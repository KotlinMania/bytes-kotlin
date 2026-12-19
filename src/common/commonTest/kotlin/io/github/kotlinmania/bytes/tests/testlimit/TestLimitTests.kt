// port-lint: tests tests/test_limit.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testlimit

import io.github.kotlinmania.bytes.buf.bufmut.put
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.slice.chunksExactMut
import io.github.kotlinmania.rustlang.core.slice.getMut
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.toUsize

public class TestLimitTests {
    @kotlin.test.Test
    public fun longLimit() {
        val buf = MutableList(10) { 0u.toUByte() }
        val limit = buf.limit(100)
        check(10 == limit.remainingMut())
        check((UByteArray(10) { 0u.toUByte() }).contentEquals(limit.getRef()))
    }

    @kotlin.test.Test
    public fun limitGetMut() {
        val buf = MutableList(128) { 0u.toUByte() }
        val limit = buf.limit(10)
        check(10 == limit.remainingMut())
        check((UByteArray(128) { 0u.toUByte() }).contentEquals(limit.getMut()))
    }

    @kotlin.test.Test
    public fun limitSetLimit() {
        val buf = MutableList(128) { 0u.toUByte() }
        val limit = buf.limit(10)
        check(10u.toUsize() == limit.limit())
        limit.setLimit(5u.toUsize())
        check(5u.toUsize() == limit.limit())
    }

    @kotlin.test.Test
    public fun limitChunkMut() {
        val buf = MutableList(20) { 0u.toUByte() }
        val limit = buf.limit(10)
        check(10u.toUsize() == limit.chunkMut().len())
        val buf1 = MutableList(10) { 0u.toUByte() }
        val limit1 = buf1.limit(20)
        check(10u.toUsize() == limit1.chunkMut().len())
    }

    @kotlin.test.Test
    public fun limitAdvanceMutPanic1() {
        val panic = kotlin.test.assertFails(block = fun() {
            val buf = MutableList(10) { 0u.toUByte() }
            val limit = buf.limit(100)
            run {
                limit.advanceMut(50)
            }
        })
        kotlin.test.assertTrue(panic.message?.contains("advance out of bounds") == true)
    }

    @kotlin.test.Test
    public fun limitAdvanceMutPanic2() {
        val panic = kotlin.test.assertFails(block = fun() {
            val buf = MutableList(100) { 0u.toUByte() }
            val limit = buf.limit(10)
            run {
                limit.advanceMut(50)
            }
        })
        kotlin.test.assertTrue(panic.message?.contains("cnt <= self.limit") == true)
    }

    @kotlin.test.Test
    public fun limitAdvanceMut() {
        val buf = MutableList(100) { 0u.toUByte() }
        val limit = buf.limit(10)
        run {
            limit.advanceMut(5)
        }
        check(5 == limit.remainingMut())
        check(5u.toUsize() == limit.chunkMut().len())
    }

    @kotlin.test.Test
    public fun limitIntoInner() {
        val bufArr = ("hello world".encodeToByteArray().toUByteArray()).copyOf()
        val buf: MutableList<UByte> = (bufArr.clone()).let { array -> array.chunksExactMut((array.size + 1).toUsize()).intoRemainder() }
        val limit = buf.limit(4)
        val dst = Vec.new()
        run {
            limit.advanceMut(2)
        }
        val buf1 = limit.intoInner()
        dst.put(buf1)
        check(dst.asSlice() == "llo world".encodeToByteArray().toUByteArray().asList())
    }
}
