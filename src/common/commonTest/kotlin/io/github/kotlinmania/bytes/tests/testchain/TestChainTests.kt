// port-lint: tests tests/test_chain.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testchain

import io.github.kotlinmania.bytes.buf.bufmut.asBufMut
import io.github.kotlinmania.bytes.buf.bufmut.chainMut
import io.github.kotlinmania.bytes.buf.bufmut.putSlice
import io.github.kotlinmania.bytes.buf.bufmut.remainingMut
import io.github.kotlinmania.bytes.buf.chain.advance
import io.github.kotlinmania.bytes.buf.chain.chunksVectored
import io.github.kotlinmania.bytes.buf.chain.copyToBytes
import io.github.kotlinmania.bytes.buf.chain.intoIter
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.ptr.constptr.wrappingOffset
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.chunksExactMut
import io.github.kotlinmania.rustlang.core.slice.copyFromSlice
import io.github.kotlinmania.rustlang.core.toIsize
import io.github.kotlinmania.rustlang.core.toUsize

public class TestChainTests {
    @kotlin.test.Test
    public fun collectTwoBufs() {
        val a = Bytes.from("hello".encodeToByteArray().map { it.toUByte() })
        val b = Bytes.from("world".encodeToByteArray().map { it.toUByte() })
        val res = a.chain(b).copyToBytes(10u.toUsize())
        check(res.deref() == "helloworld".encodeToByteArray().toUByteArray().asList())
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
        val res: Vec<UByte, Global> = Vec.from(a.chain(b).intoIter().toList(), PrimitiveLayouts.U8)
        check(res.asSlice() == "helloworld".encodeToByteArray().toUByteArray().asList())
    }

    @kotlin.test.Test
    public fun vectoredRead() {
        val a = Bytes.from("hello".encodeToByteArray().map { it.toUByte() })
        val b = Bytes.from("world".encodeToByteArray().map { it.toUByte() })
        val buf = a.chain(b)
        run {
            val b1: List<UByte> = mutableListOf()
            val b2: List<UByte> = mutableListOf()
            val b3: List<UByte> = mutableListOf()
            val b4: List<UByte> = mutableListOf()
            val iovecs = mutableListOf(IoSlice.new(b1), IoSlice.new(b2), IoSlice.new(b3), IoSlice.new(b4))
            check(2u.toUsize() == buf.chunksVectored(iovecs))
            check(iovecs[0].deref() == "hello".encodeToByteArray().toUByteArray().asList())
            check(iovecs[1].deref() == "world".encodeToByteArray().toUByteArray().asList())
            check(iovecs[2].deref() == "".encodeToByteArray().toUByteArray().asList())
            check(iovecs[3].deref() == "".encodeToByteArray().toUByteArray().asList())
        }
        buf.advance(2u.toUsize())
        run {
            val b11: List<UByte> = mutableListOf()
            val b21: List<UByte> = mutableListOf()
            val b31: List<UByte> = mutableListOf()
            val b41: List<UByte> = mutableListOf()
            val iovecs1 = mutableListOf(IoSlice.new(b11), IoSlice.new(b21), IoSlice.new(b31), IoSlice.new(b41))
            check(2u.toUsize() == buf.chunksVectored(iovecs1))
            check(iovecs1[0].deref() == "llo".encodeToByteArray().toUByteArray().asList())
            check(iovecs1[1].deref() == "world".encodeToByteArray().toUByteArray().asList())
            check(iovecs1[2].deref() == "".encodeToByteArray().toUByteArray().asList())
            check(iovecs1[3].deref() == "".encodeToByteArray().toUByteArray().asList())
        }
        buf.advance(3u.toUsize())
        run {
            val b12: List<UByte> = mutableListOf()
            val b22: List<UByte> = mutableListOf()
            val b32: List<UByte> = mutableListOf()
            val b42: List<UByte> = mutableListOf()
            val iovecs2 = mutableListOf(IoSlice.new(b12), IoSlice.new(b22), IoSlice.new(b32), IoSlice.new(b42))
            check(1u.toUsize() == buf.chunksVectored(iovecs2))
            check(iovecs2[0].deref() == "world".encodeToByteArray().toUByteArray().asList())
            check(iovecs2[1].deref() == "".encodeToByteArray().toUByteArray().asList())
            check(iovecs2[2].deref() == "".encodeToByteArray().toUByteArray().asList())
            check(iovecs2[3].deref() == "".encodeToByteArray().toUByteArray().asList())
        }
        buf.advance(3u.toUsize())
        run {
            val b13: List<UByte> = mutableListOf()
            val b23: List<UByte> = mutableListOf()
            val b33: List<UByte> = mutableListOf()
            val b43: List<UByte> = mutableListOf()
            val iovecs3 = mutableListOf(IoSlice.new(b13), IoSlice.new(b23), IoSlice.new(b33), IoSlice.new(b43))
            check(1u.toUsize() == buf.chunksVectored(iovecs3))
            check(iovecs3[0].deref() == "ld".encodeToByteArray().toUByteArray().asList())
            check(iovecs3[1].deref() == "".encodeToByteArray().toUByteArray().asList())
            check(iovecs3[2].deref() == "".encodeToByteArray().toUByteArray().asList())
            check(iovecs3[3].deref() == "".encodeToByteArray().toUByteArray().asList())
        }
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
        val chained = Vec.new<UByte>(PrimitiveLayouts.U8).chainMut(Vec.new().asBufMut()).chainMut(Vec.new().asBufMut())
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
            val chain = (ab).chain(cd)
            val a = chain.copyToBytes(1u.toUsize())
            val bc = chain.copyToBytes(2u.toUsize())
            val d = chain.copyToBytes(1u.toUsize())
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
