// port-lint: tests tests/test_iter.rs
package io.github.kotlinmania.bytes.tests.testiter

import io.github.kotlinmania.bytes.buf.iter.IntoIter
import io.github.kotlinmania.bytes.buf.iter.sizeHint
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.rustlang.core.toUsize

public class TestIterTests {
    @kotlin.test.Test
    public fun iterLen() {
        val buf = Bytes.fromStatic("hello world".encodeToByteArray().map { it.toUByte() })
        val iter = IntoIter.new(buf)
        check(iter.sizeHint() == Pair(11u.toUsize(), 11u.toUsize()))
        check(iter.len() == 11u.toUsize())
    }

    @kotlin.test.Test
    public fun emptyIterLen() {
        val buf = Bytes.new()
        val iter = IntoIter.new(buf)
        check(iter.sizeHint() == Pair(0u.toUsize(), 0u.toUsize()))
        check(iter.len() == 0u.toUsize())
    }
}
