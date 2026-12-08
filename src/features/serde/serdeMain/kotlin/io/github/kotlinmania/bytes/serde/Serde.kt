// port-lint: source serde.rs
package io.github.kotlinmania.bytes.serde

import io.github.kotlinmania.bytes.buf.iter.sizeHint
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.withCapacity
import io.github.kotlinmania.rustlang.core.cmp.min
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.copyFromSlice
import io.github.kotlinmania.serdecore.de.Deserialize
import io.github.kotlinmania.serdecore.de.Deserializer
import io.github.kotlinmania.serdecore.de.SeqAccess
import io.github.kotlinmania.serdecore.de.Visitor
import io.github.kotlinmania.serdecore.ser.Serialize
import io.github.kotlinmania.serdecore.ser.Serializer

public fun <S> Bytes.serialize(serializer: S): Result<Ok, Error> where S : Serializer = serializer.serializeBytes(this)

public open class BytesVisitor : Visitor {
    public open fun expecting(formatter: StringBuilder): Result<Unit, Error> = run { formatter.append("byte array"); Result.Ok<Unit, Error>(Unit) }

    public open fun <V> visitSeq(seq: V): Result<Bytes, Error> where V : SeqAccess {
        val len = min(seq.sizeHint().unwrapOr(0), 4096)
        val values: Vec<UByte, Global> = Vec.withCapacity(len.toInt())
        while (true) {
            val matchVal = when (val tryResult = seq.nextElement()) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<Bytes, Error>(tryResult.errValue()) }
            if (matchVal == null) break
            val value = matchVal
            values.push(value)
        }
        return Result.Ok<Bytes, Error>(Bytes.from(values))
    }

    public open fun <E> visitBytes(v: List<UByte>): Result<Bytes, E> where E : io.github.kotlinmania.serde.de.Error = Result.Ok<Bytes, E>(Bytes.copyFromSlice(v))

    public open fun <E> visitByteBuf(v: Vec<UByte, Global>): Result<Bytes, E> where E : io.github.kotlinmania.serde.de.Error = Result.Ok<Bytes, E>(Bytes.from(v))

    public open fun <E> visitStr(v: String): Result<Bytes, E> where E : io.github.kotlinmania.serde.de.Error = Result.Ok<Bytes, E>(Bytes.copyFromSlice(v.encodeToByteArray().map { it.toUByte() }))

    public open fun <E> visitString(v: RustAllocString): Result<Bytes, E> where E : io.github.kotlinmania.serde.de.Error = Result.Ok<Bytes, E>(Bytes.from(v.intoBytes()))

    public companion object
}

public fun <D> deserializeBytes(deserializer: D): Result<Bytes, Error> where D : Deserializer = deserializer.deserializeByteBuf(BytesVisitor())

public fun <S> BytesMut.serialize(serializer: S): Result<Ok, Error> where S : Serializer = serializer.serializeBytes(this)

public open class BytesMutVisitor : Visitor {
    public open fun expecting(formatter: StringBuilder): Result<Unit, Error> = run { formatter.append("byte array"); Result.Ok<Unit, Error>(Unit) }

    public open fun <V> visitSeq(seq: V): Result<BytesMut, Error> where V : SeqAccess {
        val len = min(seq.sizeHint().unwrapOr(0), 4096)
        val values: Vec<UByte, Global> = Vec.withCapacity(len.toInt())
        while (true) {
            val matchVal = when (val tryResult = seq.nextElement()) { is Result.Ok -> tryResult.okValue(); is Result.Err -> return Result.Err<BytesMut, Error>(tryResult.errValue()) }
            if (matchVal == null) break
            val value = matchVal
            values.push(value)
        }
        return Result.Ok<BytesMut, Error>(BytesMut.fromVec(values))
    }

    public open fun <E> visitBytes(v: List<UByte>): Result<BytesMut, E> where E : io.github.kotlinmania.serde.de.Error = Result.Ok<BytesMut, E>(BytesMut.from(v))

    public open fun <E> visitByteBuf(v: Vec<UByte, Global>): Result<BytesMut, E> where E : io.github.kotlinmania.serde.de.Error = Result.Ok<BytesMut, E>(BytesMut.fromVec(v))

    public open fun <E> visitStr(v: String): Result<BytesMut, E> where E : io.github.kotlinmania.serde.de.Error = Result.Ok<BytesMut, E>(BytesMut.from(v.encodeToByteArray().map { it.toUByte() }))

    public open fun <E> visitString(v: RustAllocString): Result<BytesMut, E> where E : io.github.kotlinmania.serde.de.Error = Result.Ok<BytesMut, E>(BytesMut.fromVec(v.intoBytes()))

    public companion object
}

public fun <D> deserializeBytesMut(deserializer: D): Result<BytesMut, Error> where D : Deserializer = deserializer.deserializeByteBuf(BytesMutVisitor())
