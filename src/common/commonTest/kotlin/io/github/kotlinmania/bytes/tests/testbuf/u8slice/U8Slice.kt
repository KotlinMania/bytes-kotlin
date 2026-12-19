// port-lint: tests tests/test_buf.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testbuf.u8slice

import io.github.kotlinmania.bytes.buf.bufimpl.advance
import io.github.kotlinmania.bytes.buf.bufimpl.chunk
import io.github.kotlinmania.bytes.buf.bufimpl.chunksVectored
import io.github.kotlinmania.bytes.buf.bufimpl.copyToBytes
import io.github.kotlinmania.bytes.buf.bufimpl.copyToSlice
import io.github.kotlinmania.bytes.buf.bufimpl.getF32
import io.github.kotlinmania.bytes.buf.bufimpl.getF32Le
import io.github.kotlinmania.bytes.buf.bufimpl.getF32Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getF64
import io.github.kotlinmania.bytes.buf.bufimpl.getF64Le
import io.github.kotlinmania.bytes.buf.bufimpl.getF64Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getI128
import io.github.kotlinmania.bytes.buf.bufimpl.getI128Le
import io.github.kotlinmania.bytes.buf.bufimpl.getI128Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getI16
import io.github.kotlinmania.bytes.buf.bufimpl.getI16Le
import io.github.kotlinmania.bytes.buf.bufimpl.getI16Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getI32
import io.github.kotlinmania.bytes.buf.bufimpl.getI32Le
import io.github.kotlinmania.bytes.buf.bufimpl.getI32Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getI64
import io.github.kotlinmania.bytes.buf.bufimpl.getI64Le
import io.github.kotlinmania.bytes.buf.bufimpl.getI64Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getI8
import io.github.kotlinmania.bytes.buf.bufimpl.getInt
import io.github.kotlinmania.bytes.buf.bufimpl.getIntLe
import io.github.kotlinmania.bytes.buf.bufimpl.getIntNe
import io.github.kotlinmania.bytes.buf.bufimpl.getU128
import io.github.kotlinmania.bytes.buf.bufimpl.getU128Le
import io.github.kotlinmania.bytes.buf.bufimpl.getU128Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getU16
import io.github.kotlinmania.bytes.buf.bufimpl.getU16Le
import io.github.kotlinmania.bytes.buf.bufimpl.getU16Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getU32
import io.github.kotlinmania.bytes.buf.bufimpl.getU32Le
import io.github.kotlinmania.bytes.buf.bufimpl.getU32Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getU64
import io.github.kotlinmania.bytes.buf.bufimpl.getU64Le
import io.github.kotlinmania.bytes.buf.bufimpl.getU64Ne
import io.github.kotlinmania.bytes.buf.bufimpl.getU8
import io.github.kotlinmania.bytes.buf.bufimpl.getUint
import io.github.kotlinmania.bytes.buf.bufimpl.getUintLe
import io.github.kotlinmania.bytes.buf.bufimpl.getUintNe
import io.github.kotlinmania.bytes.buf.bufimpl.hasRemaining
import io.github.kotlinmania.bytes.buf.bufimpl.remaining
import io.github.kotlinmania.bytes.tests.testbuf.INPUT
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.I128
import io.github.kotlinmania.rustlang.core.U128
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.slice.chunksExactMut
import io.github.kotlinmania.rustlang.core.slice.get
import io.github.kotlinmania.rustlang.core.slice.startsWith
import io.github.kotlinmania.rustlang.core.toUsize

internal fun makeInput(buf: List<UByte>): List<UByte> = buf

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
        var buf = makeInput(INPUT)
        ((object {
            var borrowedSlice: List<UByte>
                get() = buf
                set(newSlice) { buf = newSlice }
        })::borrowedSlice).advance(8u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 8u.toUsize())
        check(buf.hasRemaining())
        val chunk = buf.chunk()
        check(chunk.size.toUsize() <= 64u.toUsize() - 8u.toUsize())
        check(((INPUT).subList(8, (INPUT).size)).startsWith(chunk))
    }

    @kotlin.test.Test
    public fun advanceToEnd() {
        var buf = makeInput(INPUT)
        ((object {
            var borrowedSlice: List<UByte>
                get() = buf
                set(newSlice) { buf = newSlice }
        })::borrowedSlice).advance(64u.toUsize())
        check(buf.remaining() == 0u.toUsize())
        check(!buf.hasRemaining())
        val chunk = buf.chunk()
        check(chunk.isEmpty())
    }

    @kotlin.test.Test
    public fun advancePastEnd() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(INPUT)
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).advance(65u.toUsize())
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
        var buf = makeInput(INPUT)
        val chunk = UByteArray(8) { 0u.toUByte() }
        ((object {
            var borrowedSlice: List<UByte>
                get() = buf
                set(newSlice) { buf = newSlice }
        })::borrowedSlice).copyToSlice(chunk.chunksExactMut((chunk.size + 1).toUsize()).intoRemainder())
        check(buf.remaining() == 64u.toUsize() - 8u.toUsize())
        check(buf.hasRemaining())
        check(chunk.asList() == ((INPUT).subList(0, 8)))
        val chunk1 = buf.chunk()
        check(chunk1.size.toUsize() <= 64u.toUsize() - 8u.toUsize())
        check(((INPUT).subList(8, (INPUT).size)).startsWith(chunk1))
    }

    @kotlin.test.Test
    public fun copyToSliceBig() {
        var buf = makeInput(INPUT)
        val chunk = UByteArray(56) { 0u.toUByte() }
        ((object {
            var borrowedSlice: List<UByte>
                get() = buf
                set(newSlice) { buf = newSlice }
        })::borrowedSlice).copyToSlice(chunk.chunksExactMut((chunk.size + 1).toUsize()).intoRemainder())
        check(buf.remaining() == 64u.toUsize() - 56u.toUsize())
        check(buf.hasRemaining())
        check(chunk.asList() == ((INPUT).subList(0, 56)))
        val chunk1 = buf.chunk()
        check(chunk1.size.toUsize() <= 64u.toUsize() - 56u.toUsize())
        check(((INPUT).subList(56, (INPUT).size)).startsWith(chunk1))
    }

    @kotlin.test.Test
    public fun copyToSliceToEnd() {
        var buf = makeInput(INPUT)
        val chunk = UByteArray(64) { 0u.toUByte() }
        ((object {
            var borrowedSlice: List<UByte>
                get() = buf
                set(newSlice) { buf = newSlice }
        })::borrowedSlice).copyToSlice(chunk.chunksExactMut((chunk.size + 1).toUsize()).intoRemainder())
        check(buf.remaining() == 0u.toUsize())
        check(!buf.hasRemaining())
        check(chunk.asList() == INPUT)
        check(buf.chunk().isEmpty())
    }

    @kotlin.test.Test
    public fun copyToSliceOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(INPUT)
            val chunk = UByteArray(65) { 0u.toUByte() }
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).copyToSlice(chunk.chunksExactMut((chunk.size + 1).toUsize()).intoRemainder())
        })
    }

    @kotlin.test.Test
    public fun copyToBytes() {
        var buf = makeInput(INPUT)
        val chunk =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).copyToBytes(8u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 8u.toUsize())
        check(buf.hasRemaining())
        check(chunk.deref() == ((INPUT).subList(0, 8)))
        val chunk1 = buf.chunk()
        check(chunk1.size.toUsize() <= 64u.toUsize() - 8u.toUsize())
        check(((INPUT).subList(8, (INPUT).size)).startsWith(chunk1))
    }

    @kotlin.test.Test
    public fun copyToBytesBig() {
        var buf = makeInput(INPUT)
        val chunk =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).copyToBytes(56u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 56u.toUsize())
        check(buf.hasRemaining())
        check(chunk.deref() == ((INPUT).subList(0, 56)))
        val chunk1 = buf.chunk()
        check(chunk1.size.toUsize() <= 64u.toUsize() - 56u.toUsize())
        check(((INPUT).subList(56, (INPUT).size)).startsWith(chunk1))
    }

    @kotlin.test.Test
    public fun copyToBytesToEnd() {
        var buf = makeInput(INPUT)
        val chunk =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).copyToBytes(64u.toUsize())
        check(buf.remaining() == 0u.toUsize())
        check(!buf.hasRemaining())
        check(chunk.deref() == INPUT)
        check(buf.chunk().isEmpty())
    }

    @kotlin.test.Test
    public fun copyToBytesOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(INPUT)
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).copyToBytes(65u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getU8() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU8()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UByte>(typeLayoutT = PrimitiveLayouts.U8))
        check(buf.hasRemaining())
        check(value == 0xffu.toUByte())
    }

    @kotlin.test.Test
    public fun getU8Overflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU8()
        })
    }

    @kotlin.test.Test
    public fun getI8() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI8()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Byte>(typeLayoutT = PrimitiveLayouts.I8))
        check(buf.hasRemaining())
        check(value == (0xffu.toUByte()).toByte())
    }

    @kotlin.test.Test
    public fun getI8Overflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI8()
        })
    }

    @kotlin.test.Test
    public fun getU16Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU16()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16))
        check(buf.hasRemaining())
        check(value == 0xff46u.toUShort())
    }

    @kotlin.test.Test
    public fun getU16BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU16()
        })
    }

    @kotlin.test.Test
    public fun getU16Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU16Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UShort>(typeLayoutT = PrimitiveLayouts.U16))
        check(buf.hasRemaining())
        check(value == 0x46ffu.toUShort())
    }

    @kotlin.test.Test
    public fun getU16LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU16Le()
        })
    }

    @kotlin.test.Test
    public fun getU16Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU16Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU16Ne()
        })
    }

    @kotlin.test.Test
    public fun getI16Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI16()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16))
        check(buf.hasRemaining())
        check(value == (0xff46u.toUShort()).toShort())
    }

    @kotlin.test.Test
    public fun getI16BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI16()
        })
    }

    @kotlin.test.Test
    public fun getI16Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI16Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Short>(typeLayoutT = PrimitiveLayouts.I16))
        check(buf.hasRemaining())
        check(value == 0x46ff.toShort())
    }

    @kotlin.test.Test
    public fun getI16LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI16Le()
        })
    }

    @kotlin.test.Test
    public fun getI16Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI16Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI16Ne()
        })
    }

    @kotlin.test.Test
    public fun getU32Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU32()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32))
        check(buf.hasRemaining())
        check(value == 0xff467172u)
    }

    @kotlin.test.Test
    public fun getU32BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU32()
        })
    }

    @kotlin.test.Test
    public fun getU32Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU32Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<UInt>(typeLayoutT = PrimitiveLayouts.U32))
        check(buf.hasRemaining())
        check(value == 0x727146ffu)
    }

    @kotlin.test.Test
    public fun getU32LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU32Le()
        })
    }

    @kotlin.test.Test
    public fun getU32Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU32Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU32Ne()
        })
    }

    @kotlin.test.Test
    public fun getI32Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI32()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32))
        check(buf.hasRemaining())
        check(value == 0xff467172u.toInt())
    }

    @kotlin.test.Test
    public fun getI32BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI32()
        })
    }

    @kotlin.test.Test
    public fun getI32Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI32Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Int>(typeLayoutT = PrimitiveLayouts.I32))
        check(buf.hasRemaining())
        check(value == 0x727146ff)
    }

    @kotlin.test.Test
    public fun getI32LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI32Le()
        })
    }

    @kotlin.test.Test
    public fun getI32Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI32Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI32Ne()
        })
    }

    @kotlin.test.Test
    public fun getU64Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU64()
        check(buf.remaining() == 64u.toUsize() - sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64))
        check(buf.hasRemaining())
        check(value == 0xff4671726a724471uL)
    }

    @kotlin.test.Test
    public fun getU64BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU64()
        })
    }

    @kotlin.test.Test
    public fun getU64Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU64Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<ULong>(typeLayoutT = PrimitiveLayouts.U64))
        check(buf.hasRemaining())
        check(value == 0x7144726a727146ffuL)
    }

    @kotlin.test.Test
    public fun getU64LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU64Le()
        })
    }

    @kotlin.test.Test
    public fun getU64Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU64Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU64Ne()
        })
    }

    @kotlin.test.Test
    public fun getI64Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI64()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64))
        check(buf.hasRemaining())
        check(value == 0xff4671726a724471uL.toLong())
    }

    @kotlin.test.Test
    public fun getI64BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI64()
        })
    }

    @kotlin.test.Test
    public fun getI64Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI64Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Long>(typeLayoutT = PrimitiveLayouts.I64))
        check(buf.hasRemaining())
        check(value == 0x7144726a727146ffL)
    }

    @kotlin.test.Test
    public fun getI64LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI64Le()
        })
    }

    @kotlin.test.Test
    public fun getI64Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI64Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI64Ne()
        })
    }

    @kotlin.test.Test
    public fun getU128Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU128()
        check(buf.remaining() == 64u.toUsize() - sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128))
        check(buf.hasRemaining())
        check(value == U128(0xff4671726a724471uL, 0x5068765463343576uL))
    }

    @kotlin.test.Test
    public fun getU128BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU128()
        })
    }

    @kotlin.test.Test
    public fun getU128Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU128Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<U128>(typeLayoutT = PrimitiveLayouts.U128))
        check(buf.hasRemaining())
        check(value == U128(0x7635346354766850uL, 0x7144726a727146ffuL))
    }

    @kotlin.test.Test
    public fun getU128LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU128Le()
        })
    }

    @kotlin.test.Test
    public fun getU128Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU128Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getU128Ne()
        })
    }

    @kotlin.test.Test
    public fun getI128Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI128()
        check(buf.remaining() == 64u.toUsize() - sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128))
        check(buf.hasRemaining())
        check(value == (U128(0xff4671726a724471uL, 0x5068765463343576uL)).toI128())
    }

    @kotlin.test.Test
    public fun getI128BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI128()
        })
    }

    @kotlin.test.Test
    public fun getI128Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI128Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<I128>(typeLayoutT = PrimitiveLayouts.I128))
        check(buf.hasRemaining())
        check(value == U128(0x7635346354766850uL, 0x7144726a727146ffuL))
    }

    @kotlin.test.Test
    public fun getI128LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI128Le()
        })
    }

    @kotlin.test.Test
    public fun getI128Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI128Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getI128Ne()
        })
    }

    @kotlin.test.Test
    public fun getF32Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF32()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Float>(typeLayoutT = PrimitiveLayouts.F32))
        check(buf.hasRemaining())
        check(value == Float.fromBits(0xff467172u.toInt()))
    }

    @kotlin.test.Test
    public fun getF32BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF32()
        })
    }

    @kotlin.test.Test
    public fun getF32Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF32Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Float>(typeLayoutT = PrimitiveLayouts.F32))
        check(buf.hasRemaining())
        check(value == Float.fromBits(0x727146ffu.toInt()))
    }

    @kotlin.test.Test
    public fun getF32LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF32Le()
        })
    }

    @kotlin.test.Test
    public fun getF32Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF32Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF32Ne()
        })
    }

    @kotlin.test.Test
    public fun getF64Be() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF64()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Double>(typeLayoutT = PrimitiveLayouts.F64))
        check(buf.hasRemaining())
        check(value == Double.fromBits(0xff4671726a724471uL.toLong()))
    }

    @kotlin.test.Test
    public fun getF64BeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF64()
        })
    }

    @kotlin.test.Test
    public fun getF64Le() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF64Le()
        check(buf.remaining() == 64u.toUsize() - sizeOf<Double>(typeLayoutT = PrimitiveLayouts.F64))
        check(buf.hasRemaining())
        check(value == Double.fromBits(0x7144726a727146ffuL.toLong()))
    }

    @kotlin.test.Test
    public fun getF64LeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF64Le()
        })
    }

    @kotlin.test.Test
    public fun getF64Ne() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF64Ne()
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getF64Ne()
        })
    }

    @kotlin.test.Test
    public fun getUintBe() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getUint(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == 0xff4671uL)
    }

    @kotlin.test.Test
    public fun getUintBeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getUint(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getUintLe() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getUintLe(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == 0x7146ffuL)
    }

    @kotlin.test.Test
    public fun getUintLeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getUintLe(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getUintNe() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getUintNe(3u.toUsize())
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getUintNe(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getIntBe() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getInt(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == 0xffffffffffff4671uL.toLong())
    }

    @kotlin.test.Test
    public fun getIntBeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getInt(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getIntLe() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getIntLe(3u.toUsize())
        check(buf.remaining() == 64u.toUsize() - 3u.toUsize())
        check(buf.hasRemaining())
        check(value == 0x7146ffL)
    }

    @kotlin.test.Test
    public fun getIntLeOverflow() {
        kotlin.test.assertFails(block = fun() {
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getIntLe(3u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun getIntNe() {
        var buf = makeInput(INPUT)
        val value =
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getIntNe(3u.toUsize())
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
            var buf = makeInput(listOf())
            ((object {
                var borrowedSlice: List<UByte>
                    get() = buf
                    set(newSlice) { buf = newSlice }
            })::borrowedSlice).getIntNe(3u.toUsize())
        })
    }
}
