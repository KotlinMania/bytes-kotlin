// port-lint: tests tests/test_buf.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.bytes.tests.testbuf

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout

// A random 64-byte ascii string, with the first 8 bytes altered to
// give valid representations of f32 and f64 (making them easier to compare)
// and negative signed numbers when interpreting as big endian
// (testing Sign Extension for `Buf.getInt' and`Buf.getIntNe`).
public val INPUT: List<UByte> = ubyteArrayOf(255u.toUByte(), 70u.toUByte(), 113u.toUByte(), 114u.toUByte(), 106u.toUByte(), 114u.toUByte(), 68u.toUByte(), 113u.toUByte(), 80u.toUByte(), 104u.toUByte(), 118u.toUByte(), 84u.toUByte(), 99u.toUByte(), 52u.toUByte(), 53u.toUByte(), 118u.toUByte(), 118u.toUByte(), 113u.toUByte(), 51u.toUByte(), 51u.toUByte(), 102u.toUByte(), 54u.toUByte(), 98u.toUByte(), 74u.toUByte(), 114u.toUByte(), 85u.toUByte(), 116u.toUByte(), 121u.toUByte(), 72u.toUByte(), 69u.toUByte(), 83u.toUByte(), 117u.toUByte(), 84u.toUByte(), 101u.toUByte(), 107u.toUByte(), 108u.toUByte(), 87u.toUByte(), 75u.toUByte(), 103u.toUByte(), 89u.toUByte(), 100u.toUByte(), 54u.toUByte(), 52u.toUByte(), 120u.toUByte(), 103u.toUByte(), 122u.toUByte(), 120u.toUByte(), 74u.toUByte(), 119u.toUByte(), 118u.toUByte(), 65u.toUByte(), 107u.toUByte(), 112u.toUByte(), 89u.toUByte(), 89u.toUByte(), 110u.toUByte(), 112u.toUByte(), 78u.toUByte(), 74u.toUByte(), 121u.toUByte(), 90u.toUByte(), 83u.toUByte(), 82u.toUByte(), 110u.toUByte()).asList()

public class TestBufTests {
    // This is intentional.
    @kotlin.test.Test
    public fun testDerefBufForwards() {
        TestDerefBufForwardsScope.run()
    }
}

private object TestDerefBufForwardsScope {
    public open class Special : Buf<Special> {
        public override fun remaining(): Usize {
            error("remaining")
        }

        public override fun chunk(): List<UByte> {
            error("chunk")
        }

        public override fun advance(cnt: Usize) {
            error("advance")
        }

        public override fun getU8(): UByte {
            // specialized!
            return 120u.toUByte()
        }

        public companion object {
            public val TYPE_LAYOUT: StructTypeLayout<Special> =
                StructTypeLayout(
                    StructLayout.compute(
                        name = "Special",
                        fields = emptyList(),
                        repr = ReprKind.RUST,
                    ),
                    { addr ->
                        Special()
                    },
                    { addr, value ->
                    },
                )

            public fun typeLayout(): StructTypeLayout<Special> = TYPE_LAYOUT
        }
    }

    internal fun run() {
        // these should all use the specialized method
        check(Special().getU8() == 120u.toUByte())
        check((((Special() as Any?) as Buf<*>)).getU8() == 120u.toUByte())
        check((((Special() as Any?) as Buf<*>)).getU8() == 120u.toUByte())
        check(Special().getU8() == 120u.toUByte())
    }
}
