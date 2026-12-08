// port-lint: tests bytes_mut.rs
package io.github.kotlinmania.bytes.bytesmut

import io.github.kotlinmania.bytes.Arc
import io.github.kotlinmania.bytes.Thread
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.model
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.slice.asPtr

public class BytesMutInlineTests {
    @kotlin.test.Test
    public fun testOriginalCapacityToRepr() {
        check(originalCapacityToRepr(0) == 0)
        val maxWidth = 32
        for (width in 1 until (maxWidth + 1)) {
            val cap = 1 shl width - 1
            val expected =
                if (width < MIN_ORIGINAL_CAPACITY_WIDTH) {
                    0
                } else if (width < MAX_ORIGINAL_CAPACITY_WIDTH) {
                    width - MIN_ORIGINAL_CAPACITY_WIDTH
                } else {
                    MAX_ORIGINAL_CAPACITY_WIDTH - MIN_ORIGINAL_CAPACITY_WIDTH
                }
            check(originalCapacityToRepr(cap) == expected)
            if (width > 1) {
                check(originalCapacityToRepr(cap + 1) == expected)
            }
            // MIN_ORIGINAL_CAPACITY_WIDTH must be bigger than 7 to pass tests below
            if (width == MIN_ORIGINAL_CAPACITY_WIDTH + 1) {
                check(originalCapacityToRepr(cap - 24) == expected - 1)
                check(originalCapacityToRepr(cap + 76) == expected)
            } else if (width == MIN_ORIGINAL_CAPACITY_WIDTH + 2) {
                check(originalCapacityToRepr(cap - 1) == expected - 1)
                check(originalCapacityToRepr(cap - 48) == expected - 1)
            }
        }
    }

    @kotlin.test.Test
    public fun testOriginalCapacityFromRepr() {
        check(0 == originalCapacityFromRepr(0))
        val minCap = 1 shl MIN_ORIGINAL_CAPACITY_WIDTH
        check(minCap == originalCapacityFromRepr(1))
        check(minCap * 2 == originalCapacityFromRepr(2))
        check(minCap * 4 == originalCapacityFromRepr(3))
        check(minCap * 8 == originalCapacityFromRepr(4))
        check(minCap * 16 == originalCapacityFromRepr(5))
        check(minCap * 32 == originalCapacityFromRepr(6))
        check(minCap * 64 == originalCapacityFromRepr(7))
    }
}

public class BytesMutFuzzInlineTests {
    @kotlin.test.Test
    public fun bytesMutCloningFrozen() {
        model({
            val a = BytesMut.from("abcdefgh".encodeToByteArray().map { it.toUByte() }).split().freeze()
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
