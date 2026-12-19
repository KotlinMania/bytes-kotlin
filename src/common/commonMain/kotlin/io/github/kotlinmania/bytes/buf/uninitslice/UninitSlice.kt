// port-lint: source buf/uninit_slice.rs
package io.github.kotlinmania.bytes.buf.uninitslice

import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.fmt.DebugStruct
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.TransparentTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.allocateNativeCell
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
import io.github.kotlinmania.rustlang.core.mem.mutPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.ops.range.Range
import io.github.kotlinmania.rustlang.core.ops.range.RangeFrom
import io.github.kotlinmania.rustlang.core.ops.range.RangeFull
import io.github.kotlinmania.rustlang.core.ops.range.RangeInclusive
import io.github.kotlinmania.rustlang.core.ops.range.RangeTo
import io.github.kotlinmania.rustlang.core.ops.range.RangeToInclusive
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.copyNonoverlapping
import io.github.kotlinmania.rustlang.core.ptr.mutptr.write
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.toUsize

/**
 * Uninitialized byte slice.
 *
 * Returned by `BufMut.chunkMut()`, the referenced byte slice may be
 * uninitialized. The wrapper provides safe access without introducing
 * undefined behavior.
 *
 * The safety invariants of this wrapper are:
 *
 *  1. Reading from an `UninitSlice` is undefined behavior.
 *  2. Writing uninitialized bytes to an `UninitSlice` is undefined behavior.
 *
 * The difference between `UninitSlice` and `[MaybeUninit<UByte>]` is
 * that it is possible in safe code to write uninitialized bytes to an
 * `[MaybeUninit<UByte>]`, which this type prohibits.
 */
public open class UninitSlice internal constructor(
    public val fieldStorage: MutPtr,
    public val fieldLayout: TypeLayout<MutableList<MaybeUninit<UByte>>> = NativeHandleTypeLayout(),
) {
    public var field0: MutableList<MaybeUninit<UByte>>
        get() = value
        set(v) {
            value = v
        }

    public var value: MutableList<MaybeUninit<UByte>>
        get() = fieldLayout.readNative(fieldStorage.rawAddress)
        internal set(value) { fieldLayout.writeNative(fieldStorage.rawAddress, value) }

    internal constructor(value: MutableList<MaybeUninit<UByte>>, fieldLayout: TypeLayout<MutableList<MaybeUninit<UByte>>> = NativeHandleTypeLayout()) : this(allocateNativeCell(value, fieldLayout), fieldLayout)

    public fun pointerLayout(): TypeLayout<UninitSlice> = TransparentTypeLayout(fieldLayout, { ptr, layout -> UninitSlice(ptr, layout) }, { it.value })

    /**
     * Write a single byte at the specified offset.
     *
     * # Panics
     *
     * The function panics if `index` is out of bounds.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.buf.UninitSlice
     *
     * var data = ubyteArrayOf(102u.toUByte(), 111u.toUByte(), 111u.toUByte())
     * val slice = withStackFrame { callFrame -> val subSlice0 = callFrame.allocMutPtr(data); try { UninitSlice.fromRawPartsMut(subSlice0, 3) } finally { for (subIdx0 in data.indices) data[subIdx0] = PrimitiveLayouts.U8.readNative(subSlice0.rawAddress + subIdx0 * PrimitiveLayouts.U8.strideBytes) } }
     * slice.writeByte(0, 98u.toUByte())
     * check(("boo".encodeToByteArray().toUByteArray()).contentEquals(data))
     * ```
     */
    public open fun writeByte(index: Usize, byte: UByte) {
        check(index < this.len())
        this[RangeFrom(start = index)].asMutPtr().write(byte, PrimitiveLayouts.U8)
    }

    /**
     * Copies bytes from `src` into `self`.
     *
     * The length of `src` must be the same as `self`.
     *
     * # Panics
     *
     * The function panics if `src` has a different length than `self`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.buf.UninitSlice
     *
     * var data = ubyteArrayOf(102u.toUByte(), 111u.toUByte(), 111u.toUByte())
     * val slice = withStackFrame { callFrame -> val subSlice0 = callFrame.allocMutPtr(data); try { UninitSlice.fromRawPartsMut(subSlice0, 3) } finally { for (subIdx0 in data.indices) data[subIdx0] = PrimitiveLayouts.U8.readNative(subSlice0.rawAddress + subIdx0 * PrimitiveLayouts.U8.strideBytes) } }
     * slice.copyFromSlice("bar".encodeToByteArray().toUByteArray())
     * check(("bar".encodeToByteArray().toUByteArray()).contentEquals(data))
     * ```
     */
    public open fun copyFromSlice(src: List<UByte>) {
        check(this.len() == src.size.toUsize())
        run {
            withStackFrame { callFrame -> val subSlice0 = callFrame.allocPtr(src); copyNonoverlapping(subSlice0, this.asMutPtr(), this.len(), typeLayoutT = PrimitiveLayouts.U8) }
        }
    }

    /**
     * Return a raw pointer to the slice's buffer.
     *
     * # Safety
     *
     * The caller **must not** read from the referenced memory and **must not**
     * write **uninitialized** bytes to the slice either.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val data = mutableListOf(0, 1, 2)
     * var slice = data
     * val ptr = BufMut.chunkMut(slice).asMutPtr()
     * ```
     */
    public open fun asMutPtr(): MutPtr = (this.value.asMutPtr()).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }

    /**
     * Return a `[MaybeUninit<UByte>]` to this slice's buffer.
     *
     * # Safety
     *
     * The caller **must not** read from the referenced memory and **must not** write
     * **uninitialized** bytes to the slice either. This is because `BufMut` implementation
     * that created the `UninitSlice` knows which parts are initialized. Writing uninitialized
     * bytes to the slice may cause the `BufMut` to read those bytes and trigger undefined
     * behavior.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val data = mutableListOf(0, 1, 2)
     * var slice = data
     * run {
     *     val uninitSlice = BufMut.chunkMut(slice).asUninitSliceMut()
     * }
     * ```
     */
    public open fun asUninitSliceMut(): MutableList<MaybeUninit<UByte>> = this.value

    /**
     * Returns the number of bytes in the slice.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val data = mutableListOf(0, 1, 2)
     * var slice = data
     * val len = BufMut.chunkMut(slice).len()
     * check(len == 3u.toUsize())
     * ```
     */
    public open fun len(): Usize = this.value.size.toUsize()

    public open fun fmt(fmt: StringBuilder): Result<Unit, Error> =
        run {
            DebugStruct(fmt, "UninitSlice[...]").finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public open fun index(index: Range<Usize>): UninitSlice = UninitSlice.uninitRef(index.let { rangeVal -> this.value.subList(rangeVal.start.toIndex(), rangeVal.end.toIndex()) })

    public open fun indexMut(index: Range<Usize>): UninitSlice = UninitSlice.uninit(index.let { rangeVal -> this.value.subList(rangeVal.start.toIndex(), rangeVal.end.toIndex()) })

    public open fun index(index: RangeFrom<Usize>): UninitSlice = UninitSlice.uninitRef(((this.value).subList(index.start.toIndex(), (this.value).size)))

    public open fun indexMut(index: RangeFrom<Usize>): UninitSlice = UninitSlice.uninit(this.value.subList(index.start.toIndex(), this.value.size))

    public open fun index(index: RangeFull): UninitSlice = UninitSlice.uninitRef(this.value)

    public open fun indexMut(index: RangeFull): UninitSlice = UninitSlice.uninit(this.value)

    public open fun index(index: RangeInclusive<Usize>): UninitSlice = UninitSlice.uninitRef(index.let { rangeVal -> this.value.subList(rangeVal.start().toIndex(), rangeVal.end().toIndex() + 1) })

    public open fun indexMut(index: RangeInclusive<Usize>): UninitSlice = UninitSlice.uninit(index.let { rangeVal -> this.value.subList(rangeVal.start().toIndex(), rangeVal.end().toIndex() + 1) })

    public open fun index(index: RangeTo<Usize>): UninitSlice = UninitSlice.uninitRef(index.let { rangeVal -> this.value.subList(0, rangeVal.end.toIndex()) })

    public open fun indexMut(index: RangeTo<Usize>): UninitSlice = UninitSlice.uninit(index.let { rangeVal -> this.value.subList(0, rangeVal.end.toIndex()) })

    public open fun index(index: RangeToInclusive<Usize>): UninitSlice = UninitSlice.uninitRef(index.let { rangeVal -> this.value.subList(0, rangeVal.end.toIndex() + 1) })

    public open fun indexMut(index: RangeToInclusive<Usize>): UninitSlice = UninitSlice.uninit(index.let { rangeVal -> this.value.subList(0, rangeVal.end.toIndex() + 1) })

    public open operator fun get(index: Range<Usize>): UninitSlice = this.index(index)

    public open operator fun get(index: RangeFrom<Usize>): UninitSlice = this.index(index)

    public open operator fun get(index: RangeFull): UninitSlice = this.index(index)

    public open operator fun get(index: RangeInclusive<Usize>): UninitSlice = this.index(index)

    public open operator fun get(index: RangeTo<Usize>): UninitSlice = this.index(index)

    public open operator fun get(index: RangeToInclusive<Usize>): UninitSlice = this.index(index)

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public operator fun invoke(value: MutableList<MaybeUninit<UByte>>, fieldLayout: TypeLayout<MutableList<MaybeUninit<UByte>>> = NativeHandleTypeLayout()): UninitSlice = UninitSlice(value, fieldLayout)

        public fun fromFieldStorage(fieldStorage: MutPtr, fieldLayout: TypeLayout<MutableList<MaybeUninit<UByte>>> = NativeHandleTypeLayout()): UninitSlice = UninitSlice(fieldStorage, fieldLayout)

        /**
         * Creates a `UninitSlice` wrapping a slice of initialised memory.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.buf.UninitSlice
         *
         * val buffer = UByteArray(64) { 0u.toUByte() }
         * val slice = UninitSlice.new(buffer.chunksExactMut((buffer.size + 1).toUsize()).intoRemainder())
         * ```
         */
        public fun new(slice: MutableList<UByte>): UninitSlice = rustDerefPtr<UninitSlice>((((mutPtrFromRustCast(slice)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))

        /**
         * Creates a `UninitSlice` wrapping a slice of uninitialised memory.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.buf.UninitSlice
         * import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
         *
         * val buffer = run { val repeatElem0 = MaybeUninit.uninit(PrimitiveLayouts.U8); MutableList(64) { repeatElem0 } }
         * val slice = UninitSlice.uninit(buffer)
         * val vec = Vec.withCapacity(1024u.toUsize())
         * val spare: UninitSlice = vec.spareCapacityMut().into()
         * ```
         */
        public fun uninit(slice: MutableList<MaybeUninit<UByte>>): UninitSlice = rustDerefPtr<UninitSlice>(((mutPtrFromRustCast(slice)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))

        public fun uninitRef(slice: List<MaybeUninit<UByte>>): UninitSlice = rustDerefPtr<UninitSlice>(((constPtrFromRustCast(slice)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))

        /**
         * Create a `UninitSlice` from a pointer and a length.
         *
         * # Safety
         *
         * The caller must ensure that `ptr` references a valid memory region owned
         * by the caller representing a byte slice for the duration of `a`.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.buf.UninitSlice
         *
         * val bytes = Vec.from(("hello world".encodeToByteArray().toUByteArray()).toList(), PrimitiveLayouts.U8)
         * val ptr = mutPtrFromRustCast(bytes.asPtr())
         * val len = bytes.len()
         * val slice = UninitSlice.fromRawPartsMut(ptr, len)
         * ```
         */
        public fun fromRawPartsMut(ptr: MutPtr, len: Usize): UninitSlice {
            val maybeInit: MutableList<MaybeUninit<UByte>> = io.github.kotlinmania.rustlang.core.slice.raw.fromRawPartsMut(ptr, len)
            return UninitSlice.uninit(maybeInit)
        }
    }
}

public fun fromUninitSlice(slice: MutableList<UByte>): UninitSlice = UninitSlice.new(slice)

public fun fromUninitSliceMaybeUninitUByteSlice(slice: MutableList<MaybeUninit<UByte>>): UninitSlice = UninitSlice.uninit(slice)
