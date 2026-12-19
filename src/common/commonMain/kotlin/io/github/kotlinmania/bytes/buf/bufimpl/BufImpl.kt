// port-lint: source buf/buf_impl.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.buf.bufimpl

import io.github.kotlinmania.bytes.TryGetError
import io.github.kotlinmania.bytes.buf.chain.Chain
import io.github.kotlinmania.bytes.buf.reader.Reader
import io.github.kotlinmania.bytes.buf.take.Take
import io.github.kotlinmania.bytes.buf.take.asBuf
import io.github.kotlinmania.bytes.buf.take.new
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.bytes.minU64Usize
import io.github.kotlinmania.bytes.panicAdvance
import io.github.kotlinmania.bytes.panicDoesNotFit
import io.github.kotlinmania.bytes.saturatingSubUsizeU64
import io.github.kotlinmania.rustlang.core.I128
import io.github.kotlinmania.rustlang.core.U128
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.io.cursor.Cursor
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.rustDerefPtr
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.num.checkedSub
import io.github.kotlinmania.rustlang.core.ptr.ConstPtr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.chunksExactMut
import io.github.kotlinmania.rustlang.core.toUsize

// https://en.wikipedia.org/wiki/SignExtension
internal fun signExtend(value: ULong, nbytes: Usize): Long {
    val shift = (8u.toUsize() - nbytes) * 8u
    return (value shl shift.toInt()).toLong() shr shift.toInt()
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
 * var buf = "hello world".encodeToByteArray().toUByteArray()
 * check(104u.toUByte() == buf.getU8())
 * check(101u.toUByte() == buf.getU8())
 * check(108u.toUByte() == buf.getU8())
 * val rest = MutableList(8) { 0 }
 * buf.copyToSlice(rest)
 * check(rest == "lo world".encodeToByteArray().toUByteArray())
 * ```
 */
public interface Buf<T : Buf<T>> {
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
     * var buf = "hello world".encodeToByteArray().toUByteArray()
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
    public fun remaining(): Usize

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
     * var buf = "hello world".encodeToByteArray().toUByteArray()
     * check(buf.chunk() == "hello world".encodeToByteArray().toUByteArray())
     * buf.advance(6)
     * check(buf.chunk() == "world".encodeToByteArray().toUByteArray())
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
     * Fills `dst` with potentially multiple slices starting at `self`s
     * current position.
     *
     * If the `Buf` is backed by disjoint slices of bytes, `chunkVectored` enables
     * fetching more than one slice at once. `dst` is a slice of `IoSlice`
     * references, enabling the slice to be directly used with [writev]
     * without any further conversion. The sum of the lengths of all the
     * buffers written to `dst` will be less than or equal to `Buf.remaining()`.
     *
     * The entries in `dst` will be overwritten, but the data **contained** by
     * the slices **will not** be modified. The return value is the number of
     * slices written to `dst`. If `Buf.remaining()` is non-zero, then this
     * writes at least one non-empty slice to `dst`.
     *
     * This is a lower level function. Most operations are done with other
     * functions.
     *
     * # Implementer notes
     *
     * This function should never panic. Once the end of the buffer is reached,
     * i.e., `Buf.remaining` returns 0, calls to `chunkVectored` must return 0
     * without mutating `dst`.
     *
     * Implementations should also take care to properly handle being called
     * with `dst` being a zero length slice.
     *
     * [writev]: http://man7.org/linux/man-pages/man2/readv.2.html
     */
    public fun chunksVectored(dst: MutableList<IoSlice>): Usize {
        if (dst.isEmpty()) {
            return 0u.toUsize()
        }
        return if (this.hasRemaining()) {
            dst[0] = IoSlice.new(this.chunk())
            1u.toUsize()
        } else {
            0u.toUsize()
        }
    }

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
     * var buf = "hello world".encodeToByteArray().toUByteArray()
     * check(buf.chunk() == "hello world".encodeToByteArray().toUByteArray())
     * buf.advance(6)
     * check(buf.chunk() == "world".encodeToByteArray().toUByteArray())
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
    public fun advance(cnt: Usize)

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
     * var buf = "a".encodeToByteArray().toUByteArray()
     * check(buf.hasRemaining())
     * buf.getU8()
     * check(!buf.hasRemaining())
     * ```
     */
    public fun hasRemaining(): Boolean = this.remaining() > 0u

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
     * var buf = "hello world".encodeToByteArray().toUByteArray()
     * val dst = MutableList(5) { 0 }
     * buf.copyToSlice(dst)
     * check(("hello".encodeToByteArray().toUByteArray()).contentEquals(dst))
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
     * var buf = "\u0008 hello".encodeToByteArray().toUByteArray()
     * check(8 == buf.getU8())
     * ```
     *
     * # Panics
     *
     * This function panics if there is no more remaining data in `self`.
     */
    public fun getU8(): UByte {
        if (this.remaining() < 1u) {
            panicAdvance(TryGetError(requested = 1u.toUsize(), available = 0u.toUsize()))
        }
        val ret = this.chunk()[0]
        this.advance(1u.toUsize())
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
     * var buf = "\u0008 hello".encodeToByteArray().toUByteArray()
     * check(8 == buf.getI8())
     * ```
     *
     * # Panics
     *
     * This function panics if there is no more remaining data in `self`.
     */
    public fun getI8(): Byte {
        if (this.remaining() < 1u) {
            panicAdvance(TryGetError(requested = 1u.toUsize(), available = 0u.toUsize()))
        }
        val ret = this.chunk()[0].toByte()
        this.advance(1u.toUsize())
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
     * var buf = "\u0008\t hello".encodeToByteArray().toUByteArray()
     * check(0x0809 == buf.getU16())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU16(): UShort {
        run {
            return (closure@{
                val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
                if (this.remaining() < SIZE) {
                    return@closure Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp1 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp1[0].toInt() shl 8) or bytesTmp1[1].toInt()).toUShort()
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure Result.Ok<UShort, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure Result.Ok<UShort, TryGetError>(run {
                        val bytesTmp2 = buf
                        ((bytesTmp2[0].toInt() shl 8) or bytesTmp2[1].toInt()).toUShort()
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\t\u0008 hello".encodeToByteArray().toUByteArray()
     * check(0x0809 == buf.getU16Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU16Le(): UShort {
        run {
            return (closure3@{
                val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
                if (this.remaining() < SIZE) {
                    return@closure3 Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp4 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp4[1].toInt() shl 8) or bytesTmp4[0].toInt()).toUShort()
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure3 Result.Ok<UShort, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure3 Result.Ok<UShort, TryGetError>(run {
                        val bytesTmp5 = buf
                        ((bytesTmp5[1].toInt() shl 8) or bytesTmp5[0].toInt()).toUShort()
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check(0x0809 == buf.getU16Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU16Ne(): UShort {
        run {
            return (closure6@{
                val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
                if (this.remaining() < SIZE) {
                    return@closure6 Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp7 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp7[1].toInt() shl 8) or bytesTmp7[0].toInt()).toUShort()
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure6 Result.Ok<UShort, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure6 Result.Ok<UShort, TryGetError>(run {
                        val bytesTmp8 = buf
                        ((bytesTmp8[1].toInt() shl 8) or bytesTmp8[0].toInt()).toUShort()
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0008\t hello".encodeToByteArray().toUByteArray()
     * check(0x0809 == buf.getI16())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI16(): Short {
        run {
            return (closure9@{
                val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
                if (this.remaining() < SIZE) {
                    return@closure9 Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp10 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp10[0].toInt() shl 8) or bytesTmp10[1].toInt()).toShort()
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure9 Result.Ok<Short, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure9 Result.Ok<Short, TryGetError>(run {
                        val bytesTmp11 = buf
                        ((bytesTmp11[0].toInt() shl 8) or bytesTmp11[1].toInt()).toShort()
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\t\u0008 hello".encodeToByteArray().toUByteArray()
     * check(0x0809 == buf.getI16Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI16Le(): Short {
        run {
            return (closure12@{
                val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
                if (this.remaining() < SIZE) {
                    return@closure12 Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp13 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp13[1].toInt() shl 8) or bytesTmp13[0].toInt()).toShort()
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure12 Result.Ok<Short, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure12 Result.Ok<Short, TryGetError>(run {
                        val bytesTmp14 = buf
                        ((bytesTmp14[1].toInt() shl 8) or bytesTmp14[0].toInt()).toShort()
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check(0x0809 == buf.getI16Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI16Ne(): Short {
        run {
            return (closure15@{
                val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
                if (this.remaining() < SIZE) {
                    return@closure15 Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp16 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp16[1].toInt() shl 8) or bytesTmp16[0].toInt()).toShort()
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure15 Result.Ok<Short, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure15 Result.Ok<Short, TryGetError>(run {
                        val bytesTmp17 = buf
                        ((bytesTmp17[1].toInt() shl 8) or bytesTmp17[0].toInt()).toShort()
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check(0x0809A0A1 == buf.getU32())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU32(): UInt {
        run {
            return (closure18@{
                val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
                if (this.remaining() < SIZE) {
                    return@closure18 Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp19 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp19[0].toUInt() shl 24) or (bytesTmp19[1].toUInt() shl 16) or (bytesTmp19[2].toUInt() shl 8) or bytesTmp19[3].toUInt())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure18 Result.Ok<UInt, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure18 Result.Ok<UInt, TryGetError>(run {
                        val bytesTmp20 = buf
                        ((bytesTmp20[0].toUInt() shl 24) or (bytesTmp20[1].toUInt() shl 16) or (bytesTmp20[2].toUInt() shl 8) or bytesTmp20[3].toUInt())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check(0x0809A0A1 == buf.getU32Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU32Le(): UInt {
        run {
            return (closure21@{
                val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
                if (this.remaining() < SIZE) {
                    return@closure21 Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp22 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp22[3].toUInt() shl 24) or (bytesTmp22[2].toUInt() shl 16) or (bytesTmp22[1].toUInt() shl 8) or bytesTmp22[0].toUInt())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure21 Result.Ok<UInt, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure21 Result.Ok<UInt, TryGetError>(run {
                        val bytesTmp23 = buf
                        ((bytesTmp23[3].toUInt() shl 24) or (bytesTmp23[2].toUInt() shl 16) or (bytesTmp23[1].toUInt() shl 8) or bytesTmp23[0].toUInt())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     *     false -> ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     * }).asList()
     * check(0x0809A0A1 == buf.getU32Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU32Ne(): UInt {
        run {
            return (closure24@{
                val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
                if (this.remaining() < SIZE) {
                    return@closure24 Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp25 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp25[3].toUInt() shl 24) or (bytesTmp25[2].toUInt() shl 16) or (bytesTmp25[1].toUInt() shl 8) or bytesTmp25[0].toUInt())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure24 Result.Ok<UInt, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure24 Result.Ok<UInt, TryGetError>(run {
                        val bytesTmp26 = buf
                        ((bytesTmp26[3].toUInt() shl 24) or (bytesTmp26[2].toUInt() shl 16) or (bytesTmp26[1].toUInt() shl 8) or bytesTmp26[0].toUInt())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check(0x0809A0A1 == buf.getI32())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI32(): Int {
        run {
            return (closure27@{
                val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
                if (this.remaining() < SIZE) {
                    return@closure27 Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp28 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp28[0].toInt() shl 24) or (bytesTmp28[1].toInt() shl 16) or (bytesTmp28[2].toInt() shl 8) or bytesTmp28[3].toInt())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure27 Result.Ok<Int, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure27 Result.Ok<Int, TryGetError>(run {
                        val bytesTmp29 = buf
                        ((bytesTmp29[0].toInt() shl 24) or (bytesTmp29[1].toInt() shl 16) or (bytesTmp29[2].toInt() shl 8) or bytesTmp29[3].toInt())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check(0x0809A0A1 == buf.getI32Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI32Le(): Int {
        run {
            return (closure30@{
                val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
                if (this.remaining() < SIZE) {
                    return@closure30 Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp31 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp31[3].toInt() shl 24) or (bytesTmp31[2].toInt() shl 16) or (bytesTmp31[1].toInt() shl 8) or bytesTmp31[0].toInt())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure30 Result.Ok<Int, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure30 Result.Ok<Int, TryGetError>(run {
                        val bytesTmp32 = buf
                        ((bytesTmp32[3].toInt() shl 24) or (bytesTmp32[2].toInt() shl 16) or (bytesTmp32[1].toInt() shl 8) or bytesTmp32[0].toInt())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     *     false -> ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     * }).asList()
     * check(0x0809A0A1 == buf.getI32Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI32Ne(): Int {
        run {
            return (closure33@{
                val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
                if (this.remaining() < SIZE) {
                    return@closure33 Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp34 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp34[3].toInt() shl 24) or (bytesTmp34[2].toInt() shl 16) or (bytesTmp34[1].toInt() shl 8) or bytesTmp34[0].toInt())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure33 Result.Ok<Int, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure33 Result.Ok<Int, TryGetError>(run {
                        val bytesTmp35 = buf
                        ((bytesTmp35[3].toInt() shl 24) or (bytesTmp35[2].toInt() shl 16) or (bytesTmp35[1].toInt() shl 8) or bytesTmp35[0].toInt())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().toUByteArray()
     * check(0x0102030405060708 == buf.getU64())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU64(): ULong {
        run {
            return (closure36@{
                val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                if (this.remaining() < SIZE) {
                    return@closure36 Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp37 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp37[0].toULong() shl 56) or (bytesTmp37[1].toULong() shl 48) or (bytesTmp37[2].toULong() shl 40) or (bytesTmp37[3].toULong() shl 32) or (bytesTmp37[4].toULong() shl 24) or (bytesTmp37[5].toULong() shl 16) or (bytesTmp37[6].toULong() shl 8) or bytesTmp37[7].toULong())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure36 Result.Ok<ULong, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure36 Result.Ok<ULong, TryGetError>(run {
                        val bytesTmp38 = buf
                        ((bytesTmp38[0].toULong() shl 56) or (bytesTmp38[1].toULong() shl 48) or (bytesTmp38[2].toULong() shl 40) or (bytesTmp38[3].toULong() shl 32) or (bytesTmp38[4].toULong() shl 24) or (bytesTmp38[5].toULong() shl 16) or (bytesTmp38[6].toULong() shl 8) or bytesTmp38[7].toULong())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check(0x0102030405060708 == buf.getU64Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU64Le(): ULong {
        run {
            return (closure39@{
                val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                if (this.remaining() < SIZE) {
                    return@closure39 Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp40 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp40[7].toULong() shl 56) or (bytesTmp40[6].toULong() shl 48) or (bytesTmp40[5].toULong() shl 40) or (bytesTmp40[4].toULong() shl 32) or (bytesTmp40[3].toULong() shl 24) or (bytesTmp40[2].toULong() shl 16) or (bytesTmp40[1].toULong() shl 8) or bytesTmp40[0].toULong())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure39 Result.Ok<ULong, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure39 Result.Ok<ULong, TryGetError>(run {
                        val bytesTmp41 = buf
                        ((bytesTmp41[7].toULong() shl 56) or (bytesTmp41[6].toULong() shl 48) or (bytesTmp41[5].toULong() shl 40) or (bytesTmp41[4].toULong() shl 32) or (bytesTmp41[3].toULong() shl 24) or (bytesTmp41[2].toULong() shl 16) or (bytesTmp41[1].toULong() shl 8) or bytesTmp41[0].toULong())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check(0x0102030405060708 == buf.getU64Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU64Ne(): ULong {
        run {
            return (closure42@{
                val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                if (this.remaining() < SIZE) {
                    return@closure42 Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp43 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp43[7].toULong() shl 56) or (bytesTmp43[6].toULong() shl 48) or (bytesTmp43[5].toULong() shl 40) or (bytesTmp43[4].toULong() shl 32) or (bytesTmp43[3].toULong() shl 24) or (bytesTmp43[2].toULong() shl 16) or (bytesTmp43[1].toULong() shl 8) or bytesTmp43[0].toULong())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure42 Result.Ok<ULong, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure42 Result.Ok<ULong, TryGetError>(run {
                        val bytesTmp44 = buf
                        ((bytesTmp44[7].toULong() shl 56) or (bytesTmp44[6].toULong() shl 48) or (bytesTmp44[5].toULong() shl 40) or (bytesTmp44[4].toULong() shl 32) or (bytesTmp44[3].toULong() shl 24) or (bytesTmp44[2].toULong() shl 16) or (bytesTmp44[1].toULong() shl 8) or bytesTmp44[0].toULong())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().toUByteArray()
     * check(0x0102030405060708 == buf.getI64())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI64(): Long {
        run {
            return (closure45@{
                val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
                if (this.remaining() < SIZE) {
                    return@closure45 Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp46 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp46[0].toLong() shl 56) or (bytesTmp46[1].toLong() shl 48) or (bytesTmp46[2].toLong() shl 40) or (bytesTmp46[3].toLong() shl 32) or (bytesTmp46[4].toLong() shl 24) or (bytesTmp46[5].toLong() shl 16) or (bytesTmp46[6].toLong() shl 8) or bytesTmp46[7].toLong())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure45 Result.Ok<Long, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure45 Result.Ok<Long, TryGetError>(run {
                        val bytesTmp47 = buf
                        ((bytesTmp47[0].toLong() shl 56) or (bytesTmp47[1].toLong() shl 48) or (bytesTmp47[2].toLong() shl 40) or (bytesTmp47[3].toLong() shl 32) or (bytesTmp47[4].toLong() shl 24) or (bytesTmp47[5].toLong() shl 16) or (bytesTmp47[6].toLong() shl 8) or bytesTmp47[7].toLong())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check(0x0102030405060708 == buf.getI64Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI64Le(): Long {
        run {
            return (closure48@{
                val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
                if (this.remaining() < SIZE) {
                    return@closure48 Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp49 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp49[7].toLong() shl 56) or (bytesTmp49[6].toLong() shl 48) or (bytesTmp49[5].toLong() shl 40) or (bytesTmp49[4].toLong() shl 32) or (bytesTmp49[3].toLong() shl 24) or (bytesTmp49[2].toLong() shl 16) or (bytesTmp49[1].toLong() shl 8) or bytesTmp49[0].toLong())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure48 Result.Ok<Long, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure48 Result.Ok<Long, TryGetError>(run {
                        val bytesTmp50 = buf
                        ((bytesTmp50[7].toLong() shl 56) or (bytesTmp50[6].toLong() shl 48) or (bytesTmp50[5].toLong() shl 40) or (bytesTmp50[4].toLong() shl 32) or (bytesTmp50[3].toLong() shl 24) or (bytesTmp50[2].toLong() shl 16) or (bytesTmp50[1].toLong() shl 8) or bytesTmp50[0].toLong())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check(0x0102030405060708 == buf.getI64Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI64Ne(): Long {
        run {
            return (closure51@{
                val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
                if (this.remaining() < SIZE) {
                    return@closure51 Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret =
                    run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                        val bytesTmp52 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                        ((bytesTmp52[7].toLong() shl 56) or (bytesTmp52[6].toLong() shl 48) or (bytesTmp52[5].toLong() shl 40) or (bytesTmp52[4].toLong() shl 32) or (bytesTmp52[3].toLong() shl 24) or (bytesTmp52[2].toLong() shl 16) or (bytesTmp52[1].toLong() shl 8) or bytesTmp52[0].toLong())
                    } })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure51 Result.Ok<Long, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure51 Result.Ok<Long, TryGetError>(run {
                        val bytesTmp53 = buf
                        ((bytesTmp53[7].toLong() shl 56) or (bytesTmp53[6].toLong() shl 48) or (bytesTmp53[5].toLong() shl 40) or (bytesTmp53[4].toLong() shl 32) or (bytesTmp53[3].toLong() shl 24) or (bytesTmp53[2].toLong() shl 16) or (bytesTmp53[1].toLong() shl 8) or bytesTmp53[0].toLong())
                    })
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().toUByteArray()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU128(): U128 {
        run {
            return (closure54@{
                val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
                if (this.remaining() < SIZE) {
                    return@closure54 Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure54 Result.Ok<U128, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure54 Result.Ok<U128, TryGetError>(U128.fromBeBytes(buf))
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU128Le(): U128 {
        run {
            return (closure55@{
                val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
                if (this.remaining() < SIZE) {
                    return@closure55 Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure55 Result.Ok<U128, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure55 Result.Ok<U128, TryGetError>(U128.fromLeBytes(buf))
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getU128Ne(): U128 {
        run {
            return (closure56@{
                val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
                if (this.remaining() < SIZE) {
                    return@closure56 Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure56 Result.Ok<U128, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure56 Result.Ok<U128, TryGetError>(U128.fromLeBytes(buf))
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().toUByteArray()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI128(): I128 {
        run {
            return (closure57@{
                val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
                if (this.remaining() < SIZE) {
                    return@closure57 Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure57 Result.Ok<I128, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure57 Result.Ok<I128, TryGetError>(I128.fromBeBytes(buf))
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128Le())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI128Le(): I128 {
        run {
            return (closure58@{
                val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
                if (this.remaining() < SIZE) {
                    return@closure58 Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure58 Result.Ok<I128, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure58 Result.Ok<I128, TryGetError>(I128.fromLeBytes(buf))
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128Ne())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`.
     */
    public fun getI128Ne(): I128 {
        run {
            return (closure59@{
                val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
                if (this.remaining() < SIZE) {
                    return@closure59 Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
                }
                val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
                if (ret != null) {
                    val ret1 = ret
                    this.advance(SIZE)
                    return@closure59 Result.Ok<I128, TryGetError>(ret1)
                } else {
                    val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                    this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                    return@closure59 Result.Ok<I128, TryGetError>(I128.fromLeBytes(buf))
                }
            })().unwrapOrElse({ error -> panicAdvance(error) })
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
     * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray().toUByteArray()
     * check(0x010203 == buf.getUint(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getUint(nbytes: Usize): ULong {
        run {
            return (closure60@{
                val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                val sliceAt1 =
                    when (val matchVal = SIZE.checkedSub(nbytes)) {
                        null -> panicDoesNotFit(SIZE, nbytes)
                        else -> {
                            val sliceAt = matchVal
                            sliceAt
                        }
                    }
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                when (val tryResult = run { val subSlice0 = buf.slice(sliceAt1.toIndex() until buf.size).toMutableList(); try { this.tryCopyToSlice(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf[(sliceAt1.toIndex()) + subIdx0] = subSlice0[subIdx0] } }) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return@closure60 Result.Err<ULong, TryGetError>(tryResult.errValue())
                }
                return@closure60 Result.Ok<ULong, TryGetError>(run {
                    val bytesTmp61 = buf
                    ((bytesTmp61[0].toULong() shl 56) or (bytesTmp61[1].toULong() shl 48) or (bytesTmp61[2].toULong() shl 40) or (bytesTmp61[3].toULong() shl 32) or (bytesTmp61[4].toULong() shl 24) or (bytesTmp61[5].toULong() shl 16) or (bytesTmp61[6].toULong() shl 8) or bytesTmp61[7].toULong())
                })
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
     * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check(0x010203 == buf.getUintLe(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getUintLe(nbytes: Usize): ULong {
        run {
            return (closure62@{
                val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                val subslice1 =
                    when (val matchVal = run { val rRecv = buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder(); val rStart = 0u.toUsize(); val rEnd = nbytes; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }) {
                        null -> panicDoesNotFit(SIZE, nbytes)
                        else -> {
                            val subslice = matchVal
                            subslice
                        }
                    }
                when (val tryResult = this.tryCopyToSlice(subslice1)) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return@closure62 Result.Err<ULong, TryGetError>(tryResult.errValue())
                }
                return@closure62 Result.Ok<ULong, TryGetError>(run {
                    val bytesTmp63 = buf
                    ((bytesTmp63[7].toULong() shl 56) or (bytesTmp63[6].toULong() shl 48) or (bytesTmp63[5].toULong() shl 40) or (bytesTmp63[4].toULong() shl 32) or (bytesTmp63[3].toULong() shl 24) or (bytesTmp63[2].toULong() shl 16) or (bytesTmp63[1].toULong() shl 8) or bytesTmp63[0].toULong())
                })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check(0x010203 == buf.getUintNe(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getUintNe(nbytes: Usize): ULong =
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
     * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray().toUByteArray()
     * check(0x010203 == buf.getInt(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getInt(nbytes: Usize): Long = signExtend(this.getUint(nbytes), nbytes)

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
     * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check(0x010203 == buf.getIntLe(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getIntLe(nbytes: Usize): Long = signExtend(this.getUintLe(nbytes), nbytes)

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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check(0x010203 == buf.getIntNe(3))
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining data in `self`, or
     * if `nbytes` is greater than 8.
     */
    public fun getIntNe(nbytes: Usize): Long =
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
     * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte(), 154u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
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
     * var buf = ubyteArrayOf(154u.toUByte(), 153u.toUByte(), 153u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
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
     * var buf: List<UByte> = (when (false) {
     *     true -> ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte(), 154u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     *     false -> ubyteArrayOf(154u.toUByte(), 153u.toUByte(), 153u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     * }).asList()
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
     * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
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
     * var buf = ubyteArrayOf(51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 243u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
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
     * var buf: List<UByte> = (when (false) {
     *     true -> ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     *     false -> ubyteArrayOf(51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 243u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     * }).asList()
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
     * var buf = "hello world".encodeToByteArray().toUByteArray()
     * val dst = MutableList(5) { 0 }
     * check((Result.Ok<Unit, Any?>(Unit)).rustEquals(buf.tryCopyToSlice(dst)))
     * check(("hello".encodeToByteArray().toUByteArray()).contentEquals(dst))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "hello world".encodeToByteArray().toUByteArray()
     * val dst = MutableList(12) { 0 }
     * check((Result.Err(TryGetError(requested = 12, available = 11))).rustEquals(buf.tryCopyToSlice(dst)))
     * check(11 == buf.remaining())
     * ```
     */
    public fun tryCopyToSlice(dst: MutableList<UByte>): Result<Unit, TryGetError> {
        var dst1 = dst
        if (this.remaining() < dst1.size.toUsize()) {
            return Result.Err<Unit, TryGetError>(TryGetError(requested = dst1.size.toUsize(), available = this.remaining()))
        }
        while (!dst1.isEmpty()) {
            val src = this.chunk()
            val cnt = minOf(src.size.toUsize(), dst1.size.toUsize())
            run { val copyLen64 = dst1.size; val copyEnd64 = cnt.toIndex(); val srcTmp64 = ((src).subList(0, cnt.toIndex())); check(0 in 0..copyEnd64 && copyEnd64 <= copyLen64 && srcTmp64.size == copyEnd64 - 0) { "source slice length (${srcTmp64.size}) does not match destination slice length (${copyEnd64 - 0})" }; for (idxTmp64 in srcTmp64.indices) dst1[idxTmp64] = srcTmp64[idxTmp64] }
            dst1 = dst1.subList(cnt.toIndex(), dst1.size)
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
     * var buf = "\u0008 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x08u.toUByte())).rustEquals(buf.tryGetU8()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 1, available = 0))).rustEquals(buf.tryGetU8()))
     * ```
     */
    public fun tryGetU8(): Result<UByte, TryGetError> {
        if (this.remaining() < 1u) {
            return Result.Err<UByte, TryGetError>(TryGetError(requested = 1u.toUsize(), available = this.remaining()))
        }
        val ret = this.chunk()[0]
        this.advance(1u.toUsize())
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
     * var buf = "\u0008 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x08)).rustEquals(buf.tryGetI8()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 1, available = 0))).rustEquals(buf.tryGetI8()))
     * ```
     */
    public fun tryGetI8(): Result<Byte, TryGetError> {
        if (this.remaining() < 1u) {
            return Result.Err<Byte, TryGetError>(TryGetError(requested = 1u.toUsize(), available = this.remaining()))
        }
        val ret = this.chunk()[0].toByte()
        this.advance(1u.toUsize())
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
     * var buf = "\u0008\t hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetU16(): Result<UShort, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp65 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp65[0].toInt() shl 8) or bytesTmp65[1].toInt()).toUShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<UShort, TryGetError>(run {
                    val bytesTmp66 = buf
                    ((bytesTmp66[0].toInt() shl 8) or bytesTmp66[1].toInt()).toUShort()
                })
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
     * var buf = "\t\u0008 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16Le()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetU16Le(): Result<UShort, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp67 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp67[1].toInt() shl 8) or bytesTmp67[0].toInt()).toUShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<UShort, TryGetError>(run {
                    val bytesTmp68 = buf
                    ((bytesTmp68[1].toInt() shl 8) or bytesTmp68[0].toInt()).toUShort()
                })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16Ne()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetU16Ne(): Result<UShort, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp69 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp69[1].toInt() shl 8) or bytesTmp69[0].toInt()).toUShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<UShort, TryGetError>(run {
                    val bytesTmp70 = buf
                    ((bytesTmp70[1].toInt() shl 8) or bytesTmp70[0].toInt()).toUShort()
                })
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
     * var buf = "\u0008\t hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetI16(): Result<Short, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp71 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp71[0].toInt() shl 8) or bytesTmp71[1].toInt()).toShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Short, TryGetError>(run {
                    val bytesTmp72 = buf
                    ((bytesTmp72[0].toInt() shl 8) or bytesTmp72[1].toInt()).toShort()
                })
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
     * var buf = "\t\u0008 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16Le()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetI16Le(): Result<Short, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp73 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp73[1].toInt() shl 8) or bytesTmp73[0].toInt()).toShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Short, TryGetError>(run {
                    val bytesTmp74 = buf
                    ((bytesTmp74[1].toInt() shl 8) or bytesTmp74[0].toInt()).toShort()
                })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16Ne()))
     * check(1 == buf.remaining())
     * ```
     */
    public fun tryGetI16Ne(): Result<Short, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp75 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp75[1].toInt() shl 8) or bytesTmp75[0].toInt()).toShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Short, TryGetError>(run {
                    val bytesTmp76 = buf
                    ((bytesTmp76[1].toInt() shl 8) or bytesTmp76[0].toInt()).toShort()
                })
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
     * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetU32()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetU32(): Result<UInt, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp77 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp77[0].toUInt() shl 24) or (bytesTmp77[1].toUInt() shl 16) or (bytesTmp77[2].toUInt() shl 8) or bytesTmp77[3].toUInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<UInt, TryGetError>(run {
                    val bytesTmp78 = buf
                    ((bytesTmp78[0].toUInt() shl 24) or (bytesTmp78[1].toUInt() shl 16) or (bytesTmp78[2].toUInt() shl 8) or bytesTmp78[3].toUInt())
                })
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
     * var buf = ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check((Result.Ok(0x0809A0A1u)).rustEquals(buf.tryGetU32Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte())
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32Le()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetU32Le(): Result<UInt, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp79 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp79[3].toUInt() shl 24) or (bytesTmp79[2].toUInt() shl 16) or (bytesTmp79[1].toUInt() shl 8) or bytesTmp79[0].toUInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<UInt, TryGetError>(run {
                    val bytesTmp80 = buf
                    ((bytesTmp80[3].toUInt() shl 24) or (bytesTmp80[2].toUInt() shl 16) or (bytesTmp80[1].toUInt() shl 8) or bytesTmp80[0].toUInt())
                })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     *     false -> ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     * }).asList()
     * check((Result.Ok(0x0809A0A1u)).rustEquals(buf.tryGetU32Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte())
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32Ne()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetU32Ne(): Result<UInt, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp81 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp81[3].toUInt() shl 24) or (bytesTmp81[2].toUInt() shl 16) or (bytesTmp81[1].toUInt() shl 8) or bytesTmp81[0].toUInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<UInt, TryGetError>(run {
                    val bytesTmp82 = buf
                    ((bytesTmp82[3].toUInt() shl 24) or (bytesTmp82[2].toUInt() shl 16) or (bytesTmp82[1].toUInt() shl 8) or bytesTmp82[0].toUInt())
                })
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
     * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetI32(): Result<Int, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp83 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp83[0].toInt() shl 24) or (bytesTmp83[1].toInt() shl 16) or (bytesTmp83[2].toInt() shl 8) or bytesTmp83[3].toInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Int, TryGetError>(run {
                    val bytesTmp84 = buf
                    ((bytesTmp84[0].toInt() shl 24) or (bytesTmp84[1].toInt() shl 16) or (bytesTmp84[2].toInt() shl 8) or bytesTmp84[3].toInt())
                })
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
     * var buf = ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte())
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32Le()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetI32Le(): Result<Int, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp85 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp85[3].toInt() shl 24) or (bytesTmp85[2].toInt() shl 16) or (bytesTmp85[1].toInt() shl 8) or bytesTmp85[0].toInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Int, TryGetError>(run {
                    val bytesTmp86 = buf
                    ((bytesTmp86[3].toInt() shl 24) or (bytesTmp86[2].toInt() shl 16) or (bytesTmp86[1].toInt() shl 8) or bytesTmp86[0].toInt())
                })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     *     false -> ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     * }).asList()
     * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte())
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32Ne()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetI32Ne(): Result<Int, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp87 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp87[3].toInt() shl 24) or (bytesTmp87[2].toInt() shl 16) or (bytesTmp87[1].toInt() shl 8) or bytesTmp87[0].toInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Int, TryGetError>(run {
                    val bytesTmp88 = buf
                    ((bytesTmp88[3].toInt() shl 24) or (bytesTmp88[2].toInt() shl 16) or (bytesTmp88[1].toInt() shl 8) or bytesTmp88[0].toInt())
                })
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
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetU64(): Result<ULong, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp89 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp89[0].toULong() shl 56) or (bytesTmp89[1].toULong() shl 48) or (bytesTmp89[2].toULong() shl 40) or (bytesTmp89[3].toULong() shl 32) or (bytesTmp89[4].toULong() shl 24) or (bytesTmp89[5].toULong() shl 16) or (bytesTmp89[6].toULong() shl 8) or bytesTmp89[7].toULong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<ULong, TryGetError>(run {
                    val bytesTmp90 = buf
                    ((bytesTmp90[0].toULong() shl 56) or (bytesTmp90[1].toULong() shl 48) or (bytesTmp90[2].toULong() shl 40) or (bytesTmp90[3].toULong() shl 32) or (bytesTmp90[4].toULong() shl 24) or (bytesTmp90[5].toULong() shl 16) or (bytesTmp90[6].toULong() shl 8) or bytesTmp90[7].toULong())
                })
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
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64Le()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetU64Le(): Result<ULong, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp91 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp91[7].toULong() shl 56) or (bytesTmp91[6].toULong() shl 48) or (bytesTmp91[5].toULong() shl 40) or (bytesTmp91[4].toULong() shl 32) or (bytesTmp91[3].toULong() shl 24) or (bytesTmp91[2].toULong() shl 16) or (bytesTmp91[1].toULong() shl 8) or bytesTmp91[0].toULong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<ULong, TryGetError>(run {
                    val bytesTmp92 = buf
                    ((bytesTmp92[7].toULong() shl 56) or (bytesTmp92[6].toULong() shl 48) or (bytesTmp92[5].toULong() shl 40) or (bytesTmp92[4].toULong() shl 32) or (bytesTmp92[3].toULong() shl 24) or (bytesTmp92[2].toULong() shl 16) or (bytesTmp92[1].toULong() shl 8) or bytesTmp92[0].toULong())
                })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64Ne()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetU64Ne(): Result<ULong, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp93 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp93[7].toULong() shl 56) or (bytesTmp93[6].toULong() shl 48) or (bytesTmp93[5].toULong() shl 40) or (bytesTmp93[4].toULong() shl 32) or (bytesTmp93[3].toULong() shl 24) or (bytesTmp93[2].toULong() shl 16) or (bytesTmp93[1].toULong() shl 8) or bytesTmp93[0].toULong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<ULong, TryGetError>(run {
                    val bytesTmp94 = buf
                    ((bytesTmp94[7].toULong() shl 56) or (bytesTmp94[6].toULong() shl 48) or (bytesTmp94[5].toULong() shl 40) or (bytesTmp94[4].toULong() shl 32) or (bytesTmp94[3].toULong() shl 24) or (bytesTmp94[2].toULong() shl 16) or (bytesTmp94[1].toULong() shl 8) or bytesTmp94[0].toULong())
                })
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
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetI64(): Result<Long, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp95 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp95[0].toLong() shl 56) or (bytesTmp95[1].toLong() shl 48) or (bytesTmp95[2].toLong() shl 40) or (bytesTmp95[3].toLong() shl 32) or (bytesTmp95[4].toLong() shl 24) or (bytesTmp95[5].toLong() shl 16) or (bytesTmp95[6].toLong() shl 8) or bytesTmp95[7].toLong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Long, TryGetError>(run {
                    val bytesTmp96 = buf
                    ((bytesTmp96[0].toLong() shl 56) or (bytesTmp96[1].toLong() shl 48) or (bytesTmp96[2].toLong() shl 40) or (bytesTmp96[3].toLong() shl 32) or (bytesTmp96[4].toLong() shl 24) or (bytesTmp96[5].toLong() shl 16) or (bytesTmp96[6].toLong() shl 8) or bytesTmp96[7].toLong())
                })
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
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64Le()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetI64Le(): Result<Long, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp97 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp97[7].toLong() shl 56) or (bytesTmp97[6].toLong() shl 48) or (bytesTmp97[5].toLong() shl 40) or (bytesTmp97[4].toLong() shl 32) or (bytesTmp97[3].toLong() shl 24) or (bytesTmp97[2].toLong() shl 16) or (bytesTmp97[1].toLong() shl 8) or bytesTmp97[0].toLong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Long, TryGetError>(run {
                    val bytesTmp98 = buf
                    ((bytesTmp98[7].toLong() shl 56) or (bytesTmp98[6].toLong() shl 48) or (bytesTmp98[5].toLong() shl 40) or (bytesTmp98[4].toLong() shl 32) or (bytesTmp98[3].toLong() shl 24) or (bytesTmp98[2].toLong() shl 16) or (bytesTmp98[1].toLong() shl 8) or bytesTmp98[0].toLong())
                })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64Ne()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetI64Ne(): Result<Long, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp99 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp99[7].toLong() shl 56) or (bytesTmp99[6].toLong() shl 48) or (bytesTmp99[5].toLong() shl 40) or (bytesTmp99[4].toLong() shl 32) or (bytesTmp99[3].toLong() shl 24) or (bytesTmp99[2].toLong() shl 16) or (bytesTmp99[1].toLong() shl 8) or bytesTmp99[0].toLong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return Result.Ok<Long, TryGetError>(run {
                    val bytesTmp100 = buf
                    ((bytesTmp100[7].toLong() shl 56) or (bytesTmp100[6].toLong() shl 48) or (bytesTmp100[5].toLong() shl 40) or (bytesTmp100[4].toLong() shl 32) or (bytesTmp100[3].toLong() shl 24) or (bytesTmp100[2].toLong() shl 16) or (bytesTmp100[1].toLong() shl 8) or bytesTmp100[0].toLong())
                })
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
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetU128(): Result<U128, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
            if (this.remaining() < SIZE) {
                return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128Le()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetU128Le(): Result<U128, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
            if (this.remaining() < SIZE) {
                return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128Ne()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetU128Ne(): Result<U128, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
            if (this.remaining() < SIZE) {
                return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetI128(): Result<I128, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
            if (this.remaining() < SIZE) {
                return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128Le()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128Le()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetI128Le(): Result<I128, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
            if (this.remaining() < SIZE) {
                return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128Ne()))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128Ne()))
     * check(15 == buf.remaining())
     * ```
     */
    public fun tryGetI128Ne(): Result<I128, TryGetError> {
        return run {
            val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
            if (this.remaining() < SIZE) {
                return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
     * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUint(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUint(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` > 8.
     */
    public fun tryGetUint(nbytes: Usize): Result<ULong, TryGetError> {
        run {
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            val sliceAt1 =
                when (val matchVal = SIZE.checkedSub(nbytes)) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val sliceAt = matchVal
                        sliceAt
                    }
                }
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            when (val tryResult = run { val subSlice0 = buf.slice(sliceAt1.toIndex() until buf.size).toMutableList(); try { this.tryCopyToSlice(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf[(sliceAt1.toIndex()) + subIdx0] = subSlice0[subIdx0] } }) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<ULong, TryGetError>(tryResult.errValue())
            }
            return Result.Ok<ULong, TryGetError>(run {
                val bytesTmp101 = buf
                ((bytesTmp101[0].toULong() shl 56) or (bytesTmp101[1].toULong() shl 48) or (bytesTmp101[2].toULong() shl 40) or (bytesTmp101[3].toULong() shl 32) or (bytesTmp101[4].toULong() shl 24) or (bytesTmp101[5].toULong() shl 16) or (bytesTmp101[6].toULong() shl 8) or bytesTmp101[7].toULong())
            })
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
     * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUintLe(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUintLe(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` > 8.
     */
    public fun tryGetUintLe(nbytes: Usize): Result<ULong, TryGetError> {
        run {
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            val subslice1 =
                when (val matchVal = run { val rRecv = buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder(); val rStart = 0u.toUsize(); val rEnd = nbytes; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val subslice = matchVal
                        subslice
                    }
                }
            when (val tryResult = this.tryCopyToSlice(subslice1)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<ULong, TryGetError>(tryResult.errValue())
            }
            return Result.Ok<ULong, TryGetError>(run {
                val bytesTmp102 = buf
                ((bytesTmp102[7].toULong() shl 56) or (bytesTmp102[6].toULong() shl 48) or (bytesTmp102[5].toULong() shl 40) or (bytesTmp102[4].toULong() shl 32) or (bytesTmp102[3].toULong() shl 24) or (bytesTmp102[2].toULong() shl 16) or (bytesTmp102[1].toULong() shl 8) or bytesTmp102[0].toULong())
            })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUintNe(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUintNe(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` is greater than 8.
     */
    public fun tryGetUintNe(nbytes: Usize): Result<ULong, TryGetError> =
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
     * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetInt(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetInt(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` is greater than 8.
     */
    public fun tryGetInt(nbytes: Usize): Result<Long, TryGetError> {
        run {
            val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            val sliceAt1 =
                when (val matchVal = SIZE.checkedSub(nbytes)) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val sliceAt = matchVal
                        sliceAt
                    }
                }
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            when (val tryResult = run { val subSlice0 = buf.slice(sliceAt1.toIndex() until buf.size).toMutableList(); try { this.tryCopyToSlice(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf[(sliceAt1.toIndex()) + subIdx0] = subSlice0[subIdx0] } }) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Long, TryGetError>(tryResult.errValue())
            }
            return Result.Ok<Long, TryGetError>(run {
                val bytesTmp103 = buf
                ((bytesTmp103[0].toLong() shl 56) or (bytesTmp103[1].toLong() shl 48) or (bytesTmp103[2].toLong() shl 40) or (bytesTmp103[3].toLong() shl 32) or (bytesTmp103[4].toLong() shl 24) or (bytesTmp103[5].toLong() shl 16) or (bytesTmp103[6].toLong() shl 8) or bytesTmp103[7].toLong())
            })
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
     * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
     * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetIntLe(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetIntLe(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` is greater than 8.
     */
    public fun tryGetIntLe(nbytes: Usize): Result<Long, TryGetError> {
        run {
            val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            val subslice1 =
                when (val matchVal = run { val rRecv = buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder(); val rStart = 0u.toUsize(); val rEnd = nbytes; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val subslice = matchVal
                        subslice
                    }
                }
            when (val tryResult = this.tryCopyToSlice(subslice1)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Long, TryGetError>(tryResult.errValue())
            }
            return Result.Ok<Long, TryGetError>(run {
                val bytesTmp104 = buf
                ((bytesTmp104[7].toLong() shl 56) or (bytesTmp104[6].toLong() shl 48) or (bytesTmp104[5].toLong() shl 40) or (bytesTmp104[4].toLong() shl 32) or (bytesTmp104[3].toLong() shl 24) or (bytesTmp104[2].toLong() shl 16) or (bytesTmp104[1].toLong() shl 8) or bytesTmp104[0].toLong())
            })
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
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetIntNe(3)))
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf: List<UByte> = (when (false) {
     *     true -> "\u0001\u0002\u0003".encodeToByteArray().map { it.toUByte() }
     *     false -> "\u0003\u0002\u0001".encodeToByteArray().map { it.toUByte() }
     * }).asList()
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetIntNe(4)))
     * check(3 == buf.remaining())
     * ```
     *
     * # Panics
     *
     * This function panics if `nbytes` is greater than 8.
     */
    public fun tryGetIntNe(nbytes: Usize): Result<Long, TryGetError> =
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
     * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte(), 154u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check(1.2f == buf.getF32())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte())
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetF32(): Result<Float, TryGetError> {
        return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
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
     * var buf = ubyteArrayOf(154u.toUByte(), 153u.toUByte(), 153u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check(1.2f == buf.getF32Le())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte())
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32Le()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetF32Le(): Result<Float, TryGetError> {
        return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32Le()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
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
     * var buf: List<UByte> = (when (false) {
     *     true -> ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte(), 154u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     *     false -> ubyteArrayOf(154u.toUByte(), 153u.toUByte(), 153u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     * }).asList()
     * check(1.2f == buf.getF32Ne())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte())
     * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32Ne()))
     * check(3 == buf.remaining())
     * ```
     */
    public fun tryGetF32Ne(): Result<Float, TryGetError> {
        return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32Ne()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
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
     * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check(1.2 == buf.getF64())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte())
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetF64(): Result<Double, TryGetError> {
        return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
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
     * var buf = ubyteArrayOf(51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 243u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
     * check(1.2 == buf.getF64Le())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte())
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64Le()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetF64Le(): Result<Double, TryGetError> {
        return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64Le()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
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
     * var buf: List<UByte> = (when (false) {
     *     true -> ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     *     false -> ubyteArrayOf(51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 243u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
     * }).asList()
     * check(1.2 == buf.getF64Ne())
     * check(6 == buf.remaining())
     * ```
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.TryGetError
     * import io.github.kotlinmania.rustlang.core.result.Result
     *
     * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte())
     * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64Ne()))
     * check(7 == buf.remaining())
     * ```
     */
    public fun tryGetF64Ne(): Result<Double, TryGetError> {
        return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64Ne()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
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
     * val bytes = ("hello world".encodeToByteArray().toUByteArray()).copyToBytes(5)
     * check(bytes == "hello".encodeToByteArray().toUByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if `len> self.remaining()`.
     */
    public fun copyToBytes(len: Usize): Bytes {
        if (this.remaining() < len) {
            panicAdvance(TryGetError(requested = len, available = this.remaining()))
        }
        val ret = BytesMut.withCapacity(len)
        ret.put(this.take(len).asBuf())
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
     * var buf = "hello world".encodeToByteArray().toUByteArray().take(5)
     * val dst = Vec.new()
     * dst.put(buf)
     * check(dst == "hello".encodeToByteArray().toUByteArray())
     * var buf1 = buf.intoInner()
     * dst.clear()
     * dst.put(buf1)
     * check(dst == " world".encodeToByteArray().toUByteArray())
     * ```
     */
    @Suppress("UNCHECKED_CAST")
    public fun take(limit: Usize): Take<T> = new((this as T), limit)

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
     * var chain = "hello ".encodeToByteArray().toUByteArray().chain("world".encodeToByteArray().toUByteArray())
     * val full = chain.copyToBytes(11)
     * check(full.chunk() == "hello world".encodeToByteArray().toUByteArray())
     * ```
     */
    @Suppress("UNCHECKED_CAST")
    public fun <U : Buf<U>> chain(next: U): Chain<T, U> = Chain.new((this as T), next)

    /**
     * Creates an adaptor which implements the `Read` trait for `self`.
     *
     * This function returns a new value which implements `Read` by adapting
     * the `Read` trait functions to the `Buf` trait functions. Given that
     * `Buf` operations are infallible, none of the `Read` functions will
     * return with `Err`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.Bytes
     * import io.github.kotlinmania.rustlang.alloc.io.read.Read
     *
     * val buf = Bytes.from("hello world")
     * var reader = buf.reader()
     * val dst = MutableList(1024) { 0 }
     * val num = reader.read(dst).unwrap()
     * check(11 == num)
     * check(dst[0 until 11] == "hello world".encodeToByteArray().toUByteArray())
     * ```
     */
    @Suppress("UNCHECKED_CAST")
    public fun reader(): Reader<T> = io.github.kotlinmania.bytes.buf.reader.new((this as T))
}

public fun List<UByte>.remaining(): Usize = this.size.toUsize()

public fun List<UByte>.chunk(): List<UByte> = this

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.advance(cnt: Usize) {
    var selfMut by this
    if (selfMut.size.toUsize() < cnt) {
        panicAdvance(TryGetError(requested = cnt, available = selfMut.size.toUsize()))
    }
    selfMut = ((selfMut).subList(cnt.toIndex(), (selfMut).size))
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.copyToSlice(dst: MutableList<UByte>) {
    var selfMut by this
    if (selfMut.size.toUsize() < dst.size.toUsize()) {
        panicAdvance(TryGetError(requested = dst.size.toUsize(), available = selfMut.size.toUsize()))
    }
    run { val srcTmp105 = ((selfMut).subList(0, dst.size)); check(srcTmp105.size == dst.size) { "source slice length (${srcTmp105.size}) does not match destination slice length (${dst.size})" }; for (idxTmp105 in srcTmp105.indices) dst[idxTmp105] = srcTmp105[idxTmp105] }
    ((object {
        var borrowedSlice: List<UByte>
            get() = selfMut
            set(newSlice) { selfMut = newSlice }
    })::borrowedSlice).advance(dst.size.toUsize())
}

public class ListUByteBufAdapter internal constructor(
    internal var value: List<UByte>,
) : Buf<ListUByteBufAdapter> {
    public override fun remaining(): Usize = this.value.remaining()

    public override fun chunk(): List<UByte> = this.value.chunk()

    public override fun advance(cnt: Usize) = this::value.advance(cnt)

    public override fun copyToSlice(dst: MutableList<UByte>) = this::value.copyToSlice(dst)
}

public fun List<UByte>.asBuf(): ListUByteBufAdapter = ListUByteBufAdapter(this)

public fun List<UByte>.chunksVectored(dst: MutableList<IoSlice>): Usize = this.asBuf().chunksVectored(dst)

public fun List<UByte>.hasRemaining(): Boolean = this.asBuf().hasRemaining()

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU8(): UByte {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU8()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI8(): Byte {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI8()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU16(): UShort {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU16()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU16Le(): UShort {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU16Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU16Ne(): UShort {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU16Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI16(): Short {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI16()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI16Le(): Short {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI16Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI16Ne(): Short {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI16Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU32(): UInt {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU32()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU32Le(): UInt {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU32Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU32Ne(): UInt {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU32Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI32(): Int {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI32()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI32Le(): Int {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI32Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI32Ne(): Int {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI32Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU64(): ULong {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU64()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU64Le(): ULong {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU64Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU64Ne(): ULong {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU64Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI64(): Long {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI64()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI64Le(): Long {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI64Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI64Ne(): Long {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI64Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU128(): U128 {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU128()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU128Le(): U128 {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU128Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getU128Ne(): U128 {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getU128Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI128(): I128 {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI128()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI128Le(): I128 {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI128Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getI128Ne(): I128 {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getI128Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getUint(nbytes: Usize): ULong {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getUint(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getUintLe(nbytes: Usize): ULong {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getUintLe(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getUintNe(nbytes: Usize): ULong {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getUintNe(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getInt(nbytes: Usize): Long {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getInt(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getIntLe(nbytes: Usize): Long {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getIntLe(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getIntNe(nbytes: Usize): Long {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getIntNe(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getF32(): Float {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getF32()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getF32Le(): Float {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getF32Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getF32Ne(): Float {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getF32Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getF64(): Double {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getF64()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getF64Le(): Double {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getF64Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.getF64Ne(): Double {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.getF64Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryCopyToSlice(dst: MutableList<UByte>): Result<Unit, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryCopyToSlice(dst)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU8(): Result<UByte, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU8()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI8(): Result<Byte, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI8()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU16(): Result<UShort, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU16()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU16Le(): Result<UShort, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU16Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU16Ne(): Result<UShort, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU16Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI16(): Result<Short, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI16()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI16Le(): Result<Short, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI16Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI16Ne(): Result<Short, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI16Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU32(): Result<UInt, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU32()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU32Le(): Result<UInt, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU32Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU32Ne(): Result<UInt, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU32Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI32(): Result<Int, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI32()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI32Le(): Result<Int, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI32Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI32Ne(): Result<Int, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI32Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU64(): Result<ULong, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU64()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU64Le(): Result<ULong, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU64Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU64Ne(): Result<ULong, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU64Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI64(): Result<Long, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI64()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI64Le(): Result<Long, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI64Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI64Ne(): Result<Long, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI64Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU128(): Result<U128, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU128()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU128Le(): Result<U128, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU128Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetU128Ne(): Result<U128, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetU128Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI128(): Result<I128, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI128()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI128Le(): Result<I128, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI128Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetI128Ne(): Result<I128, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetI128Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetUint(nbytes: Usize): Result<ULong, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetUint(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetUintLe(nbytes: Usize): Result<ULong, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetUintLe(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetUintNe(nbytes: Usize): Result<ULong, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetUintNe(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetInt(nbytes: Usize): Result<Long, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetInt(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetIntLe(nbytes: Usize): Result<Long, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetIntLe(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetIntNe(nbytes: Usize): Result<Long, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetIntNe(nbytes)
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetF32(): Result<Float, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetF32()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetF32Le(): Result<Float, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetF32Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetF32Ne(): Result<Float, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetF32Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetF64(): Result<Double, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetF64()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetF64Le(): Result<Double, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetF64Le()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.tryGetF64Ne(): Result<Double, TryGetError> {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.tryGetF64Ne()
    } finally {
        selfMut = adapter.value
    }
}

public fun kotlin.reflect.KMutableProperty0<List<UByte>>.copyToBytes(len: Usize): Bytes {
    var selfMut by this
    val adapter = ListUByteBufAdapter(selfMut)
    return try {
        adapter.copyToBytes(len)
    } finally {
        selfMut = adapter.value
    }
}

public fun List<UByte>.take(limit: Usize): Take<ListUByteBufAdapter> = this.asBuf().take(limit)

public fun <U : Buf<U>> List<UByte>.chain(next: U): Chain<ListUByteBufAdapter, U> = this.asBuf().chain(next)

public fun List<UByte>.reader(): Reader<ListUByteBufAdapter> = this.asBuf().reader()

public fun Cursor<List<UByte>>.remaining(): Usize = saturatingSubUsizeU64(this.getRef().size.toUsize(), this.position())

public fun Cursor<List<UByte>>.chunk(): List<UByte> {
    val slice = this.getRef()
    val pos = minU64Usize(this.position(), slice.size.toUsize())
    return ((slice).subList(pos.toIndex(), (slice).size))
}

public fun Cursor<List<UByte>>.advance(cnt: Usize) {
    val len = this.getRef().size.toUsize()
    val pos = this.position()
    // We intentionally allow `cnt == 0` here even if `pos> len`.
    val maxCnt = saturatingSubUsizeU64(len, pos)
    if (cnt > maxCnt) {
        panicAdvance(TryGetError(requested = cnt, available = maxCnt))
    }
    // This will not overflow because either `cnt == 0` or the sum is not
    // greater than `len`.
    this.setPosition(pos + cnt.toULong())
}

internal class CursorListUByteBufAdapter(
    private val value: Cursor<List<UByte>>,
) : Buf<CursorListUByteBufAdapter> {
    public override fun remaining(): Usize = this.value.remaining()

    public override fun chunk(): List<UByte> = this.value.chunk()

    public override fun advance(cnt: Usize) = this.value.advance(cnt)
}

internal fun Cursor<List<UByte>>.asBuf(): CursorListUByteBufAdapter = CursorListUByteBufAdapter(this)

public fun Cursor<List<UByte>>.copyToBytes(len: Usize): Bytes = this.asBuf().copyToBytes(len)

/**
 * Fills `dst` with potentially multiple slices starting at `self`s
 * current position.
 *
 * If the `Buf` is backed by disjoint slices of bytes, `chunkVectored` enables
 * fetching more than one slice at once. `dst` is a slice of `IoSlice`
 * references, enabling the slice to be directly used with [writev]
 * without any further conversion. The sum of the lengths of all the
 * buffers written to `dst` will be less than or equal to `Buf.remaining()`.
 *
 * The entries in `dst` will be overwritten, but the data **contained** by
 * the slices **will not** be modified. The return value is the number of
 * slices written to `dst`. If `Buf.remaining()` is non-zero, then this
 * writes at least one non-empty slice to `dst`.
 *
 * This is a lower level function. Most operations are done with other
 * functions.
 *
 * # Implementer notes
 *
 * This function should never panic. Once the end of the buffer is reached,
 * i.e., `Buf.remaining` returns 0, calls to `chunkVectored` must return 0
 * without mutating `dst`.
 *
 * Implementations should also take care to properly handle being called
 * with `dst` being a zero length slice.
 *
 * [writev]: http://man7.org/linux/man-pages/man2/readv.2.html
 */
public fun Cursor<List<UByte>>.chunksVectored(dst: MutableList<IoSlice>): Usize {
    if (dst.isEmpty()) {
        return 0u.toUsize()
    }
    return if (this.hasRemaining()) {
        dst[0] = IoSlice.new(this.chunk())
        1u.toUsize()
    } else {
        0u.toUsize()
    }
}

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
 * var buf = "a".encodeToByteArray().toUByteArray()
 * check(buf.hasRemaining())
 * buf.getU8()
 * check(!buf.hasRemaining())
 * ```
 */
public fun Cursor<List<UByte>>.hasRemaining(): Boolean = this.remaining() > 0u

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
 * var buf = "hello world".encodeToByteArray().toUByteArray()
 * val dst = MutableList(5) { 0 }
 * buf.copyToSlice(dst)
 * check(("hello".encodeToByteArray().toUByteArray()).contentEquals(dst))
 * check(6 == buf.remaining())
 * ```
 *
 * # Panics
 *
 * This function panics if `self.remaining()<dst.len()`.
 */
public fun Cursor<List<UByte>>.copyToSlice(dst: MutableList<UByte>) {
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
 * var buf = "\u0008 hello".encodeToByteArray().toUByteArray()
 * check(8 == buf.getU8())
 * ```
 *
 * # Panics
 *
 * This function panics if there is no more remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU8(): UByte {
    if (this.remaining() < 1u) {
        panicAdvance(TryGetError(requested = 1u.toUsize(), available = 0u.toUsize()))
    }
    val ret = this.chunk()[0]
    this.advance(1u.toUsize())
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
 * var buf = "\u0008 hello".encodeToByteArray().toUByteArray()
 * check(8 == buf.getI8())
 * ```
 *
 * # Panics
 *
 * This function panics if there is no more remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI8(): Byte {
    if (this.remaining() < 1u) {
        panicAdvance(TryGetError(requested = 1u.toUsize(), available = 0u.toUsize()))
    }
    val ret = this.chunk()[0].toByte()
    this.advance(1u.toUsize())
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
 * var buf = "\u0008\t hello".encodeToByteArray().toUByteArray()
 * check(0x0809 == buf.getU16())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU16(): UShort {
    run {
        return (closure106@{
            val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return@closure106 Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp107 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp107[0].toInt() shl 8) or bytesTmp107[1].toInt()).toUShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure106 Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure106 Result.Ok<UShort, TryGetError>(run {
                    val bytesTmp108 = buf
                    ((bytesTmp108[0].toInt() shl 8) or bytesTmp108[1].toInt()).toUShort()
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\t\u0008 hello".encodeToByteArray().toUByteArray()
 * check(0x0809 == buf.getU16Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU16Le(): UShort {
    run {
        return (closure109@{
            val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return@closure109 Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp110 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp110[1].toInt() shl 8) or bytesTmp110[0].toInt()).toUShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure109 Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure109 Result.Ok<UShort, TryGetError>(run {
                    val bytesTmp111 = buf
                    ((bytesTmp111[1].toInt() shl 8) or bytesTmp111[0].toInt()).toUShort()
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check(0x0809 == buf.getU16Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU16Ne(): UShort {
    run {
        return (closure112@{
            val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
            if (this.remaining() < SIZE) {
                return@closure112 Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp113 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp113[1].toInt() shl 8) or bytesTmp113[0].toInt()).toUShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure112 Result.Ok<UShort, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure112 Result.Ok<UShort, TryGetError>(run {
                    val bytesTmp114 = buf
                    ((bytesTmp114[1].toInt() shl 8) or bytesTmp114[0].toInt()).toUShort()
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0008\t hello".encodeToByteArray().toUByteArray()
 * check(0x0809 == buf.getI16())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI16(): Short {
    run {
        return (closure115@{
            val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return@closure115 Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp116 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp116[0].toInt() shl 8) or bytesTmp116[1].toInt()).toShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure115 Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure115 Result.Ok<Short, TryGetError>(run {
                    val bytesTmp117 = buf
                    ((bytesTmp117[0].toInt() shl 8) or bytesTmp117[1].toInt()).toShort()
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\t\u0008 hello".encodeToByteArray().toUByteArray()
 * check(0x0809 == buf.getI16Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI16Le(): Short {
    run {
        return (closure118@{
            val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return@closure118 Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp119 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp119[1].toInt() shl 8) or bytesTmp119[0].toInt()).toShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure118 Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure118 Result.Ok<Short, TryGetError>(run {
                    val bytesTmp120 = buf
                    ((bytesTmp120[1].toInt() shl 8) or bytesTmp120[0].toInt()).toShort()
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check(0x0809 == buf.getI16Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI16Ne(): Short {
    run {
        return (closure121@{
            val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
            if (this.remaining() < SIZE) {
                return@closure121 Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp122 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp122[1].toInt() shl 8) or bytesTmp122[0].toInt()).toShort()
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure121 Result.Ok<Short, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure121 Result.Ok<Short, TryGetError>(run {
                    val bytesTmp123 = buf
                    ((bytesTmp123[1].toInt() shl 8) or bytesTmp123[0].toInt()).toShort()
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(0x0809A0A1 == buf.getU32())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU32(): UInt {
    run {
        return (closure124@{
            val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return@closure124 Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp125 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp125[0].toUInt() shl 24) or (bytesTmp125[1].toUInt() shl 16) or (bytesTmp125[2].toUInt() shl 8) or bytesTmp125[3].toUInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure124 Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure124 Result.Ok<UInt, TryGetError>(run {
                    val bytesTmp126 = buf
                    ((bytesTmp126[0].toUInt() shl 24) or (bytesTmp126[1].toUInt() shl 16) or (bytesTmp126[2].toUInt() shl 8) or bytesTmp126[3].toUInt())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(0x0809A0A1 == buf.getU32Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU32Le(): UInt {
    run {
        return (closure127@{
            val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return@closure127 Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp128 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp128[3].toUInt() shl 24) or (bytesTmp128[2].toUInt() shl 16) or (bytesTmp128[1].toUInt() shl 8) or bytesTmp128[0].toUInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure127 Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure127 Result.Ok<UInt, TryGetError>(run {
                    val bytesTmp129 = buf
                    ((bytesTmp129[3].toUInt() shl 24) or (bytesTmp129[2].toUInt() shl 16) or (bytesTmp129[1].toUInt() shl 8) or bytesTmp129[0].toUInt())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 *     false -> ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 * }).asList()
 * check(0x0809A0A1 == buf.getU32Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU32Ne(): UInt {
    run {
        return (closure130@{
            val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
            if (this.remaining() < SIZE) {
                return@closure130 Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp131 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp131[3].toUInt() shl 24) or (bytesTmp131[2].toUInt() shl 16) or (bytesTmp131[1].toUInt() shl 8) or bytesTmp131[0].toUInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure130 Result.Ok<UInt, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure130 Result.Ok<UInt, TryGetError>(run {
                    val bytesTmp132 = buf
                    ((bytesTmp132[3].toUInt() shl 24) or (bytesTmp132[2].toUInt() shl 16) or (bytesTmp132[1].toUInt() shl 8) or bytesTmp132[0].toUInt())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(0x0809A0A1 == buf.getI32())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI32(): Int {
    run {
        return (closure133@{
            val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return@closure133 Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp134 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp134[0].toInt() shl 24) or (bytesTmp134[1].toInt() shl 16) or (bytesTmp134[2].toInt() shl 8) or bytesTmp134[3].toInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure133 Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure133 Result.Ok<Int, TryGetError>(run {
                    val bytesTmp135 = buf
                    ((bytesTmp135[0].toInt() shl 24) or (bytesTmp135[1].toInt() shl 16) or (bytesTmp135[2].toInt() shl 8) or bytesTmp135[3].toInt())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(0x0809A0A1 == buf.getI32Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI32Le(): Int {
    run {
        return (closure136@{
            val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return@closure136 Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp137 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp137[3].toInt() shl 24) or (bytesTmp137[2].toInt() shl 16) or (bytesTmp137[1].toInt() shl 8) or bytesTmp137[0].toInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure136 Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure136 Result.Ok<Int, TryGetError>(run {
                    val bytesTmp138 = buf
                    ((bytesTmp138[3].toInt() shl 24) or (bytesTmp138[2].toInt() shl 16) or (bytesTmp138[1].toInt() shl 8) or bytesTmp138[0].toInt())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 *     false -> ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 * }).asList()
 * check(0x0809A0A1 == buf.getI32Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI32Ne(): Int {
    run {
        return (closure139@{
            val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
            if (this.remaining() < SIZE) {
                return@closure139 Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp140 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp140[3].toInt() shl 24) or (bytesTmp140[2].toInt() shl 16) or (bytesTmp140[1].toInt() shl 8) or bytesTmp140[0].toInt())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure139 Result.Ok<Int, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure139 Result.Ok<Int, TryGetError>(run {
                    val bytesTmp141 = buf
                    ((bytesTmp141[3].toInt() shl 24) or (bytesTmp141[2].toInt() shl 16) or (bytesTmp141[1].toInt() shl 8) or bytesTmp141[0].toInt())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().toUByteArray()
 * check(0x0102030405060708 == buf.getU64())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU64(): ULong {
    run {
        return (closure142@{
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return@closure142 Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp143 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp143[0].toULong() shl 56) or (bytesTmp143[1].toULong() shl 48) or (bytesTmp143[2].toULong() shl 40) or (bytesTmp143[3].toULong() shl 32) or (bytesTmp143[4].toULong() shl 24) or (bytesTmp143[5].toULong() shl 16) or (bytesTmp143[6].toULong() shl 8) or bytesTmp143[7].toULong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure142 Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure142 Result.Ok<ULong, TryGetError>(run {
                    val bytesTmp144 = buf
                    ((bytesTmp144[0].toULong() shl 56) or (bytesTmp144[1].toULong() shl 48) or (bytesTmp144[2].toULong() shl 40) or (bytesTmp144[3].toULong() shl 32) or (bytesTmp144[4].toULong() shl 24) or (bytesTmp144[5].toULong() shl 16) or (bytesTmp144[6].toULong() shl 8) or bytesTmp144[7].toULong())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check(0x0102030405060708 == buf.getU64Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU64Le(): ULong {
    run {
        return (closure145@{
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return@closure145 Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp146 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp146[7].toULong() shl 56) or (bytesTmp146[6].toULong() shl 48) or (bytesTmp146[5].toULong() shl 40) or (bytesTmp146[4].toULong() shl 32) or (bytesTmp146[3].toULong() shl 24) or (bytesTmp146[2].toULong() shl 16) or (bytesTmp146[1].toULong() shl 8) or bytesTmp146[0].toULong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure145 Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure145 Result.Ok<ULong, TryGetError>(run {
                    val bytesTmp147 = buf
                    ((bytesTmp147[7].toULong() shl 56) or (bytesTmp147[6].toULong() shl 48) or (bytesTmp147[5].toULong() shl 40) or (bytesTmp147[4].toULong() shl 32) or (bytesTmp147[3].toULong() shl 24) or (bytesTmp147[2].toULong() shl 16) or (bytesTmp147[1].toULong() shl 8) or bytesTmp147[0].toULong())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check(0x0102030405060708 == buf.getU64Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU64Ne(): ULong {
    run {
        return (closure148@{
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            if (this.remaining() < SIZE) {
                return@closure148 Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp149 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp149[7].toULong() shl 56) or (bytesTmp149[6].toULong() shl 48) or (bytesTmp149[5].toULong() shl 40) or (bytesTmp149[4].toULong() shl 32) or (bytesTmp149[3].toULong() shl 24) or (bytesTmp149[2].toULong() shl 16) or (bytesTmp149[1].toULong() shl 8) or bytesTmp149[0].toULong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure148 Result.Ok<ULong, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure148 Result.Ok<ULong, TryGetError>(run {
                    val bytesTmp150 = buf
                    ((bytesTmp150[7].toULong() shl 56) or (bytesTmp150[6].toULong() shl 48) or (bytesTmp150[5].toULong() shl 40) or (bytesTmp150[4].toULong() shl 32) or (bytesTmp150[3].toULong() shl 24) or (bytesTmp150[2].toULong() shl 16) or (bytesTmp150[1].toULong() shl 8) or bytesTmp150[0].toULong())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().toUByteArray()
 * check(0x0102030405060708 == buf.getI64())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI64(): Long {
    run {
        return (closure151@{
            val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return@closure151 Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp152 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp152[0].toLong() shl 56) or (bytesTmp152[1].toLong() shl 48) or (bytesTmp152[2].toLong() shl 40) or (bytesTmp152[3].toLong() shl 32) or (bytesTmp152[4].toLong() shl 24) or (bytesTmp152[5].toLong() shl 16) or (bytesTmp152[6].toLong() shl 8) or bytesTmp152[7].toLong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure151 Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure151 Result.Ok<Long, TryGetError>(run {
                    val bytesTmp153 = buf
                    ((bytesTmp153[0].toLong() shl 56) or (bytesTmp153[1].toLong() shl 48) or (bytesTmp153[2].toLong() shl 40) or (bytesTmp153[3].toLong() shl 32) or (bytesTmp153[4].toLong() shl 24) or (bytesTmp153[5].toLong() shl 16) or (bytesTmp153[6].toLong() shl 8) or bytesTmp153[7].toLong())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check(0x0102030405060708 == buf.getI64Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI64Le(): Long {
    run {
        return (closure154@{
            val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return@closure154 Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp155 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp155[7].toLong() shl 56) or (bytesTmp155[6].toLong() shl 48) or (bytesTmp155[5].toLong() shl 40) or (bytesTmp155[4].toLong() shl 32) or (bytesTmp155[3].toLong() shl 24) or (bytesTmp155[2].toLong() shl 16) or (bytesTmp155[1].toLong() shl 8) or bytesTmp155[0].toLong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure154 Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure154 Result.Ok<Long, TryGetError>(run {
                    val bytesTmp156 = buf
                    ((bytesTmp156[7].toLong() shl 56) or (bytesTmp156[6].toLong() shl 48) or (bytesTmp156[5].toLong() shl 40) or (bytesTmp156[4].toLong() shl 32) or (bytesTmp156[3].toLong() shl 24) or (bytesTmp156[2].toLong() shl 16) or (bytesTmp156[1].toLong() shl 8) or bytesTmp156[0].toLong())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check(0x0102030405060708 == buf.getI64Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI64Ne(): Long {
    run {
        return (closure157@{
            val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
            if (this.remaining() < SIZE) {
                return@closure157 Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret =
                run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                    val bytesTmp158 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                    ((bytesTmp158[7].toLong() shl 56) or (bytesTmp158[6].toLong() shl 48) or (bytesTmp158[5].toLong() shl 40) or (bytesTmp158[4].toLong() shl 32) or (bytesTmp158[3].toLong() shl 24) or (bytesTmp158[2].toLong() shl 16) or (bytesTmp158[1].toLong() shl 8) or bytesTmp158[0].toLong())
                } })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure157 Result.Ok<Long, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure157 Result.Ok<Long, TryGetError>(run {
                    val bytesTmp159 = buf
                    ((bytesTmp159[7].toLong() shl 56) or (bytesTmp159[6].toLong() shl 48) or (bytesTmp159[5].toLong() shl 40) or (bytesTmp159[4].toLong() shl 32) or (bytesTmp159[3].toLong() shl 24) or (bytesTmp159[2].toLong() shl 16) or (bytesTmp159[1].toLong() shl 8) or bytesTmp159[0].toLong())
                })
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().toUByteArray()
 * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU128(): U128 {
    run {
        return (closure160@{
            val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
            if (this.remaining() < SIZE) {
                return@closure160 Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure160 Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure160 Result.Ok<U128, TryGetError>(U128.fromBeBytes(buf))
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU128Le(): U128 {
    run {
        return (closure161@{
            val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
            if (this.remaining() < SIZE) {
                return@closure161 Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure161 Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure161 Result.Ok<U128, TryGetError>(U128.fromLeBytes(buf))
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getU128Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getU128Ne(): U128 {
    run {
        return (closure162@{
            val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
            if (this.remaining() < SIZE) {
                return@closure162 Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure162 Result.Ok<U128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure162 Result.Ok<U128, TryGetError>(U128.fromLeBytes(buf))
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().toUByteArray()
 * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI128(): I128 {
    run {
        return (closure163@{
            val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
            if (this.remaining() < SIZE) {
                return@closure163 Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure163 Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure163 Result.Ok<I128, TryGetError>(I128.fromBeBytes(buf))
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI128Le(): I128 {
    run {
        return (closure164@{
            val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
            if (this.remaining() < SIZE) {
                return@closure164 Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure164 Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure164 Result.Ok<I128, TryGetError>(I128.fromLeBytes(buf))
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check(U128(0x102030405060708uL, 0x910111213141516uL) == buf.getI128Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getI128Ne(): I128 {
    run {
        return (closure165@{
            val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
            if (this.remaining() < SIZE) {
                return@closure165 Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
            }
            val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
            if (ret != null) {
                val ret1 = ret
                this.advance(SIZE)
                return@closure165 Result.Ok<I128, TryGetError>(ret1)
            } else {
                val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
                this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
                return@closure165 Result.Ok<I128, TryGetError>(I128.fromLeBytes(buf))
            }
        })().unwrapOrElse({ error -> panicAdvance(error) })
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
 * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray().toUByteArray()
 * check(0x010203 == buf.getUint(3))
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`, or
 * if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.getUint(nbytes: Usize): ULong {
    run {
        return (closure166@{
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            val sliceAt1 =
                when (val matchVal = SIZE.checkedSub(nbytes)) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val sliceAt = matchVal
                        sliceAt
                    }
                }
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            when (val tryResult = run { val subSlice0 = buf.slice(sliceAt1.toIndex() until buf.size).toMutableList(); try { this.tryCopyToSlice(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf[(sliceAt1.toIndex()) + subIdx0] = subSlice0[subIdx0] } }) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return@closure166 Result.Err<ULong, TryGetError>(tryResult.errValue())
            }
            return@closure166 Result.Ok<ULong, TryGetError>(run {
                val bytesTmp167 = buf
                ((bytesTmp167[0].toULong() shl 56) or (bytesTmp167[1].toULong() shl 48) or (bytesTmp167[2].toULong() shl 40) or (bytesTmp167[3].toULong() shl 32) or (bytesTmp167[4].toULong() shl 24) or (bytesTmp167[5].toULong() shl 16) or (bytesTmp167[6].toULong() shl 8) or bytesTmp167[7].toULong())
            })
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
 * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check(0x010203 == buf.getUintLe(3))
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`, or
 * if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.getUintLe(nbytes: Usize): ULong {
    run {
        return (closure168@{
            val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            val subslice1 =
                when (val matchVal = run { val rRecv = buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder(); val rStart = 0u.toUsize(); val rEnd = nbytes; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }) {
                    null -> panicDoesNotFit(SIZE, nbytes)
                    else -> {
                        val subslice = matchVal
                        subslice
                    }
                }
            when (val tryResult = this.tryCopyToSlice(subslice1)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return@closure168 Result.Err<ULong, TryGetError>(tryResult.errValue())
            }
            return@closure168 Result.Ok<ULong, TryGetError>(run {
                val bytesTmp169 = buf
                ((bytesTmp169[7].toULong() shl 56) or (bytesTmp169[6].toULong() shl 48) or (bytesTmp169[5].toULong() shl 40) or (bytesTmp169[4].toULong() shl 32) or (bytesTmp169[3].toULong() shl 24) or (bytesTmp169[2].toULong() shl 16) or (bytesTmp169[1].toULong() shl 8) or bytesTmp169[0].toULong())
            })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check(0x010203 == buf.getUintNe(3))
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`, or
 * if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.getUintNe(nbytes: Usize): ULong =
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
 * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray().toUByteArray()
 * check(0x010203 == buf.getInt(3))
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`, or
 * if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.getInt(nbytes: Usize): Long = signExtend(this.getUint(nbytes), nbytes)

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
 * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check(0x010203 == buf.getIntLe(3))
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`, or
 * if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.getIntLe(nbytes: Usize): Long = signExtend(this.getUintLe(nbytes), nbytes)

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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check(0x010203 == buf.getIntNe(3))
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`, or
 * if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.getIntNe(nbytes: Usize): Long =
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
 * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte(), 154u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(1.2f == buf.getF32())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getF32(): Float = Float.fromBits(this.getU32().toInt())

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
 * var buf = ubyteArrayOf(154u.toUByte(), 153u.toUByte(), 153u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(1.2f == buf.getF32Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getF32Le(): Float = Float.fromBits(this.getU32Le().toInt())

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
 * var buf: List<UByte> = (when (false) {
 *     true -> ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte(), 154u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 *     false -> ubyteArrayOf(154u.toUByte(), 153u.toUByte(), 153u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 * }).asList()
 * check(1.2f == buf.getF32Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getF32Ne(): Float = Float.fromBits(this.getU32Ne().toInt())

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
 * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(1.2 == buf.getF64())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getF64(): Double = Double.fromBits(this.getU64().toLong())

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
 * var buf = ubyteArrayOf(51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 243u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(1.2 == buf.getF64Le())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getF64Le(): Double = Double.fromBits(this.getU64Le().toLong())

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
 * var buf: List<UByte> = (when (false) {
 *     true -> ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 *     false -> ubyteArrayOf(51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 243u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 * }).asList()
 * check(1.2 == buf.getF64Ne())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining data in `self`.
 */
public fun Cursor<List<UByte>>.getF64Ne(): Double = Double.fromBits(this.getU64Ne().toLong())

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
 * var buf = "hello world".encodeToByteArray().toUByteArray()
 * val dst = MutableList(5) { 0 }
 * check((Result.Ok<Unit, Any?>(Unit)).rustEquals(buf.tryCopyToSlice(dst)))
 * check(("hello".encodeToByteArray().toUByteArray()).contentEquals(dst))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "hello world".encodeToByteArray().toUByteArray()
 * val dst = MutableList(12) { 0 }
 * check((Result.Err(TryGetError(requested = 12, available = 11))).rustEquals(buf.tryCopyToSlice(dst)))
 * check(11 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryCopyToSlice(dst: MutableList<UByte>): Result<Unit, TryGetError> {
    var dst1 = dst
    if (this.remaining() < dst1.size.toUsize()) {
        return Result.Err<Unit, TryGetError>(TryGetError(requested = dst1.size.toUsize(), available = this.remaining()))
    }
    while (!dst1.isEmpty()) {
        val src = this.chunk()
        val cnt = minOf(src.size.toUsize(), dst1.size.toUsize())
        run { val copyLen170 = dst1.size; val copyEnd170 = cnt.toIndex(); val srcTmp170 = ((src).subList(0, cnt.toIndex())); check(0 in 0..copyEnd170 && copyEnd170 <= copyLen170 && srcTmp170.size == copyEnd170 - 0) { "source slice length (${srcTmp170.size}) does not match destination slice length (${copyEnd170 - 0})" }; for (idxTmp170 in srcTmp170.indices) dst1[idxTmp170] = srcTmp170[idxTmp170] }
        dst1 = dst1.subList(cnt.toIndex(), dst1.size)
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
 * var buf = "\u0008 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x08u.toUByte())).rustEquals(buf.tryGetU8()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 1, available = 0))).rustEquals(buf.tryGetU8()))
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU8(): Result<UByte, TryGetError> {
    if (this.remaining() < 1u) {
        return Result.Err<UByte, TryGetError>(TryGetError(requested = 1u.toUsize(), available = this.remaining()))
    }
    val ret = this.chunk()[0]
    this.advance(1u.toUsize())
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
 * var buf = "\u0008 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x08)).rustEquals(buf.tryGetI8()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 1, available = 0))).rustEquals(buf.tryGetI8()))
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI8(): Result<Byte, TryGetError> {
    if (this.remaining() < 1u) {
        return Result.Err<Byte, TryGetError>(TryGetError(requested = 1u.toUsize(), available = this.remaining()))
    }
    val ret = this.chunk()[0].toByte()
    this.advance(1u.toUsize())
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
 * var buf = "\u0008\t hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0008".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16()))
 * check(1 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU16(): Result<UShort, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
        if (this.remaining() < SIZE) {
            return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp171 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp171[0].toInt() shl 8) or bytesTmp171[1].toInt()).toUShort()
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<UShort, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<UShort, TryGetError>(run {
                val bytesTmp172 = buf
                ((bytesTmp172[0].toInt() shl 8) or bytesTmp172[1].toInt()).toUShort()
            })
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
 * var buf = "\t\u0008 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16Le()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0008".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16Le()))
 * check(1 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU16Le(): Result<UShort, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
        if (this.remaining() < SIZE) {
            return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp173 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp173[1].toInt() shl 8) or bytesTmp173[0].toInt()).toUShort()
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<UShort, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<UShort, TryGetError>(run {
                val bytesTmp174 = buf
                ((bytesTmp174[1].toInt() shl 8) or bytesTmp174[0].toInt()).toUShort()
            })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Ok(0x0809u.toUShort())).rustEquals(buf.tryGetU16Ne()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0008".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetU16Ne()))
 * check(1 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU16Ne(): Result<UShort, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16)
        if (this.remaining() < SIZE) {
            return Result.Err<UShort, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp175 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp175[1].toInt() shl 8) or bytesTmp175[0].toInt()).toUShort()
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<UShort, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<UShort, TryGetError>(run {
                val bytesTmp176 = buf
                ((bytesTmp176[1].toInt() shl 8) or bytesTmp176[0].toInt()).toUShort()
            })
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
 * var buf = "\u0008\t hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0008".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16()))
 * check(1 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI16(): Result<Short, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
        if (this.remaining() < SIZE) {
            return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp177 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp177[0].toInt() shl 8) or bytesTmp177[1].toInt()).toShort()
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Short, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Short, TryGetError>(run {
                val bytesTmp178 = buf
                ((bytesTmp178[0].toInt() shl 8) or bytesTmp178[1].toInt()).toShort()
            })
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
 * var buf = "\t\u0008 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16Le()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0008".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16Le()))
 * check(1 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI16Le(): Result<Short, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
        if (this.remaining() < SIZE) {
            return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp179 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp179[1].toInt() shl 8) or bytesTmp179[0].toInt()).toShort()
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Short, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Short, TryGetError>(run {
                val bytesTmp180 = buf
                ((bytesTmp180[1].toInt() shl 8) or bytesTmp180[0].toInt()).toShort()
            })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0008\t hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\t\u0008 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Ok(0x0809)).rustEquals(buf.tryGetI16Ne()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0008".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 2, available = 1))).rustEquals(buf.tryGetI16Ne()))
 * check(1 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI16Ne(): Result<Short, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16)
        if (this.remaining() < SIZE) {
            return Result.Err<Short, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp181 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp181[1].toInt() shl 8) or bytesTmp181[0].toInt()).toShort()
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Short, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Short, TryGetError>(run {
                val bytesTmp182 = buf
                ((bytesTmp182[1].toInt() shl 8) or bytesTmp182[0].toInt()).toShort()
            })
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
 * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetU32()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU32(): Result<UInt, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
        if (this.remaining() < SIZE) {
            return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp183 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp183[0].toUInt() shl 24) or (bytesTmp183[1].toUInt() shl 16) or (bytesTmp183[2].toUInt() shl 8) or bytesTmp183[3].toUInt())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<UInt, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<UInt, TryGetError>(run {
                val bytesTmp184 = buf
                ((bytesTmp184[0].toUInt() shl 24) or (bytesTmp184[1].toUInt() shl 16) or (bytesTmp184[2].toUInt() shl 8) or bytesTmp184[3].toUInt())
            })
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
 * var buf = ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check((Result.Ok(0x0809A0A1u)).rustEquals(buf.tryGetU32Le()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte())
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32Le()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU32Le(): Result<UInt, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
        if (this.remaining() < SIZE) {
            return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp185 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp185[3].toUInt() shl 24) or (bytesTmp185[2].toUInt() shl 16) or (bytesTmp185[1].toUInt() shl 8) or bytesTmp185[0].toUInt())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<UInt, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<UInt, TryGetError>(run {
                val bytesTmp186 = buf
                ((bytesTmp186[3].toUInt() shl 24) or (bytesTmp186[2].toUInt() shl 16) or (bytesTmp186[1].toUInt() shl 8) or bytesTmp186[0].toUInt())
            })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 *     false -> ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 * }).asList()
 * check((Result.Ok(0x0809A0A1u)).rustEquals(buf.tryGetU32Ne()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte())
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetU32Ne()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU32Ne(): Result<UInt, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32)
        if (this.remaining() < SIZE) {
            return Result.Err<UInt, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp187 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp187[3].toUInt() shl 24) or (bytesTmp187[2].toUInt() shl 16) or (bytesTmp187[1].toUInt() shl 8) or bytesTmp187[0].toUInt())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<UInt, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<UInt, TryGetError>(run {
                val bytesTmp188 = buf
                ((bytesTmp188[3].toUInt() shl 24) or (bytesTmp188[2].toUInt() shl 16) or (bytesTmp188[1].toUInt() shl 8) or bytesTmp188[0].toUInt())
            })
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
 * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI32(): Result<Int, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
        if (this.remaining() < SIZE) {
            return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp189 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp189[0].toInt() shl 24) or (bytesTmp189[1].toInt() shl 16) or (bytesTmp189[2].toInt() shl 8) or bytesTmp189[3].toInt())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Int, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Int, TryGetError>(run {
                val bytesTmp190 = buf
                ((bytesTmp190[0].toInt() shl 24) or (bytesTmp190[1].toInt() shl 16) or (bytesTmp190[2].toInt() shl 8) or bytesTmp190[3].toInt())
            })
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
 * var buf = ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32Le()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte())
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32Le()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI32Le(): Result<Int, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
        if (this.remaining() < SIZE) {
            return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp191 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp191[3].toInt() shl 24) or (bytesTmp191[2].toInt() shl 16) or (bytesTmp191[1].toInt() shl 8) or bytesTmp191[0].toInt())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Int, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Int, TryGetError>(run {
                val bytesTmp192 = buf
                ((bytesTmp192[3].toInt() shl 24) or (bytesTmp192[2].toInt() shl 16) or (bytesTmp192[1].toInt() shl 8) or bytesTmp192[0].toInt())
            })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte(), 161u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 *     false -> ubyteArrayOf(161u.toUByte(), 160u.toUByte(), 9u.toUByte(), 8u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 * }).asList()
 * check((Result.Ok(0x0809A0A1)).rustEquals(buf.tryGetI32Ne()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(8u.toUByte(), 9u.toUByte(), 160u.toUByte())
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetI32Ne()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI32Ne(): Result<Int, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32)
        if (this.remaining() < SIZE) {
            return Result.Err<Int, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp193 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp193[3].toInt() shl 24) or (bytesTmp193[2].toInt() shl 16) or (bytesTmp193[1].toInt() shl 8) or bytesTmp193[0].toInt())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Int, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Int, TryGetError>(run {
                val bytesTmp194 = buf
                ((bytesTmp194[3].toInt() shl 24) or (bytesTmp194[2].toInt() shl 16) or (bytesTmp194[1].toInt() shl 8) or bytesTmp194[0].toInt())
            })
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
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU64(): Result<ULong, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
        if (this.remaining() < SIZE) {
            return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp195 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp195[0].toULong() shl 56) or (bytesTmp195[1].toULong() shl 48) or (bytesTmp195[2].toULong() shl 40) or (bytesTmp195[3].toULong() shl 32) or (bytesTmp195[4].toULong() shl 24) or (bytesTmp195[5].toULong() shl 16) or (bytesTmp195[6].toULong() shl 8) or bytesTmp195[7].toULong())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<ULong, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<ULong, TryGetError>(run {
                val bytesTmp196 = buf
                ((bytesTmp196[0].toULong() shl 56) or (bytesTmp196[1].toULong() shl 48) or (bytesTmp196[2].toULong() shl 40) or (bytesTmp196[3].toULong() shl 32) or (bytesTmp196[4].toULong() shl 24) or (bytesTmp196[5].toULong() shl 16) or (bytesTmp196[6].toULong() shl 8) or bytesTmp196[7].toULong())
            })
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
 * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64Le()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64Le()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU64Le(): Result<ULong, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
        if (this.remaining() < SIZE) {
            return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp197 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp197[7].toULong() shl 56) or (bytesTmp197[6].toULong() shl 48) or (bytesTmp197[5].toULong() shl 40) or (bytesTmp197[4].toULong() shl 32) or (bytesTmp197[3].toULong() shl 24) or (bytesTmp197[2].toULong() shl 16) or (bytesTmp197[1].toULong() shl 8) or bytesTmp197[0].toULong())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<ULong, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<ULong, TryGetError>(run {
                val bytesTmp198 = buf
                ((bytesTmp198[7].toULong() shl 56) or (bytesTmp198[6].toULong() shl 48) or (bytesTmp198[5].toULong() shl 40) or (bytesTmp198[4].toULong() shl 32) or (bytesTmp198[3].toULong() shl 24) or (bytesTmp198[2].toULong() shl 16) or (bytesTmp198[1].toULong() shl 8) or bytesTmp198[0].toULong())
            })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Ok(0x0102030405060708uL)).rustEquals(buf.tryGetU64Ne()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetU64Ne()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU64Ne(): Result<ULong, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
        if (this.remaining() < SIZE) {
            return Result.Err<ULong, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp199 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp199[7].toULong() shl 56) or (bytesTmp199[6].toULong() shl 48) or (bytesTmp199[5].toULong() shl 40) or (bytesTmp199[4].toULong() shl 32) or (bytesTmp199[3].toULong() shl 24) or (bytesTmp199[2].toULong() shl 16) or (bytesTmp199[1].toULong() shl 8) or bytesTmp199[0].toULong())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<ULong, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<ULong, TryGetError>(run {
                val bytesTmp200 = buf
                ((bytesTmp200[7].toULong() shl 56) or (bytesTmp200[6].toULong() shl 48) or (bytesTmp200[5].toULong() shl 40) or (bytesTmp200[4].toULong() shl 32) or (bytesTmp200[3].toULong() shl 24) or (bytesTmp200[2].toULong() shl 16) or (bytesTmp200[1].toULong() shl 8) or bytesTmp200[0].toULong())
            })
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
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI64(): Result<Long, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
        if (this.remaining() < SIZE) {
            return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp201 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp201[0].toLong() shl 56) or (bytesTmp201[1].toLong() shl 48) or (bytesTmp201[2].toLong() shl 40) or (bytesTmp201[3].toLong() shl 32) or (bytesTmp201[4].toLong() shl 24) or (bytesTmp201[5].toLong() shl 16) or (bytesTmp201[6].toLong() shl 8) or bytesTmp201[7].toLong())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Long, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Long, TryGetError>(run {
                val bytesTmp202 = buf
                ((bytesTmp202[0].toLong() shl 56) or (bytesTmp202[1].toLong() shl 48) or (bytesTmp202[2].toLong() shl 40) or (bytesTmp202[3].toLong() shl 32) or (bytesTmp202[4].toLong() shl 24) or (bytesTmp202[5].toLong() shl 16) or (bytesTmp202[6].toLong() shl 8) or bytesTmp202[7].toLong())
            })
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
 * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64Le()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64Le()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI64Le(): Result<Long, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
        if (this.remaining() < SIZE) {
            return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp203 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp203[7].toLong() shl 56) or (bytesTmp203[6].toLong() shl 48) or (bytesTmp203[5].toLong() shl 40) or (bytesTmp203[4].toLong() shl 32) or (bytesTmp203[3].toLong() shl 24) or (bytesTmp203[2].toLong() shl 16) or (bytesTmp203[1].toLong() shl 8) or bytesTmp203[0].toLong())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Long, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Long, TryGetError>(run {
                val bytesTmp204 = buf
                ((bytesTmp204[7].toLong() shl 56) or (bytesTmp204[6].toLong() shl 48) or (bytesTmp204[5].toLong() shl 40) or (bytesTmp204[4].toLong() shl 32) or (bytesTmp204[3].toLong() shl 24) or (bytesTmp204[2].toLong() shl 16) or (bytesTmp204[1].toLong() shl 8) or bytesTmp204[0].toLong())
            })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Ok(0x0102030405060708L)).rustEquals(buf.tryGetI64Ne()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetI64Ne()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI64Ne(): Result<Long, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
        if (this.remaining() < SIZE) {
            return Result.Err<Long, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret =
            run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> run {
                val bytesTmp205 = rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))
                ((bytesTmp205[7].toLong() shl 56) or (bytesTmp205[6].toLong() shl 48) or (bytesTmp205[5].toLong() shl 40) or (bytesTmp205[4].toLong() shl 32) or (bytesTmp205[3].toLong() shl 24) or (bytesTmp205[2].toLong() shl 16) or (bytesTmp205[1].toLong() shl 8) or bytesTmp205[0].toLong())
            } })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<Long, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
            return Result.Ok<Long, TryGetError>(run {
                val bytesTmp206 = buf
                ((bytesTmp206[7].toLong() shl 56) or (bytesTmp206[6].toLong() shl 48) or (bytesTmp206[5].toLong() shl 40) or (bytesTmp206[4].toLong() shl 32) or (bytesTmp206[3].toLong() shl 24) or (bytesTmp206[2].toLong() shl 16) or (bytesTmp206[1].toLong() shl 8) or bytesTmp206[0].toLong())
            })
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
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128()))
 * check(15 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU128(): Result<U128, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
        if (this.remaining() < SIZE) {
            return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<U128, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
 * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128Le()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128Le()))
 * check(15 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU128Le(): Result<U128, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
        if (this.remaining() < SIZE) {
            return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<U128, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Ok(U128(0x102030405060708uL, 0x910111213141516uL))).rustEquals(buf.tryGetU128Ne()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetU128Ne()))
 * check(15 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetU128Ne(): Result<U128, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128)
        if (this.remaining() < SIZE) {
            return Result.Err<U128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> U128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<U128, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128()))
 * check(15 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI128(): Result<I128, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
        if (this.remaining() < SIZE) {
            return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromBeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<I128, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
 * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128Le()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128Le()))
 * check(15 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI128Le(): Result<I128, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
        if (this.remaining() < SIZE) {
            return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<I128, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Ok(I128(0x102030405060708L, 0x910111213141516uL))).rustEquals(buf.tryGetI128Ne()))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 16, available = 15))).rustEquals(buf.tryGetI128Ne()))
 * check(15 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetI128Ne(): Result<I128, TryGetError> {
    return run {
        val SIZE: Usize = sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128)
        if (this.remaining() < SIZE) {
            return Result.Err<I128, TryGetError>(TryGetError(requested = SIZE, available = this.remaining()))
        }
        val ret = run { val rRecv = this.chunk(); val rStart = 0u.toUsize(); val rEnd = SIZE; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }?.let({ src -> I128.fromLeBytes(rustDerefPtr<List<UByte>>(((constPtrFromRustCast(src)).let { ptrSrc -> ConstPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }))) })
        if (ret != null) {
            val ret1 = ret
            this.advance(SIZE)
            return Result.Ok<I128, TryGetError>(ret1)
        } else {
            val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
            this.copyToSlice(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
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
 * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUint(3)))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUint(4)))
 * check(3 == buf.remaining())
 * ```
 *
 * # Panics
 *
 * This function panics if `nbytes` > 8.
 */
public fun Cursor<List<UByte>>.tryGetUint(nbytes: Usize): Result<ULong, TryGetError> {
    run {
        val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
        val sliceAt1 =
            when (val matchVal = SIZE.checkedSub(nbytes)) {
                null -> panicDoesNotFit(SIZE, nbytes)
                else -> {
                    val sliceAt = matchVal
                    sliceAt
                }
            }
        val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
        when (val tryResult = run { val subSlice0 = buf.slice(sliceAt1.toIndex() until buf.size).toMutableList(); try { this.tryCopyToSlice(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf[(sliceAt1.toIndex()) + subIdx0] = subSlice0[subIdx0] } }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<ULong, TryGetError>(tryResult.errValue())
        }
        return Result.Ok<ULong, TryGetError>(run {
            val bytesTmp207 = buf
            ((bytesTmp207[0].toULong() shl 56) or (bytesTmp207[1].toULong() shl 48) or (bytesTmp207[2].toULong() shl 40) or (bytesTmp207[3].toULong() shl 32) or (bytesTmp207[4].toULong() shl 24) or (bytesTmp207[5].toULong() shl 16) or (bytesTmp207[6].toULong() shl 8) or bytesTmp207[7].toULong())
        })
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
 * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUintLe(3)))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUintLe(4)))
 * check(3 == buf.remaining())
 * ```
 *
 * # Panics
 *
 * This function panics if `nbytes` > 8.
 */
public fun Cursor<List<UByte>>.tryGetUintLe(nbytes: Usize): Result<ULong, TryGetError> {
    run {
        val SIZE: Usize = sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64)
        val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
        val subslice1 =
            when (val matchVal = run { val rRecv = buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder(); val rStart = 0u.toUsize(); val rEnd = nbytes; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }) {
                null -> panicDoesNotFit(SIZE, nbytes)
                else -> {
                    val subslice = matchVal
                    subslice
                }
            }
        when (val tryResult = this.tryCopyToSlice(subslice1)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<ULong, TryGetError>(tryResult.errValue())
        }
        return Result.Ok<ULong, TryGetError>(run {
            val bytesTmp208 = buf
            ((bytesTmp208[7].toULong() shl 56) or (bytesTmp208[6].toULong() shl 48) or (bytesTmp208[5].toULong() shl 40) or (bytesTmp208[4].toULong() shl 32) or (bytesTmp208[3].toULong() shl 24) or (bytesTmp208[2].toULong() shl 16) or (bytesTmp208[1].toULong() shl 8) or bytesTmp208[0].toULong())
        })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Ok(0x010203uL)).rustEquals(buf.tryGetUintNe(3)))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0003\u0002\u0001".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetUintNe(4)))
 * check(3 == buf.remaining())
 * ```
 *
 * # Panics
 *
 * This function panics if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.tryGetUintNe(nbytes: Usize): Result<ULong, TryGetError> =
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
 * var buf = "\u0001\u0002\u0003 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetInt(3)))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetInt(4)))
 * check(3 == buf.remaining())
 * ```
 *
 * # Panics
 *
 * This function panics if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.tryGetInt(nbytes: Usize): Result<Long, TryGetError> {
    run {
        val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
        val sliceAt1 =
            when (val matchVal = SIZE.checkedSub(nbytes)) {
                null -> panicDoesNotFit(SIZE, nbytes)
                else -> {
                    val sliceAt = matchVal
                    sliceAt
                }
            }
        val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
        when (val tryResult = run { val subSlice0 = buf.slice(sliceAt1.toIndex() until buf.size).toMutableList(); try { this.tryCopyToSlice(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf[(sliceAt1.toIndex()) + subIdx0] = subSlice0[subIdx0] } }) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Long, TryGetError>(tryResult.errValue())
        }
        return Result.Ok<Long, TryGetError>(run {
            val bytesTmp209 = buf
            ((bytesTmp209[0].toLong() shl 56) or (bytesTmp209[1].toLong() shl 48) or (bytesTmp209[2].toLong() shl 40) or (bytesTmp209[3].toLong() shl 32) or (bytesTmp209[4].toLong() shl 24) or (bytesTmp209[5].toLong() shl 16) or (bytesTmp209[6].toLong() shl 8) or bytesTmp209[7].toLong())
        })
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
 * var buf = "\u0003\u0002\u0001 hello".encodeToByteArray().toUByteArray()
 * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetIntLe(3)))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = "\u0001\u0002\u0003".encodeToByteArray().toUByteArray()
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetIntLe(4)))
 * check(3 == buf.remaining())
 * ```
 *
 * # Panics
 *
 * This function panics if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.tryGetIntLe(nbytes: Usize): Result<Long, TryGetError> {
    run {
        val SIZE: Usize = sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64)
        val buf = UByteArray(SIZE.toIndex()) { 0u.toUByte() }
        val subslice1 =
            when (val matchVal = run { val rRecv = buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder(); val rStart = 0u.toUsize(); val rEnd = nbytes; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }) {
                null -> panicDoesNotFit(SIZE, nbytes)
                else -> {
                    val subslice = matchVal
                    subslice
                }
            }
        when (val tryResult = this.tryCopyToSlice(subslice1)) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<Long, TryGetError>(tryResult.errValue())
        }
        return Result.Ok<Long, TryGetError>(run {
            val bytesTmp210 = buf
            ((bytesTmp210[7].toLong() shl 56) or (bytesTmp210[6].toLong() shl 48) or (bytesTmp210[5].toLong() shl 40) or (bytesTmp210[4].toLong() shl 32) or (bytesTmp210[3].toLong() shl 24) or (bytesTmp210[2].toLong() shl 16) or (bytesTmp210[1].toLong() shl 8) or bytesTmp210[0].toLong())
        })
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
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003 hello".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0003\u0002\u0001 hello".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Ok(0x010203L)).rustEquals(buf.tryGetIntNe(3)))
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf: List<UByte> = (when (false) {
 *     true -> "\u0001\u0002\u0003".encodeToByteArray().map { it.toUByte() }
 *     false -> "\u0003\u0002\u0001".encodeToByteArray().map { it.toUByte() }
 * }).asList()
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetIntNe(4)))
 * check(3 == buf.remaining())
 * ```
 *
 * # Panics
 *
 * This function panics if `nbytes` is greater than 8.
 */
public fun Cursor<List<UByte>>.tryGetIntNe(nbytes: Usize): Result<Long, TryGetError> =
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
 * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte(), 154u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(1.2f == buf.getF32())
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte())
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetF32(): Result<Float, TryGetError> {
    return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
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
 * var buf = ubyteArrayOf(154u.toUByte(), 153u.toUByte(), 153u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(1.2f == buf.getF32Le())
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte())
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32Le()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetF32Le(): Result<Float, TryGetError> {
    return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32Le()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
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
 * var buf: List<UByte> = (when (false) {
 *     true -> ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte(), 154u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 *     false -> ubyteArrayOf(154u.toUByte(), 153u.toUByte(), 153u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 * }).asList()
 * check(1.2f == buf.getF32Ne())
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(63u.toUByte(), 153u.toUByte(), 153u.toUByte())
 * check((Result.Err(TryGetError(requested = 4, available = 3))).rustEquals(buf.tryGetF32Ne()))
 * check(3 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetF32Ne(): Result<Float, TryGetError> {
    return Result.Ok<Float, TryGetError>(Float.fromBits((when (val tryResult = this.tryGetU32Ne()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Float, TryGetError>(tryResult.errValue()) }).toInt()))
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
 * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(1.2 == buf.getF64())
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte())
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetF64(): Result<Double, TryGetError> {
    return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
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
 * var buf = ubyteArrayOf(51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 243u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte())
 * check(1.2 == buf.getF64Le())
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte())
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64Le()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetF64Le(): Result<Double, TryGetError> {
    return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64Le()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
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
 * var buf: List<UByte> = (when (false) {
 *     true -> ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 *     false -> ubyteArrayOf(51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 243u.toUByte(), 63u.toUByte(), 32u.toUByte(), 104u.toUByte(), 101u.toUByte(), 108u.toUByte(), 108u.toUByte(), 111u.toUByte()).asList()
 * }).asList()
 * check(1.2 == buf.getF64Ne())
 * check(6 == buf.remaining())
 * ```
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.TryGetError
 * import io.github.kotlinmania.rustlang.core.result.Result
 *
 * var buf = ubyteArrayOf(63u.toUByte(), 243u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte(), 51u.toUByte())
 * check((Result.Err(TryGetError(requested = 8, available = 7))).rustEquals(buf.tryGetF64Ne()))
 * check(7 == buf.remaining())
 * ```
 */
public fun Cursor<List<UByte>>.tryGetF64Ne(): Result<Double, TryGetError> {
    return Result.Ok<Double, TryGetError>(Double.fromBits((when (val tryResult = this.tryGetU64Ne()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Double, TryGetError>(tryResult.errValue()) }).toLong()))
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
 * var buf = "hello world".encodeToByteArray().toUByteArray().take(5)
 * val dst = Vec.new()
 * dst.put(buf)
 * check(dst == "hello".encodeToByteArray().toUByteArray())
 * var buf1 = buf.intoInner()
 * dst.clear()
 * dst.put(buf1)
 * check(dst == " world".encodeToByteArray().toUByteArray())
 * ```
 */
public fun Cursor<List<UByte>>.take(limit: Usize): Take<Cursor<List<UByte>>> = new(this, limit)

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
 * var chain = "hello ".encodeToByteArray().toUByteArray().chain("world".encodeToByteArray().toUByteArray())
 * val full = chain.copyToBytes(11)
 * check(full.chunk() == "hello world".encodeToByteArray().toUByteArray())
 * ```
 */
public fun <U : Buf<U>> Cursor<List<UByte>>.chain(next: U): Chain<Cursor<List<UByte>>, U> = Chain.new(this, next)

/**
 * Creates an adaptor which implements the `Read` trait for `self`.
 *
 * This function returns a new value which implements `Read` by adapting
 * the `Read` trait functions to the `Buf` trait functions. Given that
 * `Buf` operations are infallible, none of the `Read` functions will
 * return with `Err`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.Bytes
 * import io.github.kotlinmania.rustlang.alloc.io.read.Read
 *
 * val buf = Bytes.from("hello world")
 * var reader = buf.reader()
 * val dst = MutableList(1024) { 0 }
 * val num = reader.read(dst).unwrap()
 * check(11 == num)
 * check(dst[0 until 11] == "hello world".encodeToByteArray().toUByteArray())
 * ```
 */
public fun Cursor<List<UByte>>.reader(): Reader<Cursor<List<UByte>>> = io.github.kotlinmania.bytes.buf.reader.new(this)

// The existence of this function makes the compiler catch if the Buf
// trait is "object-safe" or not.
internal fun assertTraitObject(b: Buf<*>) {}
