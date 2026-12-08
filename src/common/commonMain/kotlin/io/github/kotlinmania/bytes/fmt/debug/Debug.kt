// port-lint: source fmt/debug.rs
package io.github.kotlinmania.bytes.fmt.debug

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.bytes.fmt.BytesRef
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.result.Result as RustResult

/**
 * Alternative implementation of `std.fmt.Debug` for byte slice.
 *
 * Standard `Debug` implementation for `[UByte]` is comma separated
 * list of numbers. Since large amount of byte strings are in fact
 * ASCII strings or contain a lot of ASCII strings (e. g. HTTP),
 * it is convenient to print strings as ASCII when possible.
 */
public fun BytesRef.fmt(f: StringBuilder): Result {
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
        } else if ((0x20 until 0x7f).contains(b)) {
            f.append("${b.toInt().toChar()}")
        } else {
            f.append("\\x$b")
        }
    }
    f.append("\"")
    return RustResult.Ok(Unit)
}

public fun Bytes.fmt(f: StringBuilder): Result = f.append((BytesRef(this.asRef())).toString())

public fun BytesMut.fmt(f: StringBuilder): Result = f.append((BytesRef(this.asRef())).toString())
