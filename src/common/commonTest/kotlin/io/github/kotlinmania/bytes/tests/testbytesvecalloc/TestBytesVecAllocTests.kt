// port-lint: tests tests/test_bytes_vec_alloc.rs
package io.github.kotlinmania.bytes.tests.testbytesvecalloc

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.alloc.global.GlobalAlloc
import io.github.kotlinmania.rustlang.core.alloc.layout.Layout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.ptr.MutPtr
import io.github.kotlinmania.rustlang.core.ptr.mutptr.cast
import io.github.kotlinmania.rustlang.core.ptr.mutptr.wrappingAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicPtr
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.compareExchange
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.rustlang.core.toUsize
import io.github.kotlinmania.rustlang.std.alloc.System

public val LEDGER_LENGTH: Usize = 1024u.toUsize() * 1024u.toUsize()

public val LEDGER: Ledger = Ledger.new()

public open class Ledger internal constructor(
    allocTableCtorArg: List<Pair<AtomicPtr, AtomicUsize>>,
) : GlobalAlloc {
    public var allocTable: List<Pair<AtomicPtr, AtomicUsize>> = allocTableCtorArg
        internal set

    /**
     * Iterate over our table until we find an open entry, then insert into said entry
     */
    public open fun insert(ptr: MutPtr, size: Usize) {
        for ((entryPtr, entrySize) in ArrayDeque(this.allocTable)) {
            // SeqCst is good enough here, we don't care about perf, i just want to be correct!
            if (entryPtr.compareExchange(MutPtr(0L), ptr, Ordering.SeqCst, Ordering.SeqCst).isOk()) {
                entrySize.store(size, Ordering.SeqCst)
                return
            }
        }
        error("Ledger ran out of space.")
    }

    public open fun remove(ptr: MutPtr): Usize {
        for ((entryPtr, entrySize) in ArrayDeque(this.allocTable)) {
            // set the value to be something that will never try and be deallocated, so that we
            // don't have any chance of a race condition
            //
            // dont worry, LEDGER_LENGTH is really long to compensate for us not reclaiming space
            if (entryPtr.compareExchange(ptr, invalidPtr(Usize.MAX_VALUE), Ordering.SeqCst, Ordering.SeqCst).isOk()) {
                return entrySize.load(Ordering.SeqCst)
            }
        }
        error("Couldn't find a matching entry for $ptr")
    }

    public open fun alloc(layout: Layout): MutPtr {
        val size = layout.size()
        val ptr = System().alloc(layout)
        this.insert(ptr, size)
        return ptr
    }

    public override fun dealloc(ptr: MutPtr, layout: Layout) {
        val origSize = this.remove(ptr)
        if (origSize != layout.size()) {
            error("bad dealloc: alloc size was $origSize, dealloc size is ${layout.size()}")
        } else {
            System().dealloc(ptr, layout)
        }
    }

    public companion object {
        public operator fun invoke(
            allocTable: List<Pair<AtomicPtr, AtomicUsize>>,
        ): Ledger = Ledger(
            allocTableCtorArg = allocTable,
        )

        public fun new(): Ledger {
            val ELEM: Pair<AtomicPtr, AtomicUsize> = Pair(AtomicPtr.new(MutPtr(0L)), AtomicUsize.new(0u.toUsize()))
            val allocTable = List(LEDGER_LENGTH.toIndex()) { ELEM }
            return Ledger(allocTable = allocTable)
        }
    }
}

/**
 * Returns a dangling pointer with the given address. This is used to store
 * integer data in pointer fields.
 */
internal fun invalidPtr(addr: Usize): MutPtr {
    val ptr = MutPtr(0L).wrappingAdd(addr, PrimitiveLayouts.U8)
    check(ptr.rawAddress.toUsize() == addr)
    return ptr.cast()
}

public class TestBytesVecAllocTests {
    @kotlin.test.Test
    public fun testBytesAdvance() {
        val bytes = Bytes.from((Vec.from(listOf(10u.toUByte(), 20u.toUByte(), 30u.toUByte()), PrimitiveLayouts.U8)).asSlice())
        bytes.advance(1u.toUsize())
        drop(bytes)
    }

    @kotlin.test.Test
    public fun testBytesTruncate() {
        val bytes = Bytes.from((Vec.from(listOf(10u.toUByte(), 20u.toUByte(), 30u.toUByte()), PrimitiveLayouts.U8)).asSlice())
        bytes.truncate(2u.toUsize())
        drop(bytes)
    }

    @kotlin.test.Test
    public fun testBytesTruncateAndAdvance() {
        val bytes = Bytes.from((Vec.from(listOf(10u.toUByte(), 20u.toUByte(), 30u.toUByte()), PrimitiveLayouts.U8)).asSlice())
        bytes.truncate(2u.toUsize())
        bytes.advance(1u.toUsize())
        drop(bytes)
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
}
