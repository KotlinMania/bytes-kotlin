// port-lint: source buf/vec_deque.rs
package io.github.kotlinmania.bytes.buf.vecdeque

import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.collections.vecdeque.VecDeque
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.ops.range.Bound
import io.github.kotlinmania.rustlang.core.ops.range.RangeBounds
import io.github.kotlinmania.rustlang.core.toUsize

public fun VecDeque<UByte, Global>.remaining(): Usize = this.len()

public fun VecDeque<UByte, Global>.chunk(): List<UByte> {
    val (s1, s2) = this.asSlices()
    return if (s1.isEmpty()) {
        s2
    } else {
        s1
    }
}

public fun VecDeque<UByte, Global>.chunksVectored(dst: MutableList<IoSlice>): Usize {
    if (this.isEmpty() || dst.isEmpty()) {
        return 0u.toUsize()
    }
    val (s1, s2) = this.asSlices()
    dst[0] = IoSlice.new(s1)
    if (s2.isEmpty() || dst.size.toUsize() == 1u.toUsize()) {
        return 1u.toUsize()
    }
    dst[1] = IoSlice.new(s2)
    return 2u.toUsize()
}

public fun VecDeque<UByte, Global>.advance(cnt: Usize) {
    this.drain(run { val rEnd: Usize = cnt; object : RangeBounds<Usize> { override fun startBound(): Bound<Usize> = Bound.Unbounded(); override fun endBound(): Bound<Usize> = Bound.Excluded(rEnd) } })
}
