// port-lint: source client/legacy/connect/proxy/socks/v5/messages.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.buf.bufmut.BufMut
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.ParsingError
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.SerializeError
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TransparentTypeLayout
import io.github.kotlinmania.rustlang.core.mem.TypeLayout
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.fromUtf8
import io.github.kotlinmania.rustlang.core.str.len

/**
 *  +----+----------+----------+
 * |VER | NMETHODS | METHODS  |
 * +----+----------+----------+
 * | 1  |    1     | 1 to 255 |
 * +----+----------+----------+
 */
public open class NegotiationReq(
    public var value: AuthMethod,
) {
    public var field0: AuthMethod
        get() = value
        set(v) {
            value = v
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NegotiationReq) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "NegotiationReq(value=$value)"

    public open fun writeToBuf(buf: BytesMut): Result<Int, SerializeError> {
        if (buf.capacity() - buf.len() < 3) {
            return Result.Err<Int, SerializeError>(SerializeError.WouldOverflow)
        }
        buf.putU8(0x05)
        // Version
        buf.putU8(0x01)
        // Number of authentication methods
        buf.putU8(this.value.toUByte())
        // Authentication method
        return Result.Ok<Int, SerializeError>(3)
    }

    public companion object
}

/**
 * +----+--------+
 * |VER | METHOD |
 * +----+--------+
 * | 1  |   1    |
 * +----+--------+
 */
public open class NegotiationRes(
    public var value: AuthMethod,
) {
    public var field0: AuthMethod
        get() = value
        set(v) {
            value = v
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is NegotiationRes) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "NegotiationRes(value=$value)"

    public companion object {
        public fun tryFrom(buf: List<UByte>): Result<NegotiationRes, ParsingError> {
            if (buf.remaining() < 2) {
                return Result.Err<NegotiationRes, ParsingError>(ParsingError.Incomplete)
            }
            if (buf.getU8() != 0x05) {
                return Result.Err<NegotiationRes, ParsingError>(ParsingError.Other)
            }
            val method = when (val tryResult = buf.getU8().tryInto()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<NegotiationRes, ParsingError>(tryResult.errValue()) }
            return Result.Ok<NegotiationRes, ParsingError>(NegotiationRes(method))
        }
    }
}

/**
 * +----+------+----------+------+----------+
 * |VER | ULEN |  UNAME   | PLEN |  PASSWD  |
 * +----+------+----------+------+----------+
 * | 1  |  1   | 1 to 255 |  1   | 1 to 255 |
 * +----+------+----------+------+----------+
 */
public open class AuthenticationReq(
    public var field0: String,
    public var field1: String,
) {
    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AuthenticationReq) return false
        if (this.field0 != other.field0) return false
        if (this.field1 != other.field1) return false
        return true
    }

    override fun hashCode(): Int {
        var result = this.field0.hashCode()
        result = 31 * result + this.field1.hashCode()
        return result
    }

    override fun toString(): String = "AuthenticationReq(field0=$field0, field1=$field1)"

    public open fun writeToBuf(buf: BytesMut): Result<Int, SerializeError> {
        if (buf.capacity() - buf.len() < 3 + this.field0.length + this.field1.length) {
            return Result.Err<Int, SerializeError>(SerializeError.WouldOverflow)
        }
        buf.putU8(0x01)
        // Version
        buf.putU8(this.field0.length.toUByte())
        // Username length (guaranteed to be 255 or less)
        buf.putSlice(this.field0.encodeToByteArray().map { it.toUByte() })
        // Username
        buf.putU8(this.field1.length.toUByte())
        // Password length (guaranteed to be 255 or less)
        buf.putSlice(this.field1.encodeToByteArray().map { it.toUByte() })
        // Password
        return Result.Ok<Int, SerializeError>(3 + this.field0.length + this.field1.length)
    }

    public companion object
}

/**
 * +----+--------+
 * |VER | STATUS |
 * +----+--------+
 * | 1  |   1    |
 * +----+--------+
 */
public open class AuthenticationRes(
    public var value: Boolean,
) {
    public var field0: Boolean
        get() = value
        set(v) {
            value = v
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is AuthenticationRes) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "AuthenticationRes(value=$value)"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<AuthenticationRes> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "AuthenticationRes",
                    fields = listOf(
                        FieldSpec("value", 1L, 1L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    AuthenticationRes(
                        (PrimitiveLayouts.BOOL).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.BOOL).writeNative(addr, value.value)
                },
            )

        public fun typeLayout(): StructTypeLayout<AuthenticationRes> = TYPE_LAYOUT

        public fun tryFrom(buf: List<UByte>): Result<AuthenticationRes, ParsingError> {
            if (buf.remaining() < 2) {
                return Result.Err<AuthenticationRes, ParsingError>(ParsingError.Incomplete)
            }
            if (buf.getU8() != 0x01) {
                return Result.Err<AuthenticationRes, ParsingError>(ParsingError.Other)
            }
            return if (buf.getU8() == 0) {
                Result.Ok<AuthenticationRes, ParsingError>(AuthenticationRes(true))
            } else {
                Result.Ok<AuthenticationRes, ParsingError>(AuthenticationRes(false))
            }
        }
    }
}

/**
 * +----+-----+-------+------+----------+----------+
 * |VER | CMD |  RSV  | ATYP | DST.ADDR | DST.PORT |
 * +----+-----+-------+------+----------+----------+
 * | 1  |  1  | X'00' |  1   | Variable |    2     |
 * +----+-----+-------+------+----------+----------+
 */
public open class ProxyReq(
    public var value: Address,
) {
    public var field0: Address
        get() = value
        set(v) {
            value = v
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProxyReq) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "ProxyReq(value=$value)"

    public open fun writeToBuf(buf: BytesMut): Result<Int, SerializeError> {
        val addrLen =
            run {
                val matchVal = this.value
                when {
                    matchVal is Address.Socket && matchVal.value is SocketAddr.V4 -> 1 + 4 + 2
                    matchVal is Address.Socket && matchVal.value is SocketAddr.V6 -> 1 + 16 + 2
                    matchVal is Address.Domain -> {
                        val (domain, _) = matchVal
                        1 + 1 + domain.len() + 2
                    }
                    else -> error("unreachable")
                }
            }
        if (buf.capacity() - buf.len() < 3 + addrLen) {
            return Result.Err<Int, SerializeError>(SerializeError.WouldOverflow)
        }
        buf.putU8(0x05)
        // Version
        buf.putU8(0x01)
        // TCP tunneling command
        buf.putU8(0x00)
        // Reserved
        this.value.writeToBuf(buf)
        // Address
        return Result.Ok<Int, SerializeError>(3 + addrLen)
    }

    public companion object
}

/**
 * +----+-----+-------+------+----------+----------+
 * |VER | REP |  RSV  | ATYP | BND.ADDR | BND.PORT |
 * +----+-----+-------+------+----------+----------+
 * | 1  |  1  | X'00' |  1   | Variable |    2     |
 * +----+-----+-------+------+----------+----------+
 */
public open class ProxyRes(
    public var value: Status,
) {
    public var field0: Status
        get() = value
        set(v) {
            value = v
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is ProxyRes) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "ProxyRes(value=$value)"

    public companion object {
        public fun tryFrom(buf: List<UByte>): Result<ProxyRes, ParsingError> {
            if (buf.remaining() < 3) {
                return Result.Err<ProxyRes, ParsingError>(ParsingError.Incomplete)
            }
            // VER
            if (buf.getU8() != 0x05) {
                return Result.Err<ProxyRes, ParsingError>(ParsingError.Other)
            }
            // REP
            val status = when (val tryResult = buf.getU8().tryInto()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<ProxyRes, ParsingError>(tryResult.errValue()) }
            // RSV
            if (buf.getU8() != 0x00) {
                return Result.Err<ProxyRes, ParsingError>(ParsingError.Other)
            }
            // ATYP + ADDR
            when (val tryResult = Address.tryFrom(buf)) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<ProxyRes, ParsingError>(tryResult.errValue())
            }
            return Result.Ok<ProxyRes, ParsingError>(ProxyRes(status))
        }
    }
}

public sealed class AuthMethod(
    public val value: UByte,
) {
    public data object NoAuth : AuthMethod(0x00u.toUByte())
    public data object UserPass : AuthMethod(0x02u.toUByte())
    public data object NoneAcceptable : AuthMethod(0xFFu.toUByte())

    public fun rustEquals(other: AuthMethod): Boolean = this == other

    public fun toByte(): Byte = value.toByte()

    public fun toUByte(): UByte = value

    public fun toShort(): Short = value.toShort()

    public fun toUShort(): UShort = value.toUShort()

    public fun toInt(): Int = value.toInt()

    public fun toUInt(): UInt = value.toUInt()

    public fun toLong(): Long = value.toLong()

    public fun toULong(): ULong = value.toULong()

    public companion object {
        public fun typeLayout(): TypeLayout<AuthMethod> =
            TransparentTypeLayout<AuthMethod, UByte>(PrimitiveLayouts.U8, { discriminant ->
                when (discriminant) {
                    AuthMethod.NoAuth.value -> AuthMethod.NoAuth
                    AuthMethod.UserPass.value -> AuthMethod.UserPass
                    AuthMethod.NoneAcceptable.value -> AuthMethod.NoneAcceptable
                    else -> throw IllegalArgumentException("Invalid AuthMethod discriminant: " + discriminant)
                }
            }, { it.value })

        public fun tryFrom(byte: UByte): Result<AuthMethod, ParsingError> {
            return Result.Ok<AuthMethod, ParsingError>(when (byte) {
                0x00u.toUByte() -> AuthMethod.NoAuth
                0x02u.toUByte() -> AuthMethod.UserPass
                0xFFu.toUByte() -> AuthMethod.NoneAcceptable
                else -> {
                    return Result.Err<AuthMethod, ParsingError>(ParsingError.Other)
                }
            })
        }
    }
}

public sealed class Address {
    public data class Socket(
        public var value: SocketAddr,
    ) : Address()
    public data class Domain(
        public var field0: RustAllocString,
        public var field1: UShort,
    ) : Address()

    public fun rustEquals(other: Address): Boolean = this == other

    public open fun writeToBuf(buf: BytesMut): Result<Int, SerializeError> {
        return when {
            this is Address.Socket && (this as Address.Socket).value is SocketAddr.V4 -> {
                val (v4) = this.value as SocketAddr.V4<*>
                if (buf.capacity() - buf.len() < 1 + 4 + 2) {
                    return Result.Err<Int, SerializeError>(SerializeError.WouldOverflow)
                }
                buf.putU8(0x01)
                buf.putSlice(v4.ip().octets())
                buf.putU16(v4.port())
                // Network Order/BigEndian for port
                Result.Ok<Int, SerializeError>(7)
            }
            this is Address.Socket && (this as Address.Socket).value is SocketAddr.V6 -> {
                val (v6) = this.value as SocketAddr.V6
                if (buf.capacity() - buf.len() < 1 + 16 + 2) {
                    return Result.Err<Int, SerializeError>(SerializeError.WouldOverflow)
                }
                buf.putU8(0x04)
                buf.putSlice(v6.ip().octets())
                buf.putU16(v6.port())
                // Network Order/BigEndian for port
                Result.Ok<Int, SerializeError>(19)
            }
            this is Address.Domain -> {
                val (domain, port) = this
                if (buf.capacity() - buf.len() < 1 + 1 + domain.len() + 2) {
                    return Result.Err<Int, SerializeError>(SerializeError.WouldOverflow)
                }
                buf.putU8(0x03)
                buf.putU8(domain.len().toUByte())
                // Guarenteed to be less than 255
                buf.putSlice(domain.asBytes())
                buf.putU16(port)
                Result.Ok<Int, SerializeError>(4 + domain.len())
            }
            else -> error("unreachable")
        }
    }

    public companion object {
        public fun tryFrom(buf: List<UByte>): Result<Address, ParsingError> {
            if (buf.remaining() < 2) {
                return Result.Err<Address, ParsingError>(ParsingError.Incomplete)
            }
            return Result.Ok<Address, ParsingError>(when (buf.getU8()) {
                // IPv4
                0x01 -> {
                    val ip = MutableList(4) { 0 }
                    if (buf.remaining() < 6) {
                        return Result.Err<Address, ParsingError>(ParsingError.Incomplete)
                    }
                    buf.copyToSlice(ip)
                    val port = buf.getU16()
                    Address.Socket(SocketAddr.new(ip.into(), port))
                }
                // Domain
                0x03 -> {
                    val len = buf.getU8().toInt()
                    if (len == 0) {
                        return Result.Err<Address, ParsingError>(ParsingError.Other)
                    } else if (buf.remaining() < len + 2) {
                        return Result.Err<Address, ParsingError>(ParsingError.Incomplete)
                    }
                    val domain = when (val tryResult = fromUtf8(buf.chunk()[0 until len]).mapErr({ ParsingError.Other })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Address, ParsingError>(tryResult.errValue()) }.toString()
                    buf.advance(len)
                    val port1 = buf.getU16()
                    Address.Domain(domain, port1)
                }
                // IPv6
                0x04 -> {
                    val ip1 = MutableList(16) { 0 }
                    if (buf.remaining() < 18) {
                        return Result.Err<Address, ParsingError>(ParsingError.Incomplete)
                    }
                    buf.copyToSlice(ip1)
                    val port2 = buf.getU16()
                    Address.Socket(SocketAddr.new(ip1.into(), port2))
                }
                else -> {
                    return Result.Err<Address, ParsingError>(ParsingError.Other)
                }
            })
        }
    }
}

public sealed class Status {
    public data object Success : Status()
    public data object GeneralServerFailure : Status()
    public data object ConnectionNotAllowed : Status()
    public data object NetworkUnreachable : Status()
    public data object HostUnreachable : Status()
    public data object ConnectionRefused : Status()
    public data object TtlExpired : Status()
    public data object CommandNotSupported : Status()
    public data object AddressTypeNotSupported : Status()

    public fun rustEquals(other: Status): Boolean = this == other

    private fun kmDiscriminant(): Int =
        when (this) {
            Success -> 0
            GeneralServerFailure -> 1
            ConnectionNotAllowed -> 2
            NetworkUnreachable -> 3
            HostUnreachable -> 4
            ConnectionRefused -> 5
            TtlExpired -> 6
            CommandNotSupported -> 7
            AddressTypeNotSupported -> 8
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            f.append(when (this) {
                Status.Success -> "success"
                Status.GeneralServerFailure -> "general server failure"
                Status.ConnectionNotAllowed -> "connection not allowed"
                Status.NetworkUnreachable -> "network unreachable"
                Status.HostUnreachable -> "host unreachable"
                Status.ConnectionRefused -> "connection refused"
                Status.TtlExpired -> "ttl expired"
                Status.CommandNotSupported -> "command not supported"
                Status.AddressTypeNotSupported -> "address type not supported"
            })
            Result.Ok<Unit, Error>(Unit)
        }

    final override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun tryFrom(byte: UByte): Result<Status, ParsingError> {
            return Result.Ok<Status, ParsingError>(when (byte) {
                0x00u.toUByte() -> Status.Success
                0x01u.toUByte() -> Status.GeneralServerFailure
                0x02u.toUByte() -> Status.ConnectionNotAllowed
                0x03u.toUByte() -> Status.NetworkUnreachable
                0x04u.toUByte() -> Status.HostUnreachable
                0x05u.toUByte() -> Status.ConnectionRefused
                0x06u.toUByte() -> Status.TtlExpired
                0x07u.toUByte() -> Status.CommandNotSupported
                0x08u.toUByte() -> Status.AddressTypeNotSupported
                else -> {
                    return Result.Err<Status, ParsingError>(ParsingError.Other)
                }
            })
        }
    }
}
