// port-lint: source buf/buf_impl.rs
package io.github.kotlinmania.bytes.buf.bufimpl

import io.github.kotlinmania.bytes.TryGetError
import io.github.kotlinmania.bytes.buf.bufmut.BufMut
import io.github.kotlinmania.bytes.buf.chain.Chain
import io.github.kotlinmania.bytes.buf.take.Take
import io.github.kotlinmania.bytes.buf.take.new
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.bytes.panicAdvance
import io.github.kotlinmania.bytes.panicDoesNotFit
import io.github.kotlinmania.rustlang.core.I128
import io.github.kotlinmania.rustlang.core.U128
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.num.checkedSub
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.result.Result

// https://en.wikipedia.org/wiki/SignExtension
internal fun signExtend(value: ULong, nbytes: Int): Long {
    val shift = (8 - nbytes) * 8
    return (value shl shift).toLong() shr shift
}

/**
 * Read bytes from a buffer.
 *
 * A buffer stores bytes in memory such that read operations are infallible.
 * The underlying storage may or may not be in contiguous memory. A `Buf` value
 * is a cursor into the buffer. Reading from `Buf` advances the cursor
 * position. It can be thought of as an efficient `Iterator` for collections of
 * bytes.
 *
 * The simplest `Buf` is a `[UByte]`.
 *
 * ```kotlin
 * import bytes.Buf
 *
 * var buf = "hello world".encodeToByteArray()
 * check(104u.toUByte() == buf.getU8())
 * check(101u.toUByte() == buf.getU8())
 * check(108u.toUByte() == buf.getU8())
 * val rest = MutableList(8) { 0 }
 * buf.copyToSlice(rest)
 * check(rest == "lo world".encodeToByteArray())
 * ```
 */
public interface Buf<T> {
    /**
     * Returns the number of bytes between the current position and the end of
     * the buffer.
     *
     * This value is greater than or equal to the length of the slice returned
     * by `chunk()`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "hello world".encodeToByteArray()
     * check(buf.remaining() == 11)
     * buf.getU8()
     * check(buf.remaining() == 10)
     * ```
     *
     * # Implementer notes
     *
     * Implementations of `remaining` should ensure that the return value does
     * not change unless a call is made to `advance` or any other function that
     * is documented to change the `Buf`s current position.
     */
    public fun remaining(): Int

    /**
     * Returns a slice starting at the current position and of length between 0
     * and `Buf.remaining()`. Note that this *can* return a shorter slice (this
     * allows non-continuous internal representation).
     *
     * This is a lower level function. Most operations are done with other
     * functions.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "hello world".encodeToByteArray()
     * check(buf.chunk() == "hello world".encodeToByteArray())
     * buf.advance(6)
     * check(buf.chunk() == "world".encodeToByteArray())
     * ```
     *
     * # Implementer notes
     *
     * This function should never panic. `chunk()` should return an empty
     * slice **if and only if** `remaining()` returns 0. In other words,
     * `chunk()` returning an empty slice implies that `remaining()` will
     * return 0 and `remaining()` returning 0 implies that `chunk()` will
     * return an empty slice.
     */
    public fun chunk(): List<UByte>

    /**
     * Advance the internal cursor of the Buf
     *
     * The next call to `chunk()` will return a slice starting `cnt` bytes
     * further into the underlying buffer.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "hello world".encodeToByteArray()
     * check(buf.chunk() == "hello world".encodeToByteArray())
     * buf.advance(6)
     * check(buf.chunk() == "world".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function **may** panic if `cnt> self.remaining()`.
     *
     * # Implementer notes
     *
     * It is recommended for implementations of `advance` to panic if `cnt >
     * self.remaining()`. If the implementation does not panic, the call must
     * behave as if `cnt == self.remaining()`.
     *
     * A call with `cnt == 0` should never panic and be a no-op.
     */
    public fun advance(cnt: Int)

    /**
     * Returns true if there are any more bytes to consume
     *
     * This is equivalent to `self.remaining() != 0`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "a".encodeToByteArray()
     * check(buf.hasRemaining())
     * buf.getU8()
     * check(!buf.hasRemaining())
     * ```
     */
    public fun hasRemaining(): Boolean = this.remaining() > 0

    /**
     * Copies bytes from `self` into `dst`.
     *
     * The cursor is advanced by the number of bytes copied. `self` must have
     * enough remaining bytes to fill `dst`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "hello world".encodeToByteArray()
     * val dst = MutableList(5) { 0 }
     * buf.copyToSlice(dst)
     * check("hello".encodeToByteArray() == dst)
     * check(6 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `self.remaining()<dst.len()`.
     */
    public fun copyToSlice(dst: MutableList<UByte>) {
        this.tryCopyToSlice(dst).unwrapOrElse({ error -> panicAdvance(error) })
    }

    /**
     * Gets an unsigned 8 bit integer from `self`.
     *
     * The current position is advanced by 1.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0008 hello".encodeToByteArray()
     * check(8 == buf.getU8())
     * ```
     *
     * # Panics
     *
     * This function panics if there is no more remaining data in `self`.
     */
    public fun getU8(): UByte {
        if (this.remaining() < 1) {
            panicAdvance(TryGetError(requested = 1, available = 0))
        }
        val ret = this.chunk()[0]
        this.advance(1)
        return ret
    }

    /**
     * Gets a signed 8 bit integer from `self`.
     *
     * The current position is advanced by 1.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0008 hello".encodeToByteArray()
     * check(8 == buf.getI8())
     * ```
     *
     * # Panics
     *
     * This function panics if there is no more remaining data in `self`.
     */
    public fun getI8(): Byte {
        if (this.remaining() < 1) {
            panicAdvance(TryGetError(requested = 1, available = 0))
        }
        val ret = this.chunk()[0].toByte()
        this.advance(1)
        return ret
    }

    /**
     * Gets an unsigned 16 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0008\t hello".encodeToByteArray()
     * check(0x0809 == buf.getU16())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU16(): UShort {
        run {
            return ((closure@{
                val SIZE: Int = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
                if (this.remaining() < SIZE) {
                    return@closure Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp1 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp1[0].toInt() shl 8) or bytesTmp1[1].toInt()).toUShort() } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure Result.Ok(run { val bytesTmp2 = buf; ((bytesTmp2[0].toInt() shl 8) or bytesTmp2[1].toInt()).toUShort() })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 16 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\t\u0008 hello".encodeToByteArray()
     * check(0x0809 == buf.getU16Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU16Le(): UShort {
        run {
            return ((closure3@{
                val SIZE: Int = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
                if (this.remaining() < SIZE) {
                    return@closure3 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp4 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp4[1].toInt() shl 8) or bytesTmp4[0].toInt()).toUShort() } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure3 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure3 Result.Ok(run { val bytesTmp5 = buf; ((bytesTmp5[1].toInt() shl 8) or bytesTmp5[0].toInt()).toUShort() })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 16 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(0x0809 == buf.getU16Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU16Ne(): UShort {
        run {
            return ((closure6@{
                val SIZE: Int = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
                if (this.remaining() < SIZE) {
                    return@closure6 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp7 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp7[1].toInt() shl 8) or bytesTmp7[0].toInt()).toUShort() } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure6 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure6 Result.Ok(run { val bytesTmp8 = buf; ((bytesTmp8[1].toInt() shl 8) or bytesTmp8[0].toInt()).toUShort() })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 16 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0008\t hello".encodeToByteArray()
     * check(0x0809 == buf.getI16())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI16(): Short {
        run {
            return ((closure9@{
                val SIZE: Int = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
                if (this.remaining() < SIZE) {
                    return@closure9 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp10 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp10[0].toInt() shl 8) or bytesTmp10[1].toInt()).toShort() } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure9 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure9 Result.Ok(run { val bytesTmp11 = buf; ((bytesTmp11[0].toInt() shl 8) or bytesTmp11[1].toInt()).toShort() })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 16 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\t\u0008 hello".encodeToByteArray()
     * check(0x0809 == buf.getI16Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI16Le(): Short {
        run {
            return ((closure12@{
                val SIZE: Int = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
                if (this.remaining() < SIZE) {
                    return@closure12 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp13 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp13[1].toInt() shl 8) or bytesTmp13[0].toInt()).toShort() } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure12 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure12 Result.Ok(run { val bytesTmp14 = buf; ((bytesTmp14[1].toInt() shl 8) or bytesTmp14[0].toInt()).toShort() })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 16 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(0x0809 == buf.getI16Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI16Ne(): Short {
        run {
            return ((closure15@{
                val SIZE: Int = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
                if (this.remaining() < SIZE) {
                    return@closure15 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp16 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp16[1].toInt() shl 8) or bytesTmp16[0].toInt()).toShort() } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure15 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure15 Result.Ok(run { val bytesTmp17 = buf; ((bytesTmp17[1].toInt() shl 8) or bytesTmp17[0].toInt()).toShort() })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 32 bit integer from `self` in the big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0008\t ¡ hello".encodeToByteArray()
     * check(0x0809A0A1 == buf.getU32())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU32(): UInt {
        run {
            return ((closure18@{
                val SIZE: Int = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
                if (this.remaining() < SIZE) {
                    return@closure18 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp19 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp19[0].toUInt() shl 24) or (bytesTmp19[1].toUInt() shl 16) or (bytesTmp19[2].toUInt() shl 8) or bytesTmp19[3].toUInt()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure18 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure18 Result.Ok(run { val bytesTmp20 = buf; ((bytesTmp20[0].toUInt() shl 24) or (bytesTmp20[1].toUInt() shl 16) or (bytesTmp20[2].toUInt() shl 8) or bytesTmp20[3].toUInt()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 32 bit integer from `self` in the little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "¡ \t\u0008 hello".encodeToByteArray()
     * check(0x0809A0A1 == buf.getU32Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU32Le(): UInt {
        run {
            return ((closure21@{
                val SIZE: Int = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
                if (this.remaining() < SIZE) {
                    return@closure21 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp22 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp22[3].toUInt() shl 24) or (bytesTmp22[2].toUInt() shl 16) or (bytesTmp22[1].toUInt() shl 8) or bytesTmp22[0].toUInt()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure21 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure21 Result.Ok(run { val bytesTmp23 = buf; ((bytesTmp23[3].toUInt() shl 24) or (bytesTmp23[2].toUInt() shl 16) or (bytesTmp23[1].toUInt() shl 8) or bytesTmp23[0].toUInt()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 32 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0008\t ¡ hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "¡ \t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(0x0809A0A1 == buf.getU32Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU32Ne(): UInt {
        run {
            return ((closure24@{
                val SIZE: Int = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
                if (this.remaining() < SIZE) {
                    return@closure24 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp25 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp25[3].toUInt() shl 24) or (bytesTmp25[2].toUInt() shl 16) or (bytesTmp25[1].toUInt() shl 8) or bytesTmp25[0].toUInt()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure24 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure24 Result.Ok(run { val bytesTmp26 = buf; ((bytesTmp26[3].toUInt() shl 24) or (bytesTmp26[2].toUInt() shl 16) or (bytesTmp26[1].toUInt() shl 8) or bytesTmp26[0].toUInt()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 32 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0008\t ¡ hello".encodeToByteArray()
     * check(0x0809A0A1 == buf.getI32())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI32(): Int {
        run {
            return ((closure27@{
                val SIZE: Int = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
                if (this.remaining() < SIZE) {
                    return@closure27 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp28 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp28[0].toInt() shl 24) or (bytesTmp28[1].toInt() shl 16) or (bytesTmp28[2].toInt() shl 8) or bytesTmp28[3].toInt()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure27 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure27 Result.Ok(run { val bytesTmp29 = buf; ((bytesTmp29[0].toInt() shl 24) or (bytesTmp29[1].toInt() shl 16) or (bytesTmp29[2].toInt() shl 8) or bytesTmp29[3].toInt()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 32 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "¡ \t\u0008 hello".encodeToByteArray()
     * check(0x0809A0A1 == buf.getI32Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI32Le(): Int {
        run {
            return ((closure30@{
                val SIZE: Int = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
                if (this.remaining() < SIZE) {
                    return@closure30 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp31 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp31[3].toInt() shl 24) or (bytesTmp31[2].toInt() shl 16) or (bytesTmp31[1].toInt() shl 8) or bytesTmp31[0].toInt()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure30 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure30 Result.Ok(run { val bytesTmp32 = buf; ((bytesTmp32[3].toInt() shl 24) or (bytesTmp32[2].toInt() shl 16) or (bytesTmp32[1].toInt() shl 8) or bytesTmp32[0].toInt()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 32 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0008\t ¡ hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "¡ \t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(0x0809A0A1 == buf.getI32Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI32Ne(): Int {
        run {
            return ((closure33@{
                val SIZE: Int = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
                if (this.remaining() < SIZE) {
                    return@closure33 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp34 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp34[3].toInt() shl 24) or (bytesTmp34[2].toInt() shl 16) or (bytesTmp34[1].toInt() shl 8) or bytesTmp34[0].toInt()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure33 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure33 Result.Ok(run { val bytesTmp35 = buf; ((bytesTmp35[3].toInt() shl 24) or (bytesTmp35[2].toInt() shl 16) or (bytesTmp35[1].toInt() shl 8) or bytesTmp35[0].toInt()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 64 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray()
     * check(0x0102030405060708 == buf.getU64())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU64(): ULong {
        run {
            return ((closure36@{
                val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                if (this.remaining() < SIZE) {
                    return@closure36 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp37 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp37[0].toULong() shl 56) or (bytesTmp37[1].toULong() shl 48) or (bytesTmp37[2].toULong() shl 40) or (bytesTmp37[3].toULong() shl 32) or (bytesTmp37[4].toULong() shl 24) or (bytesTmp37[5].toULong() shl 16) or (bytesTmp37[6].toULong() shl 8) or bytesTmp37[7].toULong()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure36 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure36 Result.Ok(run { val bytesTmp38 = buf; ((bytesTmp38[0].toULong() shl 56) or (bytesTmp38[1].toULong() shl 48) or (bytesTmp38[2].toULong() shl 40) or (bytesTmp38[3].toULong() shl 32) or (bytesTmp38[4].toULong() shl 24) or (bytesTmp38[5].toULong() shl 16) or (bytesTmp38[6].toULong() shl 8) or bytesTmp38[7].toULong()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 64 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray()
     * check(0x0102030405060708 == buf.getU64Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU64Le(): ULong {
        run {
            return ((closure39@{
                val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                if (this.remaining() < SIZE) {
                    return@closure39 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp40 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp40[7].toULong() shl 56) or (bytesTmp40[6].toULong() shl 48) or (bytesTmp40[5].toULong() shl 40) or (bytesTmp40[4].toULong() shl 32) or (bytesTmp40[3].toULong() shl 24) or (bytesTmp40[2].toULong() shl 16) or (bytesTmp40[1].toULong() shl 8) or bytesTmp40[0].toULong()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure39 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure39 Result.Ok(run { val bytesTmp41 = buf; ((bytesTmp41[7].toULong() shl 56) or (bytesTmp41[6].toULong() shl 48) or (bytesTmp41[5].toULong() shl 40) or (bytesTmp41[4].toULong() shl 32) or (bytesTmp41[3].toULong() shl 24) or (bytesTmp41[2].toULong() shl 16) or (bytesTmp41[1].toULong() shl 8) or bytesTmp41[0].toULong()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 64 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(0x0102030405060708 == buf.getU64Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU64Ne(): ULong {
        run {
            return ((closure42@{
                val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                if (this.remaining() < SIZE) {
                    return@closure42 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp43 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp43[7].toULong() shl 56) or (bytesTmp43[6].toULong() shl 48) or (bytesTmp43[5].toULong() shl 40) or (bytesTmp43[4].toULong() shl 32) or (bytesTmp43[3].toULong() shl 24) or (bytesTmp43[2].toULong() shl 16) or (bytesTmp43[1].toULong() shl 8) or bytesTmp43[0].toULong()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure42 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure42 Result.Ok(run { val bytesTmp44 = buf; ((bytesTmp44[7].toULong() shl 56) or (bytesTmp44[6].toULong() shl 48) or (bytesTmp44[5].toULong() shl 40) or (bytesTmp44[4].toULong() shl 32) or (bytesTmp44[3].toULong() shl 24) or (bytesTmp44[2].toULong() shl 16) or (bytesTmp44[1].toULong() shl 8) or bytesTmp44[0].toULong()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 64 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray()
     * check(0x0102030405060708 == buf.getI64())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI64(): Long {
        run {
            return ((closure45@{
                val SIZE: Int = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
                if (this.remaining() < SIZE) {
                    return@closure45 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp46 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp46[0].toLong() shl 56) or (bytesTmp46[1].toLong() shl 48) or (bytesTmp46[2].toLong() shl 40) or (bytesTmp46[3].toLong() shl 32) or (bytesTmp46[4].toLong() shl 24) or (bytesTmp46[5].toLong() shl 16) or (bytesTmp46[6].toLong() shl 8) or bytesTmp46[7].toLong()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure45 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure45 Result.Ok(run { val bytesTmp47 = buf; ((bytesTmp47[0].toLong() shl 56) or (bytesTmp47[1].toLong() shl 48) or (bytesTmp47[2].toLong() shl 40) or (bytesTmp47[3].toLong() shl 32) or (bytesTmp47[4].toLong() shl 24) or (bytesTmp47[5].toLong() shl 16) or (bytesTmp47[6].toLong() shl 8) or bytesTmp47[7].toLong()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 64 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray()
     * check(0x0102030405060708 == buf.getI64Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI64Le(): Long {
        run {
            return ((closure48@{
                val SIZE: Int = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
                if (this.remaining() < SIZE) {
                    return@closure48 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp49 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp49[7].toLong() shl 56) or (bytesTmp49[6].toLong() shl 48) or (bytesTmp49[5].toLong() shl 40) or (bytesTmp49[4].toLong() shl 32) or (bytesTmp49[3].toLong() shl 24) or (bytesTmp49[2].toLong() shl 16) or (bytesTmp49[1].toLong() shl 8) or bytesTmp49[0].toLong()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure48 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure48 Result.Ok(run { val bytesTmp50 = buf; ((bytesTmp50[7].toLong() shl 56) or (bytesTmp50[6].toLong() shl 48) or (bytesTmp50[5].toLong() shl 40) or (bytesTmp50[4].toLong() shl 32) or (bytesTmp50[3].toLong() shl 24) or (bytesTmp50[2].toLong() shl 16) or (bytesTmp50[1].toLong() shl 8) or bytesTmp50[0].toLong()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 64 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(0x0102030405060708 == buf.getI64Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI64Ne(): Long {
        run {
            return ((closure51@{
                val SIZE: Int = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
                if (this.remaining() < SIZE) {
                    return@closure51 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp52 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp52[7].toLong() shl 56) or (bytesTmp52[6].toLong() shl 48) or (bytesTmp52[5].toLong() shl 40) or (bytesTmp52[4].toLong() shl 32) or (bytesTmp52[3].toLong() shl 24) or (bytesTmp52[2].toLong() shl 16) or (bytesTmp52[1].toLong() shl 8) or bytesTmp52[0].toLong()) } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure51 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure51 Result.Ok(run { val bytesTmp53 = buf; ((bytesTmp53[7].toLong() shl 56) or (bytesTmp53[6].toLong() shl 48) or (bytesTmp53[5].toLong() shl 40) or (bytesTmp53[4].toLong() shl 32) or (bytesTmp53[3].toLong() shl 24) or (bytesTmp53[2].toLong() shl 16) or (bytesTmp53[1].toLong() shl 8) or bytesTmp53[0].toLong()) })
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 128 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU128(): U128 {
        run {
            return ((closure54@{
                val SIZE: Int = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.u128Layout(::U128, { it.high }, { it.low }))
                if (this.remaining() < SIZE) {
                    return@closure54 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> U128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure54 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure54 Result.Ok(U128.fromBeBytes(buf))
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 128 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU128Le(): U128 {
        run {
            return ((closure55@{
                val SIZE: Int = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.u128Layout(::U128, { it.high }, { it.low }))
                if (this.remaining() < SIZE) {
                    return@closure55 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure55 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure55 Result.Ok(U128.fromLeBytes(buf))
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned 128 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU128Ne(): U128 {
        run {
            return ((closure56@{
                val SIZE: Int = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.u128Layout(::U128, { it.high }, { it.low }))
                if (this.remaining() < SIZE) {
                    return@closure56 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure56 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure56 Result.Ok(U128.fromLeBytes(buf))
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 128 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI128(): I128 {
        run {
            return ((closure57@{
                val SIZE: Int = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.i128Layout(::I128, { it.high }, { it.low }))
                if (this.remaining() < SIZE) {
                    return@closure57 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> I128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure57 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure57 Result.Ok(I128.fromBeBytes(buf))
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 128 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI128Le(): I128 {
        run {
            return ((closure58@{
                val SIZE: Int = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.i128Layout(::I128, { it.high }, { it.low }))
                if (this.remaining() < SIZE) {
                    return@closure58 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure58 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure58 Result.Ok(I128.fromLeBytes(buf))
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets a signed 128 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI128Ne(): I128 {
        run {
            return ((closure59@{
                val SIZE: Int = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.i128Layout(::I128, { it.high }, { it.low }))
                if (this.remaining() < SIZE) {
                    return@closure59 Result.Err(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure59 Result.Ok(ret1)
                } else {
                    val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                    this.copyToSlice(buf)
                    return@closure59 Result.Ok(I128.fromLeBytes(buf))
                }
            })() ?: { error -> panicAdvance(error) }())
        }
    }

    /**
     * Gets an unsigned n-byte integer from `self` in big-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray()
     * check(0x010203 == buf.getUint(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getUint(nbytes: Int): ULong {
        run {
            return (closure60@{
                val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                val sliceAt1 =
                    when (val matchVal = SIZE.checkedSub(nbytes)) {
                        null -> panicDoesNotFit(SIZE, nbytes)
                        else -> {
                            val sliceAt = matchVal
                            sliceAt
                        }
                    }
                val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                when (val tryResult = this.tryCopyToSlice(buf.subList(sliceAt1, buf.size))) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return@closure60 Result.Err(tryResult.errValue()) }
                return@closure60 Result.Ok(run { val bytesTmp61 = buf; ((bytesTmp61[0].toULong() shl 56) or (bytesTmp61[1].toULong() shl 48) or (bytesTmp61[2].toULong() shl 40) or (bytesTmp61[3].toULong() shl 32) or (bytesTmp61[4].toULong() shl 24) or (bytesTmp61[5].toULong() shl 16) or (bytesTmp61[6].toULong() shl 8) or bytesTmp61[7].toULong()) })
            })().unwrapOrElse({ error -> panicAdvance(error) })
        }
    }

    /**
     * Gets an unsigned n-byte integer from `self` in little-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray()
     * check(0x010203 == buf.getUintLe(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getUintLe(nbytes: Int): ULong {
        run {
            return (closure62@{
                val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                val buf = MutableList((SIZE).toInt()) { 0u.toUByte() }
                val subslice1 =
                    when (val matchVal = run { val rRecv = buf; val rRng = 0 until nbytes; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null }) {
                        null -> panicDoesNotFit(SIZE, nbytes)
                        else -> {
                            val subslice = matchVal
                            subslice
                        }
                    }
                when (val tryResult = this.tryCopyToSlice(subslice1)) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return@closure62 Result.Err(tryResult.errValue()) }
                return@closure62 Result.Ok(run { val bytesTmp63 = buf; ((bytesTmp63[7].toULong() shl 56) or (bytesTmp63[6].toULong() shl 48) or (bytesTmp63[5].toULong() shl 40) or (bytesTmp63[4].toULong() shl 32) or (bytesTmp63[3].toULong() shl 24) or (bytesTmp63[2].toULong() shl 16) or (bytesTmp63[1].toULong() shl 8) or bytesTmp63[0].toULong()) })
            })().unwrapOrElse({ error -> panicAdvance(error) })
        }
    }

    /**
     * Gets an unsigned n-byte integer from `self` in native-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(0x010203 == buf.getUintNe(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getUintNe(nbytes: Int): ULong =
        if (false) {
            this.getUint(nbytes)
        } else {
            this.getUintLe(nbytes)
        }

    /**
     * Gets a signed n-byte integer from `self` in big-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray()
     * check(0x010203 == buf.getInt(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getInt(nbytes: Int): Long = signExtend(this.getUint(nbytes), nbytes)

    /**
     * Gets a signed n-byte integer from `self` in little-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray()
     * check(0x010203 == buf.getIntLe(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getIntLe(nbytes: Int): Long = signExtend(this.getUintLe(nbytes), nbytes)

    /**
     * Gets a signed n-byte integer from `self` in native-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(0x010203 == buf.getIntNe(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getIntNe(nbytes: Int): Long =
        if (false) {
            this.getInt(nbytes)
        } else {
            this.getIntLe(nbytes)
        }

    /**
     * Gets an IEEE754 single-precision (4 bytes) floating point number from
     * `self` in big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "? hello".encodeToByteArray()
     * check(1.2f == buf.getF32())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getF32(): Float = Float.fromBits(this.getU32().toInt())

    /**
     * Gets an IEEE754 single-precision (4 bytes) floating point number from
     * `self` in little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "? hello".encodeToByteArray()
     * check(1.2f == buf.getF32Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getF32Le(): Float = Float.fromBits(this.getU32Le().toInt())

    /**
     * Gets an IEEE754 single-precision (4 bytes) floating point number from
     * `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "? hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "? hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(1.2f == buf.getF32Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getF32Ne(): Float = Float.fromBits(this.getU32Ne().toInt())

    /**
     * Gets an IEEE754 double-precision (8 bytes) floating point number from
     * `self` in big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "?ó333333 hello".encodeToByteArray()
     * check(1.2 == buf.getF64())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getF64(): Double = Double.fromBits(this.getU64().toLong())

    /**
     * Gets an IEEE754 double-precision (8 bytes) floating point number from
     * `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "333333ó? hello".encodeToByteArray()
     * check(1.2 == buf.getF64Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getF64Le(): Double = Double.fromBits(this.getU64Le().toLong())

    /**
     * Gets an IEEE754 double-precision (8 bytes) floating point number from
     * `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "?ó333333 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "333333ó? hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(1.2 == buf.getF64Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getF64Ne(): Double = Double.fromBits(this.getU64Ne().toLong())

    /**
     * Copies bytes from `self` into `dst`.
     *
     * The cursor is advanced by the number of bytes copied. `self` must have
     * enough remaining bytes to fill `dst`.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "hello world".encodeToByteArray()
     * val dst = MutableList(5) { 0 }
     * check((Result.Ok(Unit)).rustEquals(buf.tryCopyToSlice(dst)))
     * check("hello".encodeToByteArray() == dst)
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "hello world".encodeToByteArray()
     * val dst = MutableList(12) { 0 }
     * check((Result.Err(TryGetError(requested = 12, available = 11))).rustEquals(buf.tryCopyToSlice(dst)))
     * check(11 == buf.remaining())
     * ```
     */
    public fun tryCopyToSlice(dst: MutableList<UByte>): Result<Unit, TryGetError> {
        var dst1 = dst
        if (this.remaining() < dst1.size) {
            return Result.Err<Unit, TryGetError>(TryGetError(requested = dst1.size, available = this.remaining()))
        }
        while (!dst1.isEmpty()) {
            val src = this.chunk()
            val cnt = minOf(src.size, dst1.size)
            run { val dstTmp64 = dst1; val srcTmp64 = ((src).subList(0, cnt)); for (idxTmp64 in srcTmp64.indices) dstTmp64[idxTmp64] = srcTmp64[idxTmp64] }
            dst1 = dst1.subList(cnt, dst1.size)
            this.advance(cnt)
        }
        return Result.Ok<Unit, TryGetError>(Unit)
    }

    /**
     * Gets an unsigned 8 bit integer from `self`.
     *
     * The current position is advanced by 1.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008 hello".encodeToByteArray()
     * check((Result.Ok(0x08u.toUByte())).rustEquals(buf.tryGetU8()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 1, available = 0))).rustEquals(buf.tryGetU8()))
     * ```
     */
    public fun tryGetU8(): Result<UByte, TryGetError> {
        if (this.remaining() < 1) {
            return Result.Err<UByte, TryGetError>(TryGetError(requested = 1, available = this.remaining()))
        }
        val ret = this.chunk()[0]
        this.advance(1)
        return Result.Ok<UByte, TryGetError>(ret)
    }

    /**
     * Gets a signed 8 bit integer from `self`.
     *
     * The current position is advanced by 1.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008 hello".encodeToByteArray()
     * check((Result.Ok(0x08)).rustEquals(buf.tryGetI8()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 1, available = 0))).rustEquals(buf.tryGetI8()))
     * ```
     */
    public fun tryGetI8(): Result<Byte, TryGetError> {
        if (this.remaining() < 1) {
            return Result.Err<Byte, TryGetError>(TryGetError(requested = 1, available = this.remaining()))
        }
        val ret = this.chunk()[0].toByte()
        this.advance(1)
        return Result.Ok<Byte, TryGetError>(ret)
    }

    /**
     * Gets an unsigned 16 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\t hello".encodeToByteArray()
     * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetU16(): Result<UShort, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp65 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp65[0].toInt() shl 8) or bytesTmp65[1].toInt()).toUShort() } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<UShort, TryGetError>(run { val bytesTmp66 = buf; ((bytesTmp66[0].toInt() shl 8) or bytesTmp66[1].toInt()).toUShort() })
            }
        }
    }

    /**
     * Gets an unsigned 16 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\t\u0008 hello".encodeToByteArray()
     * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16Le()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetU16Le(): Result<UShort, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp67 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp67[1].toInt() shl 8) or bytesTmp67[0].toInt()).toUShort() } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<UShort, TryGetError>(run { val bytesTmp68 = buf; ((bytesTmp68[1].toInt() shl 8) or bytesTmp68[0].toInt()).toUShort() })
            }
        }
    }

    /**
     * Gets an unsigned 16 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16Ne()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetU16Ne(): Result<UShort, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp69 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp69[1].toInt() shl 8) or bytesTmp69[0].toInt()).toUShort() } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<UShort, TryGetError>(run { val bytesTmp70 = buf; ((bytesTmp70[1].toInt() shl 8) or bytesTmp70[0].toInt()).toUShort() })
            }
        }
    }

    /**
     * Gets a signed 16 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\t hello".encodeToByteArray()
     * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetI16(): Result<Short, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp71 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp71[0].toInt() shl 8) or bytesTmp71[1].toInt()).toShort() } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Short, TryGetError>(run { val bytesTmp72 = buf; ((bytesTmp72[0].toInt() shl 8) or bytesTmp72[1].toInt()).toShort() })
            }
        }
    }

    /**
     * Gets an signed 16 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\t\u0008 hello".encodeToByteArray()
     * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16Le()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetI16Le(): Result<Short, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp73 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp73[1].toInt() shl 8) or bytesTmp73[0].toInt()).toShort() } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Short, TryGetError>(run { val bytesTmp74 = buf; ((bytesTmp74[1].toInt() shl 8) or bytesTmp74[0].toInt()).toShort() })
            }
        }
    }

    /**
     * Gets a signed 16 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16Ne()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetI16Ne(): Result<Short, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp75 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp75[1].toInt() shl 8) or bytesTmp75[0].toInt()).toShort() } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Short, TryGetError>(run { val bytesTmp76 = buf; ((bytesTmp76[1].toInt() shl 8) or bytesTmp76[0].toInt()).toShort() })
            }
        }
    }

    /**
     * Gets an unsigned 32 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\t ¡ hello".encodeToByteArray()
     * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetU32()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetU32(): Result<UInt, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp77 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp77[0].toUInt() shl 24) or (bytesTmp77[1].toUInt() shl 16) or (bytesTmp77[2].toUInt() shl 8) or bytesTmp77[3].toUInt()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<UInt, TryGetError>(run { val bytesTmp78 = buf; ((bytesTmp78[0].toUInt() shl 24) or (bytesTmp78[1].toUInt() shl 16) or (bytesTmp78[2].toUInt() shl 8) or bytesTmp78[3].toUInt()) })
            }
        }
    }

    /**
     * Gets an unsigned 32 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "¡ \t\u0008 hello".encodeToByteArray()
     * check((Result.Ok(0x0809A0A1u)).rustEquals(buf.tryGetU32Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\t ".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32Le()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetU32Le(): Result<UInt, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp79 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp79[3].toUInt() shl 24) or (bytesTmp79[2].toUInt() shl 16) or (bytesTmp79[1].toUInt() shl 8) or bytesTmp79[0].toUInt()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<UInt, TryGetError>(run { val bytesTmp80 = buf; ((bytesTmp80[3].toUInt() shl 24) or (bytesTmp80[2].toUInt() shl 16) or (bytesTmp80[1].toUInt() shl 8) or bytesTmp80[0].toUInt()) })
            }
        }
    }

    /**
     * Gets an unsigned 32 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0008\t ¡ hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "¡ \t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(0x0809A0A1u)).rustEquals(buf.tryGetU32Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\t ".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32Ne()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetU32Ne(): Result<UInt, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp81 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp81[3].toUInt() shl 24) or (bytesTmp81[2].toUInt() shl 16) or (bytesTmp81[1].toUInt() shl 8) or bytesTmp81[0].toUInt()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<UInt, TryGetError>(run { val bytesTmp82 = buf; ((bytesTmp82[3].toUInt() shl 24) or (bytesTmp82[2].toUInt() shl 16) or (bytesTmp82[1].toUInt() shl 8) or bytesTmp82[0].toUInt()) })
            }
        }
    }

    /**
     * Gets a signed 32 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\t ¡ hello".encodeToByteArray()
     * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetI32(): Result<Int, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp83 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp83[0].toInt() shl 24) or (bytesTmp83[1].toInt() shl 16) or (bytesTmp83[2].toInt() shl 8) or bytesTmp83[3].toInt()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Int, TryGetError>(run { val bytesTmp84 = buf; ((bytesTmp84[0].toInt() shl 24) or (bytesTmp84[1].toInt() shl 16) or (bytesTmp84[2].toInt() shl 8) or bytesTmp84[3].toInt()) })
            }
        }
    }

    /**
     * Gets a signed 32 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "¡ \t\u0008 hello".encodeToByteArray()
     * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\t ".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32Le()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetI32Le(): Result<Int, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp85 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp85[3].toInt() shl 24) or (bytesTmp85[2].toInt() shl 16) or (bytesTmp85[1].toInt() shl 8) or bytesTmp85[0].toInt()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Int, TryGetError>(run { val bytesTmp86 = buf; ((bytesTmp86[3].toInt() shl 24) or (bytesTmp86[2].toInt() shl 16) or (bytesTmp86[1].toInt() shl 8) or bytesTmp86[0].toInt()) })
            }
        }
    }

    /**
     * Gets a signed 32 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0008\t ¡ hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "¡ \t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\t ".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32Ne()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetI32Ne(): Result<Int, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp87 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp87[3].toInt() shl 24) or (bytesTmp87[2].toInt() shl 16) or (bytesTmp87[1].toInt() shl 8) or bytesTmp87[0].toInt()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Int, TryGetError>(run { val bytesTmp88 = buf; ((bytesTmp88[3].toInt() shl 24) or (bytesTmp88[2].toInt() shl 16) or (bytesTmp88[1].toInt() shl 8) or bytesTmp88[0].toInt()) })
            }
        }
    }

    /**
     * Gets an unsigned 64 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray()
     * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetU64(): Result<ULong, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp89 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp89[0].toULong() shl 56) or (bytesTmp89[1].toULong() shl 48) or (bytesTmp89[2].toULong() shl 40) or (bytesTmp89[3].toULong() shl 32) or (bytesTmp89[4].toULong() shl 24) or (bytesTmp89[5].toULong() shl 16) or (bytesTmp89[6].toULong() shl 8) or bytesTmp89[7].toULong()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<ULong, TryGetError>(run { val bytesTmp90 = buf; ((bytesTmp90[0].toULong() shl 56) or (bytesTmp90[1].toULong() shl 48) or (bytesTmp90[2].toULong() shl 40) or (bytesTmp90[3].toULong() shl 32) or (bytesTmp90[4].toULong() shl 24) or (bytesTmp90[5].toULong() shl 16) or (bytesTmp90[6].toULong() shl 8) or bytesTmp90[7].toULong()) })
            }
        }
    }

    /**
     * Gets an unsigned 64 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray()
     * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64Le()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetU64Le(): Result<ULong, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp91 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp91[7].toULong() shl 56) or (bytesTmp91[6].toULong() shl 48) or (bytesTmp91[5].toULong() shl 40) or (bytesTmp91[4].toULong() shl 32) or (bytesTmp91[3].toULong() shl 24) or (bytesTmp91[2].toULong() shl 16) or (bytesTmp91[1].toULong() shl 8) or bytesTmp91[0].toULong()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<ULong, TryGetError>(run { val bytesTmp92 = buf; ((bytesTmp92[7].toULong() shl 56) or (bytesTmp92[6].toULong() shl 48) or (bytesTmp92[5].toULong() shl 40) or (bytesTmp92[4].toULong() shl 32) or (bytesTmp92[3].toULong() shl 24) or (bytesTmp92[2].toULong() shl 16) or (bytesTmp92[1].toULong() shl 8) or bytesTmp92[0].toULong()) })
            }
        }
    }

    /**
     * Gets an unsigned 64 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64Ne()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetU64Ne(): Result<ULong, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp93 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp93[7].toULong() shl 56) or (bytesTmp93[6].toULong() shl 48) or (bytesTmp93[5].toULong() shl 40) or (bytesTmp93[4].toULong() shl 32) or (bytesTmp93[3].toULong() shl 24) or (bytesTmp93[2].toULong() shl 16) or (bytesTmp93[1].toULong() shl 8) or bytesTmp93[0].toULong()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<ULong, TryGetError>(run { val bytesTmp94 = buf; ((bytesTmp94[7].toULong() shl 56) or (bytesTmp94[6].toULong() shl 48) or (bytesTmp94[5].toULong() shl 40) or (bytesTmp94[4].toULong() shl 32) or (bytesTmp94[3].toULong() shl 24) or (bytesTmp94[2].toULong() shl 16) or (bytesTmp94[1].toULong() shl 8) or bytesTmp94[0].toULong()) })
            }
        }
    }

    /**
     * Gets a signed 64 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray()
     * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetI64(): Result<Long, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp95 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp95[0].toLong() shl 56) or (bytesTmp95[1].toLong() shl 48) or (bytesTmp95[2].toLong() shl 40) or (bytesTmp95[3].toLong() shl 32) or (bytesTmp95[4].toLong() shl 24) or (bytesTmp95[5].toLong() shl 16) or (bytesTmp95[6].toLong() shl 8) or bytesTmp95[7].toLong()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Long, TryGetError>(run { val bytesTmp96 = buf; ((bytesTmp96[0].toLong() shl 56) or (bytesTmp96[1].toLong() shl 48) or (bytesTmp96[2].toLong() shl 40) or (bytesTmp96[3].toLong() shl 32) or (bytesTmp96[4].toLong() shl 24) or (bytesTmp96[5].toLong() shl 16) or (bytesTmp96[6].toLong() shl 8) or bytesTmp96[7].toLong()) })
            }
        }
    }

    /**
     * Gets a signed 64 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray()
     * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64Le()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetI64Le(): Result<Long, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp97 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp97[7].toLong() shl 56) or (bytesTmp97[6].toLong() shl 48) or (bytesTmp97[5].toLong() shl 40) or (bytesTmp97[4].toLong() shl 32) or (bytesTmp97[3].toLong() shl 24) or (bytesTmp97[2].toLong() shl 16) or (bytesTmp97[1].toLong() shl 8) or bytesTmp97[0].toLong()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Long, TryGetError>(run { val bytesTmp98 = buf; ((bytesTmp98[7].toLong() shl 56) or (bytesTmp98[6].toLong() shl 48) or (bytesTmp98[5].toLong() shl 40) or (bytesTmp98[4].toLong() shl 32) or (bytesTmp98[3].toLong() shl 24) or (bytesTmp98[2].toLong() shl 16) or (bytesTmp98[1].toLong() shl 8) or bytesTmp98[0].toLong()) })
            }
        }
    }

    /**
     * Gets a signed 64 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64Ne()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetI64Ne(): Result<Long, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> run { val bytesTmp99 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) })); ((bytesTmp99[7].toLong() shl 56) or (bytesTmp99[6].toLong() shl 48) or (bytesTmp99[5].toLong() shl 40) or (bytesTmp99[4].toLong() shl 32) or (bytesTmp99[3].toLong() shl 24) or (bytesTmp99[2].toLong() shl 16) or (bytesTmp99[1].toLong() shl 8) or bytesTmp99[0].toLong()) } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<Long, TryGetError>(run { val bytesTmp100 = buf; ((bytesTmp100[7].toLong() shl 56) or (bytesTmp100[6].toLong() shl 48) or (bytesTmp100[5].toLong() shl 40) or (bytesTmp100[4].toLong() shl 32) or (bytesTmp100[3].toLong() shl 24) or (bytesTmp100[2].toLong() shl 16) or (bytesTmp100[1].toLong() shl 8) or bytesTmp100[0].toLong()) })
            }
        }
    }

    /**
     * Gets an unsigned 128 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray()
     * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetU128(): Result<U128, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.u128Layout(::U128, { it.high }, { it.low }))
            if (this.remaining() < SIZE) {
                return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> U128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<U128, TryGetError>(U128.fromBeBytes(buf))
            }
        }
    }

    /**
     * Gets an unsigned 128 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray()
     * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128Le()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetU128Le(): Result<U128, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.u128Layout(::U128, { it.high }, { it.low }))
            if (this.remaining() < SIZE) {
                return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<U128, TryGetError>(U128.fromLeBytes(buf))
            }
        }
    }

    /**
     * Gets an unsigned 128 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128Ne()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetU128Ne(): Result<U128, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.u128Layout(::U128, { it.high }, { it.low }))
            if (this.remaining() < SIZE) {
                return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<U128, TryGetError>(U128.fromLeBytes(buf))
            }
        }
    }

    /**
     * Gets a signed 128 bit integer from `self` in big-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray()
     * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetI128(): Result<I128, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.i128Layout(::I128, { it.high }, { it.low }))
            if (this.remaining() < SIZE) {
                return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> I128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<I128, TryGetError>(I128.fromBeBytes(buf))
            }
        }
    }

    /**
     * Gets a signed 128 bit integer from `self` in little-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray()
     * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128Le()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetI128Le(): Result<I128, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.i128Layout(::I128, { it.high }, { it.low }))
            if (this.remaining() < SIZE) {
                return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<I128, TryGetError>(I128.fromLeBytes(buf))
            }
        }
    }

    /**
     * Gets a signed 128 bit integer from `self` in native-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128Ne()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetI128Ne(): Result<I128, TryGetError> {
        return run {
            val SIZE: Int = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.i128Layout(::I128, { it.high }, { it.low }))
            if (this.remaining() < SIZE) {
                return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = (run { val rRecv = this.chunk(); val rRng = 0 until SIZE; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null })?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = MutableList(SIZE) { 0u.toUByte() }
                this.copyToSlice(buf)
                return Result.Ok<I128, TryGetError>(I128.fromLeBytes(buf))
            }
        }
    }

    /**
     * Gets an unsigned n-byte integer from `self` in big-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray()
     * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUint(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUint(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` > 8.
     */
    public fun tryGetUint(nbytes: Int): Result<ULong, TryGetError> {
        run {
            val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            val sliceAt1 =
                when (val matchVal = SIZE.checkedSub(nbytes)) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val sliceAt = matchVal
                        sliceAt
                    }
                }
            val buf = MutableList(SIZE) { 0u.toUByte() }
            when (val tryResult = this.tryCopyToSlice(buf.subList(sliceAt1, buf.size))) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<ULong, TryGetError>(tryResult.errValue()) }
            return Result.Ok<ULong, TryGetError>(run { val bytesTmp101 = buf; ((bytesTmp101[0].toULong() shl 56) or (bytesTmp101[1].toULong() shl 48) or (bytesTmp101[2].toULong() shl 40) or (bytesTmp101[3].toULong() shl 32) or (bytesTmp101[4].toULong() shl 24) or (bytesTmp101[5].toULong() shl 16) or (bytesTmp101[6].toULong() shl 8) or bytesTmp101[7].toULong()) })
        }
    }

    /**
     * Gets an unsigned n-byte integer from `self` in little-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray()
     * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUintLe(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUintLe(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` > 8.
     */
    public fun tryGetUintLe(nbytes: Int): Result<ULong, TryGetError> {
        run {
            val SIZE: Int = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            val buf = MutableList(SIZE) { 0u.toUByte() }
            val subslice1 =
                when (val matchVal = run { val rRecv = buf; val rRng = 0 until nbytes; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null }) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val subslice = matchVal
                        subslice
                    }
                }
            when (val tryResult = this.tryCopyToSlice(subslice1)) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<ULong, TryGetError>(tryResult.errValue()) }
            return Result.Ok<ULong, TryGetError>(run { val bytesTmp102 = buf; ((bytesTmp102[7].toULong() shl 56) or (bytesTmp102[6].toULong() shl 48) or (bytesTmp102[5].toULong() shl 40) or (bytesTmp102[4].toULong() shl 32) or (bytesTmp102[3].toULong() shl 24) or (bytesTmp102[2].toULong() shl 16) or (bytesTmp102[1].toULong() shl 8) or bytesTmp102[0].toULong()) })
        }
    }

    /**
     * Gets an unsigned n-byte integer from `self` in native-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUintNe(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUintNe(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` is greater than 8.
     */
    public fun tryGetUintNe(nbytes: Int): Result<ULong, TryGetError> =
        if (false) {
            this.tryGetUint(nbytes)
        } else {
            this.tryGetUintLe(nbytes)
        }

    /**
     * Gets a signed n-byte integer from `self` in big-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray()
     * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetInt(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetInt(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` is greater than 8.
     */
    public fun tryGetInt(nbytes: Int): Result<Long, TryGetError> {
        run {
            val SIZE: Int = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            val sliceAt1 =
                when (val matchVal = SIZE.checkedSub(nbytes)) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val sliceAt = matchVal
                        sliceAt
                    }
                }
            val buf = MutableList(SIZE) { 0u.toUByte() }
            when (val tryResult = this.tryCopyToSlice(buf.subList(sliceAt1, buf.size))) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Long, TryGetError>(tryResult.errValue()) }
            return Result.Ok<Long, TryGetError>(run { val bytesTmp103 = buf; ((bytesTmp103[0].toLong() shl 56) or (bytesTmp103[1].toLong() shl 48) or (bytesTmp103[2].toLong() shl 40) or (bytesTmp103[3].toLong() shl 32) or (bytesTmp103[4].toLong() shl 24) or (bytesTmp103[5].toLong() shl 16) or (bytesTmp103[6].toLong() shl 8) or bytesTmp103[7].toLong()) })
        }
    }

    /**
     * Gets a signed n-byte integer from `self` in little-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray()
     * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetIntLe(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetIntLe(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` is greater than 8.
     */
    public fun tryGetIntLe(nbytes: Int): Result<Long, TryGetError> {
        run {
            val SIZE: Int = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            val buf = MutableList(SIZE) { 0u.toUByte() }
            val subslice1 =
                when (val matchVal = run { val rRecv = buf; val rRng = 0 until nbytes; if (rRng.first >= 0 && rRng.last + 1 <= rRecv.size && rRng.first <= rRng.last + 1) rRecv.subList(rRng.first, rRng.last + 1) else null }) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val subslice = matchVal
                        subslice
                    }
                }
            when (val tryResult = this.tryCopyToSlice(subslice1)) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Long, TryGetError>(tryResult.errValue()) }
            return Result.Ok<Long, TryGetError>(run { val bytesTmp104 = buf; ((bytesTmp104[7].toLong() shl 56) or (bytesTmp104[6].toLong() shl 48) or (bytesTmp104[5].toLong() shl 40) or (bytesTmp104[4].toLong() shl 32) or (bytesTmp104[3].toLong() shl 24) or (bytesTmp104[2].toLong() shl 16) or (bytesTmp104[1].toLong() shl 8) or bytesTmp104[0].toLong()) })
        }
    }

    /**
     * Gets a signed n-byte integer from `self` in native-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetIntNe(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "\u0001\u0002\u0003".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001".encodeToByteArray().map { it.toUByte() }
     * }
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetIntNe(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` is greater than 8.
     */
    public fun tryGetIntNe(nbytes: Int): Result<Long, TryGetError> =
        if (false) {
            this.tryGetInt(nbytes)
        } else {
            this.tryGetIntLe(nbytes)
        }

    /**
     * Gets an IEEE754 single-precision (4 bytes) floating point number from
     * `self` in big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "? hello".encodeToByteArray()
     * check(1.2f == buf.getF32())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "?".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetF32(): Result<Float, TryGetError> {
        return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32()) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
    }

    /**
     * Gets an IEEE754 single-precision (4 bytes) floating point number from
     * `self` in little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "? hello".encodeToByteArray()
     * check(1.2f == buf.getF32Le())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "?".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32Le()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetF32Le(): Result<Float, TryGetError> {
        return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32Le()) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
    }

    /**
     * Gets an IEEE754 single-precision (4 bytes) floating point number from
     * `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "? hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "? hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(1.2f == buf.getF32Ne())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "?".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32Ne()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetF32Ne(): Result<Float, TryGetError> {
        return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32Ne()) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
    }

    /**
     * Gets an IEEE754 double-precision (8 bytes) floating point number from
     * `self` in big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "?ó333333 hello".encodeToByteArray()
     * check(1.2 == buf.getF64())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "?ó33333".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetF64(): Result<Double, TryGetError> {
        return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64()) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
    }

    /**
     * Gets an IEEE754 double-precision (8 bytes) floating point number from
     * `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "333333ó? hello".encodeToByteArray()
     * check(1.2 == buf.getF64Le())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "?ó33333".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64Le()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetF64Le(): Result<Double, TryGetError> {
        return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64Le()) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
    }

    /**
     * Gets an IEEE754 double-precision (8 bytes) floating point number from
     * `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * Returns `Err(TryGetError)` when there are not enough
     * remaining bytes to read the value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf: List<UByte> = when (false) {
     *     true -> "?ó333333 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "333333ó? hello".encodeToByteArray().map { it.toUByte() }
     * }
     * check(1.2 == buf.getF64Ne())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "?ó33333".encodeToByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64Ne()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetF64Ne(): Result<Double, TryGetError> {
        return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64Ne()) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
    }

    /**
     * Consumes `len` bytes inside self and returns new instance of `Bytes`
     * with this data.
     *
     * This function may be optimized by the underlying type to avoid actual
     * copies. For example, `Bytes` implementation will do a shallow copy
     * (ref-count increment).
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * val bytes = ("hello world".encodeToByteArray()).copyToBytes(5)
     * check(bytes == "hello".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if `len> self.remaining()`.
     */
    public fun copyToBytes(len: Int): Bytes {
        if (this.remaining() < len) {
            panicAdvance(TryGetError(requested = len, available = this.remaining()))
        }
        val ret = BytesMut.withCapacity(len)
        ret.put(this.take(len))
        return ret.freeze()
    }

    /**
     * Creates an adaptor which will read at most `limit` bytes from `self`.
     *
     * This function returns a new instance of `Buf` which will read at most
     * `limit` bytes.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.BufMut
     *
     * var buf = "hello world".encodeToByteArray().take(5)
     * val dst = Vec.new()
     * dst.put(buf)
     * check(dst == "hello".encodeToByteArray())
     * var buf1 = buf.intoInner()
     * dst.clear()
     * dst.put(buf1)
     * check(dst == " world".encodeToByteArray())
     * ```
     */
    @Suppress("UNCHECKED_CAST")
    public fun take(limit: Int): Take<T> = new((this as T), limit)

    /**
     * Creates an adaptor which will chain this buffer with another.
     *
     * The returned `Buf` instance will first consume all bytes from `self`.
     * Afterwards the output is equivalent to the output of next.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var chain = "hello ".encodeToByteArray().chain("world".encodeToByteArray())
     * val full = chain.copyToBytes(11)
     * check(full.chunk() == "hello world".encodeToByteArray())
     * ```
     */
    @Suppress("UNCHECKED_CAST")
    public fun <U : Buf<U>> chain(next: U): Chain<T, U> = Chain.new((this as T), next)
}

public fun List<UByte>.remaining(): Int = this.size

public fun List<UByte>.chunk(): List<UByte> = this

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.advance(cnt: Int) {
    var selfMut by this
    if (selfMut.size < cnt) {
        panicAdvance(TryGetError(requested = cnt, available = selfMut.size))
    }
    selfMut = ((selfMut).subList(cnt, (selfMut).size))
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.copyToSlice(dst: MutableList<UByte>) {
    var selfMut by this
    if (selfMut.size < dst.size) {
        panicAdvance(TryGetError(requested = dst.size, available = selfMut.size))
    }
    run { val dstTmp105 = dst; val srcTmp105 = ((selfMut).subList(0, dst.size)); for (idxTmp105 in srcTmp105.indices) dstTmp105[idxTmp105] = srcTmp105[idxTmp105] }
    ((object {
        var borrowedSlice: List<UByte>
            get() = selfMut
            set(newSlice) { selfMut = newSlice }
    })::borrowedSlice).advance(dst.size)
}

// The existence of this function makes the compiler catch if the Buf
// trait is "object-safe" or not.
internal fun assertTraitObject(b: Buf<*>) {}
