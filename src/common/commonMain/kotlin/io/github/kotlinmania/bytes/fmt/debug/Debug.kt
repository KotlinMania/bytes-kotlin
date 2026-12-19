// port-lint: source fmt/debug.rs
package io.github.kotlinmania.bytes.fmt.debug

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.bytes.fmt.BytesRef
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.result.Result as RustResult

/**
 * Alternative implementation of `std.fmt.Debug` for byte slice.
 *
 * Standard `Debug` implementation for `[UByte]` is comma separated
 * list of numbers. Since large amount of byte strings are in fact
 * ASCII strings or contain a lot of ASCII strings (e. g. HTTP),
 * it is convenient to print strings as ASCII when possible.
 */
public fun BytesRef.fmt(f: StringBuilder): RustResult<Unit, Error> {
    f.append("b\"")
    for (b in this.value) {
        // https://doc.rust-lang.org/reference/tokens.html#byte-escapes
        if (b == 10u.toUByte()) {
            f.append("\\n")
        } else if (b == 13u.toUByte()) {
            f.append("\\r")
        } else if (b == 9u.toUByte()) {
            f.append("\\t")
        } else if (b == 92u.toUByte() || b == 34u.toUByte()) {
            f.append("\\${b.toInt().toChar()}")
        } else if (b == 0u.toUByte()) {
            f.append("\\0")
            // ASCII printable
        } else if ((0x20u.toUByte() until 0x7fu.toUByte()).contains(b)) {
            f.append("${b.toInt().toChar()}")
        } else {
            f.append("\\x${b.toString(16).padStart(2, '0')}")
        }
    }
    f.append("\"")
    return RustResult.Ok<Unit, Error>(Unit)
}

public fun Bytes.fmt(f: StringBuilder): RustResult<Unit, Error> =
    run {
        f.append((BytesRef(this.asRef())).toString())
        RustResult.Ok<Unit, Error>(Unit)
    }

public fun BytesMut.fmt(f: StringBuilder): RustResult<Unit, Error> =
    run {
        f.append((BytesRef(this.asRef())).toString())
        RustResult.Ok<Unit, Error>(Unit)
    }
