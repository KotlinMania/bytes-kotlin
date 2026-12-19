// port-lint: tests tests/test_chain.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testchain.common

import io.github.kotlinmania.bytes.buf.bufmut.chainMut
import io.github.kotlinmania.bytes.buf.bufmut.putSlice
import io.github.kotlinmania.bytes.buf.bufmut.remainingMut
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.ptr.constptr.wrappingOffset
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.chunksExactMut
import io.github.kotlinmania.rustlang.core.slice.copyFromSlice
import io.github.kotlinmania.rustlang.core.toIsize
import io.github.kotlinmania.rustlang.core.toUsize

public class TestChainCommonTests {
    @kotlin.test.Test
    public fun collectTwoBufs() {
        val a = Bytes.from("hello".encodeToByteArray().map { it.toUByte() })
        val b = Bytes.from("world".encodeToByteArray().map { it.toUByte() })
        val res = (a.deref() + b).copyToBytes(10)
        check(res == "helloworld".encodeToByteArray().toUByteArray().asList())
    }

    @kotlin.test.Test
    public fun writingChained() {
        val a = UByteArray(64) { 0u.toUByte() }
        val b = UByteArray(64) { 0u.toUByte() }
        run {
            val buf = (a.chunksExactMut((a.size + 1).toUsize()).intoRemainder()).chainMut(b.chunksExactMut((b.size + 1).toUsize()).intoRemainder())
            for (at in 0u until 128u) {
                val i = at.toUByte()
                buf.putU8(i)
            }
        }
        for (i1 in 0 until 64) {
            val expect = i1.toUByte()
            check(expect == a[i1])
            check((expect + 64u.toUByte()).toUByte() == b[i1])
        }
    }

    @kotlin.test.Test
    public fun iteratingTwoBufs() {
        val a = Bytes.from("hello".encodeToByteArray().map { it.toUByte() })
        val b = Bytes.from("world".encodeToByteArray().map { it.toUByte() })
        val res: Vec<UByte, Global> =
            Vec.from(ArrayDeque(((a
                .deref()) + b)).toList(), PrimitiveLayouts.U8)
        check(res.asSlice() == "helloworld".encodeToByteArray().toUByteArray().asList())
    }

    @kotlin.test.Test
    public fun chainGrowingBuffer() {
        val buff = UByteArray(10) { 32u.toUByte() }
        val vec = Vec.from(("wassup".encodeToByteArray().toUByteArray()).toList(), PrimitiveLayouts.U8)
        val chained = (buff.chunksExactMut((buff.size + 1).toUsize()).intoRemainder()).chainMut(vec).chainMut(Vec.new())
        // Required for potential overflow because remainingMut for Vec is isize.Max - vec.len(), but for chainMut is usize.Max
        chained.putSlice("hey there123123".encodeToByteArray().toUByteArray())
        check((buff).contentEquals("hey there1".encodeToByteArray().toUByteArray()))
        check(vec.asSlice() == ("wassup23123".encodeToByteArray().toUByteArray()).asList())
    }

    @kotlin.test.Test
    public fun chainOverflowRemainingMut() {
        val chained = Vec.new<UByte>(PrimitiveLayouts.U8).chainMut(Vec.new()).chainMut(Vec.new())
        check(chained.remainingMut() == Usize.MAX_VALUE)
        chained.putSlice(List(256) { 0u.toUByte() })
        check(chained.remainingMut() == Usize.MAX_VALUE)
    }

    @kotlin.test.Test
    public fun chainGetBytes() {
        withStackFrame { stackFrame ->
            val ab = Bytes.copyFromSlice("ab".encodeToByteArray().map { it.toUByte() })
            val cd = Bytes.copyFromSlice("cd".encodeToByteArray().map { it.toUByte() })
            val abPtr = stackFrame.allocPtr(ab.deref())
            val cdPtr = stackFrame.allocPtr(cd.deref())
            val chain = ((ab).deref() + cd)
            val a = chain.copyToBytes(1)
            val bc = chain.copyToBytes(2)
            val d = chain.copyToBytes(1)
            check(Bytes.copyFromSlice("a".encodeToByteArray().map { it.toUByte() }) == a)
            check(Bytes.copyFromSlice("bc".encodeToByteArray().map { it.toUByte() }) == bc)
            check(Bytes.copyFromSlice("d".encodeToByteArray().map { it.toUByte() }) == d)
            // assert `getBytes` did not allocate
            check(abPtr == a.deref().asPtr())
            // assert `getBytes` did not allocate
            check(cdPtr.wrappingOffset(1.toIsize(), PrimitiveLayouts.U8) == d.deref().asPtr())
        }
    }
}
