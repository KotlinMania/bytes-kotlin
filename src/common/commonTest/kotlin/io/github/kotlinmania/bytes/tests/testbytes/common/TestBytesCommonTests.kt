// port-lint: tests tests/test_bytes.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testbytes.common

import io.github.kotlinmania.bytes.buf.bufimpl.asBuf
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytes.fromBytesMut
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.bytes.bytesmut.fromBytes
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.convert.AsRef
import io.github.kotlinmania.rustlang.core.iter.sources.fromfn.fromFn
import io.github.kotlinmania.rustlang.core.iter.sources.repeat.repeat
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.constPtrFromRustCast
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.mem.sizeOf
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.ops.range.Bound
import io.github.kotlinmania.rustlang.core.ops.range.RangeBounds
import io.github.kotlinmania.rustlang.core.panic.unwindsafe.AssertUnwindSafe
import io.github.kotlinmania.rustlang.core.ptr.constptr.add
import io.github.kotlinmania.rustlang.core.ptr.constptr.wrappingAdd
import io.github.kotlinmania.rustlang.core.ptr.mutptr.offset
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asMutPtr
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.copyFromSlice
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.toIsize
import io.github.kotlinmania.rustlang.core.toUsize

public val LONG: List<UByte> = "mary had a little lamb, little lamb, little lamb".encodeToByteArray().map { it.toUByte() }

public val SHORT: List<UByte> = "hello world".encodeToByteArray().map { it.toUByte() }

internal fun <T> isSync() {}

internal fun <T> isSend() {}

internal fun testSliceRef(bytes: Bytes, start: Usize, end: Usize, expected: List<UByte>) {
    val slice = (((bytes.asRef()).subList(start.toIndex(), end.toIndex())))
    val sub = bytes.sliceRef(slice)
    check(sub.deref() == expected)
}

public open class SharedAtomicCounter(
    public var value: AtomicUsize,
) {
    public var field0: AtomicUsize
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): SharedAtomicCounter = SharedAtomicCounter(value)

    public open fun increment() {
        this.value.fetchAdd(1u.toUsize(), Ordering.AcqRel)
    }

    public open fun get(): Usize = this.value.load(Ordering.Acquire)

    public companion object {
        public fun new(): SharedAtomicCounter = SharedAtomicCounter(AtomicUsize.new(0u.toUsize()))
    }
}

public open class OwnedTester(
    public var buf: UByteArray,
    public var dropCount: SharedAtomicCounter,
    public var panicAsRef: Boolean,
    public val l: Usize = buf.size.toUsize(),
) : AsRef<List<UByte>>,
    AutoCloseable {
    public open fun clone(): OwnedTester = OwnedTester(buf.copyOf(), dropCount.clone(), panicAsRef)

    override fun close() {
        this.drop()
    }

    public override fun asRef(): List<UByte> {
        if (this.panicAsRef) {
            error("test-triggered panic in `AsRef<[u8]> for OwnedTester`")
        }
        return this.buf.asList()
    }

    public open fun drop() {
        this.dropCount.increment()
    }

    public companion object {
        public fun new(buf: UByteArray, dropCount: SharedAtomicCounter, l: Usize = buf.size.toUsize()): OwnedTester = OwnedTester(buf = buf, dropCount = dropCount, panicAsRef = false)
    }
}

public class TestBytesCommonTests {
    @kotlin.test.Test
    public fun testBounds() {
        isSync<Bytes>()
        isSync<BytesMut>()
        isSend<Bytes>()
        isSend<BytesMut>()
    }

    @kotlin.test.Test
    public fun testLayout() {
        check(sizeOf<Bytes>(typeLayoutT = NativeHandleTypeLayout<Bytes>()) == sizeOf<Usize>(typeLayoutT = PrimitiveLayouts.USIZE) * 4u)
        check(sizeOf<BytesMut>(typeLayoutT = NativeHandleTypeLayout<BytesMut>()) == sizeOf<Usize>(typeLayoutT = PrimitiveLayouts.USIZE) * 4u)
        check(sizeOf<Bytes>(typeLayoutT = NativeHandleTypeLayout<Bytes>()) == sizeOf<Bytes?>(typeLayoutT = NativeHandleTypeLayout<Bytes?>()))
        check(sizeOf<BytesMut>(typeLayoutT = NativeHandleTypeLayout<BytesMut>()) == sizeOf<BytesMut?>(typeLayoutT = NativeHandleTypeLayout<BytesMut?>()))
    }

    @kotlin.test.Test
    public fun fromSlice() {
        val a = Bytes.from("abcdefgh".encodeToByteArray().map { it.toUByte() })
        check(a.deref() == "abcdefgh".encodeToByteArray().toUByteArray().asList())
        check(a.deref() == "abcdefgh".encodeToByteArray().toUByteArray().asList())
        check(a.deref() == Vec.from("abcdefgh".encodeToByteArray().toUByteArray().asList(), PrimitiveLayouts.U8).asSlice())
        check("abcdefgh".encodeToByteArray().toUByteArray().asList() == a.deref())
        check("abcdefgh".encodeToByteArray().toUByteArray().asList() == a.deref())
        check(Vec.from("abcdefgh".encodeToByteArray().toUByteArray().asList(), PrimitiveLayouts.U8).asSlice() == a.deref())
        val a1 = BytesMut.from("abcdefgh".encodeToByteArray().map { it.toUByte() })
        check(a1.deref() == "abcdefgh".encodeToByteArray().toUByteArray().asList())
        check(a1.deref() == "abcdefgh".encodeToByteArray().toUByteArray().asList())
        check(a1.deref() == Vec.from("abcdefgh".encodeToByteArray().toUByteArray().asList(), PrimitiveLayouts.U8).asSlice())
        check("abcdefgh".encodeToByteArray().toUByteArray().asList() == a1.deref())
        check("abcdefgh".encodeToByteArray().toUByteArray().asList() == a1.deref())
        check(Vec.from("abcdefgh".encodeToByteArray().toUByteArray().asList(), PrimitiveLayouts.U8).asSlice() == a1.deref())
    }

    @kotlin.test.Test
    public fun fmt() {
        val a = RustAllocString.from((Bytes.from("abcdefg".encodeToByteArray().map { it.toUByte() })).toString())
        val b = "b\"abcdefg\""
        check(a.asStr() == b)
        val a1 = RustAllocString.from((BytesMut.from("abcdefg".encodeToByteArray().map { it.toUByte() })).toString())
        check(a1.asStr() == b)
    }

    @kotlin.test.Test
    public fun fmtWrite() {
        val s = String.fromIter((0 until 10).map({ "abcdefg" }))
        val a = BytesMut.withCapacity(64u.toUsize())
        a.append("${s[0 until 64]}")
        check(a.deref() == s[0 until 64].encodeToByteArray().map { it.toUByte() })
        val b = BytesMut.withCapacity(64u.toUsize())
        b.append("${s[0 until 32]}")
        b.append("${s[32 until 64]}")
        check(b.deref() == s[0 until 64].encodeToByteArray().map { it.toUByte() })
        val c = BytesMut.withCapacity(64u.toUsize())
        c.append("$s")
        check(c.deref() == s.encodeToByteArray().map { it.toUByte() })
    }

    @kotlin.test.Test
    public fun len() {
        val a = Bytes.from("abcdefg".encodeToByteArray().map { it.toUByte() })
        check(a.len() == 7u.toUsize())
        val a1 = BytesMut.from("abcdefg".encodeToByteArray().map { it.toUByte() })
        check(a1.len() == 7u.toUsize())
        val a2 = Bytes.from("".encodeToByteArray().map { it.toUByte() })
        check(a2.isEmpty())
        val a3 = BytesMut.from("".encodeToByteArray().map { it.toUByte() })
        check(a3.isEmpty())
    }

    @kotlin.test.Test
    public fun index() {
        val a = Bytes.from("hello world".encodeToByteArray().map { it.toUByte() })
        check(((a.deref()).subList(0, 5)) == ("hello".encodeToByteArray().toUByteArray()).asList())
    }

    @kotlin.test.Test
    public fun slice() {
        val a = Bytes.from("hello world".encodeToByteArray().map { it.toUByte() })
        val b = a.slice(run { val rStart: Usize = 3u.toUsize(); val rEnd: Usize = 5u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        check(b.deref() == "lo".encodeToByteArray().toUByteArray().asList())
        val b1 = a.slice(run { val rStart: Usize = 0u.toUsize(); val rEnd: Usize = 0u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        check(b1.deref() == "".encodeToByteArray().toUByteArray().asList())
        val b2 = a.slice(run { val rStart: Usize = 3u.toUsize(); val rEnd: Usize = 3u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        check(b2.deref() == "".encodeToByteArray().toUByteArray().asList())
        val b3 = a.slice(run { val rStart: Usize = a.len(); val rEnd: Usize = a.len(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        check(b3.deref() == "".encodeToByteArray().toUByteArray().asList())
        val b4 = a.slice(run { val rEnd: Usize = 5u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Unbounded(); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        check(b4.deref() == "hello".encodeToByteArray().toUByteArray().asList())
        val b5 = a.slice(run { val rStart: Usize = 3u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Unbounded() } })
        check(b5.deref() == "lo world".encodeToByteArray().toUByteArray().asList())
    }

    @kotlin.test.Test
    public fun sliceOob1() {
        kotlin.test.assertFails(block = fun() {
            val a = Bytes.from("hello world".encodeToByteArray().map { it.toUByte() })
            a.slice(run { val rStart: Usize = 5u.toUsize(); val rEnd: Usize = 44u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        })
    }

    @kotlin.test.Test
    public fun sliceOob2() {
        kotlin.test.assertFails(block = fun() {
            val a = Bytes.from("hello world".encodeToByteArray().map { it.toUByte() })
            a.slice(run { val rStart: Usize = 44u.toUsize(); val rEnd: Usize = 49u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        })
    }

    @kotlin.test.Test
    public fun sliceStartGreaterThanEnd() {
        kotlin.test.assertFails(block = fun() {
            val a = Bytes.from("hello world".encodeToByteArray().map { it.toUByte() })
            a.slice(run { val rStart: Usize = 5u.toUsize(); val rEnd: Usize = 3u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        })
    }

    @kotlin.test.Test
    public fun splitOff() {
        val hello = Bytes.from("helloworld".encodeToByteArray().map { it.toUByte() })
        val world = hello.splitOff(5u.toUsize())
        check(hello.deref() == "hello".encodeToByteArray().toUByteArray().asList())
        check(world.deref() == "world".encodeToByteArray().toUByteArray().asList())
        val hello1 = BytesMut.from("helloworld".encodeToByteArray().map { it.toUByte() })
        val world1 = hello1.splitOff(5u.toUsize())
        check(hello1.deref() == "hello".encodeToByteArray().toUByteArray().asList())
        check(world1.deref() == "world".encodeToByteArray().toUByteArray().asList())
    }

    @kotlin.test.Test
    public fun splitOffOob() {
        kotlin.test.assertFails(block = fun() {
            val hello = Bytes.from("helloworld".encodeToByteArray().map { it.toUByte() })
            hello.splitOff(44u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun bytesMutSplitOffOob() {
        val panic = kotlin.test.assertFails(block = fun() {
            val hello = BytesMut.from("helloworld".encodeToByteArray().map { it.toUByte() })
            hello.splitOff(44u.toUsize())
        })
        kotlin.test.assertTrue(panic.message?.contains("split_off out of bounds") == true)
    }

    @kotlin.test.Test
    public fun splitOffUninitialized() {
        val bytes = BytesMut.withCapacity(1024u.toUsize())
        val other = bytes.splitOff(128u.toUsize())
        check(bytes.len() == 0u.toUsize())
        check(bytes.capacity() == 128u.toUsize())
        check(other.len() == 0u.toUsize())
        check(other.capacity() == 896u.toUsize())
    }

    @kotlin.test.Test
    public fun splitOffToLoop() {
        val s = "abcdefghijklmnopqrstuvwxyzABCDEFGHIJKLMNOPQRSTUVWXYZ".encodeToByteArray().map { it.toUByte() }
        for (i in 0u.toUsize() until (s.size.toUsize() + 1u)) {
            run {
                val bytes = Bytes.from(s)
                val off = bytes.splitOff(i)
                check(i == bytes.len())
                val sum = Vec.new<UByte>(PrimitiveLayouts.U8)
                sum.extend(ArrayDeque(bytes.deref()))
                sum.extend(ArrayDeque(off.deref()))
                check(s == (sum).asSlice())
            }
            run {
                val bytes1 = BytesMut.from(s)
                val off1 = bytes1.splitOff(i)
                check(i == bytes1.len())
                val sum1 = Vec.new<UByte>(PrimitiveLayouts.U8)
                sum1.extend(bytes1)
                sum1.extend(off1)
                check(s == (sum1).asSlice())
            }
            run {
                val bytes2 = Bytes.from(s)
                val off2 = bytes2.splitTo(i)
                check(i == off2.len())
                val sum2 = Vec.new<UByte>(PrimitiveLayouts.U8)
                sum2.extend(ArrayDeque(off2.deref()))
                sum2.extend(ArrayDeque(bytes2.deref()))
                check(s == (sum2).asSlice())
            }
            run {
                val bytes3 = BytesMut.from(s)
                val off3 = bytes3.splitTo(i)
                check(i == off3.len())
                val sum3 = Vec.new<UByte>(PrimitiveLayouts.U8)
                sum3.extend(off3)
                sum3.extend(bytes3)
                check(s == (sum3).asSlice())
            }
        }
    }

    @kotlin.test.Test
    public fun splitTo1() {
        // Static
        val a = Bytes.fromStatic(SHORT)
        val b = a.splitTo(4u.toUsize())
        check(((SHORT).subList(4, (SHORT).size)) == a.deref())
        check(((SHORT).subList(0, 4)) == b.deref())
        // Allocated
        val a1 = Bytes.copyFromSlice(LONG)
        val b1 = a1.splitTo(4u.toUsize())
        check(((LONG).subList(4, (LONG).size)) == a1.deref())
        check(((LONG).subList(0, 4)) == b1.deref())
        val a2 = Bytes.copyFromSlice(LONG)
        val b2 = a2.splitTo(30u.toUsize())
        check(((LONG).subList(30, (LONG).size)) == a2.deref())
        check(((LONG).subList(0, 30)) == b2.deref())
    }

    @kotlin.test.Test
    public fun splitTo2() {
        val a = Bytes.from(LONG)
        check(LONG == a.deref())
        val b = a.splitTo(1u.toUsize())
        check(((LONG).subList(1, (LONG).size)) == a.deref())
        drop(b)
    }

    @kotlin.test.Test
    public fun splitToOob() {
        kotlin.test.assertFails(block = fun() {
            val hello = Bytes.from("helloworld".encodeToByteArray().map { it.toUByte() })
            hello.splitTo(33u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun splitToOobMut() {
        kotlin.test.assertFails(block = fun() {
            val hello = BytesMut.from("helloworld".encodeToByteArray().map { it.toUByte() })
            hello.splitTo(33u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun splitToUninitialized() {
        kotlin.test.assertFails(block = fun() {
            val bytes = BytesMut.withCapacity(1024u.toUsize())
            bytes.splitTo(128u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun splitOffToAtGtLen() {
        fun makeBytes(): Bytes {
            val bytes = BytesMut.withCapacity(100u.toUsize())
            bytes.putSlice(listOf(10u.toUByte(), 20u.toUByte(), 30u.toUByte(), 40u.toUByte()))
            return bytes.freeze()
        }
        makeBytes().splitTo(4u.toUsize())
        makeBytes().splitOff(4u.toUsize())
        check(try { Result.Ok<Unit, Throwable>(run {
            makeBytes().splitTo(5u.toUsize())
        }) } catch (e: Throwable) { Result.Err<Unit, Throwable>(e) }
            .isErr())
        check(try { Result.Ok<Unit, Throwable>(run {
            makeBytes().splitOff(5u.toUsize())
        }) } catch (e: Throwable) { Result.Err<Unit, Throwable>(e) }
            .isErr())
    }

    @kotlin.test.Test
    public fun truncate() {
        val s = "helloworld".encodeToByteArray().toUByteArray()
        val hello = Bytes.from(s.asList())
        hello.truncate(15u.toUsize())
        check(hello.deref() == s.asList())
        hello.truncate(10u.toUsize())
        check(hello.deref() == s.asList())
        hello.truncate(5u.toUsize())
        check(hello == "hello")
    }

    @kotlin.test.Test
    public fun freezeCloneShared() {
        val s = "abcdefgh".encodeToByteArray().toUByteArray()
        val b = BytesMut.from(s.asList()).split().freeze()
        check(b.deref() == s.asList())
        val c = b.clone()
        check(c.deref() == s.asList())
    }

    @kotlin.test.Test
    public fun freezeCloneUnique() {
        val s = "abcdefgh".encodeToByteArray().toUByteArray()
        val b = BytesMut.from(s.asList()).freeze()
        check(b.deref() == s.asList())
        val c = b.clone()
        check(c.deref() == s.asList())
    }

    @kotlin.test.Test
    public fun freezeAfterAdvance() {
        val s = "abcdefgh".encodeToByteArray().toUByteArray()
        val b = BytesMut.from(s.asList())
        b.advance(1u.toUsize())
        check(b.deref() == ((s).sliceArray(1 until s.size)).asList())
        val b1 = b.freeze()
        // Verify fix for #352. Previously, freeze would ignore the start offset
        // for BytesMuts in Vec mode.
        check(b1.deref() == ((s).sliceArray(1 until s.size)).asList())
    }

    @kotlin.test.Test
    public fun freezeAfterAdvanceArc() {
        val s = "abcdefgh".encodeToByteArray().toUByteArray()
        val b = BytesMut.from(s.asList())
        // Make b Arc
        b.splitTo(0u.toUsize())
        b.advance(1u.toUsize())
        check(b.deref() == ((s).sliceArray(1 until s.size)).asList())
        val b1 = b.freeze()
        check(b1.deref() == ((s).sliceArray(1 until s.size)).asList())
    }

    @kotlin.test.Test
    public fun freezeAfterSplitTo() {
        val s = "abcdefgh".encodeToByteArray().toUByteArray()
        val b = BytesMut.from(s.asList())
        b.splitTo(1u.toUsize())
        check(b.deref() == ((s).sliceArray(1 until s.size)).asList())
        val b1 = b.freeze()
        check(b1.deref() == ((s).sliceArray(1 until s.size)).asList())
    }

    @kotlin.test.Test
    public fun freezeAfterTruncate() {
        val s = "abcdefgh".encodeToByteArray().toUByteArray()
        val b = BytesMut.from(s.asList())
        b.truncate(7u.toUsize())
        check(b.deref() == ((s).sliceArray(0 until 7)).asList())
        val b1 = b.freeze()
        check(b1.deref() == ((s).sliceArray(0 until 7)).asList())
    }

    @kotlin.test.Test
    public fun freezeAfterTruncateArc() {
        val s = "abcdefgh".encodeToByteArray().toUByteArray()
        val b = BytesMut.from(s.asList())
        // Make b Arc
        b.splitTo(0u.toUsize())
        b.truncate(7u.toUsize())
        check(b.deref() == ((s).sliceArray(0 until 7)).asList())
        val b1 = b.freeze()
        check(b1.deref() == ((s).sliceArray(0 until 7)).asList())
    }

    @kotlin.test.Test
    public fun freezeAfterSplitOff() {
        val s = "abcdefgh".encodeToByteArray().toUByteArray()
        val b = BytesMut.from(s.asList())
        b.splitOff(7u.toUsize())
        check(b.deref() == ((s).sliceArray(0 until 7)).asList())
        val b1 = b.freeze()
        check(b1.deref() == ((s).sliceArray(0 until 7)).asList())
    }

    @kotlin.test.Test
    public fun fnsDefinedForBytesMut() {
        val bytes = BytesMut.from("hello world".encodeToByteArray().map { it.toUByte() })
        bytes.deref().asPtr()
        bytes.derefMut().asMutPtr()
        // Iterator
        val v: Vec<UByte, Global> =
            Vec.from(ArrayDeque(bytes
                .asRef()).toList(), PrimitiveLayouts.U8)
        check((v).asSlice() == bytes.deref())
    }

    @kotlin.test.Test
    public fun reserveConvert() {
        // Vec -> Vec
        val bytes = BytesMut.from(LONG)
        bytes.reserve(64u.toUsize())
        check(bytes.capacity() == LONG.size.toUsize() + 64u)
        // Arc -> Vec
        val bytes1 = BytesMut.from(LONG)
        val a = bytes1.splitTo(30u.toUsize())
        bytes1.reserve(128u.toUsize())
        check(bytes1.capacity() >= bytes1.len() + 128u)
        drop(a)
    }

    @kotlin.test.Test
    public fun reserveGrowth() {
        val bytes = BytesMut.withCapacity(64u.toUsize())
        bytes.put((("hello world").encodeToByteArray().map { it.toUByte() }).asBuf())
        bytes.split()
        bytes.reserve(65u.toUsize())
        check(bytes.capacity() == 117u.toUsize())
    }

    @kotlin.test.Test
    public fun reserveAllocatesAtLeastOriginalCapacity() {
        val bytes = BytesMut.withCapacity(1024u.toUsize())
        for (i in 0 until 1020) {
            bytes.putU8(i.toUByte())
        }
        bytes.split()
        bytes.reserve(16u.toUsize())
        check(bytes.capacity() == 1024u.toUsize())
    }

    // Miri is too slow
    @kotlin.test.Test
    public fun reserveMaxOriginalCapacityValue() {
        val SIZE: Usize = 128u.toUsize() * 1024u.toUsize()
        val bytes = BytesMut.withCapacity(SIZE)
        for (ignored in 0u.toUsize() until SIZE) {
            bytes.putU8(0u.toUByte())
        }
        bytes.split()
        bytes.reserve(16u.toUsize())
        check(bytes.capacity() == 64u.toUsize() * 1024u.toUsize())
    }

    @kotlin.test.Test
    public fun reserveVecRecycling() {
        val bytes = BytesMut.withCapacity(16u.toUsize())
        check(bytes.capacity() == 16u.toUsize())
        val addr = bytes.deref().asPtr().rawAddress.toUsize()
        bytes.put(("0123456789012345".encodeToByteArray().map { it.toUByte() }).asBuf())
        check(bytes.deref().asPtr().rawAddress.toUsize() == addr)
        bytes.advance(10u.toUsize())
        check(bytes.capacity() == 6u.toUsize())
        bytes.reserve(8u.toUsize())
        check(bytes.capacity() == 16u.toUsize())
        check(bytes.deref().asPtr().rawAddress.toUsize() == addr)
    }

    @kotlin.test.Test
    public fun reserveInArcUniqueDoesNotOverallocate() {
        val bytes = BytesMut.withCapacity(1000u.toUsize())
        bytes.split()
        // now bytes is Arc and refcount == 1
        check(1000u.toUsize() == bytes.capacity())
        bytes.reserve(2001u.toUsize())
        check(2001u.toUsize() == bytes.capacity())
    }

    @kotlin.test.Test
    public fun reserveInArcUniqueDoubles() {
        val bytes = BytesMut.withCapacity(1000u.toUsize())
        bytes.split()
        // now bytes is Arc and refcount == 1
        check(1000u.toUsize() == bytes.capacity())
        bytes.reserve(1001u.toUsize())
        check(2000u.toUsize() == bytes.capacity())
    }

    @kotlin.test.Test
    public fun reserveInArcUniqueDoesNotOverallocateAfterSplit() {
        val bytes = BytesMut.from(LONG)
        val origCapacity = bytes.capacity()
        drop(bytes.splitOff(LONG.size.toUsize() / 2u))
        // now bytes is Arc and refcount == 1
        val newCapacity = bytes.capacity()
        bytes.reserve(origCapacity - newCapacity)
        check(bytes.capacity() == origCapacity)
    }

    @kotlin.test.Test
    public fun reserveInArcUniqueDoesNotOverallocateAfterMultipleSplits() {
        val bytes = BytesMut.from(LONG)
        val origCapacity = bytes.capacity()
        for (ignored in 0 until 10) {
            drop(bytes.splitOff(LONG.size.toUsize() / 2u))
            // now bytes is Arc and refcount == 1
            val newCapacity = bytes.capacity()
            bytes.reserve(origCapacity - newCapacity)
        }
        check(bytes.capacity() == origCapacity)
    }

    @kotlin.test.Test
    public fun reserveInArcNonuniqueDoesNotOverallocate() {
        val bytes = BytesMut.withCapacity(1000u.toUsize())
        bytes.split()
        // now bytes is Arc and refcount == 2
        check(1000u.toUsize() == bytes.capacity())
        bytes.reserve(2001u.toUsize())
        check(2001u.toUsize() == bytes.capacity())
    }

    /**
     * This function tests `BytesMut.reserveInner`, where `BytesMut` holds
     * a unique reference to the shared vector and decide to reuse it
     * by reallocating the `Vec`.
     */
    @kotlin.test.Test
    public fun reserveSharedReuse() {
        val bytes = BytesMut.withCapacity(1000u.toUsize())
        bytes.putSlice("Hello, World!".encodeToByteArray().map { it.toUByte() })
        drop(bytes.split())
        bytes.putSlice("!123ex123,sadchELLO,_wORLD!".encodeToByteArray().map { it.toUByte() })
        // Use splitOff so that v.capacity() - self.cap != off
        drop(bytes.splitOff(9u.toUsize()))
        check(bytes.deref() == ("!123ex123".encodeToByteArray().toUByteArray()).asList())
        bytes.reserve(2000u.toUsize())
        check(bytes.deref() == ("!123ex123".encodeToByteArray().toUByteArray()).asList())
        check(bytes.capacity() == 2009u.toUsize())
    }

    @kotlin.test.Test
    public fun extendMut() {
        val bytes = BytesMut.withCapacity(0u.toUsize())
        bytes.extend(LONG)
        check(bytes.deref() == LONG)
    }

    @kotlin.test.Test
    public fun extendFromSliceMut() {
        for (i in listOf(3u.toUsize(), 34u.toUsize())) {
            val bytes = BytesMut.new()
            bytes.extendFromSlice(((LONG).subList(0, i.toIndex())))
            bytes.extendFromSlice(((LONG).subList(i.toIndex(), (LONG).size)))
            check(LONG == bytes.deref())
        }
    }

    @kotlin.test.Test
    public fun extendMutFromBytes() {
        val bytes = BytesMut.withCapacity(0u.toUsize())
        bytes.extend(listOf(Bytes.from(LONG)))
        check(bytes.deref() == LONG)
    }

    @kotlin.test.Test
    public fun extendPastLowerLimitOfSizeHint() {
        ExtendPastLowerLimitOfSizeHintScope.run()
    }

    @kotlin.test.Test
    public fun extendMutWithoutSizeHint() {
        val bytes = BytesMut.withCapacity(0u.toUsize())
        val longIter = ArrayDeque(LONG)
        // Use iter.fromFn since it doesn't know a sizeHint
        bytes.extend(fromFn({ longIter.removeFirstOrNull() }))
        check(bytes.deref() == LONG)
    }

    @kotlin.test.Test
    public fun fromStatic() {
        val a = Bytes.fromStatic("ab".encodeToByteArray().map { it.toUByte() })
        val b = a.splitOff(1u.toUsize())
        check(a.deref() == "a".encodeToByteArray().toUByteArray().asList())
        check(b.deref() == "b".encodeToByteArray().toUByteArray().asList())
    }

    @kotlin.test.Test
    public fun advanceStatic() {
        val a = Bytes.fromStatic("hello world".encodeToByteArray().map { it.toUByte() })
        a.advance(6u.toUsize())
        check(a.deref() == "world".encodeToByteArray().toUByteArray().asList())
    }

    @kotlin.test.Test
    public fun advanceVec() {
        val a = Bytes.from(Vec.from(("hello world boooo yah world zomg wat wat".encodeToByteArray().toUByteArray()).toList(), PrimitiveLayouts.U8).asSlice())
        a.advance(16u.toUsize())
        check(a.deref() == "o yah world zomg wat wat".encodeToByteArray().toUByteArray().asList())
        a.advance(4u.toUsize())
        check(a.deref() == "h world zomg wat wat".encodeToByteArray().toUByteArray().asList())
        a.advance(6u.toUsize())
        check(a.deref() == "d zomg wat wat".encodeToByteArray().toUByteArray().asList())
    }

    @kotlin.test.Test
    public fun advanceBytesMut() {
        val a = BytesMut.from("hello world boooo yah world zomg wat wat")
        a.advance(16u.toUsize())
        check(a.deref() == "o yah world zomg wat wat".encodeToByteArray().toUByteArray().asList())
        a.advance(4u.toUsize())
        check(a.deref() == "h world zomg wat wat".encodeToByteArray().toUByteArray().asList())
        // Reserve some space.
        a.reserve(1024u.toUsize())
        check(a.deref() == "h world zomg wat wat".encodeToByteArray().toUByteArray().asList())
        a.advance(6u.toUsize())
        check(a.deref() == "d zomg wat wat".encodeToByteArray().toUByteArray().asList())
    }

    // Ensures BytesMut.advance reduces always capacity
    //
    // See https://github.com/tokio-rs/bytes/issues/725
    @kotlin.test.Test
    public fun advanceBytesMutRemainingCapacity() {
        // reduce the search space under miri
        val maxCapacity =
            if (false) {
                16u.toUsize()
            } else {
                256u.toUsize()
            }
        for (capacity in 0u.toUsize()..maxCapacity) {
            for (len in 0u.toUsize()..capacity) {
                for (advance in 0u.toUsize()..len) {
                    println("testing capacity=$capacity, len=$len, advance=$advance")
                    val buf = BytesMut.withCapacity(capacity)
                    buf.resize(len, 42u.toUByte())
                    check(buf.len() == len)
                    check(buf.remaining() == len)
                    buf.advance(advance)
                    check(buf.remaining() == len - advance)
                    check(buf.capacity() == capacity - advance)
                }
            }
        }
    }

    @kotlin.test.Test
    public fun advancePastLen() {
        kotlin.test.assertFails(block = fun() {
            val a = BytesMut.from("hello world")
            a.advance(20u.toUsize())
        })
    }

    @kotlin.test.Test
    public fun mutAdvancePastLen() {
        kotlin.test.assertFails(block = fun() {
            val a = BytesMut.from("hello world")
            run {
                a.advanceMut(20u.toUsize())
            }
        })
    }

    @kotlin.test.Test
    public fun partialEqBytesmut() {
        val bytes = Bytes.from("The quick red fox".encodeToByteArray().map { it.toUByte() })
        val bytesmut = BytesMut.from("The quick red fox".encodeToByteArray().map { it.toUByte() })
        check(bytes.deref() == bytesmut.deref())
        check(bytesmut.deref() == bytes.deref())
        val bytes2 = Bytes.from("Jumped over the lazy brown dog".encodeToByteArray().map { it.toUByte() })
        check(bytes2.deref() != bytesmut.deref())
        check(bytesmut.deref() != bytes2.deref())
    }

    @kotlin.test.Test
    public fun bytesMutUnsplitBasic() {
        val buf = BytesMut.withCapacity(64u.toUsize())
        buf.extendFromSlice("aaabbbcccddd".encodeToByteArray().map { it.toUByte() })
        val splitted = buf.splitOff(6u.toUsize())
        check("aaabbb".encodeToByteArray().map { it.toUByte() } == buf.deref())
        check("cccddd".encodeToByteArray().map { it.toUByte() } == splitted.deref())
        buf.unsplit(splitted)
        check("aaabbbcccddd".encodeToByteArray().map { it.toUByte() } == buf.deref())
    }

    @kotlin.test.Test
    public fun bytesMutUnsplitEmptyOther() {
        val buf = BytesMut.withCapacity(64u.toUsize())
        buf.extendFromSlice("aaabbbcccddd".encodeToByteArray().map { it.toUByte() })
        // empty other
        val other = BytesMut.new()
        buf.unsplit(other)
        check("aaabbbcccddd".encodeToByteArray().map { it.toUByte() } == buf.deref())
    }

    @kotlin.test.Test
    public fun bytesMutUnsplitEmptySelf() {
        // empty self
        val buf = BytesMut.new()
        val other = BytesMut.withCapacity(64u.toUsize())
        other.extendFromSlice("aaabbbcccddd".encodeToByteArray().map { it.toUByte() })
        buf.unsplit(other)
        check("aaabbbcccddd".encodeToByteArray().map { it.toUByte() } == buf.deref())
    }

    @kotlin.test.Test
    public fun bytesMutUnsplitOtherKeepsCapacity() {
        val buf = BytesMut.withCapacity(64u.toUsize())
        buf.extendFromSlice("aabb".encodeToByteArray().map { it.toUByte() })
        // non empty other created "from" buf
        val other = buf.splitOff(buf.len())
        other.extendFromSlice("ccddee".encodeToByteArray().map { it.toUByte() })
        buf.unsplit(other)
        check(buf.capacity() == 64u.toUsize())
    }

    @kotlin.test.Test
    public fun bytesMutUnsplitEmptyOtherKeepsCapacity() {
        val buf = BytesMut.withCapacity(64u.toUsize())
        buf.extendFromSlice("aabbccddee".encodeToByteArray().map { it.toUByte() })
        // empty other created "from" buf
        val other = buf.splitOff(buf.len())
        buf.unsplit(other)
        check(buf.capacity() == 64u.toUsize())
    }

    @kotlin.test.Test
    public fun bytesMutUnsplitArcDifferent() {
        val buf = BytesMut.withCapacity(64u.toUsize())
        buf.extendFromSlice("aaaabbbbeeee".encodeToByteArray().map { it.toUByte() })
        buf.splitOff(8u.toUsize())
        // arc
        val buf2 = BytesMut.withCapacity(64u.toUsize())
        buf2.extendFromSlice("ccccddddeeee".encodeToByteArray().map { it.toUByte() })
        buf2.splitOff(8u.toUsize())
        // arc
        buf.unsplit(buf2)
        check("aaaabbbbccccdddd".encodeToByteArray().map { it.toUByte() } == buf.deref())
    }

    @kotlin.test.Test
    public fun bytesMutUnsplitArcNonContiguous() {
        val buf = BytesMut.withCapacity(64u.toUsize())
        buf.extendFromSlice("aaaabbbbeeeeccccdddd".encodeToByteArray().map { it.toUByte() })
        val buf2 = buf.splitOff(8u.toUsize())
        // arc
        val buf3 = buf2.splitOff(4u.toUsize())
        // arc
        buf.unsplit(buf3)
        check("aaaabbbbccccdddd".encodeToByteArray().map { it.toUByte() } == buf.deref())
    }

    @kotlin.test.Test
    public fun bytesMutUnsplitTwoSplitOffs() {
        val buf = BytesMut.withCapacity(64u.toUsize())
        buf.extendFromSlice("aaaabbbbccccdddd".encodeToByteArray().map { it.toUByte() })
        val buf2 = buf.splitOff(8u.toUsize())
        // arc
        val buf3 = buf2.splitOff(4u.toUsize())
        // arc
        buf2.unsplit(buf3)
        buf.unsplit(buf2)
        check("aaaabbbbccccdddd".encodeToByteArray().map { it.toUByte() } == buf.deref())
    }

    @kotlin.test.Test
    public fun fromIterNoSizeHint() {
        val expect = Vec.new<UByte>(PrimitiveLayouts.U8)
        val actual: Bytes =
            repeat(120u.toUByte()).scan(100, { cnt, item ->
                if (cnt >= 1) {
                    cnt -= 1
                    expect.push(item)
                    item
                } else {
                    null
                }
            })
                .collect()
        check(actual.deref() == (expect).asSlice())
    }

    @kotlin.test.Test
    public fun sliceRefWorks() {
        val bytes = Bytes.from("012345678".encodeToByteArray().map { it.toUByte() })
        testSliceRef(bytes, 0u.toUsize(), 0u.toUsize(), "".encodeToByteArray().map { it.toUByte() })
        testSliceRef(bytes, 0u.toUsize(), 3u.toUsize(), "012".encodeToByteArray().map { it.toUByte() })
        testSliceRef(bytes, 2u.toUsize(), 6u.toUsize(), "2345".encodeToByteArray().map { it.toUByte() })
        testSliceRef(bytes, 7u.toUsize(), 9u.toUsize(), "78".encodeToByteArray().map { it.toUByte() })
        testSliceRef(bytes, 9u.toUsize(), 9u.toUsize(), "".encodeToByteArray().map { it.toUByte() })
    }

    @kotlin.test.Test
    public fun sliceRefEmpty() {
        val bytes = Bytes.from("".encodeToByteArray().map { it.toUByte() })
        val slice = (((bytes.asRef()).subList(0, 0)))
        val sub = bytes.sliceRef(slice)
        check(sub.deref() == "".encodeToByteArray().map { it.toUByte() })
    }

    @kotlin.test.Test
    public fun sliceRefEmptySubslice() {
        val bytes = Bytes.from("abcde".encodeToByteArray().map { it.toUByte() })
        val subbytes = bytes.slice(run { val rStart: Usize = 0u.toUsize(); val rEnd: Usize = 0u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        val slice = subbytes.deref()
        // The `slice` object is derived from the original `bytes` object
        // so `sliceRef` should work.
        check(Bytes.new() == bytes.sliceRef(slice))
    }

    @kotlin.test.Test
    public fun sliceRefCatchesNotASubset() {
        kotlin.test.assertFails(block = fun() {
            val bytes = Bytes.from("012345678".encodeToByteArray().map { it.toUByte() })
            val slice = (("012345".encodeToByteArray().toUByteArray()).sliceArray(0 until 4))
            bytes.sliceRef(slice.asList())
        })
    }

    @kotlin.test.Test
    public fun sliceRefNotAnEmptySubset() {
        val bytes = Bytes.from("012345678".encodeToByteArray().map { it.toUByte() })
        val slice = (("".encodeToByteArray().toUByteArray()).sliceArray(0 until 0))
        check(Bytes.new() == bytes.sliceRef(slice.asList()))
    }

    @kotlin.test.Test
    public fun emptySliceRefNotAnEmptySubset() {
        val bytes = Bytes.new()
        val slice = (("some other slice".encodeToByteArray().toUByteArray()).sliceArray(0 until 0))
        check(Bytes.new() == bytes.sliceRef(slice.asList()))
    }

    @kotlin.test.Test
    public fun bytesBufMutAdvance() {
        val bytes = BytesMut.withCapacity(1024u.toUsize())
        run {
            val ptr = bytes.chunkMut().asMutPtr()
            check(1024u.toUsize() == bytes.chunkMut().len())
            bytes.advanceMut(10u.toUsize())
            val next = bytes.chunkMut().asMutPtr()
            check(1024u.toUsize() - 10u.toUsize() == bytes.chunkMut().len())
            check(ptr.offset(10.toIsize(), PrimitiveLayouts.U8) == next)
            // advance to the end
            bytes.advanceMut(1024u.toUsize() - 10u.toUsize())
            // The buffer size is doubled
            check(1024u.toUsize() == bytes.chunkMut().len())
        }
    }

    @kotlin.test.Test
    public fun bytesBufMutReuseWhenFullyConsumed() {
        val buf = BytesMut.new()
        buf.reserve(8192u.toUsize())
        buf.extendFromSlice((UByteArray(100) { 0u.toUByte() }).asList())
        val p = constPtrFromRustCast(buf.deref()[0])
        buf.advance(100u.toUsize())
        buf.reserve(8192u.toUsize())
        buf.extendFromSlice(" ".encodeToByteArray().map { it.toUByte() })
        check(constPtrFromRustCast(buf.deref()[0]) == p)
    }

    @kotlin.test.Test
    public fun bytesReserveOverflow() {
        kotlin.test.assertFails(block = fun() {
            val bytes = BytesMut.withCapacity(1024u.toUsize())
            bytes.putSlice("hello world".encodeToByteArray().map { it.toUByte() })
            bytes.reserve(Usize.MAX_VALUE)
        })
    }

    @kotlin.test.Test
    public fun bytesWithCapacityButEmpty() {
        // See https://github.com/tokio-rs/bytes/issues/340
        val vec = Vec.withCapacity<UByte>(1u.toUsize(), PrimitiveLayouts.U8)
        Bytes.from(vec.asSlice())
    }

    @kotlin.test.Test
    public fun bytesPutBytes() {
        val bytes = BytesMut.new()
        bytes.putU8(17u.toUByte())
        bytes.putBytes(19u.toUByte(), 2u.toUsize())
        check(listOf(17u.toUByte(), 19u.toUByte(), 19u.toUByte()) == bytes.asRef())
    }

    @kotlin.test.Test
    public fun boxSliceEmpty() {
        // See https://github.com/tokio-rs/bytes/issues/340
        val empty: List<UByte> = emptyList()
        val b = Bytes.from(empty)
        check(b.isEmpty())
    }

    @kotlin.test.Test
    public fun bytesIntoVec() {
        // Test kind == KIND_VEC
        val content = "helloworld".encodeToByteArray().map { it.toUByte() }
        val bytes = BytesMut.new()
        bytes.putSlice(content)
        val vec: Vec<UByte, Global> = bytes.deref().into()
        check(vec.asSlice() == content)
        // Test kind == KIND_ARC, shared.isUnique() == True
        var bytes1 = BytesMut.new()
        bytes1.putSlice("abcdewe23".encodeToByteArray().map { it.toUByte() })
        bytes1.putSlice(content)
        // Overwrite the bytes to make sure only one reference to the underlying
        // Vec exists.
        bytes1 = bytes1.splitOff(9u.toUsize())
        val vec1: Vec<UByte, Global> = bytes1.deref().into()
        check(vec1.asSlice() == content)
        // Test kind == KIND_ARC, shared.isUnique() == False
        val prefix = "abcdewe23".encodeToByteArray().map { it.toUByte() }
        val bytes2 = BytesMut.new()
        bytes2.putSlice(prefix)
        bytes2.putSlice(content)
        val vec2: Vec<UByte, Global> = bytes2.splitOff(prefix.size.toUsize()).deref().into()
        check(vec2.asSlice() == content)
        val vec3: Vec<UByte, Global> = bytes2.deref().into()
        check(vec3.asSlice() == prefix)
    }

    @kotlin.test.Test
    public fun testBytesIntoVec() {
        // Test STATIC_VTABLE.toVec
        val bs = "1b23exfcz3r".encodeToByteArray().map { it.toUByte() }
        val vec: Vec<UByte, Global> = Bytes.fromStatic(bs).deref().into()
        check(vec.asSlice() == bs)
        // Test bytesMut.SHARED_VTABLE.toVec impl
        println("1")
        val bytesMut: BytesMut = BytesMut.from(bs)
        // Set kind to KIND_ARC so that after freeze, Bytes will use bytesMut.SHARED_VTABLE
        println("2")
        drop(bytesMut.splitOff(bs.size.toUsize()))
        println("3")
        val b1 = bytesMut.freeze()
        println("4")
        val b2 = b1.clone()
        println("${(b1).deref().asPtr()}")
        // shared.isUnique() = False
        println("5")
        check(Vec.from(b2, PrimitiveLayouts.U8).asSlice() == bs)
        // shared.isUnique() = True
        println("6")
        check(Vec.from(b1, PrimitiveLayouts.U8).asSlice() == bs)
        // Test bytesMut.SHARED_VTABLE.toVec impl where offset != 0
        val bytesMut1: BytesMut = BytesMut.from(bs)
        val bytesMut2 = bytesMut1.splitOff(9u.toUsize())
        val b11 = bytesMut1.freeze()
        val b21 = bytesMut2.freeze()
        check(Vec.from(b21, PrimitiveLayouts.U8).asSlice() == ((bs).subList(9, (bs).size)))
        check(Vec.from(b11, PrimitiveLayouts.U8).asSlice() == ((bs).subList(0, 9)))
    }

    @kotlin.test.Test
    public fun testBytesIntoVecPromotableEven() {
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
    public fun testBytesVecConversion() {
        val vec = Vec.withCapacity<UByte>(10u.toUsize(), PrimitiveLayouts.U8)
        vec.extend("abcdefg".encodeToByteArray().toUByteArray())
        val b = Bytes.from(vec.asSlice())
        val v = Vec.from(b, PrimitiveLayouts.U8)
        check(v.len() == 7u.toUsize())
        check(v.capacity() == 10u.toUsize())
        val b1 = Bytes.from(v.asSlice())
        b1.advance(1u.toUsize())
        val v1 = Vec.from(b1, PrimitiveLayouts.U8)
        check(v1.len() == 6u.toUsize())
        check(v1.capacity() == 10u.toUsize())
        check(v1.asSlice() == "bcdefg".encodeToByteArray().map { it.toUByte() })
    }

    @kotlin.test.Test
    public fun testBytesMutConversion() {
        val b1 = BytesMut.withCapacity(10u.toUsize())
        b1.extend("abcdefg".encodeToByteArray().toUByteArray())
        val b2 = fromBytes(b1)
        val v = Vec.from(b2, PrimitiveLayouts.U8)
        check(v.len() == 7u.toUsize())
        check(v.capacity() == 10u.toUsize())
        val b = Bytes.from(v.asSlice())
        b.advance(1u.toUsize())
        val v1 = Vec.from(b, PrimitiveLayouts.U8)
        check(v1.len() == 6u.toUsize())
        check(v1.capacity() == 10u.toUsize())
        check(v1.asSlice() == "bcdefg".encodeToByteArray().map { it.toUByte() })
    }

    @kotlin.test.Test
    public fun testBytesCapacityLen() {
        for (cap in 0u.toUsize() until 100u.toUsize()) {
            for (len in 0u.toUsize()..cap) {
                val v = Vec.withCapacity<UByte>(cap, PrimitiveLayouts.U8)
                v.resize(len, 0u.toUByte())
                Bytes.from(v.asSlice())
            }
        }
    }

    @kotlin.test.Test
    public fun staticIsUnique() {
        val b = Bytes.fromStatic(LONG)
        check(!b.isUnique())
    }

    @kotlin.test.Test
    public fun vecIsUnique() {
        val v: Vec<UByte, Global> = Vec.from(LONG, PrimitiveLayouts.U8)
        val b = Bytes.from(v.asSlice())
        check(b.isUnique())
    }

    @kotlin.test.Test
    public fun arcIsUnique() {
        val v: Vec<UByte, Global> = Vec.from(LONG, PrimitiveLayouts.U8)
        val b = Bytes.from(v.asSlice())
        val c = b.clone()
        check(!b.isUnique())
        drop(c)
        check(b.isUnique())
    }

    @kotlin.test.Test
    public fun sharedIsUnique() {
        val v: Vec<UByte, Global> = Vec.from(LONG, PrimitiveLayouts.U8)
        val b = Bytes.from(v.asSlice())
        val c = b.clone()
        check(!c.isUnique())
        drop(b)
        check(c.isUnique())
    }

    @kotlin.test.Test
    public fun mutSharedIsUnique() {
        val b = BytesMut.from(LONG)
        val c = b.split().freeze()
        check(!c.isUnique())
        drop(b)
        check(c.isUnique())
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesStatic() {
        val bs = "1b23exfcz3r".encodeToByteArray().map { it.toUByte() }
        // Test STATIC_VTABLE.toMut
        val bytesMut = fromBytesMut(Bytes.fromStatic(bs))
        check(bytesMut.deref() == bs)
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesBytesMutVec() {
        val bs = "1b23exfcz3r".encodeToByteArray().map { it.toUByte() }
        val bsLong = "1b23exfcz3r1b23exfcz3r".encodeToByteArray().map { it.toUByte() }
        // Test case where kind == KIND_VEC
        var bytesMut: BytesMut = BytesMut.from(bs)
        bytesMut = fromBytesMut(bytesMut.freeze())
        check(bytesMut.deref() == bs)
        bytesMut.extendFromSlice(bs)
        check(bytesMut.deref() == bsLong)
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesBytesMutShared() {
        val bs = "1b23exfcz3r".encodeToByteArray().map { it.toUByte() }
        // Set kind to KIND_ARC so that after freeze, Bytes will use bytesMut.SHARED_VTABLE
        val bytesMut: BytesMut = BytesMut.from(bs)
        drop(bytesMut.splitOff(bs.size.toUsize()))
        val b1 = bytesMut.freeze()
        val b2 = b1.clone()
        // shared.isUnique() = False
        val b1m = fromBytesMut(b1)
        check(b1m.deref() == bs)
        b1m.derefMut()[0] = 57u.toUByte()
        // shared.isUnique() = True
        val b2m = fromBytesMut(b2)
        check(b2m.deref() == bs)
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesBytesMutOffset() {
        val bs = "1b23exfcz3r".encodeToByteArray().map { it.toUByte() }
        // Test bytesMut.SHARED_VTABLE.toMut impl where offset != 0
        val bytesMut1: BytesMut = BytesMut.from(bs)
        val bytesMut2 = bytesMut1.splitOff(9u.toUsize())
        val b1 = bytesMut1.freeze()
        val b2 = bytesMut2.freeze()
        val b1m = fromBytesMut(b1)
        val b2m = fromBytesMut(b2)
        check(b2m.deref() == ((bs).subList(9, (bs).size)))
        check(b1m.deref() == ((bs).subList(0, 9)))
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesPromotableEvenVec() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        // Test case where kind == KIND_VEC
        val b1 = Bytes.from(vec.clone().asSlice())
        val b1m = fromBytesMut(b1)
        check(b1m.deref() == vec.asSlice())
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesPromotableEvenArc1() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        // Test case where kind == KIND_ARC, refCnt == 1
        val b1 = Bytes.from(vec.clone().asSlice())
        drop(b1.clone())
        val b1m = fromBytesMut(b1)
        check(b1m.deref() == vec.asSlice())
    }

    @kotlin.test.Test
    public fun testBytesmutFromBytesPromotableEvenArc2() {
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
    public fun testBytesmutFromBytesPromotableEvenArcOffset() {
        val vec = Vec.fromElem(33u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)
        // Test case where offset != 0
        val b1 = Bytes.from(vec.clone().asSlice())
        val b2 = b1.splitOff(20u.toUsize())
        val b1m = fromBytesMut(b1)
        val b2m = fromBytesMut(b2)
        check(b2m.deref() == ((vec).asSlice().subList(20, (vec).len().toIndex())))
        check(b1m.deref() == ((vec).asSlice().subList(0, 20)))
    }

    @kotlin.test.Test
    public fun tryReclaimEmpty() {
        val buf = BytesMut.new()
        check(false == buf.tryReclaim(6u.toUsize()))
        buf.reserve(6u.toUsize())
        check(true == buf.tryReclaim(6u.toUsize()))
        val cap = buf.capacity()
        check(cap >= 6u)
        check(false == buf.tryReclaim(cap + 1u))
        val buf1 = BytesMut.new()
        buf1.reserve(6u.toUsize())
        val cap1 = buf1.capacity()
        check(cap1 >= 6u)
        val split = buf1.split()
        drop(buf1)
        check(0u.toUsize() == split.capacity())
        check(true == split.tryReclaim(6u.toUsize()))
        check(false == split.tryReclaim(cap1 + 1u))
    }

    @kotlin.test.Test
    public fun tryReclaimVec() {
        val buf = BytesMut.withCapacity(6u.toUsize())
        buf.putSlice("abc".encodeToByteArray().map { it.toUByte() })
        // Reclaiming a ludicrous amount of space should calmly return false
        check(false == buf.tryReclaim(Usize.MAX_VALUE))
        check(false == buf.tryReclaim(6u.toUsize()))
        buf.advance(2u.toUsize())
        check(4u.toUsize() == buf.capacity())
        // We can reclaim 5 bytes, because the byte in the buffer can be moved to the front. 6 bytes
        // cannot be reclaimed because there is already one byte stored
        check(false == buf.tryReclaim(6u.toUsize()))
        check(true == buf.tryReclaim(5u.toUsize()))
        buf.advance(1u.toUsize())
        check(true == buf.tryReclaim(6u.toUsize()))
        check(6u.toUsize() == buf.capacity())
    }

    @kotlin.test.Test
    public fun tryReclaimArc() {
        val buf = BytesMut.withCapacity(6u.toUsize())
        buf.putSlice("abc".encodeToByteArray().map { it.toUByte() })
        val x = buf.split().freeze()
        buf.putSlice("def".encodeToByteArray().map { it.toUByte() })
        // Reclaiming a ludicrous amount of space should calmly return false
        check(false == buf.tryReclaim(Usize.MAX_VALUE))
        val y = buf.split().freeze()
        val z = y.clone()
        check(false == buf.tryReclaim(6u.toUsize()))
        drop(x)
        drop(z)
        check(false == buf.tryReclaim(6u.toUsize()))
        drop(y)
        check(true == buf.tryReclaim(6u.toUsize()))
        check(6u.toUsize() == buf.capacity())
        check(0u.toUsize() == buf.len())
        buf.putSlice("abc".encodeToByteArray().map { it.toUByte() })
        buf.putSlice("def".encodeToByteArray().map { it.toUByte() })
        check(6u.toUsize() == buf.capacity())
        check(6u.toUsize() == buf.len())
        check(false == buf.tryReclaim(6u.toUsize()))
        buf.advance(4u.toUsize())
        check(true == buf.tryReclaim(4u.toUsize()))
        buf.advance(2u.toUsize())
        check(true == buf.tryReclaim(6u.toUsize()))
    }

    @kotlin.test.Test
    public fun sliceEmptyAddr() {
        withStackFrame { stackFrame ->
            val buf = Bytes.from((Vec.fromElem(0u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)).asSlice())
            val ptrStart = stackFrame.allocPtr(buf.deref())
            val ptrEnd = ptrStart.wrappingAdd(1024u.toUsize(), PrimitiveLayouts.U8)
            val emptyEnd = buf.slice(run { val rStart: Usize = 1024u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Unbounded() } })
            check(emptyEnd.len() == 0u.toUsize())
            check(emptyEnd.deref().asPtr() == ptrEnd)
            val emptyStart = buf.slice(run { val rEnd: Usize = 0u.toUsize(); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Unbounded(); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
            check(emptyStart.len() == 0u.toUsize())
            check(emptyStart.deref().asPtr() == ptrStart)
            // Is miri happy about the provenance?
            emptyEnd.deref()
            emptyStart.deref()
        }
    }

    @kotlin.test.Test
    public fun splitOffEmptyAddr() {
        withStackFrame { stackFrame ->
            val buf = Bytes.from((Vec.fromElem(0u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)).asSlice())
            val ptrStart = stackFrame.allocPtr(buf.deref())
            val ptrEnd = ptrStart.wrappingAdd(1024u.toUsize(), PrimitiveLayouts.U8)
            val emptyEnd = buf.splitOff(1024u.toUsize())
            check(emptyEnd.len() == 0u.toUsize())
            check(emptyEnd.deref().asPtr() == ptrEnd)
            buf.splitOff(0u.toUsize())
            check(buf.len() == 0u.toUsize())
            check(buf.deref().asPtr() == ptrStart)
            // Is miri happy about the provenance?
            emptyEnd.deref()
            buf.deref()
        }
    }

    @kotlin.test.Test
    public fun splitToEmptyAddr() {
        withStackFrame { stackFrame ->
            val buf = Bytes.from((Vec.fromElem(0u.toUByte(), 1024u.toUsize(), PrimitiveLayouts.U8)).asSlice())
            val ptrStart = stackFrame.allocPtr(buf.deref())
            val ptrEnd = ptrStart.wrappingAdd(1024u.toUsize(), PrimitiveLayouts.U8)
            val emptyStart = buf.splitTo(0u.toUsize())
            check(emptyStart.len() == 0u.toUsize())
            check(emptyStart.deref().asPtr() == ptrStart)
            buf.splitTo(1024u.toUsize())
            check(buf.len() == 0u.toUsize())
            check(buf.deref().asPtr() == ptrEnd)
            // Is miri happy about the provenance?
            emptyStart.deref()
            buf.deref()
        }
    }

    @kotlin.test.Test
    public fun splitOffEmptyAddrMut() {
        withStackFrame { stackFrame ->
            val buf = BytesMut.from(UByteArray(1024) { 0u.toUByte() }.asSlice())
            val ptrStart = stackFrame.allocPtr(buf.deref())
            val ptrEnd = ptrStart.wrappingAdd(1024u.toUsize(), PrimitiveLayouts.U8)
            val emptyEnd = buf.splitOff(1024u.toUsize())
            check(emptyEnd.len() == 0u.toUsize())
            check(emptyEnd.deref().asPtr() == ptrEnd)
            buf.splitOff(0u.toUsize())
            check(buf.len() == 0u.toUsize())
            check(buf.deref().asPtr() == ptrStart)
            // Is miri happy about the provenance?
            emptyEnd.deref()
            buf.deref()
        }
    }

    @kotlin.test.Test
    public fun splitToEmptyAddrMut() {
        withStackFrame { stackFrame ->
            val buf = BytesMut.from(UByteArray(1024) { 0u.toUByte() }.asSlice())
            val ptrStart = stackFrame.allocPtr(buf.deref())
            val ptrEnd = ptrStart.wrappingAdd(1024u.toUsize(), PrimitiveLayouts.U8)
            val emptyStart = buf.splitTo(0u.toUsize())
            check(emptyStart.len() == 0u.toUsize())
            check(emptyStart.deref().asPtr() == ptrStart)
            buf.splitTo(1024u.toUsize())
            check(buf.len() == 0u.toUsize())
            check(buf.deref().asPtr() == ptrEnd)
            // Is miri happy about the provenance?
            emptyStart.deref()
            buf.deref()
        }
    }

    @kotlin.test.Test
    public fun ownedIsUniqueAlwaysFalse() {
        val b1 = Bytes.fromOwner(listOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte(), 5u.toUByte(), 6u.toUByte(), 7u.toUByte()))
        check(!b1.isUnique())
        // even if refCnt == 1
        val b2 = b1.clone()
        check(!b1.isUnique())
        check(!b2.isUnique())
        drop(b1)
        check(!b2.isUnique())
        // even if refCnt == 1
    }

    @kotlin.test.Test
    public fun ownedBufSharing() {
        val buf = listOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte(), 5u.toUByte(), 6u.toUByte(), 7u.toUByte())
        val b1 = Bytes.fromOwner(buf)
        val b2 = b1.clone()
        check(buf == b1.deref())
        check(buf == b2.deref())
        check(b1.deref().asPtr() == b2.deref().asPtr())
        check(b1.len() == b2.len())
        check(b1.len() == buf.size.toUsize())
    }

    @kotlin.test.Test
    public fun ownedBufSlicing() {
        val b1 = Bytes.fromOwner(SHORT)
        check(SHORT == b1.deref())
        val b2 = b1.slice(run { val rStart: Usize = 1u.toUsize(); val rEnd: Usize = (b1.len() - 1u); object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
        check(((SHORT).subList(1, (SHORT.size.toUsize() - 1u).toIndex())) == b2.deref())
        check(SHORT.asPtr().add(1u.toUsize(), PrimitiveLayouts.U8) == b2.deref().asPtr())
        check(SHORT.size.toUsize() - 2u == b2.len())
    }

    @kotlin.test.Test
    public fun ownedDroppedExactlyOnce() {
        val buf: UByteArray = ubyteArrayOf(1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte(), 5u.toUByte())
        val dropCounter = SharedAtomicCounter.new()
        val owner = OwnedTester.new(buf, dropCounter.clone(), 5u.toUsize())
        try {
            val b1 = Bytes.fromOwner(owner)
            val b2 = b1.clone()
            check(dropCounter.get() == 0u.toUsize())
            drop(b1)
            check(dropCounter.get() == 0u.toUsize())
            val b3 = b2.slice(run { val rStart: Usize = 1u.toUsize(); val rEnd: Usize = b2.len() - 1u; object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Included(rStart); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
            drop(b2)
            check(dropCounter.get() == 0u.toUsize())
            drop(b3)
            check(dropCounter.get() == 1u.toUsize())
        } finally {
            owner.drop()
        }
    }

    @kotlin.test.Test
    public fun ownedToMut() {
        val buf: UByteArray = ubyteArrayOf(0u.toUByte(), 1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte(), 5u.toUByte(), 6u.toUByte(), 7u.toUByte(), 8u.toUByte(), 9u.toUByte())
        val dropCounter = SharedAtomicCounter.new()
        val owner = OwnedTester.new(buf, dropCounter.clone(), 10u.toUsize())
        try {
            val b1 = Bytes.fromOwner(owner)
            // Holding an owner will fail converting to a BytesMut,
            // even when the bytes instance has a refCnt == 1.
            val b11 = b1.tryIntoMut().unwrapErr()
            // That said, it's still possible, just not cheap.
            val bm1: BytesMut = fromBytesMut(b11)
            val newBuf = bm1.deref()
            check(newBuf == buf.asList())
            // `.into<BytesMut>()` has correctly dropped the owner
            check(dropCounter.get() == 1u.toUsize())
        } finally {
            owner.drop()
        }
    }

    @kotlin.test.Test
    public fun ownedToVec() {
        val buf: UByteArray = ubyteArrayOf(0u.toUByte(), 1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte(), 5u.toUByte(), 6u.toUByte(), 7u.toUByte(), 8u.toUByte(), 9u.toUByte())
        val dropCounter = SharedAtomicCounter.new()
        val owner = OwnedTester.new(buf, dropCounter.clone(), 10u.toUsize())
        try {
            val b1 = Bytes.fromOwner(owner)
            val v1 = Vec.from(b1.deref(), PrimitiveLayouts.U8)
            check((v1).asSlice() == buf.asList())
            check((v1).asSlice() == b1.deref())
            drop(b1)
            check(dropCounter.get() == 1u.toUsize())
        } finally {
            owner.drop()
        }
    }

    @kotlin.test.Test
    public fun ownedIntoVec() {
        val dropCounter = SharedAtomicCounter.new()
        val buf: UByteArray = ubyteArrayOf(0u.toUByte(), 1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte(), 5u.toUByte(), 6u.toUByte(), 7u.toUByte(), 8u.toUByte(), 9u.toUByte())
        val owner = OwnedTester.new(buf, dropCounter.clone(), 10u.toUsize())
        try {
            val b1 = Bytes.fromOwner(owner)
            val v1: Vec<UByte, Global> = b1.deref().into()
            check((v1).asSlice() == buf.asList())
            // into() vec will copy out of the owner and drop it
            check(dropCounter.get() == 1u.toUsize())
        } finally {
            owner.drop()
        }
    }

    @kotlin.test.Test
    public fun ownedSafeDropOnAsRefPanic() {
        val buf: UByteArray = ubyteArrayOf(0u.toUByte(), 1u.toUByte(), 2u.toUByte(), 3u.toUByte(), 4u.toUByte(), 5u.toUByte(), 6u.toUByte(), 7u.toUByte(), 8u.toUByte(), 9u.toUByte())
        val dropCounter = SharedAtomicCounter.new()
        val owner = OwnedTester.new(buf, dropCounter.clone(), 10u.toUsize())
        try {
            owner.panicAsRef = true
            val result =
                try { Result.Ok<Any?, Throwable>((AssertUnwindSafe({
                    Bytes.fromOwner(owner)
                }))()) } catch (e: Throwable) { Result.Err<Any?, Throwable>(e) }
            check(result.isErr())
            check(dropCounter.get() == 1u.toUsize())
        } finally {
            owner.drop()
        }
    }

    /**
     * Test `BytesMut.put` reuses allocation of `Bytes`.
     */
    @kotlin.test.Test
    public fun bytesMutPutBytesSpecialization() {
        val vec = Vec.withCapacity<UByte>(1234u.toUsize(), PrimitiveLayouts.U8)
        vec.push(10u.toUByte())
        val capacity = vec.capacity()
        check(capacity >= 1234u)
        // Make `Bytes` backed by `Vec`.
        val bytes = Bytes.from(vec.asSlice())
        val bytesMut = BytesMut.new()
        bytesMut.put(bytes)
        // Check contents is correct.
        check(listOf(10u.toUByte()) == bytesMut.asRef())
        // If allocation is reused, capacity should be equal to original vec capacity.
        check(bytesMut.capacity() == capacity)
    }

    @kotlin.test.Test
    public fun bytesMutReserveOverflow() {
        kotlin.test.assertFails(block = fun() {
            val a = BytesMut.from("hello world".encodeToByteArray().map { it.toUByte() })
            val b = a.splitOff(5u.toUsize())
            // Ensure b becomes the unique owner of the backing storage
            drop(a)
            // Trigger overflow in newCap + offset inside reserve
            b.reserve(Usize.MAX_VALUE - 6u)
            // This call relies on the corrupted cap and may cause UB & HBO
            b.putU8(104u.toUByte())
        })
    }
}

private object ExtendPastLowerLimitOfSizeHintScope {
    // See https://github.com/tokio-rs/bytes/pull/674#pullrequestreview-1913035700
    public open class Iter<I>(
        public var value: I,
    ) : Iterable<UByte> {
        public var field0: I
            get() = value
            set(v) {
                value = v
            }

        override fun iterator(): Iterator<UByte> =
            object : AbstractIterator<UByte>() {
                override fun computeNext() {
                    when (val v = this@Iter.next()) {
                        null -> done()
                        else -> setNext(v)
                    }
                }
            }

        public open fun next(): UByte? = if (this.value.hasNext()) this.value.next() else null

        public open fun sizeHint(): Pair<Usize, Usize?> = Pair(5u.toUsize(), null)

        public companion object {
            public fun <I> typeLayout(typeLayoutI: TypeLayout<I>): StructTypeLayout<Iter<I>> {
                val structLayout =
                    StructLayout.compute(
                        name = "Iter",
                        fields = listOf(
                            FieldSpec("value", typeLayoutI.sizeBytes, typeLayoutI.alignBytes),
                        ),
                        repr = ReprKind.RUST,
                    )
                return StructTypeLayout(
                    structLayout,
                    { addr ->
                        Iter(
                            (typeLayoutI).readNative(addr + structLayout.offsetOf("value")),
                        )
                    },
                    { addr, value ->
                        (typeLayoutI).writeNative(addr + structLayout.offsetOf("value"), value.value)
                    },
                )
            }
        }
    }

    internal fun run() {
        val bytes = BytesMut.withCapacity(5u.toUsize())
        bytes.extend(Iter(List(10) { 0 }))
        check(bytes.len() == 10u.toUsize())
    }
}
