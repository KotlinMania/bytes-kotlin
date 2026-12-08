// port-lint: source buf/take.rs
package io.github.kotlinmania.bytes.buf.take

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.core.cmp.min
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.alignUpBytes
import io.github.kotlinmania.rustlang.core.mem.get

/**
 * A `Buf` adapter which limits the bytes read from an underlying buffer.
 *
 * This struct is generally created by calling `take()` on `Buf`. See
 * documentation of [`take`](Buf.take) for more details.
 */
public open class Take<T>(
    public var inner: T,
    internal var limit: Int,
) {
    /**
     * Consumes this `Take`, returning the underlying value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.BufMut
     *
     * var buf = "hello world".encodeToByteArray().take(2)
     * val dst = Vec.new()
     * dst.put(buf)
     * check(dst == "he".encodeToByteArray())
     * var buf1 = buf.intoInner()
     * dst.clear()
     * dst.put(buf1)
     * check(dst == "llo world".encodeToByteArray())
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
     * val buf = "hello world".encodeToByteArray().take(2)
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
     * var buf = "hello world".encodeToByteArray().take(2)
     * val dst = Vec.new()
     * buf.getMut().advance(2)
     * dst.put(buf)
     * check(dst == "ll".encodeToByteArray())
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
     * var buf = "hello world".encodeToByteArray().take(2)
     * check(2 == buf.limit())
     * check(104u.toUByte() == buf.getU8())
     * check(1 == buf.limit())
     * ```
     */
    public open fun limit(): Int = this.limit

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
     * var buf = "hello world".encodeToByteArray().take(2)
     * val dst = Vec.new()
     * dst.put(buf)
     * check(dst == "he".encodeToByteArray())
     * dst.clear()
     * buf.setLimit(3)
     * dst.put(buf)
     * check(dst == "llo".encodeToByteArray())
     * ```
     */
    public open fun setLimit(lim: Int) {
        this.limit = lim
    }

    public companion object {
        public fun <T> typeLayout(typeLayoutT: TypeLayout<T>): TypeLayout<Take<T>> =
            object : TypeLayout<Take<T>> {
                override val alignBytes: Long = listOf(4L, typeLayoutT.alignBytes).max()
                private val off1: Long = alignUpBytes(typeLayoutT.sizeBytes, 4L)
                override val sizeBytes: Long = alignUpBytes((off1 + 4L), alignBytes)
                override fun readNative(addr: Long): Take<T> =
                    Take(
                        (typeLayoutT).readNative(addr),
                        (PrimitiveLayouts.USIZE32).readNative(addr + off1),
                    )
                override fun writeNative(addr: Long, value: Take<T>) {
                    (typeLayoutT).writeNative(addr, value.inner)
                    (PrimitiveLayouts.USIZE32).writeNative(addr + off1, value.limit)
                }
                override fun readBytes(buf: ByteArray, offset: Int): Take<T> =
                    Take(
                        (typeLayoutT).readBytes(buf, offset),
                        (PrimitiveLayouts.USIZE32).readBytes(buf, offset + off1.toInt()),
                    )
                override fun writeBytes(buf: ByteArray, offset: Int, value: Take<T>) {
                    (typeLayoutT).writeBytes(buf, offset, value.inner)
                    (PrimitiveLayouts.USIZE32).writeBytes(buf, offset + off1.toInt(), value.limit)
                }
            }
    }
}

public fun <T> new(inner: T, limit: Int): Take<T> = Take(inner = inner, limit = limit)

public fun <T : Buf<T>> Take<T>.remaining(): Int = min(this.inner.remaining(), this.limit)

public fun <T : Buf<T>> Take<T>.chunk(): List<UByte> {
    val bytes = this.inner.chunk()
    return ((bytes).subList(0, min(bytes.size, this.limit)))
}

public fun <T : Buf<T>> Take<T>.advance(cnt: Int) {
    check(cnt <= this.limit)
    this.inner.advance(cnt)
    this.limit -= cnt
}

public fun <T : Buf<T>> Take<T>.copyToBytes(len: Int): Bytes {
    check(len <= this.remaining()) { "`len` greater than remaining" }
    val r = this.inner.copyToBytes(len)
    this.limit -= len
    return r
}

internal class TakeBufAdapter<T : Buf<T>>(
    private val value: Take<T>,
) : Buf<TakeBufAdapter<T>> {
    public override fun remaining(): Int = this.value.remaining()

    public override fun chunk(): List<UByte> = this.value.chunk()

    public override fun advance(cnt: Int) = this.value.advance(cnt)

    public override fun copyToBytes(len: Int): Bytes = this.value.copyToBytes(len)
}

internal fun <T : Buf<T>> Take<T>.asBuf(): TakeBufAdapter<T> = TakeBufAdapter<T>(this)
