// port-lint: source fmt/hex.rs
package io.github.kotlinmania.bytes.fmt.hex

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.bytes.fmt.BytesRef
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.result.Result as RustResult

public fun BytesRef.fmt(f: StringBuilder): Result {
    for (b in this.value) {
        f.append("$b")
    }
    return RustResult.Ok(Unit)
}

public fun Bytes.fmt(f: StringBuilder): Result = BytesRef(this.asRef()).fmt(f)

public fun BytesMut.fmt(f: StringBuilder): Result = BytesRef(this.asRef()).fmt(f)
