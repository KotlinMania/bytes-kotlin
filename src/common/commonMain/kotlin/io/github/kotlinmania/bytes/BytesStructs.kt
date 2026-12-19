package io.github.kotlinmania.bytes

import io.github.kotlinmania.rustlang.core.Usize
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.result.Result

/**
 * Error type for the `try_get_` methods of [Buf].
 * Indicates that there were not enough remaining
 * bytes in the buffer while attempting
 * to get a value from a [Buf] with one
 * of the `try_get_` methods.
 */
public open class TryGetError(
    /**
     * The number of bytes necessary to get the value
     */
    public var requested: Usize,
    /**
     * The number of bytes available in the buffer
     */
    public var available: Usize,
) : Error {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is TryGetError) return false
        if (this.requested != other.requested) return false
        if (this.available != other.available) return false
        return true
    }

    override fun hashCode(): Int {
        var result = this.requested.hashCode()
        result = 31 * result + this.available.hashCode()
        return result
    }

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("Not enough bytes remaining in buffer to read value (requested ${this.requested} but only ${this.available} available)")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<TryGetError> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "TryGetError",
                    fields = listOf(
                        FieldSpec("requested", PrimitiveLayouts.USIZE.sizeBytes, PrimitiveLayouts.USIZE.alignBytes),
                        FieldSpec("available", PrimitiveLayouts.USIZE.sizeBytes, PrimitiveLayouts.USIZE.alignBytes),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    TryGetError(
                        (PrimitiveLayouts.USIZE).readNative(addr + TYPE_LAYOUT.structLayout.offsetOf("requested")),
                        (PrimitiveLayouts.USIZE).readNative(addr + TYPE_LAYOUT.structLayout.offsetOf("available")),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.USIZE).writeNative(addr + TYPE_LAYOUT.structLayout.offsetOf("requested"), value.requested)
                    (PrimitiveLayouts.USIZE).writeNative(addr + TYPE_LAYOUT.structLayout.offsetOf("available"), value.available)
                },
            )

        public fun typeLayout(): StructTypeLayout<TryGetError> = TYPE_LAYOUT
    }
}
