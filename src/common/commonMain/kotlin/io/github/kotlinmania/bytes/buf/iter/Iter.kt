// port-lint: source buf/iter.rs
package io.github.kotlinmania.bytes.buf.iter

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.toUsize

/**
 * Iterator over the bytes contained by the buffer.
 *
 * # Examples
 *
 * Basic usage:
 *
 * ```kotlin
 * import bytes.Bytes
 *
 * val buf = Bytes.from("abc".encodeToByteArray().toUByteArray())
 * var iter = buf.intoIter()
 * check(iter.next() == 97u.toUByte())
 * check(iter.next() == 98u.toUByte())
 * check(iter.next() == 99u.toUByte())
 * check(iter.next() == null)
 * ```
 */
public open class IntoIter<T>(
    public var inner: T,
) {
    override fun toString(): String = "IntoIter { inner: $inner }"

    /**
     * Consumes this `IntoIter`, returning the underlying value.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     * import bytes.Bytes
     *
     * val buf = Bytes.from("abc".encodeToByteArray().toUByteArray())
     * var iter = buf.intoIter()
     * check(iter.next() == 97u.toUByte())
     * val buf1 = iter.intoInner()
     * check(2 == buf1.remaining())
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
     * import bytes.Bytes
     *
     * val buf = Bytes.from("abc".encodeToByteArray().toUByteArray())
     * var iter = buf.intoIter()
     * check(iter.next() == 97u.toUByte())
     * check(2 == iter.getRef().remaining())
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
     * import bytes.BytesMut
     *
     * val buf = BytesMut.from("abc".encodeToByteArray().toUByteArray())
     * var iter = buf.intoIter()
     * check(iter.next() == 97u.toUByte())
     * iter.getMut().advance(1)
     * check(iter.next() == 99u.toUByte())
     * ```
     */
    public open fun getMut(): kotlin.reflect.KMutableProperty0<T> {
        return this::inner
    }

    public companion object {
        /**
         * Creates an iterator over the bytes contained by the buffer.
         *
         * # Examples
         *
         * ```kotlin
         * import bytes.Bytes
         *
         * val buf = Bytes.fromStatic("abc".encodeToByteArray().toUByteArray())
         * var iter = buf.intoIter()
         * check(iter.next() == 97u.toUByte())
         * check(iter.next() == 98u.toUByte())
         * check(iter.next() == 99u.toUByte())
         * check(iter.next() == null)
         * ```
         */
        public fun <T> new(inner: T): IntoIter<T> = IntoIter(inner = inner)
    }
}

public fun <T : Buf<T>> IntoIter<T>.next(): UByte? {
    if (!this.inner.hasRemaining()) {
        return null
    }
    val b = this.inner.chunk()[0]
    this.inner.advance(1u.toUsize())
    return b
}

public fun <T : Buf<T>> IntoIter<T>.sizeHint(): Pair<Usize, Usize?> {
    val rem = this.inner.remaining()
    return Pair(rem, rem)
}
