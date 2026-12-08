// port-lint: source buf/vec_deque.rs
package io.github.kotlinmania.bytes.buf.vecdeque

import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.core.ops.range.Bound
import io.github.kotlinmania.rustlang.core.ops.range.RangeBounds
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len

public fun VecDeque<UByte, Global>.remaining(): Int = this.len()

public fun VecDeque<UByte, Global>.chunk(): List<UByte> {
    val (s1, s2) = this.asSlices()
    return if (s1.isEmpty()) {
        s2
    } else {
        s1
    }
}

public fun VecDeque<UByte, Global>.advance(cnt: Int) {
    this.drain(run { val rEnd: Int = cnt; object : RangeBounds<Int> { override fun startBound(): Bound<Int> = Bound.Unbounded(); override fun endBound(): Bound<Int> = Bound.Excluded(rEnd) } })
}
