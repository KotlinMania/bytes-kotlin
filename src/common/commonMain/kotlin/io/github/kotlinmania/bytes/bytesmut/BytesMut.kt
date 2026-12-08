// port-lint: source bytes_mut.rs
package io.github.kotlinmania.bytes.bytesmut

import io.github.kotlinmania.bytes.TryGetError
import io.github.kotlinmania.bytes.abort
import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.buf.bufmut.BufMut
import io.github.kotlinmania.bytes.buf.iter.IntoIter
import io.github.kotlinmania.bytes.buf.uninitslice.UninitSlice
import io.github.kotlinmania.bytes.buf.uninitslice.fromUninitSliceMaybeUninitUByteSlice
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytes.Vtable
import io.github.kotlinmania.bytes.loom.withMut
import io.github.kotlinmania.bytes.panicAdvance
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.boxed.Box
import io.github.kotlinmania.rustlang.alloc.boxed.fromRaw
import io.github.kotlinmania.rustlang.alloc.boxed.intoRaw
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.fromRawParts
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.borrow.BorrowMut
import io.github.kotlinmania.rustlang.core.cmp.Ordering.Equal
import io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater
import io.github.kotlinmania.rustlang.core.cmp.Ordering.Less
import io.github.kotlinmania.rustlang.core.cmp.cmp
import io.github.kotlinmania.rustlang.core.cmp.max
import io.github.kotlinmania.rustlang.core.cmp.min
import io.github.kotlinmania.rustlang.core.convert.AsMut
import io.github.kotlinmania.rustlang.core.convert.AsRef
import io.github.kotlinmania.rustlang.core.fmt.Arguments
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.write
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.UnresolvedTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.manuallydrop.ManuallyDrop
import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.mem.take
import io.github.kotlinmania.rustlang.core.num.checkedAdd
import io.github.kotlinmania.rustlang.core.num.checkedShl
import io.github.kotlinmania.rustlang.core.num.checkedSub
import io.github.kotlinmania.rustlang.core.num.leadingZeros
import io.github.kotlinmania.rustlang.core.num.saturatingSub
import io.github.kotlinmania.rustlang.core.num.wrappingAdd
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.ptr.constptr.asRef
import io.github.kotlinmania.rustlang.core.ptr.constptr.cast
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.constptr.offsetFrom
import io.github.kotlinmania.rustlang.core.ptr.constptr.sub
import io.github.kotlinmania.rustlang.core.ptr.constptr.wrappingAdd
import io.github.kotlinmania.rustlang.core.ptr.copy
import io.github.kotlinmania.rustlang.core.ptr.copyNonoverlapping
import io.github.kotlinmania.rustlang.core.ptr.mutptr.add
import io.github.kotlinmania.rustlang.core.ptr.mutptr.asMut
import io.github.kotlinmania.rustlang.core.ptr.mutptr.asRef
import io.github.kotlinmania.rustlang.core.ptr.mutptr.cast
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.ptr.mutptr.offsetFrom
import io.github.kotlinmania.rustlang.core.ptr.mutptr.sub
import io.github.kotlinmania.rustlang.core.ptr.mutptr.wrappingAdd
import io.github.kotlinmania.rustlang.core.ptr.nonnull.NonNull
import io.github.kotlinmania.rustlang.core.ptr.read
import io.github.kotlinmania.rustlang.core.ptr.writeBytes
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.asPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchSub
import io.github.kotlinmania.rustlang.core.sync.atomic.intoInner
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new

/**
 * A unique reference to a contiguous slice of memory.
 *
 * `BytesMut` represents a unique view into a potentially shared memory region.
 * Given the uniqueness guarantee, owners of `BytesMut` handles are able to
 * mutate the memory.
 *
 * `BytesMut` can be thought of as containing a `buf: Arc<Vec<UByte >>`, an offset
 * into `buf`, a slice length, and a guarantee that no other `BytesMut` for the
 * same `buf` overlaps with its slice. That guarantee means that a write lock
 * is not required.
 *
 * # Growth
 *
 * `BytesMut`s `BufMut` implementation will implicitly grow its buffer as
 * necessary. However, explicitly reserving the required space up-front before
 * a series of inserts will be more efficient.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 * import bytes.BytesMut
 *
 * var buf = BytesMut.withCapacity(64)
 * buf.putU8(104u.toUByte())
 * buf.putU8(101u.toUByte())
 * buf.put("llo".encodeToByteArray())
 * check(buf == "hello".encodeToByteArray())
 * // Freeze the buffer so that it can be shared
 * val a = buf.freeze()
 * // This does not allocate, instead `b` points to the same memory.
 * val b = a.clone()
 * check(a == "hello".encodeToByteArray())
 * check(b == "hello".encodeToByteArray())
 * ```
 */
public open class BytesMut internal constructor(
    ptrCtorArg: NonNull,
    internal var len: Int,
    public var cap: Int,
    dataCtorArg: MutPtr,
) : Buf<BytesMut>, BufMut<BytesMut>, AsRef<List<UByte>>, AsMut<List<UByte>>, BorrowMut<List<UByte>>, Appendable, Iterable<UByte>, AutoCloseable {
    public var ptr: NonNull = ptrCtorArg
        internal set

    public var data: MutPtr = dataCtorArg
        internal set

    override fun iterator(): Iterator<UByte> = this.intoIter().iterator()

    override fun close() {
        this.drop()
    }

    public override fun append(value: CharSequence?): Appendable { this.writeStr(value?.toString() ?: "null"); return this }

    public override fun append(value: CharSequence?, startIndex: Int, endIndex: Int): Appendable { this.writeStr((value ?: "null").subSequence(startIndex, endIndex).toString()); return this }

    public override fun append(value: Char): Appendable { this.writeStr(value.toString()); return this }

    //
    //
    // ===== BytesMut =====
    //
    //

    /**
     * Returns the number of bytes contained in this `BytesMut`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * val b = BytesMut.from("hello".encodeToByteArray())
     * check(b.len() == 5)
     * ```
     */
    public open fun len(): Int = this.len

    /**
     * Returns true if the `BytesMut` has a length of 0.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * val b = BytesMut.withCapacity(64)
     * check(b.isEmpty())
     * ```
     */
    public open fun isEmpty(): Boolean = this.len == 0

    /**
     * Returns the number of bytes the `BytesMut` can hold without reallocating.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * val b = BytesMut.withCapacity(64)
     * check(b.capacity() == 64)
     * ```
     */
    public open fun capacity(): Int = this.cap

    /**
     * Converts `self` into an immutable `Bytes`.
     *
     * The conversion is zero cost and is used to indicate that the slice
     * referenced by the handle will no longer be mutated. Once the conversion
     * is done, the handle can be cloned and shared across threads.
     *
     * # Examples
     *
     * ```ignore-wasm
     * use bytes::{BytesMut, BufMut};
     * use std.thread;
     *
     * let mut b = BytesMut.withCapacity(64);
     * b.put(&b"hello world"[..]);
     * let b1 = b.freeze();
     * let b2 = b1.clone();
     *
     * let th = thread.spawn(move || {
     *     assertEq(&b1[..], b"hello world");
     * });
     *
     * assertEq(&b2[..], b"hello world");
     * th.join().unwrap();
     * ```
     */
    public open fun freeze(): Bytes {
        val bytes = ManuallyDrop.new(this)
        return if (bytes.deref().kind() == KIND_VEC) {
            // Just re-use `Bytes` internal Vec vtable
            run {
                val off = bytes.deref().getVecPos()
                val vec = rebuildVec((bytes).deref().ptr.asPtr(), (bytes).deref().len, (bytes).deref().cap, off)
                val b: Bytes = Bytes.from(vec)
                b.advance(off)
                b
            }
        } else {
            check(bytes.deref().kind() == KIND_ARC)
            val ptr = (bytes).deref().ptr.asPtr()
            val len = (bytes).deref().len
            val data = AtomicPtr.new((bytes).deref().data)
            Bytes.withVtable((ptr).asConstPtr(), len, data, SHARED_VTABLE)
        }
    }

    /**
     * Splits the bytes into two at the given index.
     *
     * Afterwards `self` contains elements `[0, at)`, and the returned
     * `BytesMut` contains elements `[at, capacity)`. It's guaranteed that the
     * memory does not move, that is, the address of `self` does not change,
     * and the address of the returned slice is `at` bytes after that.
     *
     * This is an `O(1)` operation that just increases the reference count
     * and sets a few indices.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var a = BytesMut.from("hello world".encodeToByteArray())
     * var b = a.splitOff(5)
     * a[0] = 106u.toUByte()
     * b[0] = 33u.toUByte()
     * check(a == "jello".encodeToByteArray())
     * check(b == "!world".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * Panics if `at> capacity`.
     */
    public open fun splitOff(at: Int): BytesMut {
        check(at <= this.capacity()) { "split_off out of bounds: $at <= ${this.capacity()}" }
        return run {
            val other = this.shallowClone()
            // SAFETY: We've checked that `at` <= `self.capacity()` above.
            other.advanceUnchecked(at)
            this.cap = at
            this.len = min(this.len, at)
            other
        }
    }

    /**
     * Removes the bytes from the current view, returning them in a new
     * `BytesMut` handle.
     *
     * Afterwards, `self` will be empty, but will retain any additional
     * capacity that it had before the operation. This is identical to
     * `self.splitTo(self.len())`.
     *
     * This is an `O(1)` operation that just increases the reference count and
     * sets a few indices.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     * import bytes.BytesMut
     *
     * var buf = BytesMut.withCapacity(1024)
     * buf.put("hello world".encodeToByteArray())
     * val other = buf.split()
     * check(buf.isEmpty())
     * check(1013 == buf.capacity())
     * check(other == "hello world".encodeToByteArray())
     * ```
     */
    public open fun split(): BytesMut {
        val len = this.len()
        return this.splitTo(len)
    }

    /**
     * Splits the buffer into two at the given index.
     *
     * Afterwards `self` contains elements `[at, len)`, and the returned `BytesMut`
     * contains elements `[0, at)`.
     *
     * This is an `O(1)` operation that just increases the reference count and
     * sets a few indices.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var a = BytesMut.from("hello world".encodeToByteArray())
     * var b = a.splitTo(5)
     * a[0] = 33u.toUByte()
     * b[0] = 106u.toUByte()
     * check(a == "!world".encodeToByteArray())
     * check(b == "jello".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * Panics if `at> len`.
     */
    public open fun splitTo(at: Int): BytesMut {
        check(at <= this.len()) { "split_to out of bounds: $at <= ${this.len()}" }
        return run {
            val other = this.shallowClone()
            // SAFETY: We've checked that `at` <= `self.len()` and we know that `self.len()` <=
            // `self.capacity()`.
            this.advanceUnchecked(at)
            other.cap = at
            other.len = at
            other
        }
    }

    /**
     * Shortens the buffer, keeping the first `len` bytes and dropping the
     * rest.
     *
     * If `len` is greater than the buffer's current length, this has no
     * effect.
     *
     * Existing underlying capacity is preserved.
     *
     * The [splitOff](`Self.splitOff()`) method can emulate `truncate`, but this causes the
     * excess bytes to be returned instead of dropped.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var buf = BytesMut.from("hello world".encodeToByteArray())
     * buf.truncate(5)
     * check(buf == "hello".encodeToByteArray())
     * ```
     */
    public open fun truncate(len: Int) {
        if (len <= this.len()) {
            // SAFETY: Shrinking the buffer cannot expose uninitialized bytes.
            this.setLen(len)
        }
    }

    /**
     * Clears the buffer, removing all data. Existing capacity is preserved.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var buf = BytesMut.from("hello world".encodeToByteArray())
     * buf.clear()
     * check(buf.isEmpty())
     * ```
     */
    public open fun clear() {
        // SAFETY: Setting the length to zero cannot expose uninitialized bytes.
        this.setLen(0)
    }

    /**
     * Resizes the buffer so that `len` is equal to `newLen`.
     *
     * If `newLen` is greater than `len`, the buffer is extended by the
     * difference with each additional byte set to `value`. If `newLen` is
     * less than `len`, the buffer is simply truncated.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var buf = BytesMut.new()
     * buf.resize(3, 0x1)
     * check(buf == listOf(0x1, 0x1, 0x1))
     * buf.resize(2, 0x2)
     * check(buf == listOf(0x1, 0x1))
     * buf.resize(4, 0x3)
     * check(buf == listOf(0x1, 0x1, 0x3, 0x3))
     * ```
     */
    public open fun resize(newLen: Int, value: UByte) {
        val additional1 =
            when (val matchVal = newLen.checkedSub(this.len())) {
                null -> {
                    this.truncate(newLen)
                    return
                }
                else -> {
                    val additional = matchVal
                    additional
                }
            }
        if (additional1 == 0) {
            return
        }
        this.reserve(additional1)
        val dst = this.spareCapacityMut().asMutPtr()
        // SAFETY: `spareCapacityMut` returns a valid, properly aligned pointer and we've
        // reserved enough space to write `additional` bytes.
        writeBytes(dst, value, additional1, typeLayoutT = UnresolvedTypeLayout<MaybeUninit<UByte>>())
        // SAFETY: There are at least `newLen` initialized bytes in the buffer so no
        // uninitialized bytes are being exposed.
        this.setLen(newLen)
    }

    /**
     * Sets the length of the buffer.
     *
     * This will explicitly set the size of the buffer without actually
     * modifying the data, so it is up to the caller to ensure that the data
     * has been initialized.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var b = BytesMut.from("hello world".encodeToByteArray())
     * run {
     *     b.setLen(5)
     * }
     * check(b == "hello".encodeToByteArray())
     * run {
     *     b.setLen(11)
     * }
     * check(b == "hello world".encodeToByteArray())
     * ```
     */
    public open fun setLen(len: Int) {
        check(len <= this.cap) { "set_len out of bounds" }
        this.len = len
    }

    /**
     * Reserves capacity for at least `additional` more bytes to be inserted
     * into the given `BytesMut`.
     *
     * More than `additional` bytes may be reserved in order to avoid frequent
     * reallocations. A call to `reserve` may result in an allocation.
     *
     * Before allocating new buffer space, the function will attempt to reclaim
     * space in the existing buffer. If the current handle references a view
     * into a larger original buffer, and all other handles referencing part
     * of the same original buffer have been dropped, then the current view
     * can be copied/shifted to the front of the buffer and the handle can take
     * ownership of the full buffer, provided that the full buffer is large
     * enough to fit the requested additional capacity.
     *
     * This optimization will only happen if shifting the data from the current
     * view to the front of the buffer is not too expensive in terms of the
     * (amortized) time required. The precise condition is subject to change;
     * as of now, the length of the data being shifted needs to be at least as
     * large as the distance that it's shifted by. If the current view is empty
     * and the original buffer is large enough to fit the requested additional
     * capacity, then reallocations will never happen.
     *
     * # Examples
     *
     * In the following example, a new buffer is allocated.
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var buf = BytesMut.from("hello".encodeToByteArray())
     * buf.reserve(64)
     * check(buf.capacity() >= 69)
     * ```
     *
     * In the following example, the existing buffer is reclaimed.
     *
     * ```kotlin
     * import bytes.BufMut
     * import bytes.BytesMut
     *
     * var buf = BytesMut.withCapacity(128)
     * buf.put(List(64) { 0 })
     * val ptr = buf.asPtr()
     * val other = buf.split()
     * check(buf.isEmpty())
     * check(buf.capacity() == 64)
     * drop(other)
     * buf.reserve(128)
     * check(buf.capacity() == 128)
     * check(buf.asPtr() == ptr)
     * ```
     *
     * # Panics
     *
     * Panics if the new capacity overflows `Int`.
     */
    public open fun reserve(additional: Int) {
        val len = this.len()
        val rem = this.capacity() - len
        if (additional <= rem) {
            // The handle can already store at least `additional` more bytes, so
            // there is no further work needed to be done.
            return
        }
        // will always succeed
        this.reserveInner(additional, true)
    }

    // In separate function to allow the short-circuits in `reserve` and `tryReclaim` to
    // be inline-able. Significantly helps performance. Returns false if it did not succeed.
    public open fun reserveInner(additional: Int, allocate: Boolean): Boolean {
        val len = this.len()
        val kind = this.kind()
        if (kind == KIND_VEC) {
            // If there's enough free space before the start of the buffer, then
            // just copy the data backwards and reuse the already-allocated
            // space.
            //
            // Otherwise, since backed by a vector, use `Vec.reserve`
            //
            // We need to make sure that this optimization does not kill the
            // amortized runtimes of BytesMut's operations.
            run {
                val off = this.getVecPos()
                // Only reuse space if we can satisfy the requested additional space.
                //
                // Also check if the value of `off` suggests that enough bytes
                // have been read to account for the overhead of shifting all
                // the data (in an amortized analysis).
                // Hence the condition `off >= self.len()`.
                //
                // This condition also already implies that the buffer is going
                // to be (at least) half-empty in the end; so we do not break
                // the (amortized) runtime with future resizes of the underlying
                // `Vec`.
                //
                // [For more details check issue #524, and PR #525.]
                if (this.capacity() - this.len() + off >= additional && off >= this.len()) {
                    // There's enough space, and it's not too much overhead:
                    // reuse the space!
                    //
                    // Just move the pointer back to the start after copying
                    // data back.
                    val basePtr = this.ptr.asPtr().sub(off)
                    // Since `off >= self.len()`, the two regions don't overlap.
                    copyNonoverlapping<UByte>((this.ptr.asPtr()).asConstPtr(), basePtr, this.len, typeLayoutT = PrimitiveLayouts.U8)
                    this.ptr = vptr(basePtr)
                    this.setVecPos(0)
                    // Length stays constant, but since we moved backwards we
                    // can gain capacity back.
                    this.cap += off
                } else {
                    if (!allocate) {
                        return false
                    }
                    // Not enough space, or reusing might be too much overhead:
                    // allocate more space!
                    val v = ManuallyDrop.new(rebuildVec(this.ptr.asPtr(), this.len, this.cap, off))
                    v.deref().reserve(additional)
                    // Update the info
                    this.ptr = vptr(v.asMutPtr().add(off))
                    this.cap = v.capacity() - off
                    check(this.len == v.len() - off)
                }
                return true
            }
        }
        check(kind == KIND_ARC)
        val shared: MutPtr = this.data
        // Reserving involves abandoning the currently shared buffer and
        // allocating a new vector with the requested capacity.
        //
        // Compute the new capacity
        var newCap1 =
            run {
                val matchVal = len.checkedAdd(additional)
                when {
                    matchVal != null -> {
                        val newCap = matchVal
                        newCap
                    }
                    !allocate -> { return false }
                    else -> error("overflow")
                }
            }
        if (rustDerefPtr<Shared>(shared).isUnique()) {
            // This is the only handle to the buffer. It can be reclaimed.
            // However, before doing the work of copying data, check to make
            // sure that the vector has enough capacity.
            val v1 = rustDerefPtr<Shared>(shared).vec
            val vCapacity = v1.capacity()
            val ptr = v1.asMutPtr()
            val offset = this.ptr.asPtr().offsetFrom((ptr).asConstPtr())
            val newCapPlusOffset1 =
                run {
                    val matchVal1 = newCap1.checkedAdd(offset)
                    when {
                        matchVal1 != null -> {
                            val newCapPlusOffset = matchVal1
                            newCapPlusOffset
                        }
                        !allocate -> { return false }
                        else -> error("overflow")
                    }
                }
            // Compare the condition in the `kind == KIND_VEC` case above
            // for more details.
            if (vCapacity >= newCapPlusOffset1) {
                this.cap = newCap1
                // no copy is necessary
            } else if (vCapacity >= newCap1 && offset >= len) {
                // The capacity is sufficient, and copying is not too much
                // overhead: reclaim the buffer!
                // `offset >= len` means: no overlap
                copyNonoverlapping<UByte>((this.ptr.asPtr()).asConstPtr(), ptr, len, typeLayoutT = PrimitiveLayouts.U8)
                this.ptr = vptr(ptr)
                this.cap = v1.capacity()
            } else {
                if (!allocate) {
                    return false
                }
                // newCap is calculated in terms of `BytesMut`, not the underlying
                // `Vec`, so it does not take the offset into account.
                //
                // Thus we have to manually add it here.
                newCap1 = newCapPlusOffset1
                // The vector capacity is not sufficient. The reserve request is
                // asking for more than the initial buffer capacity. Allocate more
                // than requested if `newCap` is not much bigger than the current
                // capacity.
                //
                // There are some situations, using `reserveExact` that the
                // buffer capacity could be below `originalCapacity`, so do a
                // check.
                val double = (v1.capacity().checkedShl(1u) ?: newCap1)
                newCap1 = max(double, newCap1)
                // No space - allocate more
                //
                // The length field of `Shared.vec` is not used by the `BytesMut`;
                // instead we use the `len` field in the `BytesMut` itself. However,
                // when calling `reserve`, it doesn't guarantee that data stored in
                // the unused capacity of the vector is copied over to the new
                // allocation, so we need to ensure that we don't have any data we
                // care about in the unused capacity before calling `reserve`.
                check(offset + len <= v1.capacity())
                v1.setLen(offset + len)
                v1.reserve(newCap1 - v1.len())
                // Update the info
                this.ptr = vptr(v1.asMutPtr().add(offset, PrimitiveLayouts.U8))
                this.cap = v1.capacity() - offset
            }
            return true
        }
        if (!allocate) {
            return false
        }
        val originalCapacityRepr = rustDerefPtr<Shared>(shared).originalCapacityRepr
        val originalCapacity = originalCapacityFromRepr(originalCapacityRepr)
        newCap1 = max(newCap1, originalCapacity)
        // Create a new vector to store the data
        val v2 = ManuallyDrop.new(Vec.withCapacity(newCap1))
        // Copy the bytes
        v2.deref().extendFromSlice(this.asRef())
        // Release the shared handle. This must be done *after* the bytes are
        // copied.
        releaseShared(shared)
        // Update self
        val data = (originalCapacityRepr shl ORIGINAL_CAPACITY_OFFSET) or KIND_VEC
        this.data = invalidPtr(data)
        this.ptr = vptr(v2.asMutPtr())
        this.cap = v2.capacity()
        check(this.len == v2.len())
        return true
    }

    // I tried splitting out tryReclaimInner after the short circuits, but it was inlined
    // regardless with Rust 1.78.0 so probably not worth it

    /**
     * Attempts to cheaply reclaim already allocated capacity for at least `additional` more
     * bytes to be inserted into the given `BytesMut` and returns `true` if it succeeded.
     *
     * `tryReclaim` behaves exactly like `reserve`, except that it never allocates new storage
     * and returns a `Boolean` indicating whether it was successful in doing so:
     *
     * `tryReclaim` returns false under these conditions:
     *  - The spare capacity left is less than `additional` bytes AND
     *  - The existing allocation cannot be reclaimed cheaply or it was less than
     *    `additional` bytes in size
     *
     * Reclaiming the allocation cheaply is possible if the `BytesMut` has no outstanding
     * references through other `BytesMut`s or `Bytes` which point to the same underlying
     * storage.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var buf = BytesMut.withCapacity(64)
     * check(true == buf.tryReclaim(64))
     * check(64 == buf.capacity())
     * buf.extendFromSlice("abcd".encodeToByteArray())
     * var split = buf.split()
     * check(60 == buf.capacity())
     * check(4 == split.capacity())
     * check(false == split.tryReclaim(64))
     * check(false == buf.tryReclaim(64))
     * // The split buffer is filled with "abcd"
     * check(false == split.tryReclaim(4))
     * // buf is empty and has capacity for 60 bytes
     * check(true == buf.tryReclaim(60))
     * drop(buf)
     * check(false == split.tryReclaim(64))
     * split.clear()
     * check(4 == split.capacity())
     * check(true == split.tryReclaim(64))
     * check(64 == split.capacity())
     * ```
     */
    public open fun tryReclaim(additional: Int): Boolean {
        val len = this.len()
        val rem = this.capacity() - len
        if (additional <= rem) {
            // The handle can already store at least `additional` more bytes, so
            // there is no further work needed to be done.
            return true
        }
        return this.reserveInner(additional, false)
    }

    /**
     * Appends given bytes to this `BytesMut`.
     *
     * If this `BytesMut` object does not have enough capacity, it is resized
     * first.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var buf = BytesMut.withCapacity(0)
     * buf.extendFromSlice("aaabbb".encodeToByteArray())
     * buf.extendFromSlice("cccddd".encodeToByteArray())
     * check("aaabbbcccddd".encodeToByteArray() == buf)
     * ```
     */
    public open fun extendFromSlice(extend: List<UByte>) {
        val cnt = extend.size
        this.reserve(cnt)
        run {
            val dst = this.spareCapacityMut()
            // Reserved above
            check(dst.size >= cnt)
            copyNonoverlapping<UByte>(extend.asPtr(), dst.asMutPtr(), cnt, typeLayoutT = PrimitiveLayouts.U8)
        }
        run {
            this.advanceMut(cnt)
        }
    }

    /**
     * Absorbs a `BytesMut` that was previously split off.
     *
     * If the two `BytesMut` objects were previously contiguous and not mutated
     * in a way that causes re-allocation i.e., if `other` was created by
     * calling `splitOff` on this `BytesMut`, then this is an `O(1)` operation
     * that just decreases a reference count and sets a few indices.
     * Otherwise this method degenerates to
     * `self.extendFromSlice(other.asRef())`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * var buf = BytesMut.withCapacity(64)
     * buf.extendFromSlice("aaabbbcccddd".encodeToByteArray())
     * val split = buf.splitOff(6)
     * check("aaabbb".encodeToByteArray() == buf)
     * check("cccddd".encodeToByteArray() == split)
     * buf.unsplit(split)
     * check("aaabbbcccddd".encodeToByteArray() == buf)
     * ```
     */
    public open fun unsplit(other: BytesMut) {
        var selfMut = this
        if (selfMut.isEmpty()) {
            selfMut = other
            return
        }
        when (val matchVal = selfMut.tryUnsplit(other)) {
            is Result.Err -> {
                val other1 = matchVal.errValue()
                selfMut.extendFromSlice(other1.asRef())
            }
            else -> {}
        }
    }

    public open fun asSlice(): List<UByte> = Slice.fromRawParts(this.ptr.asPtr(), this.len)

    public open fun asSliceMut(): MutableList<UByte> = Slice.fromRawPartsMut(this.ptr.asPtr(), this.len)

    /**
     * Advance the buffer without bounds checking.
     *
     * # SAFETY
     *
     * The caller must ensure that `count` <= `self.cap`.
     */
    public open fun advanceUnchecked(count: Int) {
        // Setting the start to 0 is a no-op, so return early if this is the
        // case.
        if (count == 0) {
            return
        }
        check(count <= this.cap) { "internal: set_start out of bounds" }
        val kind = this.kind()
        if (kind == KIND_VEC) {
            // Setting the start when in vec representation is a little more
            // complicated. First, we have to track how far ahead the
            // "start" of the byte buffer from the beginning of the vec. We
            // also have to ensure that we don't exceed the maximum shift.
            val pos = this.getVecPos() + count
            if (pos <= MAX_VEC_POS) {
                this.setVecPos(pos)
            } else {
                // The repr must be upgraded to ARC. This will never happen
                // on 64 bit systems and will only happen on 32 bit systems
                // when shifting past 134,217,727 bytes. As such, we don't
                // worry too much about performance here.
                this.promoteToShared(1)
            }
        }
        // Updating the start of the view is setting `ptr` to point to the
        // new start and updating the `len` field to reflect the new length
        // of the view.
        this.ptr = vptr(this.ptr.asPtr().add(count))
        this.len = this.len.saturatingSub(count)
        this.cap -= count
    }

    public open fun tryUnsplit(other: BytesMut): Result<Unit, BytesMut> {
        if (other.capacity() == 0) {
            return Result.Ok<Unit, BytesMut>(Unit)
        }
        val ptr = this.ptr.asPtr().add(this.len)
        return if (ptr == other.ptr.asPtr() && this.kind() == KIND_ARC && other.kind() == KIND_ARC && ((this.data).rawAddress.toULong() == (other.data).rawAddress.toULong())) {
            // Contiguous blocks, just combine directly
            this.len += other.len
            this.cap += other.cap
            Result.Ok<Unit, BytesMut>(Unit)
        } else {
            Result.Err<Unit, BytesMut>(other)
        }
    }

    public open fun kind(): Int = this.data.rawAddress.toInt() and KIND_MASK

    public open fun promoteToShared(refCnt: Int) {
        check(this.kind() == KIND_VEC)
        check(refCnt == 1 || refCnt == 2)
        val originalCapacityRepr = (this.data.rawAddress.toInt() and ORIGINAL_CAPACITY_MASK) shr ORIGINAL_CAPACITY_OFFSET
        // The vec offset cannot be concurrently mutated, so there
        // should be no danger reading it.
        val off = (this.data.rawAddress.toInt()) shr VEC_POS_OFFSET
        // First, allocate a new `Shared` instance containing the
        // `Vec` fields. It's important to note that `ptr`, `len`,
        // and `cap` cannot be mutated without having `self`.
        // This means that these fields will not be concurrently
        // updated and since the buffer hasn't been promoted to an
        // `Arc`, those three fields still are the components of the
        // vector.
        val shared = Shared(vec = rebuildVec(this.ptr.asPtr(), this.len, this.cap, off), originalCapacityRepr = originalCapacityRepr, refCount = AtomicUsize.new(refCnt))
        val shared1 = Box.intoRaw(Box.new(shared))
        // The pointer should be aligned, so this assert should
        // always succeed.
        check(shared1.toInt() and KIND_MASK == KIND_ARC)
        this.data = shared1
    }

    /**
     * Makes an exact shallow clone of `self`.
     *
     * The kind of `self` doesn't matter, but this is unchecked
     * because the clone will have the same offsets. You must
     * be sure the returned value to the user doesn't allow
     * two views into the same range.
     */
    public open fun shallowClone(): BytesMut =
        if (this.kind() == KIND_ARC) {
            incrementShared(this.data)
            read<BytesMut>(NonNull.from(this).asPtr().asConstPtr())
        } else {
            this.promoteToShared(2)
            read<BytesMut>(NonNull.from(this).asPtr().asConstPtr())
        }

    public open fun getVecPos(): Int {
        check(this.kind() == KIND_VEC)
        return this.data.rawAddress.toInt() shr VEC_POS_OFFSET
    }

    public open fun setVecPos(pos: Int) {
        check(this.kind() == KIND_VEC)
        check(pos <= MAX_VEC_POS)
        this.data = invalidPtr((pos shl VEC_POS_OFFSET) or (this.data.rawAddress.toInt() and NOT_VEC_POS_MASK))
    }

    /**
     * Returns the remaining spare capacity of the buffer as a slice of `MaybeUninit<UByte>`.
     *
     * The returned slice can be used to fill the buffer with data (e.g. by
     * reading from a file) before marking the data as initialized using the
     * [setLen] method.
     *
     * [setLen]: BytesMut.setLen
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BytesMut
     *
     * // Allocate buffer big enough for 10 bytes.
     * var buf = BytesMut.withCapacity(10)
     * // Fill in the first 3 elements.
     * val uninit = buf.spareCapacityMut()
     * uninit[0].write(0)
     * uninit[1].write(1)
     * uninit[2].write(2)
     * // Mark the first 3 bytes of the buffer as being initialized.
     * run {
     *     buf.setLen(3)
     * }
     * check(buf == listOf(0, 1, 2))
     * ```
     */
    public open fun spareCapacityMut(): MutableList<MaybeUninit<UByte>> =
        run {
            val ptr = this.ptr.asPtr().add(this.len)
            val len = this.cap - this.len
            Slice.fromRawPartsMut(ptr.cast(), len)
        }

    public open fun drop() {
        val kind = this.kind()
        if (kind == KIND_VEC) {
            run {
                val off = this.getVecPos()
                // Vector storage, free the vector
                rebuildVec(this.ptr.asPtr(), this.len, this.cap, off)
            }
        } else if (kind == KIND_ARC) {
            releaseShared(this.data)
        }
    }

    public override fun remaining(): Int = this.len()

    public override fun chunk(): List<UByte> = this.asSlice()

    public override fun advance(cnt: Int) {
        check(cnt <= this.remaining()) { "cannot advance past `remaining`: $cnt <= ${this.remaining()}" }
        run {
            // SAFETY: We've checked that `cnt` <= `self.remaining()` and we know that
            // `self.remaining()` <= `self.cap`.
            this.advanceUnchecked(cnt)
        }
    }

    public override fun copyToBytes(len: Int): Bytes = this.splitTo(len).freeze()

    public override fun remainingMut(): Int {
        // Max allocation size is isize.Max.
        return Int.MAX_VALUE - this.len()
    }

    public override fun advanceMut(cnt: Int) {
        val remaining = this.cap - this.len()
        if (cnt > remaining) {
            panicAdvance(TryGetError(requested = cnt, available = remaining))
        }
        // Addition won't overflow since it is at most `self.cap`.
        this.len = this.len() + cnt
    }

    public override fun chunkMut(): UninitSlice {
        if (this.capacity() == this.len()) {
            this.reserve(64)
        }
        return fromUninitSliceMaybeUninitUByteSlice(this.spareCapacityMut())
    }

    // Specialize these methods so they can skip checking `remainingMut`
    // and `advanceMut`.
    public override fun <T : Buf<T>> put(src: T) {
        var selfMut = this
        if (!src.hasRemaining()) {
            // prevent calling `copyToBytes`->`put`->`copyToBytes` infintely when src is empty
            return
        } else if (selfMut.capacity() == 0) {
            // When capacity is zero, try reusing allocation of `src`.
            val srcCopy = src.copyToBytes(src.remaining())
            drop(src)
            run {
                val matchVal = srcCopy.tryIntoMut()
                when (matchVal) { is Result.Ok -> {
                    val bytesMut = matchVal.okValue()
                    selfMut = bytesMut
                }; is Result.Err -> {
                    val bytes = matchVal.errValue()
                    selfMut.extendFromSlice(bytes.deref())
                } }
            }
        } else {
            // In case the src isn't contiguous, reserve upfront.
            selfMut.reserve(src.remaining())
            while (src.hasRemaining()) {
                val s = src.chunk()
                val l = s.size
                selfMut.extendFromSlice(s)
                src.advance(l)
            }
        }
    }

    public override fun putSlice(src: List<UByte>) {
        this.extendFromSlice(src)
    }

    public override fun putBytes(value: UByte, cnt: Int) {
        this.reserve(cnt)
        run {
            val dst = this.spareCapacityMut()
            // Reserved above
            check(dst.size >= cnt)
            writeBytes(dst.asMutPtr(), value, cnt, typeLayoutT = UnresolvedTypeLayout<MaybeUninit<UByte>>())
            this.advanceMut(cnt)
        }
    }

    public override fun asRef(): List<UByte> = this.asSlice()

    public open fun deref(): List<UByte> = this.asRef()

    public override fun asMut(): MutableList<UByte> = this.asSliceMut()

    public open fun derefMut(): MutableList<UByte> = this.asMut()

    public open fun eq(other: BytesMut): Boolean = this.asSlice() == other.asSlice()

    public open fun partialCmp(other: BytesMut): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.cmp(other)

    public open fun cmp(other: BytesMut): io.github.kotlinmania.rustlang.core.cmp.Ordering = this.asSlice().cmp(other.asSlice())

    public override fun hashCode(): Int {
        var state = 0
        val s: List<UByte> = this.asRef()
        state = 31 * state + (s).hashCode()
        return state
    }

    public open fun borrow(): List<UByte> = this.asRef()

    public override fun borrowMut(): MutableList<UByte> = this.asMut()

    public open fun writeStr(s: String): Result<Unit, Error> =
        if (this.remainingMut() >= s.length) {
            this.putSlice(s.encodeToByteArray().map { it.toUByte() })
            Result.Ok<Unit, Error>(Unit)
        } else {
            Result.Err<Unit, Error>(Error())
        }

    public open fun writeFmt(args: Arguments): Result<Unit, Error> = write(this, args)

    public open fun clone(): BytesMut = BytesMut.from(this.deref())

    public open fun intoIter(): IntoIter<BytesMut> = IntoIter.new(this)

    public open fun <T> extend(iter: T) where T : Iterable<UByte> {
        val iter1 = iter.iterator()
        val (lower, _) = Pair(0, null)
        this.reserve(lower)
        // Note: optimize
        // 1. If self.kind() == KIND_VEC, use Vec.extend
        for (b in iter1) {
            this.putU8(b)
        }
    }

    public open fun <T> extendUByte(iter: T) where T : Iterable<UByte> {
        this.extend(Iterable { iter })
    }

    public open fun <T> extendBytes(iter: T) where T : Iterable<Bytes> {
        for (bytes in iter) {
            this.extendFromSlice(bytes.deref())
        }
    }

    //
    //
    // ===== PartialEq / PartialOrd =====
    //
    //
    public open fun eq(other: List<UByte>): Boolean = this.deref() == other

    public open fun partialCmp(other: List<UByte>): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.deref().partialCmp(other)

    public open fun eq(other: String): Boolean = this.deref() == other.encodeToByteArray().map { it.toUByte() }

    public open fun partialCmp(other: String): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.deref().partialCmp(other.encodeToByteArray().map { it.toUByte() })

    public open fun eq(other: Vec<UByte, Global>): Boolean = this == (other).asSlice()

    public open fun partialCmp(other: Vec<UByte, Global>): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.deref().partialCmp((other).asSlice())

    public open fun eq(other: RustAllocString): Boolean = this == other

    public open fun partialCmp(other: RustAllocString): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.deref().partialCmp(other.asBytes())

    public open fun eq(other: Bytes): Boolean = other == this

    public open operator fun compareTo(other: BytesMut): Int = when (this.cmp(other)) { io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1; io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1; io.github.kotlinmania.rustlang.core.cmp.Ordering.Equal -> 0 }

    public open operator fun compareTo(other: List<UByte>): Int = when (this.partialCmp(other)) { io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1; io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1; else -> 0 }

    public open operator fun compareTo(other: String): Int = when (this.partialCmp(other)) { io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1; io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1; else -> 0 }

    public open operator fun compareTo(other: Vec<UByte, Global>): Int = when (this.partialCmp(other)) { io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1; io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1; else -> 0 }

    public open operator fun compareTo(other: RustAllocString): Int = when (this.partialCmp(other)) { io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1; io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1; else -> 0 }

    public companion object {
        public operator fun invoke(
            ptr: NonNull,
            len: Int,
            cap: Int,
            data: MutPtr,
        ): BytesMut = BytesMut(
            ptrCtorArg = ptr,
            len = len,
            cap = cap,
            dataCtorArg = data,
        )

        /**
         * Creates a new `BytesMut` with the specified capacity.
         *
         * The returned `BytesMut` will be able to hold at least `capacity` bytes
         * without reallocating.
         *
         * It is important to note that this function does not specify the length
         * of the returned `BytesMut`, but only the capacity.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.BufMut
         * import bytes.BytesMut
         *
         * var bytes = BytesMut.withCapacity(64)
         * // `bytes` contains no data, even though there is capacity
         * check(bytes.len() == 0)
         * bytes.put("hello world".encodeToByteArray())
         * check(bytes == "hello world".encodeToByteArray())
         * ```
         */
        public fun withCapacity(capacity: Int): BytesMut = BytesMut.fromVec(Vec.withCapacity(capacity))

        /**
         * Creates a new `BytesMut` with default capacity.
         *
         * Resulting object has length 0 and unspecified capacity.
         * This function does not allocate.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.BufMut
         * import bytes.BytesMut
         *
         * var bytes = BytesMut.new()
         * check(0 == bytes.len())
         * bytes.reserve(2)
         * bytes.putSlice("xy".encodeToByteArray())
         * check("xy".encodeToByteArray() == bytes)
         * ```
         */
        public fun new(): BytesMut = BytesMut.withCapacity(0)

        /**
         * Creates a new `BytesMut` containing `len` zeros.
         *
         * The resulting object has a length of `len` and a capacity greater
         * than or equal to `len`. The entire length of the object will be filled
         * with zeros.
         *
         * On some platforms or allocators this function may be faster than
         * a manual implementation.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.BytesMut
         *
         * val zeros = BytesMut.zeroed(42)
         * check(zeros.capacity() >= 42)
         * check(zeros.len() == 42)
         * zeros.intoIter().forEach({ x -> check(x == 0) })
         * ```
         */
        public fun zeroed(len: Int): BytesMut = BytesMut.fromVec(Vec.fromElem(0, len))

        // private
        // For now, use a `Vec` to manage the memory for us, but we may want to
        // change that in the future to some alternate allocator strategy.
        //
        // Thus, we don't expose an easy way to construct from a `Vec` since an
        // internal change could make a simple pattern (`BytesMut.from(vec)`)
        // suddenly a lot more expensive.
        public fun fromVec(vec: Vec<UByte, Global>): BytesMut {
            val vec1 = ManuallyDrop.new(vec)
            val ptr = vptr(vec1.asMutPtr())
            val len = vec1.len()
            val cap = vec1.capacity()
            val originalCapacityRepr = originalCapacityToRepr(cap)
            val data = (originalCapacityRepr shl ORIGINAL_CAPACITY_OFFSET) or KIND_VEC
            return BytesMut(ptr = ptr, len = len, cap = cap, data = invalidPtr(data))
        }

        public fun from(src: List<UByte>): BytesMut = BytesMut.fromVec(Vec.from(src))

        public fun from(src: String): BytesMut = BytesMut.from(src.encodeToByteArray().map { it.toUByte() })

        public fun default(): BytesMut = BytesMut.new()

        public fun <T : Iterable<UByte>> fromIter(intoIter: T): BytesMut = BytesMut.fromVec(Vec.fromIter(intoIter))

        public fun <T : Iterable<UByte>> fromIterUByte(intoIter: T): BytesMut = BytesMut.fromIter(intoIter)
    }
}

// Thread-safe reference-counted container for the shared storage. This mostly
// the same as `core.sync.Arc` but without the weak counter. The ref counting
// fns are based on the ones found in `std`.
//
// The main reason to use `Shared` instead of `core.sync.Arc` is that it ends
// up making the overall code simpler and easier to reason about. This is due to
// some of the logic around setting `Inner.arc` and other ways the `arc` field
// is used. Using `Arc` ended up requiring a number of funky transmutes and
// other shenanigans to make it work.
public open class Shared internal constructor(
    vecCtorArg: Vec<UByte, Global>,
    public var originalCapacityRepr: Int,
    public var refCount: AtomicUsize,
) {
    public var vec: Vec<UByte, Global> = vecCtorArg
        internal set

    public open fun isUnique(): Boolean {
        // The goal is to check if the current handle is the only handle
        // that currently has access to the buffer. This is done by
        // checking if the `refCount` is currently 1.
        //
        // The `Acquire` ordering synchronizes with the `Release` as
        // part of the `fetchSub` in `releaseShared`. The `fetchSub`
        // operation guarantees that any mutations done in other threads
        // are ordered before the `refCount` is decremented. As such,
        // this `Acquire` will guarantee that those mutations are
        // visible to the current thread.
        return this.refCount.load(Ordering.Acquire) == 1
    }

    public companion object {
        public operator fun invoke(
            vec: Vec<UByte, Global>,
            originalCapacityRepr: Int,
            refCount: AtomicUsize,
        ): Shared = Shared(
            vecCtorArg = vec,
            originalCapacityRepr = originalCapacityRepr,
            refCount = refCount,
        )
    }
}

// Assert that the alignment of `Shared` is divisible by 2.
// Buffer storage strategy flags.
public val KIND_ARC: Int = 0x0

public val KIND_VEC: Int = 0x1

public val KIND_MASK: Int = 0x1

// The max original capacity value. Any `Bytes` allocated with a greater initial
// capacity will default to this.
public val MAX_ORIGINAL_CAPACITY_WIDTH: Int = 17

// The original capacity algorithm will not take effect unless the originally
// allocated capacity was at least 1kb in size.
public val MIN_ORIGINAL_CAPACITY_WIDTH: Int = 10

// The original capacity is stored in powers of 2 starting at 1kb to a max of
// 64kb. Representing it as such requires only 3 bits of storage.
public val ORIGINAL_CAPACITY_MASK: Int = 0x1C

public val ORIGINAL_CAPACITY_OFFSET: Int = 2

public val VEC_POS_OFFSET: Int = 5

// When the storage is in the `Vec` representation, the pointer can be advanced
// at most this value. This is due to the amount of storage available to track
// the offset is Int - number of KIND bits and number of ORIGINAL_CAPACITY
// bits.
public val MAX_VEC_POS: Int = (UInt.MAX_VALUE shr VEC_POS_OFFSET).toInt()

public val NOT_VEC_POS_MASK: Int = 0x1F

public val PTR_WIDTH: Int = 64

public fun fromBytes(src: BytesMut): Bytes = src.freeze()

//
//
// ===== Inner =====
//
//
internal fun incrementShared(ptr: MutPtr) {
    val oldSize = rustDerefPtr<Shared>(ptr).refCount.fetchAdd(1, Ordering.Relaxed)
    if (oldSize > Int.MAX_VALUE) {
        abort()
    }
}

internal fun releaseShared(ptr: MutPtr) {
    // `Shared` storage... follow the drop steps from Arc.
    if (rustDerefPtr<Shared>(ptr).refCount.fetchSub(1, Ordering.Release) != 1) {
        return
    }
    // This fence is needed to prevent reordering of use of the data and
    // deletion of the data.  Because it is marked `Release`, the decreasing
    // of the reference count synchronizes with this `Acquire` fence. This
    // means that use of the data happens before decreasing the reference
    // count, which happens before this fence, which happens before the
    // deletion of the data.
    //
    // As explained in the [Boost documentation][1],
    //
    // > It is important to enforce any possible access to the object in one
    // > thread (through an existing reference) to *happen before* deleting
    // > the object in a different thread. This is achieved by a "release"
    // > operation after dropping a reference (any access to the object
    // > through this reference must obviously happened before), and an
    // > "acquire" operation before deleting the object.
    //
    // [1]: (www.boost.org/doc/libs/1_55_0/doc/html/atomic/usageExamples.html)
    //
    // Thread sanitizer does not support atomic fences. Use an atomic load
    // instead.
    rustDerefPtr<Shared>(ptr).refCount.load(Ordering.Acquire)
    // Drop the data
    drop(Box.fromRaw(ptr))
}

internal fun originalCapacityToRepr(cap: Int): Int {
    val width = PTR_WIDTH - ((cap shr MIN_ORIGINAL_CAPACITY_WIDTH).leadingZeros().toInt())
    return min(width, MAX_ORIGINAL_CAPACITY_WIDTH - MIN_ORIGINAL_CAPACITY_WIDTH)
}

internal fun originalCapacityFromRepr(repr: Int): Int {
    if (repr == 0) {
        return 0
    }
    return 1 shl (repr + (MIN_ORIGINAL_CAPACITY_WIDTH - 1))
}

public fun List<UByte>.eq(other: BytesMut): Boolean = other == this

public fun List<UByte>.partialCmp(other: BytesMut): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.partialCmp(other)

public fun String.eq(other: BytesMut): Boolean = other == this

public fun String.partialCmp(other: BytesMut): io.github.kotlinmania.rustlang.core.cmp.Ordering? = (this.encodeToByteArray().map { it.toUByte() }).partialCmp(other)

public fun Vec<UByte, Global>.eq(other: BytesMut): Boolean = other == this

public fun Vec<UByte, Global>.partialCmp(other: BytesMut): io.github.kotlinmania.rustlang.core.cmp.Ordering? = other.partialCmp(this)

public fun RustAllocString.eq(other: BytesMut): Boolean = other == this

public fun RustAllocString.partialCmp(other: BytesMut): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.asBytes().partialCmp(other)

public fun <T> BytesMut.eq(other: T): Boolean = this == other

public fun <T> BytesMut.partialCmpPartialOrd(other: T): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.partialCmp(other)

public fun List<UByte>.eqBytesMut(other: BytesMut): Boolean = other == this

public fun List<UByte>.partialCmpBytesMut(other: BytesMut): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.partialCmp(other)

public fun String.eqBytesMut(other: BytesMut): Boolean = other == this

public fun String.partialCmpBytesMut(other: BytesMut): io.github.kotlinmania.rustlang.core.cmp.Ordering? = other.partialCmp(this)

public fun Bytes.eq(other: BytesMut): Boolean = other == this

public fun fromVecUByte(bytes: BytesMut): Vec<UByte, Global> {
    val kind = bytes.kind()
    val bytes1 = ManuallyDrop.new(bytes)
    var vec1 =
        if (kind == KIND_VEC) {
            run {
                val off = bytes1.deref().getVecPos()
                rebuildVec((bytes1).deref().ptr.asPtr(), (bytes1).deref().len, (bytes1).deref().cap, off)
            }
        } else {
            val shared = (bytes1).deref().data
            if (rustDerefPtr<Shared>(shared).isUnique()) {
                val vec = take(rustDerefPtr<Shared>(shared).vec, { Vec.new() })
                releaseShared(shared)
                vec
            } else {
                return ManuallyDrop.intoInner(bytes1).deref().toVec()
            }
        }
    val len = (bytes1).deref().len
    run {
        copy<UByte>(((bytes1).deref().ptr.asPtr()).asConstPtr(), vec1.asMutPtr(), len)
        vec1.setLen(len)
    }
    return vec1
}

internal fun vptr(ptr: MutPtr): NonNull =
    if (false) {
        (NonNull.new(ptr) ?: error("Vec pointer should be non-null"))
    } else {
        NonNull.newUnchecked(ptr)
    }

/**
 * Returns a dangling pointer with the given address. This is used to store
 * integer data in pointer fields.
 *
 * It is equivalent to `addr as * T`, but this fails on miri when strict
 * provenance checking is enabled.
 */
internal fun invalidPtr(addr: Int): MutPtr {
    val ptr = MutPtr(0L).wrappingAdd(addr)
    check(ptr.toInt() == addr)
    return ptr.cast()
}

internal fun rebuildVec(ptr: MutPtr, len: Int, cap: Int, off: Int): Vec<UByte, Global> {
    var len1 = len
    var cap1 = cap
    val ptr1 = ptr.sub(off, PrimitiveLayouts.U8)
    len1 += off
    cap1 += off
    return Vec.fromRawParts(ptr1, len1, cap1)
}

// ===== impl SharedVtable =====
public var SHARED_VTABLE: Vtable = Vtable(clone = ::sharedVClone, intoVec = ::sharedVToVec, intoMut = ::sharedVToMut, isUnique = ::sharedVIsUnique, drop = ::sharedVDrop)

internal fun sharedVClone(data: AtomicPtr, ptr: ConstPtr, len: Int): Bytes {
    val shared = (data.load(Ordering.Relaxed)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }
    incrementShared(shared)
    val data1 = AtomicPtr.new(MutPtr(shared.rawAddress, shared.rawMeta))
    return Bytes.withVtable(ptr, len, data1, SHARED_VTABLE)
}

internal fun sharedVToVec(data: AtomicPtr, ptr: ConstPtr, len: Int): Vec<UByte, Global> {
    val shared: MutPtr = data.load(Ordering.Relaxed).cast()
    return if (rustDerefPtr<Shared>(shared).isUnique()) {
        val shared1 = rustDerefPtr<Shared>(shared)
        // Drop shared
        val vec = (shared1.vec).also { shared1.vec = Vec.new() }
        releaseShared(NonNull.from(shared1).asPtr())
        // Copy back buffer
        copy<UByte>(ptr, vec.asMutPtr(), len, typeLayoutT = PrimitiveLayouts.U8)
        vec.setLen(len)
        vec
    } else {
        val v = Vec.from(Slice.fromRawParts(ptr, len))
        releaseShared(shared)
        v
    }
}

internal fun sharedVToMut(data: AtomicPtr, ptr: ConstPtr, len: Int): BytesMut {
    val shared: MutPtr = data.load(Ordering.Relaxed).cast()
    return if (rustDerefPtr<Shared>(shared).isUnique()) {
        val shared1 = rustDerefPtr<Shared>(shared)
        // The capacity is always the original capacity of the buffer
        // minus the offset from the start of the buffer
        val v = shared1.vec
        val vCapacity = v.capacity()
        val vPtr = v.asMutPtr()
        val offset = ptr.offsetFrom((vPtr).asConstPtr(), PrimitiveLayouts.U8)
        val cap = vCapacity - offset
        val ptr1 = vptr(MutPtr(ptr.rawAddress, ptr.rawMeta))
        BytesMut(ptr = ptr1, len = len, cap = cap, data = NonNull.from(shared1).asPtr())
    } else {
        val v1 = Vec.from(Slice.fromRawParts(ptr, len))
        releaseShared(shared)
        BytesMut.fromVec(v1)
    }
}

internal fun sharedVIsUnique(data: AtomicPtr): Boolean {
    val shared = data.load(Ordering.Acquire)
    val refCount = rustDerefPtr<Shared>(shared.cast()).refCount.load(Ordering.Relaxed)
    return refCount == 1
}

internal fun sharedVDrop(data: AtomicPtr, ptr: ConstPtr, len: Int) {
    data.withMut({ shared ->
        releaseShared(((shared).read()).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })
    })
}

// compile-fails

/**
 * ```compile_fail
 * use bytes.BytesMut;
 * @deny(unusedMustUse)
 * {
 *     let mut b1 = BytesMut.from("hello world");
 *     b1.splitTo(6);
 * }
 * ```
 */
internal fun splitToMustUse() {}

/**
 * ```compile_fail
 * use bytes.BytesMut;
 * @deny(unusedMustUse)
 * {
 *     let mut b1 = BytesMut.from("hello world");
 *     b1.splitOff(6);
 * }
 * ```
 */
internal fun splitOffMustUse() {}

/**
 * ```compile_fail
 * use bytes.BytesMut;
 * @deny(unusedMustUse)
 * {
 *     let mut b1 = BytesMut.from("hello world");
 *     b1.split();
 * }
 * ```
 */
internal fun splitMustUse() {}
