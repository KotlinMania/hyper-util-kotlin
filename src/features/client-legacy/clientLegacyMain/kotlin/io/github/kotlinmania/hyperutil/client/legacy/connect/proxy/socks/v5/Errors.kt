// port-lint: source client/legacy/connect/proxy/socks/v5/errors.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5

import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4.messages.Status
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.result.Result

public sealed class SocksV5Error {
    public data object HostTooLong : SocksV5Error()
    public data class Auth(
        public var value: AuthError,
    ) : SocksV5Error()
    public data class Command(
        public var value: Status,
    ) : SocksV5Error()

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        when (this) {
            SocksV5Error.HostTooLong -> run {
                f.append("host address is more than 255 characters")
                Result.Ok<Unit, Error>(Unit)
            }
            is SocksV5Error.Command -> {
                val (e) = this
                e.fmt(f)
            }
            is SocksV5Error.Auth -> {
                val (e1) = this
                e1.fmt(f)
            }
        }

    final override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun from(err: Status): SocksV5Error = SocksV5Error.Command(err)

        public fun from(err: AuthError): SocksV5Error = SocksV5Error.Auth(err)
    }
}

public sealed class AuthError {
    public data object Unsupported : AuthError()
    public data object MethodMismatch : AuthError()
    public data object Failed : AuthError()

    private fun kmDiscriminant(): Int =
        when (this) {
            Unsupported -> 0
            MethodMismatch -> 1
            Failed -> 2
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
                AuthError.Unsupported -> "server does not support user/pass authentication"
                AuthError.MethodMismatch -> "server implements authentication incorrectly"
                AuthError.Failed -> "credentials not accepted"
            })
            Result.Ok<Unit, Error>(Unit)
        }

    final override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()
}
