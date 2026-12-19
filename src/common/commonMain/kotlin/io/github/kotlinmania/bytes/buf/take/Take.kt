// port-lint: source buf/take.rs
package io.github.kotlinmania.bytes.buf.take

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.toUsize

/**
 * A `Buf` adapter which limits the bytes read from an underlying buffer.
 *
 * This struct is generally created by calling `take()` on `Buf`. See
 * documentation of [`take`](Buf.take) for more details.
 */
public open class Take<T>(
    public var inner: T,
    internal var limit: Usize,
) {
    override fun toString(): String = "Take { inner: $inner, limit: $limit }"

    /**
     * Consumes this `Take`, returning the underlying value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.BufMut
     *
     * var buf = "hello world".encodeToByteArray().toUByteArray().take(2)
     * val dst = Vec.new()
     * dst.put(buf)
     * check(dst == "he".encodeToByteArray().toUByteArray())
     * var buf1 = buf.intoInner()
     * dst.clear()
     * dst.put(buf1)
     * check(dst == "llo world".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun intoInner(): T = this.inner

    /**
     * Gets a reference to the underlying `Buf`.
     *
     * It is inadvisable to directly read from the underlying `Buf`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * val buf = "hello world".encodeToByteArray().toUByteArray().take(2)
     * check(11 == buf.getRef().remaining())
     * ```
     */
    public open fun getRef(): T = this.inner

    /**
     * Gets a mutable reference to the underlying `Buf`.
     *
     * It is inadvisable to directly read from the underlying `Buf`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.BufMut
     *
     * var buf = "hello world".encodeToByteArray().toUByteArray().take(2)
     * val dst = Vec.new()
     * buf.getMut().advance(2)
     * dst.put(buf)
     * check(dst == "ll".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun getMut(): kotlin.reflect.KMutableProperty0<T> {
        return this::inner
    }

    /**
     * Returns the maximum number of bytes that can be read.
     *
     * # Note
     *
     * If the inner `Buf` has fewer bytes than indicated by this method then
     * that is the actual number of available bytes.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = "hello world".encodeToByteArray().toUByteArray().take(2)
     * check(2 == buf.limit())
     * check(104u.toUByte() == buf.getU8())
     * check(1 == buf.limit())
     * ```
     */
    public open fun limit(): Usize = this.limit

    /**
     * Sets the maximum number of bytes that can be read.
     *
     * # Note
     *
     * If the inner `Buf` has fewer bytes than `lim` then that is the actual
     * number of available bytes.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.BufMut
     *
     * var buf = "hello world".encodeToByteArray().toUByteArray().take(2)
     * val dst = Vec.new()
     * dst.put(buf)
     * check(dst == "he".encodeToByteArray().toUByteArray())
     * dst.clear()
     * buf.setLimit(3)
     * dst.put(buf)
     * check(dst == "llo".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun setLimit(lim: Usize) {
        this.limit = lim
    }

    public companion object {
        public fun <T> typeLayout(typeLayoutT: TypeLayout<T>): StructTypeLayout<Take<T>> {
            val structLayout =
                StructLayout.compute(
                    name = "Take",
                    fields = listOf(
                        FieldSpec("inner", typeLayoutT.sizeBytes, typeLayoutT.alignBytes),
                        FieldSpec("limit", PrimitiveLayouts.USIZE.sizeBytes, PrimitiveLayouts.USIZE.alignBytes),
                    ),
                    repr = ReprKind.RUST,
                )
            return StructTypeLayout(
                structLayout,
                { addr ->
                    Take(
                        (typeLayoutT).readNative(addr + structLayout.offsetOf("inner")),
                        (PrimitiveLayouts.USIZE).readNative(addr + structLayout.offsetOf("limit")),
                    )
                },
                { addr, value ->
                    (typeLayoutT).writeNative(addr + structLayout.offsetOf("inner"), value.inner)
                    (PrimitiveLayouts.USIZE).writeNative(addr + structLayout.offsetOf("limit"), value.limit)
                },
            )
        }
    }
}

public fun <T> new(inner: T, limit: Usize): Take<T> = Take(inner = inner, limit = limit)

public fun <T : Buf<T>> Take<T>.remaining(): Usize = minOf(this.inner.remaining(), this.limit)

public fun <T : Buf<T>> Take<T>.chunk(): List<UByte> {
    val bytes = this.inner.chunk()
    return ((bytes).subList(0, minOf(bytes.size.toUsize(), this.limit).toIndex()))
}

public fun <T : Buf<T>> Take<T>.advance(cnt: Usize) {
    check(cnt <= this.limit)
    this.inner.advance(cnt)
    this.limit -= cnt
}

public fun <T : Buf<T>> Take<T>.copyToBytes(len: Usize): Bytes {
    check(len <= this.remaining()) { "`len` greater than remaining" }
    val r = this.inner.copyToBytes(len)
    this.limit -= len
    return r
}

public fun <T : Buf<T>> Take<T>.chunksVectored(dst: MutableList<IoSlice>): Usize {
    val dst1 = dst
    val LEN: Usize = 16u.toUsize()
    if (this.limit == 0u.toUsize()) {
        return 0u.toUsize()
    }
    val slices: MutableList<IoSlice> = run { val repeatElem0 = IoSlice.new(listOf()); MutableList(LEN.toIndex()) { repeatElem0 } }
    val cnt = this.inner.chunksVectored(slices.subList(0, minOf(dst1.size.toUsize(), LEN).toIndex()))
    var limit = this.limit
    run {
        val zipSlice0 = ((dst1).subList(0, cnt.toIndex()))
        for (zipIdx in 0 until minOf(zipSlice0.size, slices.size)) {
            val i = zipIdx.toUsize()
            val slice = slices[zipIdx]
            when (val matchVal = run { val rRecv = slice.deref(); val rStart = 0u.toUsize(); val rEnd = limit; if (rStart <= rEnd && rEnd <= rRecv.size.toUsize()) rRecv.subList(rStart.toIndex(), rEnd.toIndex()) else null }) {
                null -> {
                    // SAFETY: We could do this safely with `IoSlice.advance` if we had a larger MSRV.
                    val buf = slice.deref()
                    zipSlice0[zipIdx] = IoSlice.new(buf)
                    limit -= slice.deref().len()
                }
                else -> {
                    val buf1 = matchVal
                    // SAFETY: We could do this safely with `IoSlice.advance` if we had a larger MSRV.
                    val buf2 = buf1
                    zipSlice0[zipIdx] = IoSlice.new(buf2)
                    return i + 1u
                }
            }
        }
    }
    return cnt
}

internal class TakeBufAdapter<T : Buf<T>>(
    private val value: Take<T>,
) : Buf<TakeBufAdapter<T>> {
    public override fun remaining(): Usize = this.value.remaining()

    public override fun chunk(): List<UByte> = this.value.chunk()

    public override fun advance(cnt: Usize) = this.value.advance(cnt)

    public override fun copyToBytes(len: Usize): Bytes = this.value.copyToBytes(len)

    public override fun chunksVectored(dst: MutableList<IoSlice>): Usize = this.value.chunksVectored(dst)
}

internal fun <T : Buf<T>> Take<T>.asBuf(): TakeBufAdapter<T> = TakeBufAdapter<T>(this)
