// port-lint: tests client/legacy/connect/http.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.http

import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connection
import io.github.kotlinmania.hyperutil.client.legacy.connect.Internal
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.future.future.Future
import io.github.kotlinmania.rustlang.core.net.parser.fromStrIpAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.net.TcpListener
import io.github.kotlinmania.socket2.Domain
import io.github.kotlinmania.socket2.Protocol
import io.github.kotlinmania.socket2.Type
import io.github.kotlinmania.socket2.socket.Socket

internal fun <C> connect(connector: C, dst: Uri, connectCFn: (C, Internal, Uri) -> Future): Result<Connection, Error> = connectCFn(connector, Internal(), dst)

public class HttpInlineTests {
    @kotlin.test.Test
    public fun testErrorsEnforceHttp() {
        val dst = "https://example.domain/foo/bar?baz".parse().unwrap()
        val connector = HttpConnector.new()
        val err = connect(connector, dst, { wArg0, wArg1, wArg2 -> wArg0.connect(wArg1, wArg2) }).unwrapErr()
        check(err.msg == INVALID_NOT_HTTP)
    }

    @kotlin.test.Test
    public fun testErrorsMissingScheme() {
        val dst = "example.domain".parse().unwrap()
        val connector = HttpConnector.new()
        connector.enforceHttp(false)
        val err = connect(connector, dst, { wArg0, wArg1, wArg2 -> wArg0.connect(wArg1, wArg2) }).unwrapErr()
        check(err.msg == INVALID_MISSING_SCHEME)
    }

    @kotlin.test.Test
    public fun localAddressFiltersIncompatibleRemoteAddrsWithoutHappyEyeballs() {
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val port = server.localAddr().unwrap().port()
        val connector = HttpConnector.new()
        connector.setLocalAddress(fromStrIpAddr("::1").unwrap())
        connector.setHappyEyeballsTimeout(null)
        val err = connect(connector, RustAllocString.from("http://127.0.0.1:$port").parse().unwrap(), { wArg0, wArg1, wArg2 -> wArg0.connect(wArg1, wArg2) }).unwrapErr()
        check(err.msg == "tcp connect error")
    }

    @kotlin.test.Test
    public fun noTcpKeepaliveConfig() {
        check(TcpKeepaliveConfig.default().intoTcpkeepalive() == null)
    }

    @kotlin.test.Test
    public fun tcpKeepaliveTimeConfig() {
        val kac = Unit.let { structBase0 -> TcpKeepaliveConfig(time = Duration.fromSecs(60uL), interval = structBase0.interval, retries = structBase0.retries) }
        when (val matchVal = kac.intoTcpkeepalive()) {
            null -> {
                error("test failed")
            }
            else -> {
                val tcpKeepalive = matchVal
                check(RustAllocString.from("$tcpKeepalive").contains("time: Some(60s)"))
            }
        }
    }

    @kotlin.test.Test
    public fun tcpKeepaliveIntervalConfig() {
        val kac = Unit.let { structBase1 -> TcpKeepaliveConfig(time = structBase1.time, interval = Duration.fromSecs(1uL), retries = structBase1.retries) }
        when (val matchVal = kac.intoTcpkeepalive()) {
            null -> {
                error("test failed")
            }
            else -> {
                val tcpKeepalive = matchVal
                check(RustAllocString.from("$tcpKeepalive").contains("interval: Some(1s)"))
            }
        }
    }

    @kotlin.test.Test
    public fun tcpKeepaliveRetriesConfig() {
        val kac = Unit.let { structBase2 -> TcpKeepaliveConfig(time = structBase2.time, interval = structBase2.interval, retries = 3u) }
        when (val matchVal = kac.intoTcpkeepalive()) {
            null -> {
                error("test failed")
            }
            else -> {
                val tcpKeepalive = matchVal
                check(RustAllocString.from("$tcpKeepalive").contains("retries: Some(3)"))
            }
        }
    }

    @kotlin.test.Test
    public fun testSetPort() {
        // Respect explicit ports no matter what the resolved port is.
        val addr = SocketAddr.from(Pair(listOf(0, 0, 0, 0), 6881))
        setPort(addr, 42u.toUShort(), true)
        check(addr.port() == 42)
        // Ignore default  host port, and use the socket port instead.
        val addr1 = SocketAddr.from(Pair(listOf(0, 0, 0, 0), 6881))
        setPort(addr1, 443u.toUShort(), false)
        check(addr1.port() == 6881)
        // Use the default port if the resolved port is `0`.
        val addr2 = SocketAddr.from(Pair(listOf(0, 0, 0, 0), 0))
        setPort(addr2, 443u.toUShort(), false)
        check(addr2.port() == 443)
    }
}
