package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4

import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.dstPort
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.Handshaking
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.SocksError
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.readMessage
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4.messages.Request
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4.messages.Response
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.Address
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.Status
import io.github.kotlinmania.hyperutil.client.stripIpv6Brackets
import io.github.kotlinmania.hyperutil.rt.io.writeAll
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.net.ipaddr.IpAddr
import io.github.kotlinmania.rustlang.core.net.parser.fromStrIpAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddrV4
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.towerservice.Service

public typealias Error<C> = SocksError<C.Error>

public typealias Future<C> = Handshaking<C.Future, C.Response, C.Error>

/**
 * Tunnel Proxy via SOCKSv4
 *
 * This is a connector that can be used by the `legacy.Client`. It wraps
 * another connector, and after getting an underlying connection, it establishes
 * a TCP tunnel over it using SOCKSv4.
 */
public open class SocksV4<C>(
    public var inner: C,
    public var config: SocksConfig,
) {
    public open fun clone(): SocksV4<C> = SocksV4(inner, config)

    override fun toString(): String = "SocksV4(inner=$inner, config=$config)"

    /**
     * Resolve domain names locally on the client, rather than on the proxy server.
     *
     * Disabled by default as local resolution of domain names can be detected as a
     * DNS leak.
     */
    public open fun localDns(localDns: Boolean): SocksV4<C> {
        val selfMut = this.clone()
        selfMut.config.localDns = localDns
        return selfMut
    }

    public companion object {
        /**
         * Create a new SOCKSv4 handshake service
         *
         * Wraps an underlying connector and stores the address of a tunneling
         * proxying server.
         *
         * A `SocksV4` can then be called with any destination. The `dst` passed to
         * `call` will not be used to create the underlying connection, but will
         * be used in a SOCKS handshake with the proxy destination.
         */
        public fun <C> new(proxyDst: Uri, connector: C): SocksV4<C> = SocksV4(inner = connector, config = SocksConfig.new(proxyDst))
    }
}

public fun <C> SocksV4<C>.pollReady(cx: Context): Poll<Result<Unit, SocksError<Error>>> where C : Service<Uri> = this.inner.pollReady(cx).mapErr({ SocksError.Inner(it) })

public fun <C> SocksV4<C>.call(dst: Uri): Handshaking<Future, Response, Error> where C : Service<Uri> {
    val config = this.config.clone()
    val connecting = this.inner.call(config.proxy.clone())
    val fut =
        run {
            val port = dstPort(dst)
            val hostFromUri = when (val tryResult = (dst.host()?.let { Result.Ok<String, SocksError>(it) } ?: Result.Err<String, SocksError>(SocksError.MissingHost()))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
            // Note: host() returns the host part of the URI which could be a square bracketed IPv6
            // address. We need to remove any brackets to make it a valid IP address.
            //
            // Whilst SOCKSv4 does not support IPv6, this bracket stripping will enable an IPv6
            // destination to be correctly rejected down the line. Without it, we would end up with
            // a DNS resolution failure which would be confusing.
            val host = RustAllocString.from(stripIpv6Brackets(hostFromUri))
            val conn = when (val tryResult = connecting.mapErr({ SocksError.Inner(it) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
            config.execute(conn, host, port)
        }
    return Handshaking(fut = Box.pin(fut), marker = Handshaking.default())
}

public open class SocksConfig(
    public var proxy: Uri,
    public var localDns: Boolean,
) {
    public open fun clone(): SocksConfig = SocksConfig(proxy, localDns)

    override fun toString(): String = "SocksConfig(proxy=$proxy, localDns=$localDns)"

    public open fun <T, E> execute(conn: T, host: RustAllocString, port: UShort): Result<T, SocksError<E>> where T : Read<T>, T : Write<T> {
        val address =
            run {
                val matchVal = fromStrIpAddr(host.asStr())
                when {
                    matchVal is Result.Ok && matchVal.okValue() is IpAddr.V6 -> {
                        return Result.Err<T, SocksError<E>>(SocksError.from(SocksV4Error.IpV6))
                    }
                    matchVal is Result.Ok && matchVal.okValue() is IpAddr.V4 -> {
                        val okValueVal1 = matchVal.okValue()
                        check(okValueVal1 is IpAddr.V4)
                        val (ip) = okValueVal1
                        Address.Socket(SocketAddrV4.new(ip, port))
                    }
                    matchVal is Result.Err -> {
                        if (this.localDns) {
                            when (val tryResult = when (val tryResult = Pair(host, port).toSocketAddrs()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(tryResult.errValue()) }.findMap({ s ->
                                if (s is SocketAddr.V4) {
                                    val (v4) = s
                                    Address.Socket(v4)
                                } else {
                                    null
                                }
                            }).okOr(SocksError.DnsFailure())) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(tryResult.errValue()) }
                        } else {
                            Address.Domain(host, port)
                        }
                    }
                    else -> error("unreachable")
                }
            }
        val sendBuf = BytesMut.withCapacity(1024)
        val recvBuf = BytesMut.withCapacity(1024)
        // Send Request
        val req = Request(address)
        val n = when (val tryResult = req.writeToBuf(sendBuf)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(SocksError.from(tryResult.errValue())) }
        when (val tryResult = writeAll(conn, sendBuf[0 until n])) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(SocksError.from(tryResult.errValue()))
        }
        // Read Response
        val res: Response = when (val tryResult = readMessage(conn, recvBuf, { wArg0 -> Response.tryFrom(wArg0) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(tryResult.errValue()) }
        return if (res.value == Status.Success) {
            Result.Ok<T, SocksError<E>>(conn)
        } else {
            Result.Err<T, SocksError<E>>(SocksError.from(SocksV4Error.Command(res.value)))
        }
    }

    public companion object {
        public fun new(proxy: Uri): SocksConfig = SocksConfig(proxy = proxy, localDns = false)
    }
}
