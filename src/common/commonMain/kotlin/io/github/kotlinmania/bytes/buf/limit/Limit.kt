// port-lint: source buf/limit.rs
package io.github.kotlinmania.bytes.buf.limit

import io.github.kotlinmania.bytes.buf.bufmut.BufMut
import io.github.kotlinmania.bytes.buf.uninitslice.UninitSlice
import io.github.kotlinmania.rustlang.core.cmp.min
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len

/**
 * A `BufMut` adapter which limits the amount of bytes that can be written
 * to an underlying buffer.
 */
public open class Limit<T>(
    public var inner: T,
    internal var limit: Int,
) {
    /**
     * Consumes this `Limit`, returning the underlying value.
     */
    public open fun intoInner(): T = this.inner

    /**
     * Gets a reference to the underlying `BufMut`.
     *
     * It is inadvisable to directly write to the underlying `BufMut`.
     */
    public open fun getRef(): T = this.inner

    /**
     * Gets a mutable reference to the underlying `BufMut`.
     *
     * It is inadvisable to directly write to the underlying `BufMut`.
     */
    public open fun getMut(): kotlin.reflect.KMutableProperty0<T> {
        return this::inner
    }

    /**
     * Returns the maximum number of bytes that can be written
     *
     * # Note
     *
     * If the inner `BufMut` has fewer bytes than indicated by this method then
     * that is the actual number of available bytes.
     */
    public open fun limit(): Int = this.limit

    /**
     * Sets the maximum number of bytes that can be written.
     *
     * # Note
     *
     * If the inner `BufMut` has fewer bytes than `lim` then that is the actual
     * number of available bytes.
     */
    public open fun setLimit(lim: Int) {
        this.limit = lim
    }

    public companion object
}

public fun <T> new(inner: T, limit: Int): Limit<T> = Limit(inner = inner, limit = limit)

public fun <T : BufMut<T>> Limit<T>.remainingMut(): Int = min(this.inner.remainingMut(), this.limit)

public fun <T : BufMut<T>> Limit<T>.chunkMut(): UninitSlice {
    val bytes = this.inner.chunkMut()
    val end = min(bytes.len(), this.limit)
    return bytes[0 until end]
}

public fun <T : BufMut<T>> Limit<T>.advanceMut(cnt: Int) {
    check(cnt <= this.limit)
    this.inner.advanceMut(cnt)
    this.limit -= cnt
}

internal class LimitBufMutAdapter<T : BufMut<T>>(
    private val value: Limit<T>,
) : BufMut<LimitBufMutAdapter<T>> {
    public override fun remainingMut(): Int = this.value.remainingMut()

    public override fun chunkMut(): UninitSlice = this.value.chunkMut()

    public override fun advanceMut(cnt: Int) = this.value.advanceMut(cnt)
}

internal fun <T : BufMut<T>> Limit<T>.asBufMut(): LimitBufMutAdapter<T> = LimitBufMutAdapter<T>(this)
