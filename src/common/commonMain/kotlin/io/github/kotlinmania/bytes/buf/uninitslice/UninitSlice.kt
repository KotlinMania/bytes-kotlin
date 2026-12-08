// port-lint: source buf/uninit_slice.rs
package io.github.kotlinmania.bytes.buf.uninitslice

import io.github.kotlinmania.rustlang.core.fmt.DebugStruct
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.RustMutableReference
import io.github.kotlinmania.rustlang.core.mem.TransparentTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.UnresolvedTypeLayout
import io.github.kotlinmania.rustlang.core.mem.allocateNativeCell
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
import io.github.kotlinmania.rustlang.core.mem.mutPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.ops.range.Range
import io.github.kotlinmania.rustlang.core.ops.range.RangeFrom
import io.github.kotlinmania.rustlang.core.ops.range.RangeFull
import io.github.kotlinmania.rustlang.core.ops.range.RangeInclusive
import io.github.kotlinmania.rustlang.core.ops.range.RangeTo
import io.github.kotlinmania.rustlang.core.ops.range.RangeToInclusive
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.copyNonoverlapping
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.ptr.mutptr.write
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len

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
    public val fieldLayout: TypeLayout<MutableList<MaybeUninit<UByte>>> = UnresolvedTypeLayout(),
) {
    public var field0: MutableList<MaybeUninit<UByte>>
        get() = value
        set(v) {
            value = v
        }

    public var value: MutableList<MaybeUninit<UByte>>
        get() = fieldLayout.readNative(fieldStorage.rawAddress)
        internal set(value) { fieldLayout.writeNative(fieldStorage.rawAddress, value) }

    internal constructor(value: MutableList<MaybeUninit<UByte>>, fieldLayout: TypeLayout<MutableList<MaybeUninit<UByte>>> = UnresolvedTypeLayout()) : this(allocateNativeCell(value, fieldLayout), fieldLayout)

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
     * val slice = UninitSlice.fromRawPartsMut(data.asMutPtr(), 3)
     * slice.writeByte(0, 98u.toUByte())
     * check("boo".encodeToByteArray() == data)
     * ```
     */
    public open fun writeByte(index: Int, byte: UByte) {
        check(index < this.len())
        this[index until this.size].asMutPtr().write(byte, PrimitiveLayouts.U8)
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
     * val slice = UninitSlice.fromRawPartsMut(data.asMutPtr(), 3)
     * slice.copyFromSlice("bar".encodeToByteArray())
     * check("bar".encodeToByteArray() == data)
     * ```
     */
    public open fun copyFromSlice(src: List<UByte>) {
        check(this.len() == src.size)
        run {
            copyNonoverlapping<UByte>(src.asPtr(), this.asMutPtr(), this.len(), typeLayoutT = PrimitiveLayouts.U8)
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
     * check(len == 3)
     * ```
     */
    public open fun len(): Int = this.value.size

    public open fun fmt(fmt: StringBuilder): Result<Unit, Error> = run { DebugStruct(fmt, "UninitSlice[...]").finish(); Result.Ok<Unit, Error>(Unit) }

    public open fun index(index: Range<Int>): UninitSlice = UninitSlice.uninitRef(this.value[index])

    public open fun indexMut(index: Range<Int>): RustMutableReference<UninitSlice> = UninitSlice.uninit(this.value[index])

    public open fun index(index: RangeFrom<Int>): UninitSlice = UninitSlice.uninitRef(this.value[index])

    public open fun indexMut(index: RangeFrom<Int>): RustMutableReference<UninitSlice> = UninitSlice.uninit(this.value[index])

    public open fun index(index: RangeFull): UninitSlice = UninitSlice.uninitRef(this.value[index])

    public open fun indexMut(index: RangeFull): RustMutableReference<UninitSlice> = UninitSlice.uninit(this.value[index])

    public open fun index(index: RangeInclusive<Int>): UninitSlice = UninitSlice.uninitRef(this.value[index])

    public open fun indexMut(index: RangeInclusive<Int>): RustMutableReference<UninitSlice> = UninitSlice.uninit(this.value[index])

    public open fun index(index: RangeTo<Int>): UninitSlice = UninitSlice.uninitRef(this.value[index])

    public open fun indexMut(index: RangeTo<Int>): RustMutableReference<UninitSlice> = UninitSlice.uninit(this.value[index])

    public open fun index(index: RangeToInclusive<Int>): UninitSlice = UninitSlice.uninitRef(this.value[index])

    public open fun indexMut(index: RangeToInclusive<Int>): RustMutableReference<UninitSlice> = UninitSlice.uninit(this.value[index])

    public open operator fun get(index: Range<Int>): UninitSlice = this.index(index)

    public open operator fun get(index: RangeFrom<Int>): UninitSlice = this.index(index)

    public open operator fun get(index: RangeFull): UninitSlice = this.index(index)

    public open operator fun get(index: RangeInclusive<Int>): UninitSlice = this.index(index)

    public open operator fun get(index: RangeTo<Int>): UninitSlice = this.index(index)

    public open operator fun get(index: RangeToInclusive<Int>): UninitSlice = this.index(index)

    public companion object {
        public operator fun invoke(value: MutableList<MaybeUninit<UByte>>, fieldLayout: TypeLayout<MutableList<MaybeUninit<UByte>>> = UnresolvedTypeLayout()): UninitSlice = UninitSlice(value, fieldLayout)

        public fun fromFieldStorage(fieldStorage: MutPtr, fieldLayout: TypeLayout<MutableList<MaybeUninit<UByte>>> = UnresolvedTypeLayout()): UninitSlice = UninitSlice(fieldStorage, fieldLayout)

        /**
         * Creates a `UninitSlice` wrapping a slice of initialised memory.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.buf.UninitSlice
         *
         * var buffer = UByteArray(64) { 0u.toUByte() }
         * val slice = UninitSlice.new(buffer)
         * ```
         */
        public fun new(slice: MutableList<UByte>): RustMutableReference<UninitSlice> = RustMutableReference(MutPtr(((((mutPtrFromRustCast(slice)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })).rawAddress), UnresolvedTypeLayout<UninitSlice>())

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
         * val vec = Vec.withCapacity(1024)
         * val spare: UninitSlice = vec.spareCapacityMut().into()
         * ```
         */
        public fun uninit(slice: MutableList<MaybeUninit<UByte>>): RustMutableReference<UninitSlice> = RustMutableReference(MutPtr((((mutPtrFromRustCast(slice)).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })).rawAddress), UnresolvedTypeLayout<UninitSlice>())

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
         * val bytes = "hello world".encodeToByteArray().toVec()
         * val ptr = mutPtrFromRustCast(bytes.asPtr())
         * val len = bytes.len()
         * val slice = UninitSlice.fromRawPartsMut(ptr, len)
         * ```
         */
        public fun fromRawPartsMut(ptr: MutPtr, len: Int): RustMutableReference<UninitSlice> {
            val maybeInit: MutableList<MaybeUninit<UByte>> = io.github.kotlinmania.rustlang.core.slice.raw.fromRawPartsMut(ptr, len)
            return UninitSlice.uninit(maybeInit)
        }

        public fun from(slice: MutableList<UByte>): UninitSlice = UninitSlice.new(slice)
    }
}
