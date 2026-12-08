package io.github.kotlinmania.bytes

import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.result.Result

/**
 * Error type for the `try_get_` methods of [Buf].
 * Indicates that there were not enough remaining
 * bytes in the buffer while attempting
 * to get a value from a [Buf] with one
 * of the `try_get_` methods.
 */
public open class TryGetError(
    /**
     * The number of bytes necessary to get the value
     */
    public var requested: Int,
    /**
     * The number of bytes available in the buffer
     */
    public var available: Int,
) {
    public open fun fmt(f: StringBuilder): Result<Unit, Error> = run { f.append("Not enough bytes remaining in buffer to read value (requested ${this.requested} but only ${this.available} available)"); Result.Ok<Unit, Error>(Unit) }

    public companion object
}
