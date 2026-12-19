// port-lint: tests tests/test_take.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testtake.common

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.copyFromSlice

public class TestTakeCommonTests {
    @kotlin.test.Test
    public fun longTake() {
        // Tests that get a take with a size greater than the buffer length will not
        // overrun the buffer. Regression test for #138.
        val buf = ("hello world".encodeToByteArray().toUByteArray()).take(100)
        check(11 == buf.remaining())
        check(("hello world".encodeToByteArray().toUByteArray()).contentEquals(buf.chunk()))
    }

    @kotlin.test.Test
    public fun takeCopyToBytes() {
        withStackFrame { stackFrame ->
            val abcd = Bytes.copyFromSlice("abcd".encodeToByteArray().map { it.toUByte() })
            val abcdPtr = stackFrame.allocPtr(abcd.deref())
            val take = (abcd).deref().take(2)
            val a = take.copyToBytes(1)
            check(Bytes.copyFromSlice("a".encodeToByteArray().map { it.toUByte() }) == a)
            // assert `toBytes` did not allocate
            check(abcdPtr == a.deref().asPtr())
            check(Bytes.copyFromSlice("bcd".encodeToByteArray().map { it.toUByte() }) == abcd)
        }
    }

    @kotlin.test.Test
    public fun takeCopyToBytesPanics() {
        kotlin.test.assertFails(block = fun() {
            val abcd = Bytes.copyFromSlice("abcd".encodeToByteArray().map { it.toUByte() })
            abcd.deref().take(2).copyToBytes(3)
        })
    }
}
