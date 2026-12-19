// port-lint: tests tests/test_take.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testtake

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.buf.take.chunksVectored
import io.github.kotlinmania.bytes.buf.take.copyToBytes
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.copyFromSlice
import io.github.kotlinmania.rustlang.core.toUsize

public class TestTakeTests {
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
            val take = (abcd).take(2u.toUsize())
            val a = take.copyToBytes(1u.toUsize())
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
            abcd.take(2u.toUsize()).copyToBytes(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun takeChunksVectored() {
        fun chain(): Buf<*> = Bytes.from(ubyteArrayOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte()).toVec().asSlice()).chain(Bytes.from(ubyteArrayOf(4u.toUByte(), 5u.toUByte(), 6u.toUByte()).toVec().asSlice()))
        run {
            val dst = run { val repeatElem0 = IoSlice.new(listOf()); MutableList(2) { repeatElem0 } }
            val take = chain().take(0u.toUsize())
            check(take.chunksVectored(dst) == 0u.toUsize())
        }
        run {
            val dst1 = run { val repeatElem1 = IoSlice.new(listOf()); MutableList(2) { repeatElem1 } }
            val take1 = chain().take(1u.toUsize())
            check(take1.chunksVectored(dst1) == 1u.toUsize())
            check(dst1[0].deref() == listOf(1))
        }
        run {
            val dst2 = run { val repeatElem2 = IoSlice.new(listOf()); MutableList(2) { repeatElem2 } }
            val take2 = chain().take(3u.toUsize())
            check(take2.chunksVectored(dst2) == 1u.toUsize())
            check(dst2[0].deref() == listOf(1, 2, 3))
        }
        run {
            val dst3 = run { val repeatElem3 = IoSlice.new(listOf()); MutableList(2) { repeatElem3 } }
            val take3 = chain().take(4u.toUsize())
            check(take3.chunksVectored(dst3) == 2u.toUsize())
            check(dst3[0].deref() == listOf(1, 2, 3))
            check(dst3[1].deref() == listOf(4))
        }
        run {
            val dst4 = run { val repeatElem4 = IoSlice.new(listOf()); MutableList(2) { repeatElem4 } }
            val take4 = chain().take(6u.toUsize())
            check(take4.chunksVectored(dst4) == 2u.toUsize())
            check(dst4[0].deref() == listOf(1, 2, 3))
            check(dst4[1].deref() == listOf(4, 5, 6))
        }
        run {
            val dst5 = run { val repeatElem5 = IoSlice.new(listOf()); MutableList(2) { repeatElem5 } }
            val take5 = chain().take(7u.toUsize())
            check(take5.chunksVectored(dst5) == 2u.toUsize())
            check(dst5[0].deref() == listOf(1, 2, 3))
            check(dst5[1].deref() == listOf(4, 5, 6))
        }
    }
}
