// port-lint: source client/legacy/connect/proxy/socks/v4/messages.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4.messages

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.buf.bufmut.BufMut
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.ParsingError
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.SerializeError
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddrV4
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len

/**
 * +-----+-----+----+----+----+----+----+----+-------------+------+------------+------+
 * |  VN |  CD | DSTPORT |        DSTIP      |    USERID   | NULL |   DOMAIN   | NULL |
 * +-----+-----+----+----+----+----+----+----+-------------+------+------------+------+
 * |  1  |  1  |    2    |         4         |   Variable  |  1   |  Variable  |   1  |
 * +-----+-----+----+----+----+----+----+----+-------------+------+------------+------+
 *                                                                ^^^^^^^^^^^^^^^^^^^^^
 *                                                   optional: only do if IP is 0.0.0.X
 */
public open class Request(
    public var value: Address,
) {
    public var field0: Address
        get() = value
        set(v) {
            value = v
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Request) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "Request(value=$value)"

    public open fun <B : BufMut> writeToBuf(buf: B): Result<Int, SerializeError> {
        return when (val matchVal = this.value) {
            is Address.Socket -> {
                val (socket) = matchVal
                if (buf.remainingMut() < 9) {
                    return Result.Err<Int, SerializeError>(SerializeError.WouldOverflow)
                }
                buf.putU8(0x04u.toUByte())
                // Version
                buf.putU8(0x01u.toUByte())
                // CONNECT
                buf.putU16(socket.port())
                // Port
                buf.putSlice(socket.ip().octets())
                // IP
                buf.putU8(0x00u.toUByte())
                // NULL terminating an empty USERID
                Result.Ok<Int, SerializeError>(9)
            }
            is Address.Domain -> {
                val (domain, port) = matchVal
                if (buf.remainingMut() < 9 + domain.len() + 1) {
                    return Result.Err<Int, SerializeError>(SerializeError.WouldOverflow)
                }
                buf.putU8(0x04u.toUByte())
                // Version
                buf.putU8(0x01u.toUByte())
                // CONNECT
                buf.putU16(port)
                // Port
                buf.putSlice(listOf(0x00u.toUByte(), 0x00u.toUByte(), 0x00u.toUByte(), 0xFFu.toUByte()))
                // Invalid IP
                buf.putU8(0x00u.toUByte())
                // NULL terminating an empty USERID
                buf.putSlice(domain.asBytes())
                // Domain
                buf.putU8(0x00u.toUByte())
                // NULL
                Result.Ok<Int, SerializeError>(9 + domain.len() + 1)
            }
        }
    }

    public companion object
}

/**
 * +-----+-----+----+----+----+----+----+----+
 * |  VN |  CD | DSTPORT |       DSTIP       |
 * +-----+-----+----+----+----+----+----+----+
 * |  1  |  1  |    2    |         4         |
 * +-----+-----+----+----+----+----+----+----+
 *             ^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^^
 *              ignore: only for SOCKSv4 BIND
 */
public open class Response(
    public var value: Status,
) {
    public var field0: Status
        get() = value
        set(v) {
            value = v
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Response) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "Response(value=$value)"

    public companion object {
        public fun tryFrom(buf: List<UByte>): Result<Response, ParsingError> {
            if (buf.remaining() < 8) {
                return Result.Err<Response, ParsingError>(ParsingError.Incomplete)
            }
            if (buf.getU8() != 0x00) {
                return Result.Err<Response, ParsingError>(ParsingError.Other)
            }
            val status = when (val tryResult = buf.getU8().tryInto()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Response, ParsingError>(tryResult.errValue()) }
            run {
                val port = buf.getU16()
                val ip = MutableList(4) { 0 }
                buf.copyToSlice(ip)
                SocketAddrV4.new(ip.into(), port)
            }
            return Result.Ok<Response, ParsingError>(Response(status))
        }
    }
}

public sealed class Address {
    public data class Socket(
        public var value: SocketAddrV4,
    ) : Address()
    public data class Domain(
        public var field0: RustAllocString,
        public var field1: UShort,
    ) : Address()

    public fun rustEquals(other: Address): Boolean = this == other
}

public sealed class Status(
    public val value: Int,
) {
    public data object Success : Status(90)
    public data object Failed : Status(91)
    public data object IdentFailure : Status(92)
    public data object IdentMismatch : Status(93)

    public fun rustEquals(other: Status): Boolean = this == other

    public fun toByte(): Byte = value.toByte()

    public fun toUByte(): UByte = value.toUByte()

    public fun toShort(): Short = value.toShort()

    public fun toUShort(): UShort = value.toUShort()

    public fun toInt(): Int = value

    public fun toUInt(): UInt = value.toUInt()

    public fun toLong(): Long = value.toLong()

    public fun toULong(): ULong = value.toULong()

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            f.append(when (this) {
                Status.Success -> "success"
                Status.Failed -> "server failed to execute command"
                Status.IdentFailure -> "server ident service failed"
                Status.IdentMismatch -> "server ident service did not recognise client identifier"
            })
            Result.Ok<Unit, Error>(Unit)
        }

    final override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun tryFrom(byte: UByte): Result<Status, ParsingError> {
            return Result.Ok<Status, ParsingError>(when (byte) {
                90u.toUByte() -> Status.Success
                91u.toUByte() -> Status.Failed
                92u.toUByte() -> Status.IdentFailure
                93u.toUByte() -> Status.IdentMismatch
                else -> {
                    return Result.Err<Status, ParsingError>(ParsingError.Other)
                }
            })
        }
    }
}
