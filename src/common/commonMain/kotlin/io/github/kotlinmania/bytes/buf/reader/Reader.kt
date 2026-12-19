// port-lint: source buf/reader.rs
package io.github.kotlinmania.bytes.buf.reader

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.toUsize

/**
 * A `Buf` adapter which implements `io.Read` for the inner value.
 *
 * This struct is generally created by calling `reader()` on `Buf`. See
 * documentation of [`reader`](Buf.reader) for more
 * details.
 */
public open class Reader<B>(
    public var buf: B,
) {
    override fun toString(): String = "Reader { buf: $buf }"

    public companion object
}

public fun <B> new(buf: B): Reader<B> = Reader(buf = buf)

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
 * val buf = "hello world".encodeToByteArray().toUByteArray().reader()
 * check("hello world".encodeToByteArray().toUByteArray() == buf.getRef())
 * ```
 */
public fun <B : Buf<B>> Reader<B>.getRef(): B = this.buf

/**
 * Gets a mutable reference to the underlying `Buf`.
 *
 * It is inadvisable to directly read from the underlying `Buf`.
 */
public fun <B : Buf<B>> Reader<B>.getMut(): B = this.buf

/**
 * Consumes this `Reader`, returning the underlying value.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.Buf
 * import io.github.kotlinmania.rustlang.alloc.io.copy.copy
 *
 * var buf = "hello world".encodeToByteArray().toUByteArray().reader()
 * val dst = Vec.new()
 * copy(buf, dst).unwrap()
 * val buf1 = buf.intoInner()
 * check(0 == buf1.remaining())
 * ```
 */
public fun <B : Buf<B>> Reader<B>.intoInner(): B = this.buf

public fun <B : Buf<B>> Reader<B>.read(dst: MutableList<UByte>): Result<Usize, Error> {
    val len = minOf(this.buf.remaining(), dst.size.toUsize())
    this.buf.copyToSlice(dst.subList(0, len.toIndex()))
    return Result.Ok<Usize, Error>(len)
}

public fun <B : Buf<B>> Reader<B>.fillBuf(): Result<List<UByte>, Error> = Result.Ok<List<UByte>, Error>(this.buf.chunk())

public fun <B : Buf<B>> Reader<B>.consume(amt: Usize) {
    this.buf.advance(amt)
}
