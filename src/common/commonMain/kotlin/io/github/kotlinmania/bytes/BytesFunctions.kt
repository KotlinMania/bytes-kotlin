package io.github.kotlinmania.bytes

import io.github.kotlinmania.rustlang.alloc.io.error.new
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.convert.num.tryFrom
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.num.saturatingSub
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.toUsize

internal fun abort(): Nothing =
    run {
        error("process aborted")
    }

internal fun saturatingSubUsizeU64(a: Usize, b: ULong): Usize =
    run {
        val matchVal = Usize.tryFrom(b)
        when (matchVal) { is Result.Ok<*, *> -> {
            val b1 = matchVal.okValue()
            a.saturatingSub(b1)
        }; is Result.Err<*, *> -> {
            0u.toUsize()
        } }
    }

internal fun minU64Usize(a: ULong, b: Usize): Usize =
    run {
        val matchVal = Usize.tryFrom(a)
        when (matchVal) { is Result.Ok<*, *> -> {
            val a1 = matchVal.okValue()
            minOf(a1, b)
        }; is Result.Err<*, *> -> {
            b
        } }
    }

/**
 * Panic with a nice error message.
 */
internal fun panicAdvance(errorInfo: TryGetError): Nothing {
    error("advance out of bounds: the len is ${errorInfo.available} but advancing by ${errorInfo.requested}")
}

internal fun panicDoesNotFit(size: Usize, nbytes: Usize): Nothing {
    error("size too large: the integer type can fit $size bytes, but nbytes is $nbytes")
}

public fun fromError(error: TryGetError): Error = Error.new(ErrorKind.Other, error)
