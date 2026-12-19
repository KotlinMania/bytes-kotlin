// port-lint: tests tests/test_buf.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testbuf.vecdeque

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.tests.testbuf.INPUT
import io.github.kotlinmania.rustlang.alloc.collections.vecdeque.VecDeque
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.I128
import io.github.kotlinmania.rustlang.core.U128
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.ops.range.Bound
import io.github.kotlinmania.rustlang.core.ops.range.RangeBounds
import io.github.kotlinmania.rustlang.core.slice.chunksExactMut
import io.github.kotlinmania.rustlang.core.slice.get
import io.github.kotlinmania.rustlang.core.slice.splitAt
import io.github.kotlinmania.rustlang.core.slice.startsWith
import io.github.kotlinmania.rustlang.core.toUsize

internal fun makeInput(buf: List<UByte>): Buf<*> {
    val deque = VecDeque.new()
    if (!buf.isEmpty()) {
        // Construct |b|some bytes|a| `VecDeque`
        val mid = buf.size.toUsize() / 2u
        val (a, b) = buf.splitAt(mid)
        deque.reserveExact(buf.size.toUsize() + 1u)
        val extraSpace = deque.capacity() - b.size.toUsize() - 1u
        deque.resize(extraSpace, 0)
        deque.extend(a)
        deque.drain(run { val rEnd: Usize = extraSpace; object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Unbounded(); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        deque.extend(b)
        val (a1, b1) = deque.asSlices()
        check(!a1.isEmpty()) { "could not setup test - attempt to create discontiguous VecDeque failed" }
        check(!b1.isEmpty()) { "could not setup test - attempt to create discontiguous VecDeque failed" }
    }
    return deque
}

public class TestBufTests {
    @kotlin.test.Test
    public fun emptyState() {
        val buf = makeInput(listOf())
        check(buf.remaining() == 0u.toUsize())
        check(!buf.hasRemaining())
        check(buf.chunk().isEmpty())
    }

    @kotlin.test.Test
    public fun freshState() {
        val buf = makeInput(INPUT)
        check(buf.remaining() == 64u.toUsize())
        check(buf.hasRemaining())
        val chunk = buf.chunk()
        check(chunk.size.toUsize() <= 64u)
        check(INPUT.startsWith(chunk))
    }

    @kotlin.test.Test
    public fun advance() {
        val buf = makeInput(INPUT)
        buf.advance(8u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 8u.toUsize())
        check(buf.hasRemaining())
        val chunk = buf.chunk()
        check(chunk.size.toUsize() <= 64u.toUsize() - 8u.toUsize())
        check(((INPUT).subList(8, (INPUT).size)).startsWith(chunk))
    }

    @kotlin.test.Test
    public fun advanceToEnd() {
        val buf = makeInput(INPUT)
        buf.advance(64u.toUsize())
        check(buf.remaining() == 0u.toUsize())
        check(!buf.hasRemaining())
        val chunk = buf.chunk()
        check(chunk.isEmpty())
    }

    @kotlin.test.Test
    public fun advancePastEnd() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(INPUT)
            buf.advance(65u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun chunksVectoredEmpty() {
        val buf = makeInput(listOf())
        val bufs = run { val repeatElem0 = IoSlice.new(listOf()); MutableList(16) { repeatElem0 } }
        val n = buf.chunksVectored(bufs)
        check(n == 0u.toUsize())
        check(bufs.all({ buf1 -> buf1.deref().isEmpty() }))
    }

    @kotlin.test.Test
    public fun chunksVectoredIsComplete() {
        val buf = makeInput(INPUT)
        val bufs = run { val repeatElem1 = IoSlice.new(listOf()); MutableList(16) { repeatElem1 } }
        val n = buf.chunksVectored(bufs)
        check(n > 0u)
        check(n <= 16u)
        val bufsConcat = Vec.from(((bufs).subList(0, n.toIndex())).flatMap({ b -> ArrayDeque((b).deref().toList()) }).toList(), PrimitiveLayouts.U8)
        if (true) {
            check(bufsConcat.asSlice() == INPUT)
        } else {
            check(bufsConcat.len() < INPUT.size.toUsize())
            check(INPUT.startsWith(bufsConcat.asSlice()))
        }
        for (i in n until 16u.toUsize()) {
            check(bufs[i].deref().isEmpty())
        }
    }

    @kotlin.test.Test
    public fun copyToSlice() {
        val buf = makeInput(INPUT)
        val chunk = UByteArray(8) { 0u.toUByte() }
        buf.copyToSlice(chunk.chunksExactMut((chunk.size + 1).toUsize()).intoRemainder())
        check(buf.remaining() == 64u.toUsize() - 8u.toUsize())
        check(buf.hasRemaining())
        check(chunk.asList() == ((INPUT).subList(0, 8)))
        val chunk1 = buf.chunk()
        check(chunk1.size.toUsize() <= 64u.toUsize() - 8u.toUsize())
        check(((INPUT).subList(8, (INPUT).size)).startsWith(chunk1))
    }

    @kotlin.test.Test
    public fun copyToSliceBig() {
        val buf = makeInput(INPUT)
        val chunk = UByteArray(56) { 0u.toUByte() }
        buf.copyToSlice(chunk.chunksExactMut((chunk.size + 1).toUsize()).intoRemainder())
        check(buf.remaining() == 64u.toUsize() - 56u.toUsize())
        check(buf.hasRemaining())
        check(chunk.asList() == ((INPUT).subList(0, 56)))
        val chunk1 = buf.chunk()
        check(chunk1.size.toUsize() <= 64u.toUsize() - 56u.toUsize())
        check(((INPUT).subList(56, (INPUT).size)).startsWith(chunk1))
    }

    @kotlin.test.Test
    public fun copyToSliceToEnd() {
        val buf = makeInput(INPUT)
        val chunk = UByteArray(64) { 0u.toUByte() }
        buf.copyToSlice(chunk.chunksExactMut((chunk.size + 1).toUsize()).intoRemainder())
        check(buf.remaining() == 0u.toUsize())
        check(!buf.hasRemaining())
        check(chunk.asList() == INPUT)
        check(buf.chunk().isEmpty())
    }

    @kotlin.test.Test
    public fun copyToSliceOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(INPUT)
            val chunk = UByteArray(65) { 0u.toUByte() }
            buf.copyToSlice(chunk.chunksExactMut((chunk.size + 1).toUsize()).intoRemainder())
        })
    }

    @kotlin.test.Test
    public fun copyToBytes() {
        val buf = makeInput(INPUT)
        val chunk = buf.copyToBytes(8u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 8u.toUsize())
        check(buf.hasRemaining())
        check(chunk.deref() == ((INPUT).subList(0, 8)))
        val chunk1 = buf.chunk()
        check(chunk1.size.toUsize() <= 64u.toUsize() - 8u.toUsize())
        check(((INPUT).subList(8, (INPUT).size)).startsWith(chunk1))
    }

    @kotlin.test.Test
    public fun copyToBytesBig() {
        val buf = makeInput(INPUT)
        val chunk = buf.copyToBytes(56u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 56u.toUsize())
        check(buf.hasRemaining())
        check(chunk.deref() == ((INPUT).subList(0, 56)))
        val chunk1 = buf.chunk()
        check(chunk1.size.toUsize() <= 64u.toUsize() - 56u.toUsize())
        check(((INPUT).subList(56, (INPUT).size)).startsWith(chunk1))
    }

    @kotlin.test.Test
    public fun copyToBytesToEnd() {
        val buf = makeInput(INPUT)
        val chunk = buf.copyToBytes(64u.toUsize())
        check(buf.remaining() == 0u.toUsize())
        check(!buf.hasRemaining())
        check(chunk.deref() == INPUT)
        check(buf.chunk().isEmpty())
    }

    @kotlin.test.Test
    public fun copyToBytesOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(INPUT)
            buf.copyToBytes(65u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getU8() {
        val buf = makeInput(INPUT)
        val value = buf.getU8()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UByte>(typeLayoutT = PrimitiveLayouts.U8))
        check(buf.hasRemaining())
        check(value == 0xffu.toUByte())
    }

    @kotlin.test.Test
    public fun getU8Overflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU8()
        })
    }

    @kotlin.test.Test
    public fun getI8() {
        val buf = makeInput(INPUT)
        val value = buf.getI8()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Byte>(typeLayoutT = PrimitiveLayouts.I8))
        check(buf.hasRemaining())
        check(value == (0xffu.toUByte()).toByte())
    }

    @kotlin.test.Test
    public fun getI8Overflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI8()
        })
    }

    @kotlin.test.Test
    public fun getU16Be() {
        val buf = makeInput(INPUT)
        val value = buf.getU16()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16))
        check(buf.hasRemaining())
        check(value == 0xff46u.toUShort())
    }

    @kotlin.test.Test
    public fun getU16BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU16()
        })
    }

    @kotlin.test.Test
    public fun getU16Le() {
        val buf = makeInput(INPUT)
        val value = buf.getU16Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16))
        check(buf.hasRemaining())
        check(value == 0x46ffu.toUShort())
    }

    @kotlin.test.Test
    public fun getU16LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU16Le()
        })
    }

    @kotlin.test.Test
    public fun getU16Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getU16Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16))
        check(buf.hasRemaining())
        check(value == if (false) {
            0xff46u.toUShort()
        } else {
            0x46ffu.toUShort()
        })
    }

    @kotlin.test.Test
    public fun getU16NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU16Ne()
        })
    }

    @kotlin.test.Test
    public fun getI16Be() {
        val buf = makeInput(INPUT)
        val value = buf.getI16()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16))
        check(buf.hasRemaining())
        check(value == (0xff46u.toUShort()).toShort())
    }

    @kotlin.test.Test
    public fun getI16BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI16()
        })
    }

    @kotlin.test.Test
    public fun getI16Le() {
        val buf = makeInput(INPUT)
        val value = buf.getI16Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16))
        check(buf.hasRemaining())
        check(value == 0x46ff.toShort())
    }

    @kotlin.test.Test
    public fun getI16LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI16Le()
        })
    }

    @kotlin.test.Test
    public fun getI16Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getI16Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16))
        check(buf.hasRemaining())
        check(value == if (false) {
            (0xff46u.toUShort()).toShort()
        } else {
            0x46ff
        })
    }

    @kotlin.test.Test
    public fun getI16NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI16Ne()
        })
    }

    @kotlin.test.Test
    public fun getU32Be() {
        val buf = makeInput(INPUT)
        val value = buf.getU32()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32))
        check(buf.hasRemaining())
        check(value == 0xff467172u)
    }

    @kotlin.test.Test
    public fun getU32BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU32()
        })
    }

    @kotlin.test.Test
    public fun getU32Le() {
        val buf = makeInput(INPUT)
        val value = buf.getU32Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32))
        check(buf.hasRemaining())
        check(value == 0x727146ffu)
    }

    @kotlin.test.Test
    public fun getU32LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU32Le()
        })
    }

    @kotlin.test.Test
    public fun getU32Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getU32Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32))
        check(buf.hasRemaining())
        check(value == if (false) {
            0xff467172u
        } else {
            0x727146ffu
        })
    }

    @kotlin.test.Test
    public fun getU32NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU32Ne()
        })
    }

    @kotlin.test.Test
    public fun getI32Be() {
        val buf = makeInput(INPUT)
        val value = buf.getI32()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32))
        check(buf.hasRemaining())
        check(value == 0xff467172u.toInt())
    }

    @kotlin.test.Test
    public fun getI32BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI32()
        })
    }

    @kotlin.test.Test
    public fun getI32Le() {
        val buf = makeInput(INPUT)
        val value = buf.getI32Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32))
        check(buf.hasRemaining())
        check(value == 0x727146ff)
    }

    @kotlin.test.Test
    public fun getI32LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI32Le()
        })
    }

    @kotlin.test.Test
    public fun getI32Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getI32Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32))
        check(buf.hasRemaining())
        check(value == if (false) {
            0xff467172u.toInt()
        } else {
            0x727146ff
        })
    }

    @kotlin.test.Test
    public fun getI32NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI32Ne()
        })
    }

    @kotlin.test.Test
    public fun getU64Be() {
        val buf = makeInput(INPUT)
        val value = buf.getU64()
        check(buf.remaining() == 64u.toUsize() - sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64))
        check(buf.hasRemaining())
        check(value == 0xff4671726a724471uL)
    }

    @kotlin.test.Test
    public fun getU64BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU64()
        })
    }

    @kotlin.test.Test
    public fun getU64Le() {
        val buf = makeInput(INPUT)
        val value = buf.getU64Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64))
        check(buf.hasRemaining())
        check(value == 0x7144726a727146ffuL)
    }

    @kotlin.test.Test
    public fun getU64LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU64Le()
        })
    }

    @kotlin.test.Test
    public fun getU64Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getU64Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64))
        check(buf.hasRemaining())
        check(value == if (false) {
            0xff4671726a724471uL
        } else {
            0x7144726a727146ffuL
        })
    }

    @kotlin.test.Test
    public fun getU64NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU64Ne()
        })
    }

    @kotlin.test.Test
    public fun getI64Be() {
        val buf = makeInput(INPUT)
        val value = buf.getI64()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64))
        check(buf.hasRemaining())
        check(value == 0xff4671726a724471uL.toLong())
    }

    @kotlin.test.Test
    public fun getI64BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI64()
        })
    }

    @kotlin.test.Test
    public fun getI64Le() {
        val buf = makeInput(INPUT)
        val value = buf.getI64Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64))
        check(buf.hasRemaining())
        check(value == 0x7144726a727146ffL)
    }

    @kotlin.test.Test
    public fun getI64LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI64Le()
        })
    }

    @kotlin.test.Test
    public fun getI64Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getI64Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64))
        check(buf.hasRemaining())
        check(value == if (false) {
            0xff4671726a724471uL.toLong()
        } else {
            0x7144726a727146ffL
        })
    }

    @kotlin.test.Test
    public fun getI64NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI64Ne()
        })
    }

    @kotlin.test.Test
    public fun getU128Be() {
        val buf = makeInput(INPUT)
        val value = buf.getU128()
        check(buf.remaining() == 64u.toUsize() - sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128))
        check(buf.hasRemaining())
        check(value == U128(0xff4671726a724471uL, 0x5068765463343576uL))
    }

    @kotlin.test.Test
    public fun getU128BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU128()
        })
    }

    @kotlin.test.Test
    public fun getU128Le() {
        val buf = makeInput(INPUT)
        val value = buf.getU128Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128))
        check(buf.hasRemaining())
        check(value == U128(0x7635346354766850uL, 0x7144726a727146ffuL))
    }

    @kotlin.test.Test
    public fun getU128LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU128Le()
        })
    }

    @kotlin.test.Test
    public fun getU128Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getU128Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128))
        check(buf.hasRemaining())
        check(value == if (false) {
            U128(0xff4671726a724471uL, 0x5068765463343576uL)
        } else {
            U128(0x7635346354766850uL, 0x7144726a727146ffuL)
        })
    }

    @kotlin.test.Test
    public fun getU128NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getU128Ne()
        })
    }

    @kotlin.test.Test
    public fun getI128Be() {
        val buf = makeInput(INPUT)
        val value = buf.getI128()
        check(buf.remaining() == 64u.toUsize() - sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128))
        check(buf.hasRemaining())
        check(value == (U128(0xff4671726a724471uL, 0x5068765463343576uL)).toI128())
    }

    @kotlin.test.Test
    public fun getI128BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI128()
        })
    }

    @kotlin.test.Test
    public fun getI128Le() {
        val buf = makeInput(INPUT)
        val value = buf.getI128Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128))
        check(buf.hasRemaining())
        check(value == U128(0x7635346354766850uL, 0x7144726a727146ffuL))
    }

    @kotlin.test.Test
    public fun getI128LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI128Le()
        })
    }

    @kotlin.test.Test
    public fun getI128Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getI128Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128))
        check(buf.hasRemaining())
        check(value == if (false) {
            (U128(0xff4671726a724471uL, 0x5068765463343576uL)).toI128()
        } else {
            I128(0x7635346354766850L, 0x7144726a727146ffuL)
        })
    }

    @kotlin.test.Test
    public fun getI128NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getI128Ne()
        })
    }

    @kotlin.test.Test
    public fun getF32Be() {
        val buf = makeInput(INPUT)
        val value = buf.getF32()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Float>(typeLayoutT = PrimitiveLayouts.F32))
        check(buf.hasRemaining())
        check(value == Float.fromBits(0xff467172u.toInt()))
    }

    @kotlin.test.Test
    public fun getF32BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getF32()
        })
    }

    @kotlin.test.Test
    public fun getF32Le() {
        val buf = makeInput(INPUT)
        val value = buf.getF32Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Float>(typeLayoutT = PrimitiveLayouts.F32))
        check(buf.hasRemaining())
        check(value == Float.fromBits(0x727146ffu.toInt()))
    }

    @kotlin.test.Test
    public fun getF32LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getF32Le()
        })
    }

    @kotlin.test.Test
    public fun getF32Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getF32Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Float>(typeLayoutT = PrimitiveLayouts.F32))
        check(buf.hasRemaining())
        check(value == Float.fromBits((if (false) {
            0xff467172u
        } else {
            0x727146ffu
        }).toInt()))
    }

    @kotlin.test.Test
    public fun getF32NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getF32Ne()
        })
    }

    @kotlin.test.Test
    public fun getF64Be() {
        val buf = makeInput(INPUT)
        val value = buf.getF64()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Double>(typeLayoutT = PrimitiveLayouts.F64))
        check(buf.hasRemaining())
        check(value == Double.fromBits(0xff4671726a724471uL.toLong()))
    }

    @kotlin.test.Test
    public fun getF64BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getF64()
        })
    }

    @kotlin.test.Test
    public fun getF64Le() {
        val buf = makeInput(INPUT)
        val value = buf.getF64Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Double>(typeLayoutT = PrimitiveLayouts.F64))
        check(buf.hasRemaining())
        check(value == Double.fromBits(0x7144726a727146ffuL.toLong()))
    }

    @kotlin.test.Test
    public fun getF64LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getF64Le()
        })
    }

    @kotlin.test.Test
    public fun getF64Ne() {
        val buf = makeInput(INPUT)
        val value = buf.getF64Ne()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Double>(typeLayoutT = PrimitiveLayouts.F64))
        check(buf.hasRemaining())
        check(value == Double.fromBits((if (false) {
            0xff4671726a724471uL
        } else {
            0x7144726a727146ffuL
        }).toLong()))
    }

    @kotlin.test.Test
    public fun getF64NeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getF64Ne()
        })
    }

    @kotlin.test.Test
    public fun getUintBe() {
        val buf = makeInput(INPUT)
        val value = buf.getUint(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == 0xff4671uL)
    }

    @kotlin.test.Test
    public fun getUintBeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getUint(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getUintLe() {
        val buf = makeInput(INPUT)
        val value = buf.getUintLe(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == 0x7146ffuL)
    }

    @kotlin.test.Test
    public fun getUintLeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getUintLe(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getUintNe() {
        val buf = makeInput(INPUT)
        val value = buf.getUintNe(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == if (false) {
            0xff4671uL
        } else {
            0x7146ffuL
        })
    }

    @kotlin.test.Test
    public fun getUintNeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getUintNe(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getIntBe() {
        val buf = makeInput(INPUT)
        val value = buf.getInt(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == 0xffffffffffff4671uL.toLong())
    }

    @kotlin.test.Test
    public fun getIntBeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getInt(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getIntLe() {
        val buf = makeInput(INPUT)
        val value = buf.getIntLe(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == 0x7146ffL)
    }

    @kotlin.test.Test
    public fun getIntLeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getIntLe(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getIntNe() {
        val buf = makeInput(INPUT)
        val value = buf.getIntNe(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == if (false) {
            0xffffffffffff4671uL.toLong()
        } else {
            0x7146ffL
        })
    }

    @kotlin.test.Test
    public fun getIntNeOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = makeInput(listOf())
            buf.getIntNe(3u.toUsize())
        })
    }
}
