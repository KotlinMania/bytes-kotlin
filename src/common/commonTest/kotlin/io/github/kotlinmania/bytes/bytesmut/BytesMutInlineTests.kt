// port-lint: tests bytes_mut.rs
package io.github.kotlinmania.bytes.bytesmut

import io.github.kotlinmania.rustlang.core.toUsize

public class BytesMutInlineTests {
    @kotlin.test.Test
    public fun testOriginalCapacityToRepr() {
        check(originalCapacityToRepr(0u.toUsize()) == 0u.toUsize())
        val maxWidth = 32u.toUsize()
        for (width in 1u.toUsize() until (maxWidth + 1u)) {
            val cap = 1u.toUsize() shl (width - 1u).toInt()
            val expected =
                if (width < MIN_ORIGINAL_CAPACITY_WIDTH) {
                    0u.toUsize()
                } else if (width < MAX_ORIGINAL_CAPACITY_WIDTH) {
                    width - MIN_ORIGINAL_CAPACITY_WIDTH
                } else {
                    MAX_ORIGINAL_CAPACITY_WIDTH - MIN_ORIGINAL_CAPACITY_WIDTH
                }
            check(originalCapacityToRepr(cap) == expected)
            if (width > 1u) {
                check(originalCapacityToRepr(cap + 1u) == expected)
            }
            // MIN_ORIGINAL_CAPACITY_WIDTH must be bigger than 7 to pass tests below
            if (width == MIN_ORIGINAL_CAPACITY_WIDTH + 1u) {
                check(originalCapacityToRepr(cap - 24u) == expected - 1u)
                check(originalCapacityToRepr(cap + 76u) == expected)
            } else if (width == MIN_ORIGINAL_CAPACITY_WIDTH + 2u) {
                check(originalCapacityToRepr(cap - 1u) == expected - 1u)
                check(originalCapacityToRepr(cap - 48u) == expected - 1u)
            }
        }
    }

    @kotlin.test.Test
    public fun testOriginalCapacityFromRepr() {
        check(0u.toUsize() == originalCapacityFromRepr(0u.toUsize()))
        val minCap = 1u.toUsize() shl MIN_ORIGINAL_CAPACITY_WIDTH.toInt()
        check(minCap == originalCapacityFromRepr(1u.toUsize()))
        check(minCap * 2u == originalCapacityFromRepr(2u.toUsize()))
        check(minCap * 4u == originalCapacityFromRepr(3u.toUsize()))
        check(minCap * 8u == originalCapacityFromRepr(4u.toUsize()))
        check(minCap * 16u == originalCapacityFromRepr(5u.toUsize()))
        check(minCap * 32u == originalCapacityFromRepr(6u.toUsize()))
        check(minCap * 64u == originalCapacityFromRepr(7u.toUsize()))
    }
}
