// port-lint: tests tests/test_reader.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testreader

import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts

public class TestReaderTests {
    @kotlin.test.Test
    public fun read() {
        val buf1 = "hello ".encodeToByteArray().toUByteArray()
        val buf2 = "world".encodeToByteArray().toUByteArray()
        val buf = buf1.chain(buf2)
        // Disambiguate with Read.chain
        val buffer = Vec.new<UByte>(PrimitiveLayouts.U8)
        buf.reader().readToEnd(buffer).unwrap()
        check("hello world".encodeToByteArray().map { it.toUByte() } == (buffer).asSlice())
    }

    @kotlin.test.Test
    public fun bufRead() {
        val buf1 = "hell".encodeToByteArray().toUByteArray()
        val buf2 = "o\nworld".encodeToByteArray().toUByteArray()
        val reader = buf1.chain(buf2).reader()
        val line = String.new()
        reader.readLine(line).unwrap()
        check("hello\n" == line.asStr())
        line.clear()
        reader.readLine(line).unwrap()
        check("world" == line.asStr())
    }

    @kotlin.test.Test
    public fun getMut() {
        val buf = "hello world".encodeToByteArray().toUByteArray()
        val reader = buf.reader()
        val bufMut = reader.getMut()
        check(11 == bufMut.remaining())
        check(("hello world".encodeToByteArray().toUByteArray()).contentEquals(bufMut))
    }
}
