// port-lint: tests bytes.rs
package io.github.kotlinmania.bytes.bytes

import io.github.kotlinmania.bytes.Arc
import io.github.kotlinmania.bytes.Thread
import io.github.kotlinmania.bytes.model
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.slice.asPtr

public class BytesFuzzInlineTests {
    @kotlin.test.Test
    public fun bytesCloningVec() {
        model({
            val a = Bytes.from("abcdefgh".encodeToByteArray().toVec())
            val addr = a.deref().asPtr().toInt()
            // test the Bytes.clone is Sync by putting it in an Arc
            val a1 = a
            val a2 = a1.clone()
            val t1 =
                Thread.spawn({
                    val b: Bytes = a1.clone()
                    check(b.deref().asPtr().toInt() == addr)
                })
            val t2 =
                Thread.spawn({
                    val b: Bytes = a2.clone()
                    check(b.deref().asPtr().toInt() == addr)
                })
            t1.join().unwrap()
            t2.join().unwrap()
        })
    }
}
