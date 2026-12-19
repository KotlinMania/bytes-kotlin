// port-lint: source buf/chain.rs
package io.github.kotlinmania.bytes.buf.chain

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.buf.bufmut.BufMut
import io.github.kotlinmania.bytes.buf.iter.IntoIter
import io.github.kotlinmania.bytes.buf.take.asBuf
import io.github.kotlinmania.bytes.buf.uninitslice.UninitSlice
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.num.saturatingAdd
import io.github.kotlinmania.rustlang.core.toUsize

public typealias Item = UByte

/**
 * A `Chain` sequences two buffers.
 *
 * `Chain` is an adapter that links two underlying buffers and provides a
 * continuous view across both buffers. It is able to sequence either immutable
 * buffers ([Buf] values) or mutable buffers ([BufMut] values).
 *
 * This struct is generally created by calling [Buf.chain]. Please see that
 * function's documentation for more detail.
 *
 * # Examples
 *
 * ```kotlin
 * import bytes.Buf
 * import bytes.Bytes
 *
 * var buf = ("hello ".encodeToByteArray().toUByteArray()).chain("world".encodeToByteArray().toUByteArray())
 * val full: Bytes = buf.copyToBytes(11)
 * check(full == "hello world".encodeToByteArray().toUByteArray())
 * ```
 *
 * [Buf.chain]: Buf.chain
 */
public open class Chain<T, U>(
    public var a: T,
    public var b: U,
) {
    override fun toString(): String = "Chain { a: $a, b: $b }"

    /**
     * Gets a reference to the first underlying `Buf`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * val buf = ("hello".encodeToByteArray().toUByteArray()).chain("world".encodeToByteArray().toUByteArray())
     * check(buf.firstRef() == "hello".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun firstRef(): T = this.a

    /**
     * Gets a mutable reference to the first underlying `Buf`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = ("hello".encodeToByteArray().toUByteArray()).chain("world".encodeToByteArray().toUByteArray())
     * buf.firstMut().advance(1)
     * val full = buf.copyToBytes(9)
     * check(full == "elloworld".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun firstMut(): kotlin.reflect.KMutableProperty0<T> {
        return this::a
    }

    /**
     * Gets a reference to the last underlying `Buf`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * val buf = ("hello".encodeToByteArray().toUByteArray()).chain("world".encodeToByteArray().toUByteArray())
     * check(buf.lastRef() == "world".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun lastRef(): U = this.b

    /**
     * Gets a mutable reference to the last underlying `Buf`.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * var buf = ("hello ".encodeToByteArray().toUByteArray()).chain("world".encodeToByteArray().toUByteArray())
     * buf.lastMut().advance(1)
     * val full = buf.copyToBytes(10)
     * check(full == "hello orld".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun lastMut(): kotlin.reflect.KMutableProperty0<U> {
        return this::b
    }

    /**
     * Consumes this `Chain`, returning the underlying values.
     *
     * # Examples
     *
     * ```kotlin
     * import bytes.Buf
     *
     * val chain = ("hello".encodeToByteArray().toUByteArray()).chain("world".encodeToByteArray().toUByteArray())
     * val (first, last) = chain.intoInner()
     * check(first == "hello".encodeToByteArray().toUByteArray())
     * check(last == "world".encodeToByteArray().toUByteArray())
     * ```
     */
    public open fun intoInner(): Pair<T, U> = Pair(this.a, this.b)

    public companion object {
        /**
         * Creates a new `Chain` sequencing the provided values.
         */
        public fun <T, U> new(a: T, b: U): Chain<T, U> = Chain(a = a, b = b)
    }
}

public fun <T, U> Chain<T, U>.remaining(): Usize where T : Buf<T>, U : Buf<U> = this.a.remaining().saturatingAdd(this.b.remaining())

public fun <T, U> Chain<T, U>.chunk(): List<UByte> where T : Buf<T>, U : Buf<U> =
    if (this.a.hasRemaining()) {
        this.a.chunk()
    } else {
        this.b.chunk()
    }

public fun <T, U> Chain<T, U>.advance(cnt: Usize) where T : Buf<T>, U : Buf<U> {
    var cnt1 = cnt
    val aRem = this.a.remaining()
    if (aRem != 0u.toUsize()) {
        if (aRem >= cnt1) {
            this.a.advance(cnt1)
            return
        }
        // Consume what is left of a
        this.a.advance(aRem)
        cnt1 -= aRem
    }
    this.b.advance(cnt1)
}

public fun <T, U> Chain<T, U>.chunksVectored(dst: MutableList<IoSlice>): Usize where T : Buf<T>, U : Buf<U> {
    var n = this.a.chunksVectored(dst)
    n += this.b.chunksVectored(dst.subList(n.toIndex(), dst.size))
    return n
}

public fun <T, U> Chain<T, U>.copyToBytes(len: Usize): Bytes where T : Buf<T>, U : Buf<U> {
    val aRem = this.a.remaining()
    return if (aRem >= len) {
        this.a.copyToBytes(len)
    } else if (aRem == 0u.toUsize()) {
        this.b.copyToBytes(len)
    } else {
        check(len - aRem <= this.b.remaining()) { "`len` greater than remaining" }
        val ret = BytesMut.withCapacity(len)
        ret.put(this.a)
        ret.put((this.b).take(len - aRem).asBuf())
        ret.freeze()
    }
}

internal class ChainBufAdapter<T, U>(
    private val value: Chain<T, U>,
) : Buf<ChainBufAdapter<T, U>> where T : Buf<T>, U : Buf<U> {
    public override fun remaining(): Usize = this.value.remaining()

    public override fun chunk(): List<UByte> = this.value.chunk()

    public override fun advance(cnt: Usize) = this.value.advance(cnt)

    public override fun chunksVectored(dst: MutableList<IoSlice>): Usize = this.value.chunksVectored(dst)

    public override fun copyToBytes(len: Usize): Bytes = this.value.copyToBytes(len)
}

internal fun <T, U> Chain<T, U>.asBuf(): ChainBufAdapter<T, U> where T : Buf<T>, U : Buf<U> = ChainBufAdapter<T, U>(this)

public fun <T, U> Chain<T, U>.remainingMut(): Usize where T : BufMut<T>, U : BufMut<U> = this.a.remainingMut().saturatingAdd(this.b.remainingMut())

public fun <T, U> Chain<T, U>.chunkMut(): UninitSlice where T : BufMut<T>, U : BufMut<U> =
    if (this.a.hasRemainingMut()) {
        this.a.chunkMut()
    } else {
        this.b.chunkMut()
    }

public fun <T, U> Chain<T, U>.advanceMut(cnt: Usize) where T : BufMut<T>, U : BufMut<U> {
    var cnt1 = cnt
    val aRem = this.a.remainingMut()
    if (aRem != 0u.toUsize()) {
        if (aRem >= cnt1) {
            this.a.advanceMut(cnt1)
            return
        }
        // Consume what is left of a
        this.a.advanceMut(aRem)
        cnt1 -= aRem
    }
    this.b.advanceMut(cnt1)
}

internal class ChainBufMutAdapter<T, U>(
    private val value: Chain<T, U>,
) : BufMut<ChainBufMutAdapter<T, U>> where T : BufMut<T>, U : BufMut<U> {
    public override fun remainingMut(): Usize = this.value.remainingMut()

    public override fun chunkMut(): UninitSlice = this.value.chunkMut()

    public override fun advanceMut(cnt: Usize) = this.value.advanceMut(cnt)
}

internal fun <T, U> Chain<T, U>.asBufMut(): ChainBufMutAdapter<T, U> where T : BufMut<T>, U : BufMut<U> = ChainBufMutAdapter<T, U>(this)

public fun <T, U> Chain<T, U>.intoIter(): IntoIter<Chain<T, U>> where T : Buf<T>, U : Buf<U> = IntoIter.new(this)
