// port-lint: source buf/writer.rs
package io.github.kotlinmania.bytes.buf.writer

import io.github.kotlinmania.bytes.buf.bufmut.BufMut
import io.github.kotlinmania.rustlang.core.cmp.min
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.getMut

/**
 * A `BufMut` adapter which implements `io.Write` for the inner value.
 *
 * This struct is generally created by calling `writer()` on `BufMut`. See
 * documentation of [`writer`](BufMut.writer) for more
 * details.
 */
public open class Writer<B>(
    public var buf: B,
) {
    public companion object
}

public fun <B> new(buf: B): Writer<B> = Writer(buf = buf)

/**
 * Gets a reference to the underlying `BufMut`.
 *
 * It is inadvisable to directly write to the underlying `BufMut`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.withCapacity(1024).writer()
 * check(1024 == buf.getRef().capacity())
 * ```
 */
public fun <B : BufMut<B>> Writer<B>.getRef(): B = this.buf

/**
 * Gets a mutable reference to the underlying `BufMut`.
 *
 * It is inadvisable to directly write to the underlying `BufMut`.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 *
 * val buf = Vec.new().writer()
 * buf.getMut().reserve(1024)
 * check(1024 == buf.getRef().capacity())
 * ```
 */
public fun <B : BufMut<B>> Writer<B>.getMut(): B = this.buf

/**
 * Consumes this `Writer`, returning the underlying value.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.BufMut
 * import io.github.kotlinmania.rustlang.std.io.copy
 *
 * val buf = Vec.new().writer()
 * var src = "hello world".encodeToByteArray()
 * copy(src, buf).unwrap()
 * val buf1 = buf.intoInner()
 * check(buf1 == "hello world".encodeToByteArray())
 * ```
 */
public fun <B : BufMut<B>> Writer<B>.intoInner(): B = this.buf

public fun <B : BufMut<B>> Writer<B>.write(src: List<UByte>): Result<Int, Error> {
    val n = min(this.buf.remainingMut(), src.size)
    this.buf.putSlice(((src).subList(0, n)))
    return Result.Ok<Int, Error>(n)
}

public fun <B : BufMut<B>> Writer<B>.flush(): Result<Unit, Error> = Result.Ok<Unit, Error>(Unit)
