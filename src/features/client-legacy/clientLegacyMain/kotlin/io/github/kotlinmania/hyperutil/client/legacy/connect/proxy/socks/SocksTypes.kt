package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks

import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4.SocksV4Error
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.SocksV5Error
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result

public sealed class SocksError<C> : io.github.kotlinmania.rustlang.core.error.Error {
    public data class Inner<C>(
        public var value: C,
    ) : SocksError<C>()
    public data class Io<C>(
        public var value: Error,
    ) : SocksError<C>()
    public class DnsFailure<C>() : SocksError<C>()
    public class MissingHost<C>() : SocksError<C>()
    public class MissingPort<C>() : SocksError<C>()
    public data class V4<C>(
        public var value: SocksV4Error,
    ) : SocksError<C>()
    public data class V5<C>(
        public var value: SocksV5Error,
    ) : SocksError<C>()
    public data class Parsing<C>(
        public var value: ParsingError,
    ) : SocksError<C>()
    public data class Serialize<C>(
        public var value: SerializeError,
    ) : SocksError<C>()

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
        f.append("SOCKS error: ")
        return when (this) {
            is SocksError.Inner -> run {
                f.append("failed to create underlying connection")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is SocksError.Io -> run {
                f.append("io error during SOCKS handshake")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is SocksError.DnsFailure -> run {
                f.append("could not resolve to acceptable address type")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is SocksError.MissingHost -> run {
                f.append("missing destination host")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is SocksError.MissingPort -> run {
                f.append("missing destination port")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is SocksError.Parsing -> run {
                f.append("failed parsing server response")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is SocksError.Serialize -> run {
                f.append("failed serialize request")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is SocksError.V4 -> {
                val (e) = this
                e.fmt(f)
            }
            is SocksError.V5 -> {
                val (e1) = this
                e1.fmt(f)
            }
        }
    }

    final override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun <C> from(err: Error): SocksError<C> = SocksError.Io(err)

        public fun <C> from(err: ParsingError): SocksError<C> = SocksError.Parsing(err)

        public fun <C> from(err: SerializeError): SocksError<C> = SocksError.Serialize(err)

        public fun <C> from(err: SocksV4Error): SocksError<C> = SocksError.V4(err)

        public fun <C> from(err: SocksV5Error): SocksError<C> = SocksError.V5(err)
    }
}

public sealed class ParsingError {
    public data object Incomplete : ParsingError()
    public data object WouldOverflow : ParsingError()
    public data object Other : ParsingError()

    private fun kmDiscriminant(): Int =
        when (this) {
            Incomplete -> 0
            WouldOverflow -> 1
            Other -> 2
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()
}

public sealed class SerializeError {
    public data object WouldOverflow : SerializeError()

    private fun kmDiscriminant(): Int =
        when (this) {
            WouldOverflow -> 0
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()
}

public typealias BoxHandshaking<T, E> = Pin<Future<Result<T, SocksError<E>>>>
