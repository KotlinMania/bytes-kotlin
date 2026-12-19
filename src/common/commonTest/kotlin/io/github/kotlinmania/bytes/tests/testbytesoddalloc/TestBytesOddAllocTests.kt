// port-lint: tests tests/test_bytes_odd_alloc.rs
package io.github.kotlinmania.bytes.tests.testbytesoddalloc

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytes.fromBytesMut
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.alloc.global.GlobalAlloc
import io.github.kotlinmania.rustlang.core.alloc.layout.Layout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.mutptr.isNull
import io.github.kotlinmania.rustlang.core.ptr.mutptr.offset
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.toIsize
import io.github.kotlinmania.rustlang.core.toUsize
import io.github.kotlinmania.rustlang.std.alloc.System
import io.github.kotlinmania.rustlang.std.process.abort

// Test using `Bytes` with an allocator that hands out "odd" pointers for
// vectors (pointers where the LSB is set).

public val ODD: Odd = Odd()

public open class Odd : GlobalAlloc {
    public open fun alloc(layout: Layout): MutPtr {
        return if (layout.align() == 1u.toUsize() && layout.size() > 0u) {
            // Allocate slightly bigger so that we can offset the pointer by 1
            val size = layout.size() + 1u
            val newLayout =
                run {
                    val matchVal = Layout.fromSizeAlign(size, 1u.toUsize())
                    when (matchVal) { is Result.Ok<*, *> -> {
                        val layout1 = matchVal.okValue()
                        layout1
                    }; is Result.Err<*, *> -> {
                        val err = matchVal.errValue()
                        return MutPtr(0L)
                    } }
                }
            val ptr = System().alloc(newLayout)
            if (!ptr.isNull()) {
                ptr.offset(1.toIsize(), PrimitiveLayouts.U8)
            } else {
                ptr
            }
        } else {
            System().alloc(layout)
        }
    }

    public override fun dealloc(ptr: MutPtr, layout: Layout) {
        if (layout.align() == 1u.toUsize() && layout.size() > 0u) {
            val size = layout.size() + 1u
            val newLayout =
                run {
                    val matchVal = Layout.fromSizeAlign(size, 1u.toUsize())
                    when (matchVal) { is Result.Ok<*, *> -> {
                        val layout1 = matchVal.okValue()
                        layout1
                    }; is Result.Err<*, *> -> {
                        val err = matchVal.errValue()
                        abort()
                    } }
                }
            System().dealloc(ptr.offset(-1.toIsize(), PrimitiveLayouts.U8), newLayout)
        } else {
            System().dealloc(ptr, layout)
        }
    }

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Odd> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Odd",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Odd()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<Odd> = TYPE_LAYOUT
    }
}

public class TestBytesOddAllocTests {
    @kotlin.test.Test
    public fun sanityCheckOddAllocator() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        val p = vec.asPtr().rawAddress.toUsize()
        check(p and 0x1u == 0x1u.toUsize()) { ("0b" + p.toULong().toString(2)) }
    }

    @kotlin.test.Test
    public fun testBytesFromVecDrop() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        Bytes.from(vec.asSlice())
    }

    @kotlin.test.Test
    public fun testBytesCloneDrop() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        val b1 = Bytes.from(vec.asSlice())
        b1.clone()
    }

    @kotlin.test.Test
    public fun testBytesIntoVec() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        // Test cases where kind == KIND_VEC
        val b1 = Bytes.from(vec.clone().asSlice())
        check(Vec.from(b1, PrimitiveLayouts.U8) == vec)
        // Test cases where kind == KIND_ARC, refCnt == 1
        val b11 = Bytes.from(vec.clone().asSlice())
        drop(b11.clone())
        check(Vec.from(b11, PrimitiveLayouts.U8) == vec)
        // Test cases where kind == KIND_ARC, refCnt == 2
        val b12 = Bytes.from(vec.clone().asSlice())
        val b2 = b12.clone()
        check(Vec.from(b12, PrimitiveLayouts.U8) == vec)
        // Test cases where vtable = SHARED_VTABLE, kind == KIND_ARC, refCnt == 1
        check(Vec.from(b2, PrimitiveLayouts.U8) == vec)
        // Test cases where offset != 0
        val b13 = Bytes.from(vec.clone().asSlice())
        val b21 = b13.splitOff(20u.toUsize())
        check(Vec.from(b21, PrimitiveLayouts.U8).asSlice() == ((vec).asSlice().subList(20, (vec).len().toIndex())))
        check(Vec.from(b13, PrimitiveLayouts.U8).asSlice() == ((vec).asSlice().subList(0, 20)))
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesVec() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        // Test case where kind == KIND_VEC
        val b1 = Bytes.from(vec.clone().asSlice())
        val b1m = fromBytesMut(b1)
        check(b1m.deref() == vec.asSlice())
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesArc1() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        // Test case where kind == KIND_ARC, refCnt == 1
        val b1 = Bytes.from(vec.clone().asSlice())
        drop(b1.clone())
        val b1m = fromBytesMut(b1)
        check(b1m.deref() == vec.asSlice())
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesArc2() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        // Test case where kind == KIND_ARC, refCnt == 2
        val b1 = Bytes.from(vec.clone().asSlice())
        val b2 = b1.clone()
        val b1m = fromBytesMut(b1)
        check(b1m.deref() == vec.asSlice())
        // Test case where vtable = SHARED_VTABLE, kind == KIND_ARC, refCnt == 1
        val b2m = fromBytesMut(b2)
        check(b2m.deref() == vec.asSlice())
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesArcOffset() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        // Test case where offset != 0
        val b1 = Bytes.from(vec.clone().asSlice())
        val b2 = b1.splitOff(20u.toUsize())
        val b1m = fromBytesMut(b1)
        val b2m = fromBytesMut(b2)
        check(b2m.deref() == ((vec).asSlice().subList(20, (vec).len().toIndex())))
        check(b1m.deref() == ((vec).asSlice().subList(0, 20)))
    }
}
