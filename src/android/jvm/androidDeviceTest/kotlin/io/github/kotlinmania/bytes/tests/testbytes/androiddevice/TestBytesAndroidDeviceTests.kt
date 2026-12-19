// port-lint: tests tests/test_bytes.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testbytes.androiddevice

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.convert.AsRef
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.slice.copyFromSlice
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.toUsize
import io.github.kotlinmania.rustlang.std.sync.barrier.Barrier
import io.github.kotlinmania.rustlang.std.thread.functions.spawn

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

public class TestBytesAndroidDeviceTests {
    // Only run these tests on little endian systems. CI uses qemu for testing
    // big endian... and qemu doesn't really support threading all that well.
    // wasm without experimental threads proposal doesn't support threads
    @kotlin.test.Test
    public fun stress() {
        val THREADS: Usize = 8u.toUsize()
        val ITERS: Usize =
            if (false) {
                100u.toUsize()
            } else {
                1000u.toUsize()
            }
        for (i in 0u.toUsize() until ITERS) {
            val data = run { val repeatElem0 = i.toUByte(); List(256) { repeatElem0 } }
            val buf = Bytes.copyFromSlice(data.asList())
            val barrier = Barrier.new(THREADS)
            val joins = Vec.withCapacity(THREADS)
            for (ignored in 0u.toUsize() until THREADS) {
                val c = barrier.clone()
                val buf1 = buf.clone()
                joins.push(
                    spawn({
                        c.wait()
                        val buf2: Bytes = buf1.clone()
                        drop(buf2)
                    }),
                )
            }
            for (th in joins) {
                th.join().unwrap()
            }
            check(buf == data.asList())
        }
    }
}
