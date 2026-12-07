// port-lint: tests tests/test_serde.rs
package io.github.kotlinmania.bytes

import io.github.kotlinmania.serdetest.Token
import io.github.kotlinmania.serdetest.assertDeTokens
import io.github.kotlinmania.serdetest.assertDeTokensError
import kotlin.test.Test
import io.github.kotlinmania.serdetest.assertTokens as serdeAssertTokens

class SerdeTest {
    private fun assertTokens(
        value: Bytes,
        tokens: List<Token>,
    ) {
        serdeAssertTokens(value, Bytes, tokens)
    }

    private fun assertTokens(
        value: BytesMut,
        tokens: List<Token>,
    ) {
        serdeAssertTokens(value, BytesMut, tokens)
    }

    @Test
    fun testSerDeEmpty() {
        val b = Bytes.new()
        assertTokens(b, listOf(Token.Bytes(byteArrayOf())))
        val bMut = BytesMut.withCapacity(0)
        assertTokens(bMut, listOf(Token.Bytes(byteArrayOf())))
    }

    @Test
    fun testSerDe() {
        val b = Bytes.from("bytes".encodeToByteArray())
        assertTokens(b, listOf(Token.Bytes("bytes".encodeToByteArray())))
        val bMut = BytesMut.from("bytes".encodeToByteArray())
        assertTokens(bMut, listOf(Token.Bytes("bytes".encodeToByteArray())))
    }

    @Test
    fun testDeSeqUnsignedBytes() {
        val raw = byteArrayOf(0x00, 0x7f, 0x80.toByte(), 0xff.toByte())
        val seqTokens =
            listOf(
                Token.Seq(len = 4),
                Token.U8(0x00u),
                Token.U8(0x7fu),
                Token.U8(0x80u),
                Token.U8(0xffu),
                Token.SeqEnd,
            )
        assertDeTokens(Bytes.from(raw), Bytes, seqTokens)
        assertDeTokens(BytesMut.from(raw), BytesMut, seqTokens)

        val negativeTokens =
            listOf(
                Token.Seq(len = 1),
                Token.I8(-1),
                Token.SeqEnd,
            )
        assertDeTokensError(Bytes, negativeTokens, "invalid value: integer `-1`, expected u8")
        assertDeTokensError(BytesMut, negativeTokens, "invalid value: integer `-1`, expected u8")
    }
}
