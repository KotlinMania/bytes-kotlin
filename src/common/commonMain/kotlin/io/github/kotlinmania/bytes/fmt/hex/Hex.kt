// port-lint: source fmt/hex.rs
package io.github.kotlinmania.bytes.fmt.hex

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.bytes.fmt.BytesRef
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.result.Result as RustResult

public fun BytesRef.fmt(f: StringBuilder): RustResult<Unit, Error> {
    for (b in this.value) {
        f.append("${b.toString(16).padStart(2, '0')}")
    }
    return RustResult.Ok<Unit, Error>(Unit)
}

public fun Bytes.fmt(f: StringBuilder): RustResult<Unit, Error> =
    run {
        BytesRef(this.asRef()).fmt(f)
        RustResult.Ok<Unit, Error>(Unit)
    }

public fun BytesMut.fmt(f: StringBuilder): RustResult<Unit, Error> =
    run {
        BytesRef(this.asRef()).fmt(f)
        RustResult.Ok<Unit, Error>(Unit)
    }
