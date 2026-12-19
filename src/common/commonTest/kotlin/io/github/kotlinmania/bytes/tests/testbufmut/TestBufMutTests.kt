// port-lint: tests tests/test_buf_mut.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testbufmut

import io.github.kotlinmania.bytes.buf.bufimpl.asBuf
import io.github.kotlinmania.bytes.buf.bufmut.BufMut
import io.github.kotlinmania.bytes.buf.bufmut.advanceMut
import io.github.kotlinmania.bytes.buf.bufmut.chunkMut
import io.github.kotlinmania.bytes.buf.bufmut.put
import io.github.kotlinmania.bytes.buf.bufmut.putBytes
import io.github.kotlinmania.bytes.buf.bufmut.putInt
import io.github.kotlinmania.bytes.buf.bufmut.putIntLe
import io.github.kotlinmania.bytes.buf.bufmut.putU16
import io.github.kotlinmania.bytes.buf.bufmut.putU16Le
import io.github.kotlinmania.bytes.buf.bufmut.putU8
import io.github.kotlinmania.bytes.buf.bufmut.remainingMut
import io.github.kotlinmania.bytes.buf.uninitslice.UninitSlice
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.Isize
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.maybeuninit.MaybeUninit
import io.github.kotlinmania.rustlang.core.mem.transmuteWithLayouts
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.slice.chunksExactMut
import io.github.kotlinmania.rustlang.core.slice.copyFromSlice
import io.github.kotlinmania.rustlang.core.slice.splitAt
import io.github.kotlinmania.rustlang.core.toUsize

internal fun <T> doTestSliceSmall(make: (MutableList<UByte>) -> T) where T : BufMut<T> {
    val buf = UByteArray(8) { 88u.toUByte() }
    val slice = make(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
    slice.putBytes(65u.toUByte(), 2u.toUsize())
    slice.putU8(66u.toUByte())
    slice.putSlice("BCC".encodeToByteArray().map { it.toUByte() })
    check(2u.toUsize() == slice.remainingMut())
    check(("AABBCCXX".encodeToByteArray().toUByteArray()).contentEquals(buf))
    val slice1 = make(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
    slice1.putU32(0x61626364u)
    check(4u.toUsize() == slice1.remainingMut())
    check(("abcdCCXX".encodeToByteArray().toUByteArray()).contentEquals(buf))
    val slice2 = make(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
    slice2.putU32Le(0x30313233u)
    check(4u.toUsize() == slice2.remainingMut())
    check(("3210CCXX".encodeToByteArray().toUByteArray()).contentEquals(buf))
}

internal fun <T> doTestSliceLarge(make: (MutableList<UByte>) -> T) where T : BufMut<T> {
    val LEN: Usize = 100u.toUsize()
    val FILL: UByteArray = UByteArray(LEN.toIndex()) { 89u.toUByte() }
    val test =
        { fill: (T, Usize) -> Unit ->
            for (bufLen in 0u.toUsize() until LEN) {
                val buf = UByteArray(LEN.toIndex()) { 88u.toUByte() }
                for (fillLen in 0u.toUsize()..bufLen) {
                    val slice = run { val subSlice0 = buf.slice(0 until bufLen.toIndex()).toMutableList(); try { make(subSlice0) } finally { for (subIdx0 in subSlice0.indices) buf[subIdx0] = subSlice0[subIdx0] } }
                    fill(slice, fillLen)
                    check(bufLen - fillLen == slice.remainingMut())
                    val (head, tail) = buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder().splitAt(fillLen)
                    check(((FILL).sliceArray(0 until fillLen.toIndex())).asList() == head)
                    check(tail.all({ b -> b == 88u.toUByte() }))
                }
            }
        }
    test({ slice, fillLen -> slice.putSlice(((FILL).sliceArray(0 until fillLen.toIndex())).asList()) })
    test({ slice, fillLen -> slice.putBytes(FILL[0], fillLen) })
}

internal fun <T> doTestSlicePutSlicePanics(make: (MutableList<UByte>) -> T) where T : BufMut<T> {
    val buf = UByteArray(4) { 88u.toUByte() }
    val slice = make(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
    slice.putSlice("12345".encodeToByteArray().map { it.toUByte() })
}

internal fun <T> doTestSlicePutBytesPanics(make: (MutableList<UByte>) -> T) where T : BufMut<T> {
    val buf = UByteArray(4) { 88u.toUByte() }
    val slice = make(buf.chunksExactMut((buf.size + 1).toUsize()).intoRemainder())
    slice.putBytes(49u.toUByte(), 5u.toUsize())
}

internal fun makeMaybeUninitSlice(slice: MutableList<UByte>): MutableList<MaybeUninit<UByte>> {
    // SAFETY: [u8] has the same layout as [MaybeUninit<u8>].
    return transmuteWithLayouts<MutableList<UByte>, MutableList<MaybeUninit<UByte>>>(slice, NativeHandleTypeLayout<MutableList<UByte>>(), NativeHandleTypeLayout<MutableList<MaybeUninit<UByte>>>())
}

public class TestBufMutTests {
    @kotlin.test.Test
    public fun testVecAsMutBuf() {
        val buf = Vec.withCapacity<UByte>(64u.toUsize(), PrimitiveLayouts.U8)
        check(buf.remainingMut() == Isize.MAX_VALUE.toUsize())
        check(buf.chunkMut().len() >= 64u)
        buf.put("zomg".encodeToByteArray().toUByteArray())
        check(buf.asSlice() == ("zomg".encodeToByteArray().toUByteArray()).asList())
        check(buf.remainingMut() == Isize.MAX_VALUE.toUsize() - 4u)
        check(buf.capacity() == 64u.toUsize())
        for (ignored in 0 until 16) {
            buf.put("zomg".encodeToByteArray().toUByteArray())
        }
        check(buf.len() == 68u.toUsize())
    }

    @kotlin.test.Test
    public fun testVecPutBytes() {
        val buf = Vec.new()
        buf.push(17)
        buf.putBytes(19, 2u.toUsize())
        check(listOf(17, 19, 19) == (buf).asSlice())
    }

    @kotlin.test.Test
    public fun testPutU8() {
        val buf = Vec.withCapacity<UByte>(8u.toUsize(), PrimitiveLayouts.U8)
        buf.putU8(33u.toUByte())
        check("!".encodeToByteArray().map { it.toUByte() } == (buf).asSlice())
    }

    @kotlin.test.Test
    public fun testPutU16() {
        val buf = Vec.withCapacity<UByte>(8u.toUsize(), PrimitiveLayouts.U8)
        buf.putU16(8532u.toUShort())
        check("!T".encodeToByteArray().map { it.toUByte() } == (buf).asSlice())
        buf.clear()
        buf.putU16Le(8532u.toUShort())
        check("T!".encodeToByteArray().map { it.toUByte() } == (buf).asSlice())
    }

    @kotlin.test.Test
    public fun testPutInt() {
        val buf = Vec.withCapacity<UByte>(8u.toUsize(), PrimitiveLayouts.U8)
        buf.putInt(0x1020304050607080L, 3u.toUsize())
        check(ubyteArrayOf(96u.toUByte(), 112u.toUByte(), 128u.toUByte()).asList() == (buf).asSlice())
    }

    @kotlin.test.Test
    public fun testPutIntNbytesOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = Vec.withCapacity(8u.toUsize())
            buf.putInt(0x1020304050607080L, 9u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun testPutIntLe() {
        val buf = Vec.withCapacity<UByte>(8u.toUsize(), PrimitiveLayouts.U8)
        buf.putIntLe(0x1020304050607080L, 3u.toUsize())
        check(ubyteArrayOf(128u.toUByte(), 112u.toUByte(), 96u.toUByte()).asList() == (buf).asSlice())
    }

    @kotlin.test.Test
    public fun testPutIntLeNbytesOverflow() {
        kotlin.test.assertFails(block = fun() {
            val buf = Vec.withCapacity(8u.toUsize())
            buf.putIntLe(0x1020304050607080L, 9u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun testVecAdvanceMut() {
        val panic = kotlin.test.assertFails(block = fun() {
            // Verify fix for #354
            val buf = Vec.withCapacity(8u.toUsize())
            run {
                buf.advanceMut(12u.toUsize())
            }
        })
        kotlin.test.assertTrue(panic.message?.contains("advance out of bounds: the len is 8 but advancing by 12") == true)
    }

    @kotlin.test.Test
    public fun testClone() {
        val buf = BytesMut.withCapacity(100u.toUsize())
        buf.writeStr("this is a test")
        val buf2 = buf.clone()
        buf.writeStr(" of our emergency broadcast system")
        check(buf != buf2)
    }

    @kotlin.test.Test
    public fun testSliceBufMutSmall() {
        doTestSliceSmall({ x: MutableList<UByte> ->
            x
        })
    }

    @kotlin.test.Test
    public fun testSliceBufMutLarge() {
        doTestSliceLarge({ x: MutableList<UByte> ->
            x
        })
    }

    @kotlin.test.Test
    public fun testSliceBufMutPutSliceOverflow() {
        kotlin.test.assertFails(block = fun() {
            doTestSlicePutSlicePanics({ x: MutableList<UByte> ->
                x
            })
        })
    }

    @kotlin.test.Test
    public fun testSliceBufMutPutBytesOverflow() {
        kotlin.test.assertFails(block = fun() {
            doTestSlicePutBytesPanics({ x: MutableList<UByte> ->
                x
            })
        })
    }

    @kotlin.test.Test
    public fun testMaybeUninitBufMutSmall() {
        doTestSliceSmall(::makeMaybeUninitSlice)
    }

    @kotlin.test.Test
    public fun testMaybeUninitBufMutLarge() {
        doTestSliceLarge(::makeMaybeUninitSlice)
    }

    @kotlin.test.Test
    public fun testMaybeUninitBufMutPutSliceOverflow() {
        kotlin.test.assertFails(block = fun() {
            doTestSlicePutSlicePanics(::makeMaybeUninitSlice)
        })
    }

    @kotlin.test.Test
    public fun testMaybeUninitBufMutPutBytesOverflow() {
        kotlin.test.assertFails(block = fun() {
            doTestSlicePutBytesPanics(::makeMaybeUninitSlice)
        })
    }

    // This is intentional.
    @kotlin.test.Test
    public fun testDerefBufmutForwards() {
        TestDerefBufmutForwardsScope.run()
    }

    @kotlin.test.Test
    public fun writeBytePanicsIfOutOfBounds() {
        kotlin.test.assertFails(block = fun() {
            val data = ubyteArrayOf(98u.toUByte(), 97u.toUByte(), 114u.toUByte())
            val slice = withStackFrame { callFrame -> val subSlice0 = callFrame.allocMutPtr(data); try { UninitSlice.fromRawPartsMut(subSlice0, 3u.toUsize()) } finally { for (subIdx0 in data.indices) data[subIdx0] = PrimitiveLayouts.U8.readNative(subSlice0.rawAddress + subIdx0 * PrimitiveLayouts.U8.strideBytes) } }
            slice.writeByte(4u.toUsize(), 102u.toUByte())
        })
    }

    @kotlin.test.Test
    public fun copyFromSlicePanicsIfDifferentLength1() {
        kotlin.test.assertFails(block = fun() {
            val data = ubyteArrayOf(98u.toUByte(), 97u.toUByte(), 114u.toUByte())
            val slice = withStackFrame { callFrame -> val subSlice0 = callFrame.allocMutPtr(data); try { UninitSlice.fromRawPartsMut(subSlice0, 3u.toUsize()) } finally { for (subIdx0 in data.indices) data[subIdx0] = PrimitiveLayouts.U8.readNative(subSlice0.rawAddress + subIdx0 * PrimitiveLayouts.U8.strideBytes) } }
            slice.copyFromSlice("a".encodeToByteArray().map { it.toUByte() })
        })
    }

    @kotlin.test.Test
    public fun copyFromSlicePanicsIfDifferentLength2() {
        kotlin.test.assertFails(block = fun() {
            val data = ubyteArrayOf(98u.toUByte(), 97u.toUByte(), 114u.toUByte())
            val slice = withStackFrame { callFrame -> val subSlice0 = callFrame.allocMutPtr(data); try { UninitSlice.fromRawPartsMut(subSlice0, 3u.toUsize()) } finally { for (subIdx0 in data.indices) data[subIdx0] = PrimitiveLayouts.U8.readNative(subSlice0.rawAddress + subIdx0 * PrimitiveLayouts.U8.strideBytes) } }
            slice.copyFromSlice("abcd".encodeToByteArray().map { it.toUByte() })
        })
    }

    /**
     * Test if with zero capacity BytesMut does not infinitely recurse in put from Buf
     */
    @kotlin.test.Test
    public fun testBytesMutReuse() {
        val buf = BytesMut.new()
        buf.put((emptyList<UByte>()).asBuf())
        val buf1 = BytesMut.new()
        buf1.put((((ubyteArrayOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte()) as Any?) as List<UByte>)).asBuf())
    }
}

private object TestDerefBufmutForwardsScope {
    public open class Special : BufMut<Special> {
        public override fun remainingMut(): Usize {
            error("remaining_mut")
        }

        public override fun chunkMut(): UninitSlice {
            error("chunk_mut")
        }

        public override fun advanceMut(cnt: Usize) {
            error("advance")
        }

        public override fun putU8(n: UByte) {
            // specialized!
        }

        public companion object {
            public val TYPE_LAYOUT: StructTypeLayout<Special> =
                StructTypeLayout(
                    StructLayout.compute(
                        name = "Special",
                        fields = emptyList(),
                        repr = ReprKind.RUST,
                    ),
                    { addr ->
                        Special()
                    },
                    { addr, value ->
                    },
                )

            public fun typeLayout(): StructTypeLayout<Special> = TYPE_LAYOUT
        }
    }

    internal fun run() {
        // these should all use the specialized method
        Special().putU8(120u.toUByte())
        (((Special() as Any?) as BufMut<*>)).putU8(120u.toUByte())
        (((Special() as Any?) as BufMut<*>)).putU8(120u.toUByte())
        Special().putU8(120u.toUByte())
    }
}
