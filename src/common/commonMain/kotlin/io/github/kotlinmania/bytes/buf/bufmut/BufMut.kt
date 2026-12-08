// port-lint: source buf/buf_mut.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.buf.bufmut

import io.github.kotlinmania.bytes.TryGetError
import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.buf.chain.Chain
import io.github.kotlinmania.bytes.buf.limit.Limit
import io.github.kotlinmania.bytes.buf.limit.new
import io.github.kotlinmania.bytes.buf.uninitslice.UninitSlice
import io.github.kotlinmania.bytes.panicAdvance
import io.github.kotlinmania.bytes.panicDoesNotFit
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.I128
import io.github.kotlinmania.rustlang.core.U128
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
import io.github.kotlinmania.rustlang.core.mem.sizeOfVal
import io.github.kotlinmania.rustlang.core.mem.take
import io.github.kotlinmania.rustlang.core.num.checkedSub
import io.github.kotlinmania.rustlang.core.num.saturatingAdd
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.copyNonoverlapping
import io.github.kotlinmania.rustlang.core.ptr.mutptr.add
import io.github.kotlinmania.rustlang.core.ptr.mutptr.len
import io.github.kotlinmania.rustlang.core.ptr.mutptr.splitAtMut
import io.github.kotlinmania.rustlang.core.ptr.writeBytes
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.slice.splitAtMut
import io.github.kotlinmania.rustlang.core.str.len

/**
 * A trait for values that provide sequential write access to bytes.
 *
 * Write bytes to a buffer
 *
 * A buffer stores bytes in memory such that write operations are infallible.
 * The underlying storage may or may not be in contiguous memory. A `BufMut`
 * value is a cursor into the buffer. Writing to `BufMut` advances the cursor
 * position.
 *
 * The simplest `BufMut` is a `Vec<UByte>`.
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.put("hello world".encodeToByteArray())
 * check(buf == "hello world".encodeToByteArray())
 * ```
 */
public interface BufMut<SelfType> {
    /**
     * Returns the number of bytes that can be written from the current
     * position until the end of the buffer is reached.
     *
     * This value is greater than or equal to the length of the slice returned
     * by `chunkMut()`.
     *
     * Writing to a `BufMut` may involve allocating more memory on the fly.
     * Implementations may fail before reaching the number of bytes indicated
     * by this method if they encounter an allocation failure.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val dst = MutableList(10) { 0 }
     * var buf = dst
     * val originalRemaining = buf.remainingMut()
     * buf.put("hello".encodeToByteArray())
     * check(originalRemaining - 5 == buf.remainingMut())
     * ```
     *
     * # Implementer notes
     *
     * Implementations of `remainingMut` should ensure that the return value
     * does not change unless a call is made to `advanceMut` or any other
     * function that is documented to change the `BufMut`s current position.
     *
     * # Note
     *
     * `remainingMut` may return value smaller than actual available space.
     */
    public fun remainingMut(): Int

    /**
     * Advance the internal cursor of the BufMut
     *
     * The next call to `chunkMut` will return a slice starting `cnt` bytes
     * further into the underlying buffer.
     *
     * # Safety
     *
     * The caller must ensure that the next `cnt` bytes of `chunk` are
     * initialized.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.withCapacity(16)
     * // Write some data
     * run { val dstTmp0 = buf.chunkMut(); val srcTmp0 = ("he".encodeToByteArray()); for (idxTmp0 in srcTmp0.indices) dstTmp0[idxTmp0] = srcTmp0[idxTmp0] }
     * buf.advanceMut(2)
     * // write more bytes
     * run { val dstTmp1 = buf.chunkMut(); val srcTmp1 = ("llo".encodeToByteArray()); for (idxTmp1 in srcTmp1.indices) dstTmp1[idxTmp1] = srcTmp1[idxTmp1] }
     * run {
     *     buf.advanceMut(3)
     * }
     * check(5 == buf.len())
     * check(buf == "hello".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function **may** panic if `cnt> self.remainingMut()`.
     *
     * # Implementer notes
     *
     * It is recommended for implementations of `advanceMut` to panic if
     * `cnt> self.remainingMut()`. If the implementation does not panic,
     * the call must behave as if `cnt == self.remainingMut()`.
     *
     * A call with `cnt == 0` should never panic and be a no-op.
     */
    public fun advanceMut(cnt: Int)

    /**
     * Returns true if there is space in `self` for more bytes.
     *
     * This is equivalent to `self.remainingMut() != 0`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val dst = MutableList(5) { 0 }
     * var buf = dst
     * check(buf.hasRemainingMut())
     * buf.put("hello".encodeToByteArray())
     * check(!buf.hasRemainingMut())
     * ```
     */
    public fun hasRemainingMut(): Boolean = this.remainingMut() > 0

    /**
     * Returns a mutable slice starting at the current BufMut position and of
     * length between 0 and `BufMut.remainingMut()`. Note that this *can* be shorter than the
     * whole remainder of the buffer (this allows non-continuous implementation).
     *
     * This is a lower level function. Most operations are done with other
     * functions.
     *
     * The returned byte slice may represent uninitialized memory.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.withCapacity(16)
     * run {
     *     // MaybeUninit.asMutPtr
     *     buf.chunkMut()[0 until buf.chunkMut().size].asMutPtr().write(104u.toUByte())
     *     buf.chunkMut()[1 until buf.chunkMut().size].asMutPtr().write(101u.toUByte())
     *     buf.advanceMut(2)
     *     buf.chunkMut()[0 until buf.chunkMut().size].asMutPtr().write(108u.toUByte())
     *     buf.chunkMut()[1 until buf.chunkMut().size].asMutPtr().write(108u.toUByte())
     *     buf.chunkMut()[2 until buf.chunkMut().size].asMutPtr().write(111u.toUByte())
     *     buf.advanceMut(3)
     * }
     * check(5 == buf.len())
     * check(buf == "hello".encodeToByteArray())
     * ```
     *
     * # Implementer notes
     *
     * This function should never panic. `chunkMut()` should return an empty
     * slice **if and only if** `remainingMut()` returns 0. In other words,
     * `chunkMut()` returning an empty slice implies that `remainingMut()` will
     * return 0 and `remainingMut()` returning 0 implies that `chunkMut()` will
     * return an empty slice.
     *
     * This function may trigger an out-of-memory abort if it tries to allocate
     * memory and fails to do so.
     */
    public fun chunkMut(): UninitSlice

    /**
     * Transfer bytes into `self` from `src` and advance the cursor by the
     * number of bytes written.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU8(104u.toUByte())
     * buf.put("ello".encodeToByteArray())
     * buf.put(" world".encodeToByteArray())
     * check(buf == "hello world".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * Panics if `self` does not have enough capacity to contain `src`.
     */
    public fun <T : Buf<T>> put(src: T) {
        if (this.remainingMut() < src.remaining()) {
            panicAdvance(TryGetError(requested = src.remaining(), available = this.remainingMut()))
        }
        while (src.hasRemaining()) {
            val s = src.chunk()
            val d = this.chunkMut()
            val cnt = minOf(s.size, d.len())
            run { val dstTmp0 = d; val srcTmp0 = ((s).subList(0, cnt)); for (idxTmp0 in srcTmp0.indices) dstTmp0[idxTmp0] = srcTmp0[idxTmp0] }
            // SAFETY: We just initialized `cnt` bytes in `self`.
            this.advanceMut(cnt)
            src.advance(cnt)
        }
    }

    /**
     * Transfer bytes into `self` from `src` and advance the cursor by the
     * number of bytes written.
     *
     * `self` must have enough remaining capacity to contain all of `src`.
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val dst = MutableList(6) { 0 }
     * run {
     *     var buf = dst
     *     buf.putSlice("hello".encodeToByteArray())
     *     check(1 == buf.remainingMut())
     * }
     * check("hello\u0000".encodeToByteArray() == dst)
     * ```
     */
    public fun putSlice(src: List<UByte>) {
        var src1 = src
        if (this.remainingMut() < src1.size) {
            panicAdvance(TryGetError(requested = src1.size, available = this.remainingMut()))
        }
        while (!src1.isEmpty()) {
            val dst = this.chunkMut()
            val cnt = minOf(src1.size, dst.len())
            run { val dstTmp1 = dst; val srcTmp1 = ((src1).subList(0, cnt)); for (idxTmp1 in srcTmp1.indices) dstTmp1[idxTmp1] = srcTmp1[idxTmp1] }
            src1 = ((src1).subList(cnt, (src1).size))
            // SAFETY: We just initialized `cnt` bytes in `self`.
            this.advanceMut(cnt)
        }
    }

    /**
     * Put `cnt` bytes `val` into `self`.
     *
     * Logically equivalent to calling `self.putU8(val)` `cnt` times, but may work faster.
     *
     * `self` must have at least `cnt` remaining capacity.
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val dst = MutableList(6) { 0 }
     * run {
     *     var buf = dst
     *     buf.putBytes(97u.toUByte(), 4)
     *     check(2 == buf.remainingMut())
     * }
     * check("aaaa\u0000\u0000".encodeToByteArray() == dst)
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putBytes(value: UByte, cnt: Int) {
        var cnt1 = cnt
        if (this.remainingMut() < cnt1) {
            panicAdvance(TryGetError(requested = cnt1, available = this.remainingMut()))
        }
        while (cnt1 > 0) {
            val dst = this.chunkMut()
            val dstLen = minOf(dst.len(), cnt1)
            // SAFETY: The pointer is valid for `dstLen <= dst.len()` bytes.
            writeBytes(dst.asMutPtr(), value, dstLen)
            // SAFETY: We just initialized `dstLen` bytes in `self`.
            this.advanceMut(dstLen)
            cnt1 -= dstLen
        }
    }

    /**
     * Writes an unsigned 8 bit integer to `self`.
     *
     * The current position is advanced by 1.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU8(0x01)
     * check(buf == "\u0001".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU8(n: UByte) {
        val src = ubyteArrayOf(n)
        this.putSlice(src.asList())
    }

    /**
     * Writes a signed 8 bit integer to `self`.
     *
     * The current position is advanced by 1.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI8(0x01)
     * check(buf == "\u0001".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI8(n: Byte) {
        val src = ubyteArrayOf(n.toUByte())
        this.putSlice(src.asList())
    }

    /**
     * Writes an unsigned 16 bit integer to `self` in big-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU16(0x0809)
     * check(buf == "\u0008\t".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU16(n: UShort) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf((rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 16 bit integer to `self` in little-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU16Le(0x0809)
     * check(buf == "\t\u0008".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU16Le(n: UShort) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 16 bit integer to `self` in native-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU16Ne(0x0809)
     * if (false) {
     *     check(buf == "\u0008\t".encodeToByteArray())
     * } else {
     *     check(buf == "\t\u0008".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU16Ne(n: UShort) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte()) }).asList())
    }

    /**
     * Writes a signed 16 bit integer to `self` in big-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI16(0x0809)
     * check(buf == "\u0008\t".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI16(n: Short) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf((rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
    }

    /**
     * Writes a signed 16 bit integer to `self` in little-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI16Le(0x0809)
     * check(buf == "\t\u0008".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI16Le(n: Short) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte()) }).asList())
    }

    /**
     * Writes a signed 16 bit integer to `self` in native-endian byte order.
     *
     * The current position is advanced by 2.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI16Ne(0x0809)
     * if (false) {
     *     check(buf == "\u0008\t".encodeToByteArray())
     * } else {
     *     check(buf == "\t\u0008".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI16Ne(n: Short) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 32 bit integer to `self` in big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU32(0x0809A0A1)
     * check(buf == "\u0008\t ¡".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU32(n: UInt) {
        this.putSlice((run { val rawBits = n; ubyteArrayOf((rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 32 bit integer to `self` in little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU32Le(0x0809A0A1)
     * check(buf == "¡ \t\u0008".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU32Le(n: UInt) {
        this.putSlice((run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 32 bit integer to `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU32Ne(0x0809A0A1)
     * if (false) {
     *     check(buf == "\u0008\t ¡".encodeToByteArray())
     * } else {
     *     check(buf == "¡ \t\u0008".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU32Ne(n: UInt) {
        this.putSlice((run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte()) }).asList())
    }

    /**
     * Writes a signed 32 bit integer to `self` in big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI32(0x0809A0A1)
     * check(buf == "\u0008\t ¡".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI32(n: Int) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf((rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
    }

    /**
     * Writes a signed 32 bit integer to `self` in little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI32Le(0x0809A0A1)
     * check(buf == "¡ \t\u0008".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI32Le(n: Int) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte()) }).asList())
    }

    /**
     * Writes a signed 32 bit integer to `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI32Ne(0x0809A0A1)
     * if (false) {
     *     check(buf == "\u0008\t ¡".encodeToByteArray())
     * } else {
     *     check(buf == "¡ \t\u0008".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI32Ne(n: Int) {
        this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 64 bit integer to `self` in the big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU64(0x0102030405060708)
     * check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU64(n: ULong) {
        this.putSlice((run { val rawBits = n; ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 64 bit integer to `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU64Le(0x0102030405060708)
     * check(buf == "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU64Le(n: ULong) {
        this.putSlice((run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 64 bit integer to `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU64Ne(0x0102030405060708)
     * if (false) {
     *     check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008".encodeToByteArray())
     * } else {
     *     check(buf == "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU64Ne(n: ULong) {
        this.putSlice((run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }).asList())
    }

    /**
     * Writes a signed 64 bit integer to `self` in the big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI64(0x0102030405060708)
     * check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI64(n: Long) {
        this.putSlice((run { val rawBits = n.toULong(); ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
    }

    /**
     * Writes a signed 64 bit integer to `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI64Le(0x0102030405060708)
     * check(buf == "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI64Le(n: Long) {
        this.putSlice((run { val rawBits = n.toULong(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }).asList())
    }

    /**
     * Writes a signed 64 bit integer to `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI64Ne(0x0102030405060708)
     * if (false) {
     *     check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008".encodeToByteArray())
     * } else {
     *     check(buf == "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI64Ne(n: Long) {
        this.putSlice((run { val rawBits = n.toULong(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }).asList())
    }

    /**
     * Writes an unsigned 128 bit integer to `self` in the big-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU128(U128(0x102030405060708uL, 0x910111213141516uL))
     * check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU128(n: U128) {
        this.putSlice(n.toBeBytes().asList())
    }

    /**
     * Writes an unsigned 128 bit integer to `self` in little-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU128Le(U128(0x102030405060708uL, 0x910111213141516uL))
     * check(buf == "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU128Le(n: U128) {
        this.putSlice(n.toLeBytes().asList())
    }

    /**
     * Writes an unsigned 128 bit integer to `self` in native-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putU128Ne(U128(0x102030405060708uL, 0x910111213141516uL))
     * if (false) {
     *     check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016".encodeToByteArray())
     * } else {
     *     check(buf == "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putU128Ne(n: U128) {
        this.putSlice(n.toLeBytes().asList())
    }

    /**
     * Writes a signed 128 bit integer to `self` in the big-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI128(U128(0x102030405060708uL, 0x910111213141516uL))
     * check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI128(n: I128) {
        this.putSlice(n.toBeBytes().asList())
    }

    /**
     * Writes a signed 128 bit integer to `self` in little-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI128Le(U128(0x102030405060708uL, 0x910111213141516uL))
     * check(buf == "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI128Le(n: I128) {
        this.putSlice(n.toLeBytes().asList())
    }

    /**
     * Writes a signed 128 bit integer to `self` in native-endian byte order.
     *
     * The current position is advanced by 16.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putI128Ne(U128(0x102030405060708uL, 0x910111213141516uL))
     * if (false) {
     *     check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016".encodeToByteArray())
     * } else {
     *     check(buf == "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putI128Ne(n: I128) {
        this.putSlice(n.toLeBytes().asList())
    }

    /**
     * Writes an unsigned n-byte integer to `self` in big-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putUint(0x010203, 3)
     * check(buf == "\u0001\u0002\u0003".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self` or if `nbytes` is greater than 8.
     */
    public fun putUint(n: ULong, nbytes: Int) {
        val start1 =
            when (val matchVal = sizeOfVal(n, typeLayoutT = PrimitiveLayouts.U64).checkedSub(nbytes)) {
                null -> panicDoesNotFit(nbytes, sizeOfVal(n, typeLayoutT = PrimitiveLayouts.U64))
                else -> {
                    val start = matchVal
                    start
                }
            }
        this.putSlice(((run { val rawBits = n; ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).sliceArray(start1 until run { val rawBits = n; ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }.size)).asList())
    }

    /**
     * Writes an unsigned n-byte integer to `self` in the little-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putUintLe(0x010203, 3)
     * check(buf == "\u0003\u0002\u0001".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self` or if `nbytes` is greater than 8.
     */
    public fun putUintLe(n: ULong, nbytes: Int) {
        val slice = run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }
        val slice2 =
            when (val matchVal = slice.get(0 until nbytes)) {
                null -> panicDoesNotFit(nbytes, slice.size)
                else -> {
                    val slice1 = matchVal
                    slice1
                }
            }
        this.putSlice(slice2.asList())
    }

    /**
     * Writes an unsigned n-byte integer to `self` in the native-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putUintNe(0x010203, 3)
     * if (false) {
     *     check(buf == "\u0001\u0002\u0003".encodeToByteArray())
     * } else {
     *     check(buf == "\u0003\u0002\u0001".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self` or if `nbytes` is greater than 8.
     */
    public fun putUintNe(n: ULong, nbytes: Int) {
        if (false) {
            this.putUint(n, nbytes)
        } else {
            this.putUintLe(n, nbytes)
        }
    }

    /**
     * Writes low `nbytes` of a signed integer to `self` in big-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putInt(0x0504010203, 3)
     * check(buf == "\u0001\u0002\u0003".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self` or if `nbytes` is greater than 8.
     */
    public fun putInt(n: Long, nbytes: Int) {
        val start1 =
            when (val matchVal = sizeOfVal(n, typeLayoutT = PrimitiveLayouts.I64).checkedSub(nbytes)) {
                null -> panicDoesNotFit(nbytes, sizeOfVal(n, typeLayoutT = PrimitiveLayouts.I64))
                else -> {
                    val start = matchVal
                    start
                }
            }
        this.putSlice(((run { val rawBits = n.toULong(); ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).sliceArray(start1 until run { val rawBits = n.toULong(); ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }.size)).asList())
    }

    /**
     * Writes low `nbytes` of a signed integer to `self` in little-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putIntLe(0x0504010203, 3)
     * check(buf == "\u0003\u0002\u0001".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self` or if `nbytes` is greater than 8.
     */
    public fun putIntLe(n: Long, nbytes: Int) {
        val slice = run { val rawBits = n.toULong(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }
        val slice2 =
            when (val matchVal = slice.get(0 until nbytes)) {
                null -> panicDoesNotFit(nbytes, slice.size)
                else -> {
                    val slice1 = matchVal
                    slice1
                }
            }
        this.putSlice(slice2.asList())
    }

    /**
     * Writes low `nbytes` of a signed integer to `self` in native-endian byte order.
     *
     * The current position is advanced by `nbytes`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putIntNe(0x010203, 3)
     * if (false) {
     *     check(buf == "\u0001\u0002\u0003".encodeToByteArray())
     * } else {
     *     check(buf == "\u0003\u0002\u0001".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self` or if `nbytes` is greater than 8.
     */
    public fun putIntNe(n: Long, nbytes: Int) {
        if (false) {
            this.putInt(n, nbytes)
        } else {
            this.putIntLe(n, nbytes)
        }
    }

    /**
     * Writes an IEEE754 single-precision (4 bytes) floating point number to
     * `self` in big-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putF32(1.2f)
     * check(buf == "?".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putF32(n: Float) {
        this.putU32(n.toRawBits().toUInt())
    }

    /**
     * Writes an IEEE754 single-precision (4 bytes) floating point number to
     * `self` in little-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putF32Le(1.2f)
     * check(buf == "?".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putF32Le(n: Float) {
        this.putU32Le(n.toRawBits().toUInt())
    }

    /**
     * Writes an IEEE754 single-precision (4 bytes) floating point number to
     * `self` in native-endian byte order.
     *
     * The current position is advanced by 4.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putF32Ne(1.2f)
     * if (false) {
     *     check(buf == "?".encodeToByteArray())
     * } else {
     *     check(buf == "?".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putF32Ne(n: Float) {
        this.putU32Ne(n.toRawBits().toUInt())
    }

    /**
     * Writes an IEEE754 double-precision (8 bytes) floating point number to
     * `self` in big-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putF64(1.2)
     * check(buf == "?ó333333".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putF64(n: Double) {
        this.putU64(n.toRawBits().toULong())
    }

    /**
     * Writes an IEEE754 double-precision (8 bytes) floating point number to
     * `self` in little-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putF64Le(1.2)
     * check(buf == "333333ó?".encodeToByteArray())
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putF64Le(n: Double) {
        this.putU64Le(n.toRawBits().toULong())
    }

    /**
     * Writes an IEEE754 double-precision (8 bytes) floating point number to
     * `self` in native-endian byte order.
     *
     * The current position is advanced by 8.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val buf = Vec.new()
     * buf.putF64Ne(1.2)
     * if (false) {
     *     check(buf == "?ó333333".encodeToByteArray())
     * } else {
     *     check(buf == "333333ó?".encodeToByteArray())
     * }
     * ```
     *
     * # Panics
     *
     * This function panics if there is not enough remaining capacity in
     * `self`.
     */
    public fun putF64Ne(n: Double) {
        this.putU64Ne(n.toRawBits().toULong())
    }

    /**
     * Creates an adaptor which can write at most `limit` bytes to `self`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * val arr = UByteArray(128) { 0u.toUByte() }
     * check(arr.remainingMut() == 128)
     * val dst = arr.limit(10)
     * check(dst.remainingMut() == 10)
     * ```
     */
    @Suppress("UNCHECKED_CAST")
    public fun limit(limit: Int): Limit<SelfType> = new((this as SelfType), limit)

    /**
     * Creates an adapter which will chain this buffer with another.
     *
     * The returned `BufMut` instance will first write to all bytes from
     * `self`. Afterwards, it will write to `next`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.BufMut
     *
     * var a = UByteArray(5) { 0u.toUByte() }
     * var b = UByteArray(6) { 0u.toUByte() }
     * var chain = (a).chainMut(b)
     * chain.putSlice("hello world".encodeToByteArray())
     * check(a == "hello".encodeToByteArray())
     * check(b == " world".encodeToByteArray())
     * ```
     */
    @Suppress("UNCHECKED_CAST")
    public fun <U : BufMut<U>> chainMut(next: U): Chain<SelfType, U> = Chain.new((this as SelfType), next)
}

public fun MutableList<UByte>.remainingMut(): Int = this.size

public fun MutableList<UByte>.chunkMut(): UninitSlice = UninitSlice.new(this)

public fun MutableList<UByte>.advanceMut(cnt: Int) {
    var selfMut = this
    if (selfMut.size < cnt) {
        panicAdvance(TryGetError(requested = cnt, available = selfMut.size))
    }
    // Lifetime dance taken from `implementation Write for &[UByte]`.
    val (_, b) = take(selfMut, { mutableListOf() }).splitAtMut(cnt)
    selfMut = b
}

public fun MutableList<UByte>.putSlice(src: List<UByte>) {
    if (this.size < src.size) {
        panicAdvance(TryGetError(requested = src.size, available = this.size))
    }
    run { val dstTmp2 = this; val srcTmp2 = src; for (idxTmp2 in srcTmp2.indices) dstTmp2[idxTmp2] = srcTmp2[idxTmp2] }
    // SAFETY: We just initialized `src.len()` bytes.
    this.advanceMut(src.size)
}

public fun MutableList<UByte>.putBytes(value: UByte, cnt: Int) {
    if (this.size < cnt) {
        panicAdvance(TryGetError(requested = cnt, available = this.size))
    }
    // SAFETY: We just checked that the pointer is valid for `cnt` bytes.
    run {
        writeBytes(this.asMutPtr(), value, cnt, typeLayoutT = PrimitiveLayouts.U8)
        this.advanceMut(cnt)
    }
}

@kotlin.jvm.JvmName("MutableListRemainingMutOverload2") public fun MutableList<MaybeUninit<UByte>>.remainingMut(): Int = this.size

@kotlin.jvm.JvmName("MutableListChunkMutOverload2") public fun MutableList<MaybeUninit<UByte>>.chunkMut(): UninitSlice = UninitSlice.uninit(this)

@kotlin.jvm.JvmName("MutableListAdvanceMutOverload2") public fun MutableList<MaybeUninit<UByte>>.advanceMut(cnt: Int) {
    var selfMut = this
    if (selfMut.size < cnt) {
        panicAdvance(TryGetError(requested = cnt, available = selfMut.size))
    }
    // Lifetime dance taken from `implementation Write for &[UByte]`.
    val (_, b) = take(selfMut, { mutableListOf() }).splitAtMut(cnt)
    selfMut = b
}

@kotlin.jvm.JvmName("MutableListPutSliceOverload2") public fun MutableList<MaybeUninit<UByte>>.putSlice(src: List<UByte>) {
    if (this.size < src.size) {
        panicAdvance(TryGetError(requested = src.size, available = this.size))
    }
    // SAFETY: We just checked that the pointer is valid for `src.len()` bytes.
    run {
        copyNonoverlapping<UByte>(src.asPtr(), this.asMutPtr(), src.size, typeLayoutT = PrimitiveLayouts.U8)
        this.advanceMut(src.size)
    }
}

@kotlin.jvm.JvmName("MutableListPutBytesOverload2") public fun MutableList<MaybeUninit<UByte>>.putBytes(value: UByte, cnt: Int) {
    if (this.size < cnt) {
        panicAdvance(TryGetError(requested = cnt, available = this.size))
    }
    // SAFETY: We just checked that the pointer is valid for `cnt` bytes.
    run {
        writeBytes((this.asMutPtr()).let { ptrSrc -> MutPtr(ptrSrc.rawAddress, ptrSrc.rawMeta) }, value, cnt, typeLayoutT = PrimitiveLayouts.U8)
        this.advanceMut(cnt)
    }
}

public fun Vec<UByte, Global>.remainingMut(): Int {
    // A vector can never have more than isize.Max bytes
    return Int.MAX_VALUE - this.len()
}

public fun Vec<UByte, Global>.advanceMut(cnt: Int) {
    val len = this.len()
    val remaining = this.capacity() - len
    if (remaining < cnt) {
        panicAdvance(TryGetError(requested = cnt, available = remaining))
    }
    // Addition will not overflow since the sum is at most the capacity.
    this.setLen(len + cnt)
}

public fun Vec<UByte, Global>.chunkMut(): UninitSlice {
    if (this.capacity() == this.len()) {
        this.reserve(64)
        // Grow the vec
    }
    val cap = this.capacity()
    val len = this.len()
    val ptr = this.asMutPtr()
    // SAFETY: Since `ptr` is valid for `cap` bytes, `ptr.add(len)` must be
    // valid for `cap - len` bytes. The subtraction will not underflow since
    // `len <= cap`.
    return UninitSlice.fromRawPartsMut(ptr.add(len, PrimitiveLayouts.U8), cap - len)
}

// Specialize these methods so they can skip checking `remainingMut`
// and `advanceMut`.
public fun <T : Buf<T>> Vec<UByte, Global>.put(src: T) {
    // In case the src isn't contiguous, reserve upfront.
    this.reserve(src.remaining())
    while (src.hasRemaining()) {
        val s = src.chunk()
        val l = s.size
        this.extendFromSlice(s)
        src.advance(l)
    }
}

public fun Vec<UByte, Global>.putSlice(src: List<UByte>) {
    this.extendFromSlice(src)
}

public fun Vec<UByte, Global>.putBytes(value: UByte, cnt: Int) {
    // If the addition overflows, then the `resize` will fail.
    val newLen = this.len().saturatingAdd(cnt)
    this.resize(newLen, value)
}

/**
 * Returns true if there is space in `self` for more bytes.
 *
 * This is equivalent to `self.remainingMut() != 0`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val dst = MutableList(5) { 0 }
 * var buf = dst
 * check(buf.hasRemainingMut())
 * buf.put("hello".encodeToByteArray())
 * check(!buf.hasRemainingMut())
 * ```
 */
public fun Vec<UByte, Global>.hasRemainingMut(): Boolean = this.remainingMut() > 0

/**
 * Writes an unsigned 8 bit integer to `self`.
 *
 * The current position is advanced by 1.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU8(0x01)
 * check(buf == "\u0001".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU8(n: UByte) {
    val src = ubyteArrayOf(n)
    this.putSlice(src.asList())
}

/**
 * Writes a signed 8 bit integer to `self`.
 *
 * The current position is advanced by 1.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI8(0x01)
 * check(buf == "\u0001".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI8(n: Byte) {
    val src = ubyteArrayOf(n.toUByte())
    this.putSlice(src.asList())
}

/**
 * Writes an unsigned 16 bit integer to `self` in big-endian byte order.
 *
 * The current position is advanced by 2.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU16(0x0809)
 * check(buf == "\u0008\t".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU16(n: UShort) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf((rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
}

/**
 * Writes an unsigned 16 bit integer to `self` in little-endian byte order.
 *
 * The current position is advanced by 2.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU16Le(0x0809)
 * check(buf == "\t\u0008".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU16Le(n: UShort) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte()) }).asList())
}

/**
 * Writes an unsigned 16 bit integer to `self` in native-endian byte order.
 *
 * The current position is advanced by 2.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU16Ne(0x0809)
 * if (false) {
 *     check(buf == "\u0008\t".encodeToByteArray())
 * } else {
 *     check(buf == "\t\u0008".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU16Ne(n: UShort) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte()) }).asList())
}

/**
 * Writes a signed 16 bit integer to `self` in big-endian byte order.
 *
 * The current position is advanced by 2.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI16(0x0809)
 * check(buf == "\u0008\t".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI16(n: Short) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf((rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
}

/**
 * Writes a signed 16 bit integer to `self` in little-endian byte order.
 *
 * The current position is advanced by 2.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI16Le(0x0809)
 * check(buf == "\t\u0008".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI16Le(n: Short) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte()) }).asList())
}

/**
 * Writes a signed 16 bit integer to `self` in native-endian byte order.
 *
 * The current position is advanced by 2.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI16Ne(0x0809)
 * if (false) {
 *     check(buf == "\u0008\t".encodeToByteArray())
 * } else {
 *     check(buf == "\t\u0008".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI16Ne(n: Short) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte()) }).asList())
}

/**
 * Writes an unsigned 32 bit integer to `self` in big-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU32(0x0809A0A1)
 * check(buf == "\u0008\t ¡".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU32(n: UInt) {
    this.putSlice((run { val rawBits = n; ubyteArrayOf((rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
}

/**
 * Writes an unsigned 32 bit integer to `self` in little-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU32Le(0x0809A0A1)
 * check(buf == "¡ \t\u0008".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU32Le(n: UInt) {
    this.putSlice((run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte()) }).asList())
}

/**
 * Writes an unsigned 32 bit integer to `self` in native-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU32Ne(0x0809A0A1)
 * if (false) {
 *     check(buf == "\u0008\t ¡".encodeToByteArray())
 * } else {
 *     check(buf == "¡ \t\u0008".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU32Ne(n: UInt) {
    this.putSlice((run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte()) }).asList())
}

/**
 * Writes a signed 32 bit integer to `self` in big-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI32(0x0809A0A1)
 * check(buf == "\u0008\t ¡".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI32(n: Int) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf((rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
}

/**
 * Writes a signed 32 bit integer to `self` in little-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI32Le(0x0809A0A1)
 * check(buf == "¡ \t\u0008".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI32Le(n: Int) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte()) }).asList())
}

/**
 * Writes a signed 32 bit integer to `self` in native-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI32Ne(0x0809A0A1)
 * if (false) {
 *     check(buf == "\u0008\t ¡".encodeToByteArray())
 * } else {
 *     check(buf == "¡ \t\u0008".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI32Ne(n: Int) {
    this.putSlice((run { val rawBits = n.toUInt(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte()) }).asList())
}

/**
 * Writes an unsigned 64 bit integer to `self` in the big-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU64(0x0102030405060708)
 * check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU64(n: ULong) {
    this.putSlice((run { val rawBits = n; ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
}

/**
 * Writes an unsigned 64 bit integer to `self` in little-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU64Le(0x0102030405060708)
 * check(buf == "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU64Le(n: ULong) {
    this.putSlice((run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }).asList())
}

/**
 * Writes an unsigned 64 bit integer to `self` in native-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU64Ne(0x0102030405060708)
 * if (false) {
 *     check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008".encodeToByteArray())
 * } else {
 *     check(buf == "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU64Ne(n: ULong) {
    this.putSlice((run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }).asList())
}

/**
 * Writes a signed 64 bit integer to `self` in the big-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI64(0x0102030405060708)
 * check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI64(n: Long) {
    this.putSlice((run { val rawBits = n.toULong(); ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).asList())
}

/**
 * Writes a signed 64 bit integer to `self` in little-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI64Le(0x0102030405060708)
 * check(buf == "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI64Le(n: Long) {
    this.putSlice((run { val rawBits = n.toULong(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }).asList())
}

/**
 * Writes a signed 64 bit integer to `self` in native-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI64Ne(0x0102030405060708)
 * if (false) {
 *     check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008".encodeToByteArray())
 * } else {
 *     check(buf == "\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI64Ne(n: Long) {
    this.putSlice((run { val rawBits = n.toULong(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }).asList())
}

/**
 * Writes an unsigned 128 bit integer to `self` in the big-endian byte order.
 *
 * The current position is advanced by 16.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU128(U128(0x102030405060708uL, 0x910111213141516uL))
 * check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU128(n: U128) {
    this.putSlice(n.toBeBytes().asList())
}

/**
 * Writes an unsigned 128 bit integer to `self` in little-endian byte order.
 *
 * The current position is advanced by 16.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU128Le(U128(0x102030405060708uL, 0x910111213141516uL))
 * check(buf == "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU128Le(n: U128) {
    this.putSlice(n.toLeBytes().asList())
}

/**
 * Writes an unsigned 128 bit integer to `self` in native-endian byte order.
 *
 * The current position is advanced by 16.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putU128Ne(U128(0x102030405060708uL, 0x910111213141516uL))
 * if (false) {
 *     check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016".encodeToByteArray())
 * } else {
 *     check(buf == "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putU128Ne(n: U128) {
    this.putSlice(n.toLeBytes().asList())
}

/**
 * Writes a signed 128 bit integer to `self` in the big-endian byte order.
 *
 * The current position is advanced by 16.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI128(U128(0x102030405060708uL, 0x910111213141516uL))
 * check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI128(n: I128) {
    this.putSlice(n.toBeBytes().asList())
}

/**
 * Writes a signed 128 bit integer to `self` in little-endian byte order.
 *
 * The current position is advanced by 16.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI128Le(U128(0x102030405060708uL, 0x910111213141516uL))
 * check(buf == "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI128Le(n: I128) {
    this.putSlice(n.toLeBytes().asList())
}

/**
 * Writes a signed 128 bit integer to `self` in native-endian byte order.
 *
 * The current position is advanced by 16.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putI128Ne(U128(0x102030405060708uL, 0x910111213141516uL))
 * if (false) {
 *     check(buf == "\u0001\u0002\u0003\u0004\u0005\u0006\u0007\u0008\t\u0010\u0011\u0012\u0013\u0014\u0015\u0016".encodeToByteArray())
 * } else {
 *     check(buf == "\u0016\u0015\u0014\u0013\u0012\u0011\u0010\t\u0008\u0007\u0006\u0005\u0004\u0003\u0002\u0001".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putI128Ne(n: I128) {
    this.putSlice(n.toLeBytes().asList())
}

/**
 * Writes an unsigned n-byte integer to `self` in big-endian byte order.
 *
 * The current position is advanced by `nbytes`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putUint(0x010203, 3)
 * check(buf == "\u0001\u0002\u0003".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self` or if `nbytes` is greater than 8.
 */
public fun Vec<UByte, Global>.putUint(n: ULong, nbytes: Int) {
    val start1 =
        when (val matchVal = sizeOfVal(n, typeLayoutT = PrimitiveLayouts.U64).checkedSub(nbytes)) {
            null -> panicDoesNotFit(nbytes, sizeOfVal(n, typeLayoutT = PrimitiveLayouts.U64))
            else -> {
                val start = matchVal
                start
            }
        }
    this.putSlice(((run { val rawBits = n; ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).sliceArray(start1 until run { val rawBits = n; ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }.size)).asList())
}

/**
 * Writes an unsigned n-byte integer to `self` in the little-endian byte order.
 *
 * The current position is advanced by `nbytes`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putUintLe(0x010203, 3)
 * check(buf == "\u0003\u0002\u0001".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self` or if `nbytes` is greater than 8.
 */
public fun Vec<UByte, Global>.putUintLe(n: ULong, nbytes: Int) {
    val slice = run { val rawBits = n; ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }
    val slice2 =
        when (val matchVal = slice.get(0 until nbytes)) {
            null -> panicDoesNotFit(nbytes, slice.size)
            else -> {
                val slice1 = matchVal
                slice1
            }
        }
    this.putSlice(slice2.asList())
}

/**
 * Writes an unsigned n-byte integer to `self` in the native-endian byte order.
 *
 * The current position is advanced by `nbytes`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putUintNe(0x010203, 3)
 * if (false) {
 *     check(buf == "\u0001\u0002\u0003".encodeToByteArray())
 * } else {
 *     check(buf == "\u0003\u0002\u0001".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self` or if `nbytes` is greater than 8.
 */
public fun Vec<UByte, Global>.putUintNe(n: ULong, nbytes: Int) {
    if (false) {
        this.putUint(n, nbytes)
    } else {
        this.putUintLe(n, nbytes)
    }
}

/**
 * Writes low `nbytes` of a signed integer to `self` in big-endian byte order.
 *
 * The current position is advanced by `nbytes`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putInt(0x0504010203, 3)
 * check(buf == "\u0001\u0002\u0003".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self` or if `nbytes` is greater than 8.
 */
public fun Vec<UByte, Global>.putInt(n: Long, nbytes: Int) {
    val start1 =
        when (val matchVal = sizeOfVal(n, typeLayoutT = PrimitiveLayouts.I64).checkedSub(nbytes)) {
            null -> panicDoesNotFit(nbytes, sizeOfVal(n, typeLayoutT = PrimitiveLayouts.I64))
            else -> {
                val start = matchVal
                start
            }
        }
    this.putSlice(((run { val rawBits = n.toULong(); ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }).sliceArray(start1 until run { val rawBits = n.toULong(); ubyteArrayOf((rawBits shr 56).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 8).toUByte(), rawBits.toUByte()) }.size)).asList())
}

/**
 * Writes low `nbytes` of a signed integer to `self` in little-endian byte order.
 *
 * The current position is advanced by `nbytes`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putIntLe(0x0504010203, 3)
 * check(buf == "\u0003\u0002\u0001".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self` or if `nbytes` is greater than 8.
 */
public fun Vec<UByte, Global>.putIntLe(n: Long, nbytes: Int) {
    val slice = run { val rawBits = n.toULong(); ubyteArrayOf(rawBits.toUByte(), (rawBits shr 8).toUByte(), (rawBits shr 16).toUByte(), (rawBits shr 24).toUByte(), (rawBits shr 32).toUByte(), (rawBits shr 40).toUByte(), (rawBits shr 48).toUByte(), (rawBits shr 56).toUByte()) }
    val slice2 =
        when (val matchVal = slice.get(0 until nbytes)) {
            null -> panicDoesNotFit(nbytes, slice.size)
            else -> {
                val slice1 = matchVal
                slice1
            }
        }
    this.putSlice(slice2.asList())
}

/**
 * Writes low `nbytes` of a signed integer to `self` in native-endian byte order.
 *
 * The current position is advanced by `nbytes`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putIntNe(0x010203, 3)
 * if (false) {
 *     check(buf == "\u0001\u0002\u0003".encodeToByteArray())
 * } else {
 *     check(buf == "\u0003\u0002\u0001".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self` or if `nbytes` is greater than 8.
 */
public fun Vec<UByte, Global>.putIntNe(n: Long, nbytes: Int) {
    if (false) {
        this.putInt(n, nbytes)
    } else {
        this.putIntLe(n, nbytes)
    }
}

/**
 * Writes an IEEE754 single-precision (4 bytes) floating point number to
 * `self` in big-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putF32(1.2f)
 * check(buf == "?".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putF32(n: Float) {
    this.putU32(n.toRawBits().toUInt())
}

/**
 * Writes an IEEE754 single-precision (4 bytes) floating point number to
 * `self` in little-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putF32Le(1.2f)
 * check(buf == "?".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putF32Le(n: Float) {
    this.putU32Le(n.toRawBits().toUInt())
}

/**
 * Writes an IEEE754 single-precision (4 bytes) floating point number to
 * `self` in native-endian byte order.
 *
 * The current position is advanced by 4.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putF32Ne(1.2f)
 * if (false) {
 *     check(buf == "?".encodeToByteArray())
 * } else {
 *     check(buf == "?".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putF32Ne(n: Float) {
    this.putU32Ne(n.toRawBits().toUInt())
}

/**
 * Writes an IEEE754 double-precision (8 bytes) floating point number to
 * `self` in big-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putF64(1.2)
 * check(buf == "?ó333333".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putF64(n: Double) {
    this.putU64(n.toRawBits().toULong())
}

/**
 * Writes an IEEE754 double-precision (8 bytes) floating point number to
 * `self` in little-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putF64Le(1.2)
 * check(buf == "333333ó?".encodeToByteArray())
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putF64Le(n: Double) {
    this.putU64Le(n.toRawBits().toULong())
}

/**
 * Writes an IEEE754 double-precision (8 bytes) floating point number to
 * `self` in native-endian byte order.
 *
 * The current position is advanced by 8.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new()
 * buf.putF64Ne(1.2)
 * if (false) {
 *     check(buf == "?ó333333".encodeToByteArray())
 * } else {
 *     check(buf == "333333ó?".encodeToByteArray())
 * }
 * ```
 *
 * # Panics
 *
 * This function panics if there is not enough remaining capacity in
 * `self`.
 */
public fun Vec<UByte, Global>.putF64Ne(n: Double) {
    this.putU64Ne(n.toRawBits().toULong())
}

/**
 * Creates an adaptor which can write at most `limit` bytes to `self`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val arr = UByteArray(128) { 0u.toUByte() }
 * check(arr.remainingMut() == 128)
 * val dst = arr.limit(10)
 * check(dst.remainingMut() == 10)
 * ```
 */
public fun Vec<UByte, Global>.limit(limit: Int): Limit<Vec<UByte, Global>> = new(this, limit)

/**
 * Creates an adapter which will chain this buffer with another.
 *
 * The returned `BufMut` instance will first write to all bytes from
 * `self`. Afterwards, it will write to `next`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * var a = UByteArray(5) { 0u.toUByte() }
 * var b = UByteArray(6) { 0u.toUByte() }
 * var chain = (a).chainMut(b)
 * chain.putSlice("hello world".encodeToByteArray())
 * check(a == "hello".encodeToByteArray())
 * check(b == " world".encodeToByteArray())
 * ```
 */
public fun <U : BufMut<U>> Vec<UByte, Global>.chainMut(next: U): Chain<Vec<UByte, Global>, U> = Chain.new(this, next)

// The existence of this function makes the compiler catch if the BufMut
// trait is "object-safe" or not.
internal fun assertTraitObject(b: BufMut<*>) {}
