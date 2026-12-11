package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5

import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.dstPort
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.Handshaking
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.SocksError
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.readMessage
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4.messages.Address
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4.messages.Status
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.AuthMethod
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.AuthenticationReq
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.AuthenticationRes
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.NegotiationReq
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.NegotiationRes
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.ProxyReq
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages.ProxyRes
import io.github.kotlinmania.hyperutil.client.stripIpv6Brackets
import io.github.kotlinmania.hyperutil.rt.io.writeAll
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.net.parser.fromStrIpAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.towerservice.Service

public typealias Error<C> = SocksError<C.Error>

public typealias Future<C> = Handshaking<C.Future, C.Response, C.Error>

/**
 * Tunnel Proxy via SOCKSv5
 *
 * This is a connector that can be used by the `legacy.Client`. It wraps
 * another connector, and after getting an underlying connection, it establishes
 * a TCP tunnel over it using SOCKSv5.
 */
public open class SocksV5<C>(
    public var inner: C,
    public var config: SocksConfig,
) {
    public open fun clone(): SocksV5<C> = SocksV5(inner, config)

    override fun toString(): String = "SocksV5(inner=$inner, config=$config)"

    /**
     * Use User/Pass authentication method during handshake.
     *
     * Username and Password must be maximum of 255 characters each.
     * 0 length strings are allowed despite RFC prohibiting it. This is done for
     * compatibility with server implementations that use empty credentials
     * to allow returning error codes during IP authentication.
     */
    public open fun withAuth(user: RustAllocString, pass: RustAllocString): SocksV5<C> {
        val selfMut = this.clone()
        selfMut.config.proxyAuth = Pair(user, pass)
        return selfMut
    }

    /**
     * Resolve domain names locally on the client, rather than on the proxy server.
     *
     * Disabled by default as local resolution of domain names can be detected as a
     * DNS leak.
     */
    public open fun localDns(localDns: Boolean): SocksV5<C> {
        val selfMut = this.clone()
        selfMut.config.localDns = localDns
        return selfMut
    }

    /**
     * Send all messages of the handshake optmistically (without waiting for server response).
     *
     * A typical SOCKS handshake with user/pass authentication takes 3 round trips Optimistic sending
     * can reduce round trip times and dramatically increase speed of handshake at the cost of
     * reduced portability; many server implementations do not support optimistic sending as it
     * is not defined in the RFC.
     *
     * Recommended to ensure connector works correctly without optimistic sending before trying
     * with optimistic sending.
     */
    public open fun sendOptimistically(optimistic: Boolean): SocksV5<C> {
        val selfMut = this.clone()
        selfMut.config.optimistic = optimistic
        return selfMut
    }

    public companion object {
        /**
         * Create a new SOCKSv5 handshake service.
         *
         * Wraps an underlying connector and stores the address of a tunneling
         * proxying server.
         *
         * A `SocksV5` can then be called with any destination. The `dst` passed to
         * `call` will not be used to create the underlying connection, but will
         * be used in a SOCKS handshake with the proxy destination.
         */
        public fun <C> new(proxyDst: Uri, connector: C): SocksV5<C> = SocksV5(inner = connector, config = SocksConfig.new(proxyDst))
    }
}

public fun <C> SocksV5<C>.pollReady(cx: Context): Poll<Result<Unit, SocksError<Error>>> where C : Service<Uri> = this.inner.pollReady(cx).mapErr({ SocksError.Inner(it) })

public fun <C> SocksV5<C>.call(dst: Uri): Handshaking<Future, Response, Error> where C : Service<Uri> {
    val config = this.config.clone()
    val connecting = this.inner.call(config.proxy.clone())
    val fut =
        run {
            val port = dstPort(dst)
            val hostFromUri = when (val tryResult = (dst.host()?.let { Result.Ok<String, SocksError>(it) } ?: Result.Err<String, SocksError>(SocksError.MissingHost()))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
            // Note: host() returns the host part of the URI which could be a square bracketed IPv6
            // address. We need to remove any brackets to make it a valid IP address.
            val host = RustAllocString.from(stripIpv6Brackets(hostFromUri))
            val conn = when (val tryResult = connecting.mapErr({ SocksError.Inner(it) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
            config.execute(conn, host, port)
        }
    return Handshaking(fut = Box.pin(fut), marker = Handshaking.default())
}

public open class SocksConfig(
    public var proxy: Uri,
    public var proxyAuth: Pair<RustAllocString, RustAllocString>?,
    public var localDns: Boolean,
    public var optimistic: Boolean,
) {
    public open fun clone(): SocksConfig = SocksConfig(proxy, proxyAuth, localDns, optimistic)

    override fun toString(): String = "SocksConfig(proxy=$proxy, proxyAuth=$proxyAuth, localDns=$localDns, optimistic=$optimistic)"

    public open fun <T, E> execute(conn: T, host: RustAllocString, port: UShort): Result<T, SocksError<E>> where T : Read<T>, T : Write<T> {
        val address =
            run {
                val matchVal = fromStrIpAddr(host.asStr())
                when {
                    matchVal is Result.Ok -> {
                        val ip = matchVal.okValue()
                        Address.Socket(SocketAddr.new(ip, port))
                    }
                    matchVal is Result.Err && host.len() <= 255 -> {
                        if (this.localDns) {
                            val socket = when (val tryResult = ((when (val tryResult = Pair(host, port).toSocketAddrs()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(tryResult.errValue()) }.next())?.let { Result.Ok<T, SocksError<E>>(it) } ?: Result.Err<T, SocksError<E>>(SocksError.DnsFailure()))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(tryResult.errValue()) }
                            Address.Socket(socket)
                        } else {
                            Address.Domain(host, port)
                        }
                    }
                    matchVal is Result.Err -> {
                        return Result.Err<T, SocksError<E>>(SocksError.from(SocksV5Error.HostTooLong))
                    }
                    else -> error("unreachable")
                }
            }
        val method =
            if (this.proxyAuth != null) {
                AuthMethod.UserPass
            } else {
                AuthMethod.NoAuth
            }
        val recvBuf = BytesMut.withCapacity(513)
        // Max length of valid recievable message is 513 from Auth Request
        val sendBuf = BytesMut.withCapacity(262)
        // Max length of valid sendable message is 262 from Auth Response
        var state: State = State.SendingNegReq
        while (true) {
            when (state) {
                State.SendingNegReq -> {
                    val req = NegotiationReq(method)
                    val start = sendBuf.len()
                    when (val tryResult = req.writeToBuf(sendBuf)) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(SocksError.from(tryResult.errValue()))
                    }
                    when (val tryResult = writeAll(conn, sendBuf[start until sendBuf.size])) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(SocksError.from(tryResult.errValue()))
                    }
                    if (this.optimistic) {
                        if (method == AuthMethod.UserPass) {
                            state = State.SendingAuthReq
                        } else {
                            state = State.SendingProxyReq
                        }
                    } else {
                        state = State.ReadingNegRes
                    }
                }
                State.ReadingNegRes -> {
                    val res: NegotiationRes = when (val tryResult = readMessage(conn, recvBuf, { wArg0 -> NegotiationRes.tryFrom(wArg0) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(tryResult.errValue()) }
                    if (res.value == AuthMethod.NoneAcceptable) {
                        return Result.Err<T, SocksError<E>>(SocksError.from(SocksV5Error.Auth(AuthError.Unsupported)))
                    }
                    if (res.value != method) {
                        return Result.Err<T, SocksError<E>>(SocksError.from(SocksV5Error.Auth(AuthError.MethodMismatch)))
                    }
                    if (this.optimistic) {
                        if (res.value == AuthMethod.UserPass) {
                            state = State.ReadingAuthRes
                        } else {
                            state = State.ReadingProxyRes
                        }
                    } else if (res.value == AuthMethod.UserPass) {
                        state = State.SendingAuthReq
                    } else {
                        state = State.SendingProxyReq
                    }
                }
                State.SendingAuthReq -> {
                    val (user, pass) = this.proxyAuth!!
                    val req1 = AuthenticationReq(user, pass)
                    val start1 = sendBuf.len()
                    when (val tryResult = req1.writeToBuf(sendBuf)) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(SocksError.from(tryResult.errValue()))
                    }
                    when (val tryResult = writeAll(conn, sendBuf[start1 until sendBuf.size])) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(SocksError.from(tryResult.errValue()))
                    }
                    if (this.optimistic) {
                        state = State.SendingProxyReq
                    } else {
                        state = State.ReadingAuthRes
                    }
                }
                State.ReadingAuthRes -> {
                    val res1: AuthenticationRes = when (val tryResult = readMessage(conn, recvBuf, { wArg0 -> AuthenticationRes.tryFrom(wArg0) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(tryResult.errValue()) }
                    if (!res1.value) {
                        return Result.Err<T, SocksError<E>>(SocksError.from(SocksV5Error.Auth(AuthError.Failed)))
                    }
                    if (this.optimistic) {
                        state = State.ReadingProxyRes
                    } else {
                        state = State.SendingProxyReq
                    }
                }
                State.SendingProxyReq -> {
                    val req2 = ProxyReq(address)
                    val start2 = sendBuf.len()
                    when (val tryResult = req2.writeToBuf(sendBuf)) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(SocksError.from(tryResult.errValue()))
                    }
                    when (val tryResult = writeAll(conn, sendBuf[start2 until sendBuf.size])) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(SocksError.from(tryResult.errValue()))
                    }
                    if (this.optimistic) {
                        state = State.ReadingNegRes
                    } else {
                        state = State.ReadingProxyRes
                    }
                }
                State.ReadingProxyRes -> {
                    val res2: ProxyRes = when (val tryResult = readMessage(conn, recvBuf, { wArg0 -> ProxyRes.tryFrom(wArg0) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, SocksError<E>>(tryResult.errValue()) }
                    if (res2.value == Status.Success) {
                        return Result.Ok<T, SocksError<E>>(conn)
                    } else {
                        return Result.Err<T, SocksError<E>>(SocksError.from(SocksV5Error.Command(res2.value)))
                    }
                }
            }
        }
    }

    public companion object {
        public fun new(proxy: Uri): SocksConfig = SocksConfig(proxy = proxy, proxyAuth = null, localDns = false, optimistic = false)
    }
}
