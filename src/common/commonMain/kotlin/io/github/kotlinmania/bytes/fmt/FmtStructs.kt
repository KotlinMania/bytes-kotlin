package io.github.kotlinmania.bytes.fmt

/**
 * `BytesRef` is not a part of public API of bytes crate.
 */
public open class BytesRef(
    public var value: List<UByte>,
) {
    public var field0: List<UByte>
        get() = value
        set(v) {
            value = v
        }

    public companion object
}
