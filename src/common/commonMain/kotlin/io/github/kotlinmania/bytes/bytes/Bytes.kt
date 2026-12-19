// port-lint: source bytes.rs
package io.github.kotlinmania.bytes.bytes

import io.github.kotlinmania.bytes.abort
import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.buf.iter.IntoIter
import io.github.kotlinmania.bytes.buf.iter.next
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.bytes.loom.withMut
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.alloc.dealloc
import io.github.kotlinmania.rustlang.alloc.boxed.Box
import io.github.kotlinmania.rustlang.alloc.boxed.fromRaw
import io.github.kotlinmania.rustlang.alloc.boxed.intoRaw
import io.github.kotlinmania.rustlang.alloc.boxed.new
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.fromIteratorFromIterVecT
import io.github.kotlinmania.rustlang.alloc.vec.fromRawParts
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.alloc.layout.Layout
import io.github.kotlinmania.rustlang.core.cmp.cmp
import io.github.kotlinmania.rustlang.core.cmp.partialCmp
import io.github.kotlinmania.rustlang.core.convert.AsRef
import io.github.kotlinmania.rustlang.core.fmt.DebugStruct
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.forget
import io.github.kotlinmania.rustlang.core.mem.linearSliceView
import io.github.kotlinmania.rustlang.core.mem.manuallydrop.ManuallyDrop
import io.github.kotlinmania.rustlang.core.mem.replace
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.num.checkedAdd
import io.github.kotlinmania.rustlang.core.ops.range.Bound
import io.github.kotlinmania.rustlang.core.ops.range.RangeBounds
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.ptr.constptr.isNull
import io.github.kotlinmania.rustlang.core.ptr.constptr.offsetFrom
import io.github.kotlinmania.rustlang.core.ptr.constptr.wrappingAdd
import io.github.kotlinmania.rustlang.core.ptr.copy
import io.github.kotlinmania.rustlang.core.ptr.eq
import io.github.kotlinmania.rustlang.core.ptr.mutptr.cast
import io.github.kotlinmania.rustlang.core.ptr.nonnull.NonNull
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.raw.fromRawParts
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.compareExchange
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchSub
import io.github.kotlinmania.rustlang.core.sync.atomic.intoInner
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.toUsize

public fun interface FnCallback {
    public operator fun invoke(arg0: AtomicPtr): Boolean
}

public fun interface FnCallback1 {
    public operator fun invoke(arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize)
}

public fun interface FnCallback2 {
    public operator fun invoke(arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize): Bytes
}

public fun interface VtableIntoVecCallback {
    public operator fun invoke(arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize): Vec<UByte, Global>
}

public fun interface VtableIntoMutCallback {
    public operator fun invoke(arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize): BytesMut
}

public fun interface PromotableToVecFCallback {
    public operator fun invoke(arg0: MutPtr): MutPtr
}

/**
 * A cheaply cloneable and sliceable chunk of contiguous memory.
 *
 * `Bytes` is an efficient container for storing and operating on contiguous
 * slices of memory. It is intended for use primarily in networking code, but
 * could have applications elsewhere as well.
 *
 * `Bytes` values facilitate zero-copy network programming by allowing multiple
 * `Bytes` objects to point to the same underlying memory.
 *
 * `Bytes` does not have a single implementation. It is an interface, whose
 * exact behavior is implemented through dynamic dispatch in several underlying
 * implementations of `Bytes`.
 *
 * All `Bytes` implementations must fulfill the following requirements:
 * - They are cheaply cloneable and thereby shareable between an unlimited amount
 *   of components, for example by modifying a reference count.
 * - Instances can be sliced to refer to a subset of the original buffer.
 *
 * ```kotlin
 * import bytes.Bytes
 *
 * var mem = Bytes.from("Hello world")
 * val a = mem.slice(0 until 5)
 * check(a == "Hello")
 * val b = mem.splitTo(6)
 * check(mem == "world")
 * check(b == "Hello ")
 * ```
 *
 * # Memory layout
 *
 * The `Bytes` struct itself is fairly small, limited to 4 `Usize` fields used
 * to track information about which segment of the underlying memory the
 * `Bytes` handle has access to.
 *
 * `Bytes` keeps both a pointer to the shared state containing the full memory
 * slice and a pointer to the start of the region visible by the handle.
 * `Bytes` also tracks the length of its view into the memory.
 *
 * # Sharing
 *
 * `Bytes` contains a vtable, which allows implementations of `Bytes` to define
 * how sharing/cloning is implemented in detail.
 * When `Bytes.clone()` is called, `Bytes` will call the vtable function for
 * cloning the backing storage in order to share it behind multiple `Bytes`
 * instances.
 *
 * For `Bytes` implementations which refer to constant memory (e.g. created
 * via `Bytes.fromStatic()`) the cloning implementation will be a no-op.
 *
 * For `Bytes` implementations which point to a reference counted shared storage
 * (e.g. an `Arc<[UByte]>`), sharing will be implemented by increasing the
 * reference count.
 *
 * Due to this mechanism, multiple `Bytes` instances may point to the same
 * shared memory region.
 * Each `Bytes` instance can point to different sections within that
 * memory region, and `Bytes` instances may or may not have overlapping views
 * into the memory.
 *
 * The following diagram visualizes a scenario where 2 `Bytes` instances make
 * use of an `Arc`-based backing storage, and provide access to different views:
 *
 * ```text
 *
 *    Arc ptrs                   ┌─────────┐
 *    ________________________ / │ Bytes 2 │
 *   /                           └─────────┘
 *  /          ┌───────────┐     |         |
 * |_________/ │  Bytes 1  │     |         |
 * |           └───────────┘     |         |
 * |           |           | ___/ data     | tail
 * |      data |      tail |/              |
 * v           v           v               v
 * ┌─────┬─────┬───────────┬───────────────┬─────┐
 * │ Arc │     │           │               │     │
 * └─────┴─────┴───────────┴───────────────┴─────┘
 * ```
 */
public open class Bytes internal constructor(
    ptrCtorArg: ConstPtr,
    internal var len: Usize,
    dataCtorArg: AtomicPtr,
    public var vtable: Vtable,
) : Buf<Bytes>,
    AsRef<List<UByte>>,
    Iterable<UByte>,
    AutoCloseable {
    public var ptr: ConstPtr = ptrCtorArg
        internal set

    // inlined "trait object"
    public var data: AtomicPtr = dataCtorArg
        internal set

    override fun iterator(): Iterator<UByte> =
        object : AbstractIterator<UByte>() {
            private val iter = this@Bytes.intoIter()
            override fun computeNext() {
                when (val v = iter.next()) {
                    null -> done()
                    else -> setNext(v)
                }
            }
        }

    override fun close() {
        this.drop()
    }

    /**
     * Returns the number of bytes contained in this `Bytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * val b = Bytes.from("hello".encodeToByteArray().toUByteArray())
     * check(b.len() == 5u.toUsize())
     * ```
     */
    public open fun len(): Usize = this.len

    /**
     * Returns true if the `Bytes` has a length of 0.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * val b = Bytes.new()
     * check(b.isEmpty())
     * ```
     */
    public open fun isEmpty(): Boolean = this.len == 0u.toUsize()

    /**
     * Returns true if this is the only reference to the data and
     * `Into<BytesMut>` would avoid cloning the underlying buffer.
     *
     * Always returns false if the data is backed by a [static slice](Bytes.fromStatic),
     * or an [owner](Bytes.fromOwner).
     *
     * The result of this method may be invalidated immediately if another
     * thread clones this value while this is being called. Ensure you have
     * unique access to this value (`Bytes`) first if you need to be
     * certain the result is valid (i.e. for safety reasons).
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * val a = Bytes.from(Vec.from(listOf(1, 2, 3)))
     * check(a.isUnique())
     * val b = a.clone()
     * check(!a.isUnique())
     * ```
     */
    public open fun isUnique(): Boolean = (this.vtable.isUnique)(this.data)

    /**
     * Returns a slice of self for the provided range.
     *
     * This will increment the reference count for the underlying memory and
     * return a new `Bytes` handle set to the slice.
     *
     * This operation is `O(1)`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * val a = Bytes.from("hello world".encodeToByteArray().toUByteArray())
     * val b = a.slice(2 until 5)
     * check(b == "llo".encodeToByteArray().toUByteArray())
     * ```
     *
     * # Panics
     *
     * Requires that `begin <= end` and `end <= self.len()`, otherwise slicing
     * will panic.
     */
    public open fun slice(range: RangeBounds<Usize>): Bytes {
        val len = this.len()
        val begin =
            when (val matchVal = range.startBound()) {
                is Bound.Included -> {
                    val (n) = matchVal
                    n
                }
                is Bound.Excluded -> {
                    val (n1) = matchVal
                    (n1.checkedAdd(1u.toUsize()) ?: error("out of range"))
                }
                is Bound.Unbounded -> 0u.toUsize()
            }
        val end =
            when (val matchVal1 = range.endBound()) {
                is Bound.Included -> {
                    val (n2) = matchVal1
                    (n2.checkedAdd(1u.toUsize()) ?: error("out of range"))
                }
                is Bound.Excluded -> {
                    val (n3) = matchVal1
                    n3
                }
                is Bound.Unbounded -> len
            }
        check(begin <= end) { "range start must not be greater than end: $begin <= $end" }
        check(end <= len) { "range end out of bounds: $end <= $len" }
        if (end == begin) {
            return Bytes.newEmptyWithPtr(this.ptr.wrappingAdd(begin, PrimitiveLayouts.U8))
        }
        val ret = this.clone()
        ret.len = end - begin
        ret.ptr = ret.ptr.add(begin, PrimitiveLayouts.U8)
        return ret
    }

    /**
     * Returns a slice of self that is equivalent to the given `subset`.
     *
     * When processing a `Bytes` buffer with other tools, one often gets a
     * `[UByte]` which is in fact a slice of the `Bytes`, i.e. a subset of it.
     * This function turns that `[UByte]` into another `Bytes`, as if one had
     * called `self.slice()` with the offsets that correspond to `subset`.
     *
     * This operation is `O(1)`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * val bytes = Bytes.from("012345678".encodeToByteArray().toUByteArray())
     * val asSlice = bytes.asRef()
     * val subset = asSlice[2 until 6]
     * val subslice = bytes.sliceRef(subset)
     * check(subslice == "2345".encodeToByteArray().toUByteArray())
     * ```
     *
     * # Panics
     *
     * Requires that the given `sub` slice is in fact contained within the
     * `Bytes` buffer; otherwise this function will panic.
     */
    public open fun sliceRef(subset: List<UByte>): Bytes {
        // Empty slice and empty Bytes may have their pointers reset
        // so explicitly allow empty slice to be a subslice of any slice.
        if (subset.isEmpty()) {
            return Bytes.new()
        }
        val bytesP = this.deref().asPtr().rawAddress.toUsize()
        val bytesLen = this.len()
        val subP = subset.asPtr().rawAddress.toUsize()
        val subLen = subset.size.toUsize()
        check(subP >= bytesP) { "subset pointer (${subset.asPtr()}) is smaller than self pointer (${this.deref().asPtr()})" }
        check(subP + subLen <= bytesP + bytesLen) { "subset is out of bounds: self = (${this.deref().asPtr()}, $bytesLen), subset = (${subset.asPtr()}, $subLen)" }
        val subOffset = subP - bytesP
        return this.slice(run { val rStart: Usize = subOffset; val rEnd: Usize = (subOffset + subLen); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
    }

    /**
     * Splits the bytes into two at the given index.
     *
     * Afterwards `self` contains elements `[0, at)`, and the returned `Bytes`
     * contains elements `[at, len)`. It's guaranteed that the memory does not
     * move, that is, the address of `self` does not change, and the address of
     * the returned slice is `at` bytes after that.
     *
     * This is an `O(1)` operation that just increases the reference count and
     * sets a few indices.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * var a = Bytes.from("hello world".encodeToByteArray().toUByteArray())
     * val b = a.splitOff(5)
     * check(a == "hello".encodeToByteArray().toUByteArray())
     * check(b == " world".encodeToByteArray().toUByteArray())
     * ```
     *
     * # Panics
     *
     * Panics if `at> len`.
     */
    public open fun splitOff(at: Usize): Bytes {
        if (at == this.len()) {
            return Bytes.newEmptyWithPtr(this.ptr.wrappingAdd(at, PrimitiveLayouts.U8))
        }
        if (at == 0u.toUsize()) {
            return replace(this, Bytes.newEmptyWithPtr(this.ptr))
        }
        check(at <= this.len()) { "split_off out of bounds: $at <= ${this.len()}" }
        val ret = this.clone()
        this.len = at
        ret.incStart(at)
        return ret
    }

    /**
     * Splits the bytes into two at the given index.
     *
     * Afterwards `self` contains elements `[at, len)`, and the returned
     * `Bytes` contains elements `[0, at)`.
     *
     * This is an `O(1)` operation that just increases the reference count and
     * sets a few indices.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * var a = Bytes.from("hello world".encodeToByteArray().toUByteArray())
     * val b = a.splitTo(5)
     * check(a == " world".encodeToByteArray().toUByteArray())
     * check(b == "hello".encodeToByteArray().toUByteArray())
     * ```
     *
     * # Panics
     *
     * Panics if `at> len`.
     */
    public open fun splitTo(at: Usize): Bytes {
        if (at == this.len()) {
            val endPtr = this.ptr.wrappingAdd(at, PrimitiveLayouts.U8)
            return replace(this, Bytes.newEmptyWithPtr(endPtr))
        }
        if (at == 0u.toUsize()) {
            return Bytes.newEmptyWithPtr(this.ptr)
        }
        check(at <= this.len()) { "split_to out of bounds: $at <= ${this.len()}" }
        val ret = this.clone()
        this.incStart(at)
        ret.len = at
        return ret
    }

    /**
     * Shortens the buffer, keeping the first `len` bytes and dropping the
     * rest.
     *
     * If `len` is greater than the buffer's current length, this has no
     * effect.
     *
     * The [splitOff](`Self.splitOff()`) method can emulate `truncate`, but this causes the
     * excess bytes to be returned instead of dropped.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * var buf = Bytes.from("hello world".encodeToByteArray().toUByteArray())
     * buf.truncate(5)
     * check(buf == "hello".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun truncate(len: Usize) {
        if (len < this.len) {
            // The Vec "promotable" vtables do not store the capacity,
            // so we cannot truncate while using this repr. We *have* to
            // promote using `splitOff` so the capacity can be stored.
            if ((this.vtable === PROMOTABLE_EVEN_VTABLE) || (this.vtable === PROMOTABLE_ODD_VTABLE)) {
                drop(this.splitOff(len))
            } else {
                this.len = len
            }
        }
    }

    /**
     * Clears the buffer, removing all data.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     *
     * var buf = Bytes.from("hello world".encodeToByteArray().toUByteArray())
     * buf.clear()
     * check(buf.isEmpty())
     * ```
     */
    public open fun clear() {
        this.truncate(0u.toUsize())
    }

    /**
     * Try to convert self into `BytesMut`.
     *
     * If `self` is unique for the entire original buffer, this will succeed
     * and return a `BytesMut` with the contents of `self` without copying.
     * If `self` is not unique for the entire original buffer, this will fail
     * and return self.
     *
     * This will also always fail if the buffer was constructed via either
     * [fromOwner](Bytes.fromOwner) or [fromStatic](Bytes.fromStatic).
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Bytes
     * import bytes.BytesMut
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * val bytes = Bytes.from(Vec.from(("hello".encodeToByteArray().toUByteArray()).toList(), PrimitiveLayouts.U8))
     * check((bytes.tryIntoMut()).rustEquals(Result.Ok(BytesMut.from("hello".encodeToByteArray().toUByteArray()))))
     * ```
     */
    public open fun tryIntoMut(): Result<BytesMut, Bytes> =
        if (this.isUnique()) {
            Result.Ok<BytesMut, Bytes>(BytesMut.from(this.deref()))
        } else {
            Result.Err<BytesMut, Bytes>(this)
        }

    // private
    public open fun asSlice(): List<UByte> = linearSliceView(this.ptr, this.len, PrimitiveLayouts.U8)

    public open fun incStart(by: Usize) {
        // should already be asserted, but debug assert for tests
        check(this.len >= by) { "internal: inc_start out of bounds" }
        this.len -= by
        this.ptr = this.ptr.add(by, PrimitiveLayouts.U8)
    }

    // Vtable must enforce this behavior

    public open fun drop() {
        (this.vtable.drop)(this.data, this.ptr, this.len)
    }

    public open fun clone(): Bytes = (this.vtable.clone)(this.data, this.ptr, this.len)

    public override fun remaining(): Usize = this.len()

    public override fun chunk(): List<UByte> = this.asSlice()

    public override fun advance(cnt: Usize) {
        check(cnt <= this.len()) { "cannot advance past `remaining`: $cnt <= ${this.len()}" }
        run {
            this.incStart(cnt)
        }
    }

    public override fun copyToBytes(len: Usize): Bytes = this.splitTo(len)

    public open fun deref(): List<UByte> = this.asSlice()

    public override fun asRef(): List<UByte> = this.asSlice()

    public override fun hashCode(): Int {
        var state = 0
        state = 31 * state + (this.asSlice()).hashCode()
        return state
    }

    public open fun borrow(): List<UByte> = this.asSlice()

    public open fun intoIter(): IntoIter<Bytes> = IntoIter.new(this)

    // impl Eq
    public open fun eq(other: Bytes): Boolean = this.asSlice() == other.asSlice()

    public open fun partialCmp(other: Bytes): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.cmp(other)

    public open fun cmp(other: Bytes): io.github.kotlinmania.rustlang.core.cmp.Ordering = this.asSlice().cmp(other.asSlice())

    public open fun eq(other: List<UByte>): Boolean = this.asSlice() == other

    public open fun partialCmp(other: List<UByte>): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.asSlice().partialCmp(other)

    public open fun eq(other: String): Boolean = this.asSlice() == other.encodeToByteArray().map { it.toUByte() }

    public open fun partialCmp(other: String): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.asSlice().partialCmp(other.encodeToByteArray().map { it.toUByte() })

    public open fun eq(other: Vec<UByte, Global>): Boolean = this.deref() == (other).asSlice()

    public open fun partialCmp(other: Vec<UByte, Global>): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.asSlice().partialCmp((other).asSlice())

    public open fun eq(other: RustAllocString): Boolean = this.eq(other)

    public open fun partialCmp(other: RustAllocString): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.asSlice().partialCmp(other.asBytes())

    public open operator fun compareTo(other: Bytes): Int =
        when (this.cmp(other)) {
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Equal -> 0
        }

    public open operator fun compareTo(other: List<UByte>): Int =
        when (this.partialCmp(other)) {
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1
            else -> 0
        }

    public open operator fun compareTo(other: String): Int =
        when (this.partialCmp(other)) {
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1
            else -> 0
        }

    public open operator fun compareTo(other: Vec<UByte, Global>): Int =
        when (this.partialCmp(other)) {
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1
            else -> 0
        }

    public open operator fun compareTo(other: RustAllocString): Int =
        when (this.partialCmp(other)) {
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Less -> -1
            io.github.kotlinmania.rustlang.core.cmp.Ordering.Greater -> 1
            else -> 0
        }

    override fun equals(other: Any?): Boolean =
        when (other) {
            is Bytes -> this.eq(other)
            is String -> this.eq(other)
            is RustAllocString -> this.eq(other)
            else -> false
        }

    public companion object {
        public operator fun invoke(
            ptr: ConstPtr,
            len: Usize,
            data: AtomicPtr,
            vtable: Vtable,
        ): Bytes = Bytes(
            ptrCtorArg = ptr,
            len = len,
            dataCtorArg = data,
            vtable = vtable,
        )

        /**
         * Creates a new empty `Bytes`.
         *
         * This will not allocate and the returned `Bytes` handle will be empty.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.Bytes
         *
         * val b = Bytes.new()
         * check(b == "".encodeToByteArray().toUByteArray())
         * ```
         */
        public fun new(): Bytes {
            // Make it a named const to work around
            // "unsizing casts are not allowed in const fn"
            val EMPTY: List<UByte> = listOf()
            return Bytes.fromStatic(EMPTY)
        }

        /**
         * Creates a new `Bytes` from a static slice.
         *
         * The returned `Bytes` will point directly to the static slice. There is
         * no allocating or copying.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.Bytes
         *
         * val b = Bytes.fromStatic("hello".encodeToByteArray().toUByteArray())
         * check(b == "hello".encodeToByteArray().toUByteArray())
         * ```
         */
        public fun fromStatic(bytes: List<UByte>): Bytes = Bytes(ptr = bytes.asPtr(), len = bytes.size.toUsize(), data = AtomicPtr.new(MutPtr(0L)), vtable = STATIC_VTABLE)

        /**
         * Creates a new `Bytes` with length zero and the given pointer as the address.
         */
        public fun newEmptyWithPtr(ptr: ConstPtr): Bytes {
            check(!ptr.isNull())
            // Detach this pointer's provenance from whichever allocation it came from, and reattach it
            // to the provenance of the fake ZST [u8;0] at the same address.
            val ptr1 = withoutProvenance(ptr.rawAddress.toUsize())
            return Bytes(ptr = ptr1, len = 0u.toUsize(), data = AtomicPtr.new(MutPtr(0L)), vtable = STATIC_VTABLE)
        }

        /**
         * Create [Bytes] with a buffer whose scope is controlled
         * via an explicit owner.
         *
         * A common use case is to zero-copy construct from mapped memory.
         *
         * ```kotlin
         * import bytes.Bytes
         * import io.github.kotlinmania.rustlang.core.result.Result
         * import memmap2.Mmap
         *
         * val file = when (val tryResult = File.open("uploadBundle.tar.gz")) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
         * val mmap = when (val tryResult = Mmap.map(file)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
         * val b = Bytes.fromOwner(mmap)
         * return Result.Ok(Unit)
         * ```
         *
         * The `owner` will be transferred to the constructed [Bytes] object, which
         * will ensure it is dropped once all remaining clones of the constructed
         * object are dropped. The owner will then be responsible for dropping the
         * specified region of memory as part of its [Drop] implementation.
         *
         * Note that converting [Bytes] constructed from an owner into a [BytesMut]
         * will always create a deep copy of the buffer into newly allocated memory.
         */
        public fun fromOwner(owner: List<UByte>): Bytes {
            // Safety & Miri:
            // The ownership of `owner` is first transferred to the `Owned` wrapper and `Bytes` object.
            // This ensures that the owner is pinned in memory, allowing us to call `.asRef()` safely
            // since the scope of the owner is controlled by the scope of the new `Bytes` object,
            // and the scope of the resulting borrowed `[UByte]` matches that of the owner.
            // Note that this remains safe so long as we only call `.asRef()` once.
            //
            // There are some additional special considerations here:
            // * We rely on Bytes's Drop impl to clean up memory should `.asRef()` panic.
            // * Setting the `ptr` and `len` on the bytes object last (after moving the owner to
            // Bytes) allows Miri checks to pass since it avoids obtaining the `[UByte]` slice
            // from a stack-owned Holder.
            // More details on this: https://github.com/tokio-rs/bytes/pull/742/#discussionR1813375863
            // and: https://github.com/tokio-rs/bytes/pull/742/#discussionR1813316032
            val owned = Box.intoRaw(Box.new(Owned(refCnt = AtomicUsize.new(1u.toUsize()), owner = owner), NativeHandleTypeLayout<Owned<List<UByte>>>()))
            val ret = Bytes(ptr = (NonNull.dangling().asPtr()).asConstPtr(), len = 0u.toUsize(), data = AtomicPtr.new(owned), vtable = Owned.VTABLE<List<UByte>>())
            val buf = rustDerefPtr<Owned<List<UByte>>>(owned).owner
            ret.ptr = buf.asPtr()
            ret.len = buf.size.toUsize()
            return ret
        }

        /**
         * Creates `Bytes` instance from slice, by copying it.
         */
        public fun copyFromSlice(data: List<UByte>): Bytes = Bytes.from(Vec.from(data, PrimitiveLayouts.U8))

        public fun withVtable(ptr: ConstPtr, len: Usize, data: AtomicPtr, vtable: Vtable): Bytes = Bytes(ptr = ptr, len = len, data = data, vtable = vtable)

        public fun <T : Iterable<UByte>> fromIter(intoIter: T): Bytes = Bytes.from(fromIteratorFromIterVecT(intoIter, PrimitiveLayouts.U8))

        // impl From
        public fun default(): Bytes = Bytes.new()

        public fun from(slice: List<UByte>): Bytes = Bytes.fromStatic(slice)

        public fun from(slice: String): Bytes = Bytes.fromStatic(slice.encodeToByteArray().map { it.toUByte() })

        public fun from(vec: Vec<UByte, Global>): Bytes {
            val vec1 = ManuallyDrop.new(vec)
            val ptr = vec1.deref().asMutPtr()
            val len = vec1.deref().len()
            val cap = vec1.deref().capacity()
            // Avoid an extra allocation if possible.
            if (len == cap) {
                val vec2 = ManuallyDrop.intoInner(vec1)
                return Bytes.from(vec2.intoBoxedSlice())
            }
            val shared = Shared(buf = ptr, cap = cap, refCnt = AtomicUsize.new(1u.toUsize()))
            try {
                val shared1 = Box.intoRaw(Box.new(shared, NativeHandleTypeLayout<Shared>()))
                // The pointer should be aligned, so this assert should
                // always succeed.
                check(0u.toUsize() == (shared1.rawAddress.toUsize() and KIND_MASK)) { "internal: Box<Shared> should have an aligned pointer" }
                return Bytes(ptr = (ptr).asConstPtr(), len = len, data = AtomicPtr.new(MutPtr(shared1.rawAddress, shared1.rawMeta)), vtable = SHARED_VTABLE)
            } finally {
                shared.drop()
            }
        }

        public fun fromBoxUByteSlice(slice: List<UByte>): Bytes {
            // Holder<[u8]> doesn't contain a heap allocation for empty slices,
            // so the pointer isn't aligned enough for the KIND_VEC stashing to
            // work.
            if (slice.isEmpty()) {
                return Bytes.new()
            }
            val len = slice.size.toUsize()
            val ptr = (Box.intoRaw(Box.new(slice, NativeHandleTypeLayout<List<UByte>>()))).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }
            return if (ptr.rawAddress.toUsize() and 0x1u == 0u.toUsize()) {
                val data = ptrMap(ptr, { addr: Usize -> addr or KIND_VEC })
                Bytes(ptr = (ptr).asConstPtr(), len = len, data = AtomicPtr.new(data), vtable = PROMOTABLE_EVEN_VTABLE)
            } else {
                Bytes(ptr = (ptr).asConstPtr(), len = len, data = AtomicPtr.new(ptr), vtable = PROMOTABLE_ODD_VTABLE)
            }
        }

        public fun from(s: RustAllocString): Bytes = Bytes.from(s.intoBytes().asSlice())
    }
}

public open class Vtable(
    /**
     * fn(data, ptr, len)
     */
    public var clone: FnCallback2,
    /**
     * fn(data, ptr, len)
     *
     * `into_ *` consumes the `Bytes`, returning the respective value.
     */
    public var intoVec: VtableIntoVecCallback,
    public var intoMut: VtableIntoMutCallback,
    /**
     * fn(data)
     */
    public var isUnique: FnCallback,
    /**
     * fn(data, ptr, len)
     */
    public var drop: FnCallback1,
) {
    // ===== impl Vtable =====
    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            DebugStruct(f, "Vtable")
                .field("clone", (constPtrFromRustCast(this.clone)))
                .field("drop", (constPtrFromRustCast(this.drop)))
                .finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object
}

public fun List<UByte>.eq(other: Bytes): Boolean = other.deref() == this

public fun List<UByte>.partialCmp(other: Bytes): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.partialCmp(other)

public fun String.eq(other: Bytes): Boolean = other.eq(this)

public fun String.partialCmp(other: Bytes): io.github.kotlinmania.rustlang.core.cmp.Ordering? = (this.encodeToByteArray().map { it.toUByte() }).partialCmp(other)

public fun Vec<UByte, Global>.eq(other: Bytes): Boolean = other.eq(this)

public fun Vec<UByte, Global>.partialCmp(other: Bytes): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.partialCmp(other)

public fun RustAllocString.eq(other: Bytes): Boolean = other == this

public fun RustAllocString.partialCmp(other: Bytes): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.asBytes().partialCmp(other)

public fun List<UByte>.eqBytes(other: Bytes): Boolean = other.deref() == this

public fun List<UByte>.partialCmpBytes(other: Bytes): io.github.kotlinmania.rustlang.core.cmp.Ordering? = this.partialCmp(other)

public fun String.eqBytes(other: Bytes): Boolean = other.eq(this)

public fun String.partialCmpBytes(other: Bytes): io.github.kotlinmania.rustlang.core.cmp.Ordering? = (this.encodeToByteArray().map { it.toUByte() }).partialCmp(other)

/**
 * Convert self into `BytesMut`.
 *
 * If `bytes` is unique for the entire original buffer, this will return a
 * `BytesMut` with the contents of `bytes` without copying.
 * If `bytes` is not unique for the entire original buffer, this will make
 * a copy of `bytes` subset of the original buffer in a new `BytesMut`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.Bytes
 * import bytes.BytesMut
 *
 * val bytes = Bytes.from(Vec.from(("hello".encodeToByteArray().toUByteArray()).toList(), PrimitiveLayouts.U8))
 * check(BytesMut.from(bytes) == BytesMut.from("hello".encodeToByteArray().toUByteArray()))
 * ```
 */
public fun fromBytesMut(bytes: Bytes): BytesMut {
    val bytes1 = ManuallyDrop.new(bytes)
    return ((bytes1).deref().vtable.intoMut)((bytes1).deref().data, (bytes1).deref().ptr, (bytes1).deref().len)
}

public fun fromVecUByte(bytes: Bytes): Vec<UByte, Global> {
    val bytes1 = ManuallyDrop.new(bytes)
    return ((bytes1).deref().vtable.intoVec)((bytes1).deref().data, (bytes1).deref().ptr, (bytes1).deref().len)
}

// ===== impl StaticVtable =====
public val STATIC_VTABLE: Vtable
    get() = Vtable(clone = ::staticClone, intoVec = ::staticToVec, intoMut = ::staticToMut, isUnique = ::staticIsUnique, drop = ::staticDrop)

internal fun staticClone(arg0: AtomicPtr, ptr: ConstPtr, len: Usize): Bytes {
    val slice = linearSliceView(ptr, len, PrimitiveLayouts.U8)
    return Bytes.fromStatic(slice)
}

internal fun staticToVec(arg0: AtomicPtr, ptr: ConstPtr, len: Usize): Vec<UByte, Global> {
    val slice = linearSliceView(ptr, len, PrimitiveLayouts.U8)
    return Vec.from(slice, PrimitiveLayouts.U8)
}

internal fun staticToMut(arg0: AtomicPtr, ptr: ConstPtr, len: Usize): BytesMut {
    val slice = linearSliceView(ptr, len, PrimitiveLayouts.U8)
    return BytesMut.from(slice)
}

internal fun staticIsUnique(arg0: AtomicPtr): Boolean = false

internal fun staticDrop(arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize) {
    // nothing to drop for &static [u8]
}

// ===== impl OwnedVtable =====
public open class Owned<T>(
    public var refCnt: AtomicUsize,
    public var owner: T,
) {
    public companion object {
        public fun <T> VTABLE(): Vtable = Vtable(clone = { arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize -> ownedClone<T>(arg0, arg1, arg2) }, intoVec = { arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize -> ownedToVec<T>(arg0, arg1, arg2) }, intoMut = { arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize -> ownedToMut<T>(arg0, arg1, arg2) }, isUnique = ::ownedIsUnique, drop = { arg0: AtomicPtr, arg1: ConstPtr, arg2: Usize -> ownedDrop<T>(arg0, arg1, arg2) })
    }
}

internal fun <T> ownedClone(data: AtomicPtr, ptr: ConstPtr, len: Usize): Bytes {
    val owned = data.load(Ordering.Relaxed)
    val oldCnt = rustDerefPtr<AtomicUsize>(owned.cast()).fetchAdd(1u.toUsize(), Ordering.Relaxed)
    if (oldCnt > Usize.MAX_VALUE shr 1) {
        abort()
    }
    return Bytes(ptr = ptr, len = len, data = AtomicPtr.new(owned), vtable = Owned.VTABLE<T>())
}

internal fun <T> ownedToVec(data: AtomicPtr, ptr: ConstPtr, len: Usize): Vec<UByte, Global> {
    val slice = linearSliceView(ptr, len, PrimitiveLayouts.U8)
    val vec = Vec.from(slice, PrimitiveLayouts.U8)
    ownedDropImpl<T>(data.load(Ordering.Relaxed))
    return vec
}

internal fun <T> ownedToMut(data: AtomicPtr, ptr: ConstPtr, len: Usize): BytesMut = BytesMut.fromVec(ownedToVec<T>(data, ptr, len))

internal fun ownedIsUnique(data: AtomicPtr): Boolean = false

internal fun <T> ownedDropImpl(owned: MutPtr) {
    run {
        val refCnt = rustDerefPtr<AtomicUsize>(owned.cast())
        val oldCnt = refCnt.fetchSub(1u.toUsize(), Ordering.Release)
        check(oldCnt > 0u && oldCnt <= Usize.MAX_VALUE shr 1) { "expected non-zero refcount and no underflow" }
        if (oldCnt != 1u.toUsize()) {
            return
        }
        refCnt.load(Ordering.Acquire)
    }
    drop(Box.fromRaw<Owned<T>>(owned, NativeHandleTypeLayout<Owned<T>>()))
}

internal fun <T> ownedDrop(data: AtomicPtr, ptr: ConstPtr, len: Usize) {
    val owned = data.load(Ordering.Relaxed)
    ownedDropImpl<T>(owned)
}

// ===== impl PromotableVtable =====
public val PROMOTABLE_EVEN_VTABLE: Vtable = Vtable(clone = ::promotableEvenClone, intoVec = ::promotableEvenToVec, intoMut = ::promotableEvenToMut, isUnique = ::promotableIsUnique, drop = ::promotableEvenDrop)

public val PROMOTABLE_ODD_VTABLE: Vtable = Vtable(clone = ::promotableOddClone, intoVec = ::promotableOddToVec, intoMut = ::promotableOddToMut, isUnique = ::promotableIsUnique, drop = ::promotableOddDrop)

internal fun promotableEvenClone(data: AtomicPtr, ptr: ConstPtr, len: Usize): Bytes {
    val shared = data.load(Ordering.Acquire)
    val kind = shared.rawAddress.toUsize() and KIND_MASK
    return if (kind == KIND_ARC) {
        shallowCloneArc(shared, ptr, len)
    } else {
        check(kind == KIND_VEC)
        val buf = ptrMap(shared, { addr: Usize -> addr and KIND_MASK.inv() })
        shallowCloneVec(data, (shared).asConstPtr(), buf, ptr, len)
    }
}

internal fun promotableToVec(data: AtomicPtr, ptr: ConstPtr, len: Usize, f: PromotableToVecFCallback): Vec<UByte, Global> {
    val shared = data.load(Ordering.Acquire)
    val kind = shared.rawAddress.toUsize() and KIND_MASK
    return if (kind == KIND_ARC) {
        sharedToVecImpl(shared, ptr, len)
    } else {
        // If Bytes holds a Vec, then the offset must be 0.
        check(kind == KIND_VEC)
        val buf = f(shared)
        val cap = ptr.offsetFrom((buf).asConstPtr(), PrimitiveLayouts.U8).toUsize() + len
        // Copy back buffer
        copy(ptr, buf, len, typeLayoutT = PrimitiveLayouts.U8)
        Vec.fromRawParts<UByte>(buf, len, cap, PrimitiveLayouts.U8)
    }
}

internal fun promotableToMut(data: AtomicPtr, ptr: ConstPtr, len: Usize, f: PromotableToVecFCallback): BytesMut {
    val shared = data.load(Ordering.Acquire)
    val kind = shared.rawAddress.toUsize() and KIND_MASK
    return if (kind == KIND_ARC) {
        sharedToMutImpl(shared, ptr, len)
    } else {
        // KIND_VEC is a view of an underlying buffer at a certain offset.
        // The ptr + len always represents the end of that buffer.
        // Before truncating it, it is first promoted to KIND_ARC.
        // Thus, we can safely reconstruct a Vec from it without leaking memory.
        check(kind == KIND_VEC)
        val buf = f(shared)
        val off = ptr.offsetFrom((buf).asConstPtr(), PrimitiveLayouts.U8).toUsize()
        val cap = off + len
        val v = Vec.fromRawParts<UByte>(buf, cap, cap, PrimitiveLayouts.U8)
        val b = BytesMut.fromVec(v)
        b.advanceUnchecked(off)
        b
    }
}

internal fun promotableEvenToVec(data: AtomicPtr, ptr: ConstPtr, len: Usize): Vec<UByte, Global> =
    promotableToVec(data, ptr, len, { shared ->
        ptrMap(shared, { addr: Usize -> addr and KIND_MASK.inv() })
    })

internal fun promotableEvenToMut(data: AtomicPtr, ptr: ConstPtr, len: Usize): BytesMut =
    promotableToMut(data, ptr, len, { shared ->
        ptrMap(shared, { addr: Usize -> addr and KIND_MASK.inv() })
    })

internal fun promotableEvenDrop(data: AtomicPtr, ptr: ConstPtr, len: Usize) {
    data.withMut({ shared ->
        val shared1 = (shared).read()
        val kind = shared1.rawAddress.toUsize() and KIND_MASK
        if (kind == KIND_ARC) {
            releaseShared(shared1)
        } else {
            check(kind == KIND_VEC)
            val buf = ptrMap(shared1, { addr: Usize -> addr and KIND_MASK.inv() })
            freeBoxedSlice(buf, ptr, len)
        }
    })
}

internal fun promotableOddClone(data: AtomicPtr, ptr: ConstPtr, len: Usize): Bytes {
    val shared = data.load(Ordering.Acquire)
    val kind = shared.rawAddress.toUsize() and KIND_MASK
    return if (kind == KIND_ARC) {
        shallowCloneArc(MutPtr(shared.rawAddress, shared.rawMeta), ptr, len)
    } else {
        check(kind == KIND_VEC)
        shallowCloneVec(data, (shared).asConstPtr(), shared, ptr, len)
    }
}

internal fun promotableOddToVec(data: AtomicPtr, ptr: ConstPtr, len: Usize): Vec<UByte, Global> = promotableToVec(data, ptr, len, { shared -> shared })

internal fun promotableOddToMut(data: AtomicPtr, ptr: ConstPtr, len: Usize): BytesMut = promotableToMut(data, ptr, len, { shared -> shared })

internal fun promotableOddDrop(data: AtomicPtr, ptr: ConstPtr, len: Usize) {
    data.withMut({ shared ->
        val shared1 = (shared).read()
        val kind = shared1.rawAddress.toUsize() and KIND_MASK
        if (kind == KIND_ARC) {
            releaseShared(shared1)
        } else {
            check(kind == KIND_VEC)
            freeBoxedSlice(shared1, ptr, len)
        }
    })
}

internal fun promotableIsUnique(data: AtomicPtr): Boolean {
    val shared = data.load(Ordering.Acquire)
    val kind = shared.rawAddress.toUsize() and KIND_MASK
    return if (kind == KIND_ARC) {
        val refCnt = rustDerefPtr<Shared>(shared.cast()).refCnt.load(Ordering.Relaxed)
        refCnt == 1u.toUsize()
    } else {
        true
    }
}

internal fun freeBoxedSlice(buf: MutPtr, offset: ConstPtr, len: Usize) {
    val cap = offset.offsetFrom((buf).asConstPtr(), PrimitiveLayouts.U8).toUsize() + len
    dealloc(buf, Layout.fromSizeAlign(cap, 1u.toUsize()).unwrap())
}

// ===== impl SharedVtable =====
public open class Shared internal constructor(
    bufCtorArg: MutPtr,
    public var cap: Usize,
    public var refCnt: AtomicUsize,
) : AutoCloseable {
    // Holds arguments to dealloc upon Drop, but otherwise doesn't use them
    public var buf: MutPtr = bufCtorArg
        internal set

    override fun close() {
        this.drop()
    }

    public open fun drop() {
        dealloc(this.buf, Layout.fromSizeAlign(this.cap, 1u.toUsize()).unwrap())
    }

    public companion object {
        public operator fun invoke(
            buf: MutPtr,
            cap: Usize,
            refCnt: AtomicUsize,
        ): Shared = Shared(
            bufCtorArg = buf,
            cap = cap,
            refCnt = refCnt,
        )
    }
}

private val constCheckL1360C6: List<Unit> = listOf()

// Assert that the alignment of `Shared` is divisible by 2.
public val SHARED_VTABLE: Vtable = Vtable(clone = ::sharedClone, intoVec = ::sharedToVec, intoMut = ::sharedToMut, isUnique = ::sharedIsUnique, drop = ::sharedDrop)

public val KIND_ARC: Usize = 0x0u.toUsize()

public val KIND_VEC: Usize = 0x1u.toUsize()

public val KIND_MASK: Usize = 0x1u.toUsize()

internal fun sharedClone(data: AtomicPtr, ptr: ConstPtr, len: Usize): Bytes {
    val shared = data.load(Ordering.Relaxed)
    return shallowCloneArc(MutPtr(shared.rawAddress, shared.rawMeta), ptr, len)
}

internal fun sharedToVecImpl(shared: MutPtr, ptr: ConstPtr, len: Usize): Vec<UByte, Global> {
    // Check that the refCnt is 1 (unique).
    //
    // If it is unique, then it is set to 0 with AcqRel fence for the same
    // reason in releaseShared.
    //
    // Otherwise, we take the other branch and call releaseShared.
    return if (rustDerefPtr<Shared>(shared).refCnt.compareExchange(1u.toUsize(), 0u.toUsize(), Ordering.AcqRel, Ordering.Relaxed).isOk()) {
        // Deallocate the `Shared` instance without running its destructor.
        val shared1 = Box.fromRaw<Shared>(shared, NativeHandleTypeLayout<Shared>()).deref()
        try {
            val shared2 = ManuallyDrop.new(shared1)
            val buf = (shared2).deref().buf
            val cap = (shared2).deref().cap
            // Copy back buffer
            copy(ptr, buf, len, typeLayoutT = PrimitiveLayouts.U8)
            Vec.fromRawParts<UByte>(buf, len, cap, PrimitiveLayouts.U8)
        } finally {
            shared1.drop()
        }
    } else {
        val v = Vec.from(linearSliceView(ptr, len, PrimitiveLayouts.U8), PrimitiveLayouts.U8)
        releaseShared(shared)
        v
    }
}

internal fun sharedToVec(data: AtomicPtr, ptr: ConstPtr, len: Usize): Vec<UByte, Global> = sharedToVecImpl(data.load(Ordering.Relaxed), ptr, len)

internal fun sharedToMutImpl(shared: MutPtr, ptr: ConstPtr, len: Usize): BytesMut {
    // The goal is to check if the current handle is the only handle
    // that currently has access to the buffer. This is done by
    // checking if the `refCnt` is currently 1.
    //
    // The `Acquire` ordering synchronizes with the `Release` as
    // part of the `fetchSub` in `releaseShared`. The `fetchSub`
    // operation guarantees that any mutations done in other threads
    // are ordered before the `refCnt` is decremented. As such,
    // this `Acquire` will guarantee that those mutations are
    // visible to the current thread.
    //
    // Otherwise, we take the other branch, copy the data and call `releaseShared`.
    return if (rustDerefPtr<Shared>(shared).refCnt.load(Ordering.Acquire) == 1u.toUsize()) {
        // Deallocate the `Shared` instance without running its destructor.
        val shared1 = Box.fromRaw<Shared>(shared, NativeHandleTypeLayout<Shared>()).deref()
        try {
            val shared2 = ManuallyDrop.new(shared1)
            val buf = (shared2).deref().buf
            val cap = (shared2).deref().cap
            // Rebuild Vec
            val off = ptr.offsetFrom((buf).asConstPtr(), PrimitiveLayouts.U8).toUsize()
            val v = Vec.fromRawParts<UByte>(buf, len + off, cap, PrimitiveLayouts.U8)
            val b = BytesMut.fromVec(v)
            b.advanceUnchecked(off)
            b
        } finally {
            shared1.drop()
        }
    } else {
        // Copy the data from Shared in a new Vec, then release it
        val v1 = Vec.from(linearSliceView(ptr, len, PrimitiveLayouts.U8), PrimitiveLayouts.U8)
        releaseShared(shared)
        BytesMut.fromVec(v1)
    }
}

internal fun sharedToMut(data: AtomicPtr, ptr: ConstPtr, len: Usize): BytesMut = sharedToMutImpl(data.load(Ordering.Relaxed), ptr, len)

public fun sharedIsUnique(data: AtomicPtr): Boolean {
    val shared = data.load(Ordering.Acquire)
    val refCnt = rustDerefPtr<Shared>(shared.cast()).refCnt.load(Ordering.Relaxed)
    return refCnt == 1u.toUsize()
}

internal fun sharedDrop(data: AtomicPtr, ptr: ConstPtr, len: Usize) {
    data.withMut({ shared ->
        releaseShared((shared).read().cast())
    })
}

internal fun shallowCloneArc(shared: MutPtr, ptr: ConstPtr, len: Usize): Bytes {
    val oldSize = rustDerefPtr<Shared>(shared).refCnt.fetchAdd(1u.toUsize(), Ordering.Relaxed)
    if (oldSize > Usize.MAX_VALUE shr 1) {
        abort()
    }
    return Bytes(ptr = ptr, len = len, data = AtomicPtr.new(MutPtr(shared.rawAddress, shared.rawMeta)), vtable = SHARED_VTABLE)
}

internal fun shallowCloneVec(atom: AtomicPtr, ptr: ConstPtr, buf: MutPtr, offset: ConstPtr, len: Usize): Bytes {
    // If the buffer is still tracked in a `Vec<UByte>`. It is time to
    // promote the vec to an `Arc`. This could potentially be called
    // concurrently, so some care must be taken.
    // First, allocate a new `Shared` instance containing the
    // `Vec` fields. It's important to note that `ptr`, `len`,
    // and `cap` cannot be mutated without having `self`.
    // This means that these fields will not be concurrently
    // updated and since the buffer hasn't been promoted to an
    // `Arc`, those three fields still are the components of the
    // vector.
    val shared = Shared(buf = buf, cap = offset.offsetFrom((buf).asConstPtr(), PrimitiveLayouts.U8).toUsize() + len, refCnt = AtomicUsize.new(2u.toUsize()))
    try {
        val shared1 = Box.intoRaw(Box.new(shared, NativeHandleTypeLayout<Shared>()))
        // The pointer should be aligned, so this assert should
        // always succeed.
        check(0u.toUsize() == (shared1.rawAddress.toUsize() and KIND_MASK)) { "internal: Box<Shared> should have an aligned pointer" }
        // Try compare & swapping the pointer into the `arc` field.
        // `Release` is used synchronize with other threads that
        // will load the `arc` field.
        //
        // If the `compareExchange` fails, then the thread lost the
        // race to promote the buffer to shared. The `Acquire`
        // ordering will synchronize with the `compareExchange`
        // that happened in the other thread and the `Shared`
        // pointed to by `actual` will be visible.
        return run {
            val matchVal = atom.compareExchange(MutPtr(ptr.rawAddress, ptr.rawMeta), MutPtr(shared1.rawAddress, shared1.rawMeta), Ordering.AcqRel, Ordering.Acquire)
            when (matchVal) { is Result.Ok<*, *> -> {
                val actual = matchVal.okValue()
                check(eq((actual).asConstPtr(), ptr))
                // The upgrade was successful, the new handle can be
                // returned.
                Bytes(ptr = offset, len = len, data = AtomicPtr.new(MutPtr(shared1.rawAddress, shared1.rawMeta)), vtable = SHARED_VTABLE)
            }; is Result.Err<*, *> -> {
                val actual1 = matchVal.errValue()
                // The upgrade failed, a concurrent clone happened. Release
                // the allocation that was made in this thread, it will not
                // be needed.
                val shared2 = Box.fromRaw<Shared>(shared1, NativeHandleTypeLayout<Shared>())
                forget(shared2.deref())
                // Buffer already promoted to shared storage, so increment ref
                // count.
                shallowCloneArc(MutPtr(actual1.rawAddress, actual1.rawMeta), offset, len)
            } }
        }
    } finally {
        shared.drop()
    }
}

internal fun releaseShared(ptr: MutPtr) {
    // `Shared` storage... follow the drop steps from Arc.
    if (rustDerefPtr<Shared>(ptr).refCnt.fetchSub(1u.toUsize(), Ordering.Release) != 1u.toUsize()) {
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
    rustDerefPtr<Shared>(ptr).refCnt.load(Ordering.Acquire)
    // Drop the data
    drop(Box.fromRaw<Shared>(ptr, NativeHandleTypeLayout<Shared>()))
}

internal fun ptrMap(ptr: MutPtr, f: (Usize) -> Usize): MutPtr {
    val oldAddr = ptr.rawAddress.toUsize()
    val newAddr = f(oldAddr)
    return MutPtr(newAddr.toLong())
}

internal fun withoutProvenance(ptr: Usize): ConstPtr = ConstPtr(0L).wrappingAdd(ptr, PrimitiveLayouts.U8)

// compile-fails

/**
 * ```compile_fail
 * use bytes.Bytes;
 * @deny(unusedMustUse)
 * {
 *     let mut b1 = Bytes.from("hello world");
 *     b1.splitTo(6);
 * }
 * ```
 */
internal fun splitToMustUse() {}

/**
 * ```compile_fail
 * use bytes.Bytes;
 * @deny(unusedMustUse)
 * {
 *     let mut b1 = Bytes.from("hello world");
 *     b1.splitOff(6);
 * }
 * ```
 */
internal fun splitOffMustUse() {}
