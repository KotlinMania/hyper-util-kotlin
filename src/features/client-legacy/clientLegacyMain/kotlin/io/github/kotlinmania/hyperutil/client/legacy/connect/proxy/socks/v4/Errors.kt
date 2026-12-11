// port-lint: source client/legacy/connect/proxy/socks/v4/errors.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4

import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.Status
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.result.Result

public sealed class SocksV4Error {
    public data object IpV6 : SocksV4Error()
    public data class Command(
        public var value: Status,
    ) : SocksV4Error()

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        when (this) {
            SocksV4Error.IpV6 -> run {
                f.append("IPV6 is not supported")
                Result.Ok<Unit, Error>(Unit)
            }
            is SocksV4Error.Command -> {
                val (status) = this
                status.fmt(f)
            }
        }

    final override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun from(err: Status): SocksV4Error = SocksV4Error.Command(err)
    }
}
