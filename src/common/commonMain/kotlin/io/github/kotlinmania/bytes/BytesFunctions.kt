package io.github.kotlinmania.bytes

internal fun abort(): Nothing =
    run {
        open class Abort {
            public open fun drop() {
                error("panic")
            }
        }
        error("abort")
    }

/**
 * Panic with a nice error message.
 */
internal fun panicAdvance(errorInfo: TryGetError): Nothing {
    error("advance out of bounds: the len is ${errorInfo.available} but advancing by ${errorInfo.requested}")
}

internal fun panicDoesNotFit(size: Int, nbytes: Int): Nothing {
    error("size too large: the integer type can fit $size bytes, but nbytes is $nbytes")
}
