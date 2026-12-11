// port-lint: source client/legacy/connect/http.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.http

import io.github.kotlinmania.futuresutil.future.Either
import io.github.kotlinmania.futuresutil.future.select
import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.http.uri.scheme.Scheme
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connected
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connection
import io.github.kotlinmania.hyperutil.client.legacy.connect.dns.GaiResolver
import io.github.kotlinmania.hyperutil.client.legacy.connect.dns.Name
import io.github.kotlinmania.hyperutil.client.legacy.connect.dns.SocketAddrs
import io.github.kotlinmania.hyperutil.client.legacy.connect.dns.resolve
import io.github.kotlinmania.hyperutil.client.stripIpv6Brackets
import io.github.kotlinmania.hyperutil.rt.tokio.TokioIo
import io.github.kotlinmania.hyperutil.rt.tokio.inner
import io.github.kotlinmania.hyperutil.rt.tokio.new
import io.github.kotlinmania.libc.ifNametoindex
import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.ffi.cstr.CString
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.fmt.builders.debugTupleNew
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.marker.PhantomData
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.withStackFrame
import io.github.kotlinmania.rustlang.core.net.ipaddr.IpAddr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv4Addr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv6Addr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.num.checkedDiv
import io.github.kotlinmania.rustlang.core.num.nonzero.NonZeroU32
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.ptr.MutRef
import io.github.kotlinmania.rustlang.core.ptr.constptr.len
import io.github.kotlinmania.rustlang.core.ptr.constptr.read
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.asPtr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.socket2.Domain
import io.github.kotlinmania.socket2.Protocol
import io.github.kotlinmania.socket2.TcpKeepalive
import io.github.kotlinmania.socket2.Type
import io.github.kotlinmania.socket2.socket.Socket
import io.github.kotlinmania.tokio.net.TcpSocket
import io.github.kotlinmania.tokio.net.TcpStream
import io.github.kotlinmania.tokio.net.UnixStream
import io.github.kotlinmania.tokio.net.windows.namedpipe.NamedPipeClient
import io.github.kotlinmania.tokio.time.Sleep
import io.github.kotlinmania.tokio.time.sleep
import io.github.kotlinmania.tokio.time.timeout
import io.github.kotlinmania.tracing.debug
import io.github.kotlinmania.tracing.trace
import io.github.kotlinmania.tracing.warn
import io.github.kotlinmania.rustlang.core.error.Error as StdError

public typealias Response = TokioIo<TcpStream>

public typealias Error = ConnectError

/**
 * A connector for the `http` scheme.
 *
 * Performs DNS resolution in a thread pool, and then connects over TCP.
 *
 * # Note
 *
 * Sets the [`HttpInfo`](HttpInfo) value on responses, which includes
 * transport information such as the remote socket address used.
 */
public open class HttpConnector<R>(
    public var config: Config,
    public var resolver: R,
) {
    public open fun clone(): HttpConnector<R> = HttpConnector(config, resolver)

    /**
     * Option to enforce all `Uri`s have the `http` scheme.
     *
     * Enabled by default.
     */
    public open fun enforceHttp(isEnforced: Boolean) {
        this.configMut().enforceHttp = isEnforced
    }

    /**
     * Set that all sockets have `SO_KEEPALIVE` set with the supplied duration
     * to remain idle before sending TCP keepalive probes.
     *
     * If `None`, keepalive is disabled.
     *
     * Default is `None`.
     */
    public open fun setKeepalive(time: Duration?) {
        this.configMut().tcpKeepaliveConfig.time = time
    }

    /**
     * Set the duration between two successive TCP keepalive retransmissions,
     * if acknowledgement to the previous keepalive transmission is not received.
     */
    public open fun setKeepaliveInterval(interval: Duration?) {
        this.configMut().tcpKeepaliveConfig.interval = interval
    }

    /**
     * Set the number of retransmissions to be carried out before declaring that remote end is not available.
     */
    public open fun setKeepaliveRetries(retries: UInt?) {
        this.configMut().tcpKeepaliveConfig.retries = retries
    }

    /**
     * Sets the `SO_LINGER` duration for TCP sockets.
     *
     * Default is `None`, leaving the socket's linger option unchanged.
     *
     * A zero duration enables abortive close: closing the socket discards
     * unsent data and resets the connection instead of closing it gracefully.
     * A nonzero duration may block socket closure while pending data is sent,
     * depending on the platform. This option does not close active connections.
     *
     * If the platform rejects the option, a warning is logged and the
     * connection attempt continues.
     */
    public open fun setLinger(linger: Duration?) {
        this.configMut().linger = linger
    }

    /**
     * Set that all sockets have `SO_NODELAY` set to the supplied value `nodelay`.
     *
     * Default is `false`.
     */
    public open fun setNodelay(nodelay: Boolean) {
        this.configMut().nodelay = nodelay
    }

    /**
     * Sets the value of the SO_SNDBUF option on the socket.
     */
    public open fun setSendBufferSize(size: Int?) {
        this.configMut().sendBufferSize = size
    }

    /**
     * Sets the value of the SO_RCVBUF option on the socket.
     */
    public open fun setRecvBufferSize(size: Int?) {
        this.configMut().recvBufferSize = size
    }

    /**
     * Set that all sockets are bound to the configured address before connection.
     *
     * If `None`, the sockets will not be bound.
     *
     * Default is `None`.
     */
    public open fun setLocalAddress(addr: IpAddr?) {
        val (v4, v6) =
            when (addr) {
                is IpAddr.V4 -> {
                    val (a) = addr
                    Pair(a, null)
                }
                is IpAddr.V6 -> {
                    val (a1) = addr
                    Pair(null, a1)
                }
                else -> Pair(null, null)
            }
        val cfg = this.configMut()
        cfg.localAddressIpv4 = v4
        cfg.localAddressIpv6 = v6
    }

    /**
     * Set that all sockets are bound to the configured IPv4 or IPv6 address (depending on host's
     * preferences) before connection.
     */
    public open fun setLocalAddresses(addrIpv4: Ipv4Addr, addrIpv6: Ipv6Addr) {
        val cfg = this.configMut()
        cfg.localAddressIpv4 = addrIpv4
        cfg.localAddressIpv6 = addrIpv6
    }

    /**
     * Set the connect timeout.
     *
     * If a domain resolves to multiple IP addresses, the timeout will be
     * evenly divided across them.
     *
     * Default is `None`.
     */
    public open fun setConnectTimeout(dur: Duration?) {
        this.configMut().connectTimeout = dur
    }

    /**
     * Set timeout for [RFC 6555 (Happy Eyeballs)][RFC 6555] algorithm.
     *
     * If hostname resolves to both IPv4 and IPv6 addresses and connection
     * cannot be established using preferred address family before timeout
     * elapses, then connector will in parallel attempt connection using other
     * address family.
     *
     * If `None`, parallel connection attempts are disabled.
     *
     * Default is 300 milliseconds.
     *
     * [RFC 6555]: https://tools.ietf.org/html/rfc6555
     */
    public open fun setHappyEyeballsTimeout(dur: Duration?) {
        this.configMut().happyEyeballsTimeout = dur
    }

    /**
     * Set that all socket have `SO_REUSEADDR` set to the supplied value `reuseAddress`.
     *
     * Default is `false`.
     */
    public open fun setReuseAddress(reuseAddress: Boolean): HttpConnector<R> {
        this.configMut().reuseAddress = reuseAddress
        return this
    }

    /**
     * Sets the name of the interface to bind sockets produced by this
     * connector.
     *
     * On Linux, this sets the `SO_BINDTODEVICE` option on this socket (see
     * [man.socket] for details). On macOS (and macOS-derived systems like
     * iOS), illumos, and Solaris, this will instead use the `IP_BOUND_IF`
     * socket option (see [man.ip]).
     *
     * If a socket is bound to an interface, only packets received from that particular
     * interface are processed by the socket. Note that this only works for some socket
     * types, particularly `AF_INET`` sockets.
     *
     * On Linux it can be used to specify a [VRF], but the binary needs
     * to either have `CAP_NET_RAW` or to be run as root.
     *
     * This function is only available on the following operating systems:
     * - Linux, including Android
     * - Fuchsia
     * - illumos and Solaris
     * - macOS, iOS, visionOS, watchOS, and tvOS
     *
     * [VRF]: https://www.kernel.org/doc/Documentation/networking/vrf.txt
     * [man.socket]: https://man7.org/linux/man-pages/man7/socket.7.html
     * [man.ip]: https://docs.oracle.com/cd/E86824_01/html/E54777/ip-7p.html
     */
    public open fun setInterface(iface: RustAllocString): HttpConnector<R> {
        val iface1 = iface
        run {
            this.configMut().iface = iface1
        }
        run {
            val iface2 = CString.new(iface1).expect("interface name should not have nulls in it")
            this.configMut().iface = iface2
        }
        return this
    }

    /**
     * Sets the mark on sockets produced by this connector.
     *
     * This sets the `SO_MARK` option on the socket (see [man.socket]
     * for details). The mark can be matched by policy routing rules and
     * packet filters.
     *
     * Setting the mark requires the binary to either have `CAP_NET_ADMIN`
     * or to be run as root.
     *
     * This function is only available on the following operating systems:
     * - Linux, including Android
     * - Fuchsia
     *
     * [man.socket]: https://man7.org/linux/man-pages/man7/socket.7.html
     */
    public open fun setMark(mark: UInt?) {
        this.configMut().mark = mark
    }

    /**
     * Sets the value of the TCP_USER_TIMEOUT option on the socket.
     */
    public open fun setTcpUserTimeout(time: Duration?) {
        this.configMut().tcpUserTimeout = time
    }

    // private
    public open fun configMut(): Config {
        // If the are HttpConnector clones, this will clone the inner
        // config. So mutating the config won't ever affect previous
        // clones.
        return Arc.makeMut(this.config)
    }

    // R: Debug required for now to allow adding it to debug output later...
    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            debugStructNew(f, "HttpConnector").finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public companion object {
        // ===== impl HttpConnector =====

        /**
         * Construct a new HttpConnector.
         */
        public fun new(): HttpConnector<GaiResolver> = HttpConnector.newWithResolver(GaiResolver.new())

        /**
         * Construct a new HttpConnector.
         *
         * Takes a [`Resolver`](client.legacy.connect.dns#resolvers-are-services) to handle DNS lookups.
         */
        public fun <R> newWithResolver(resolver: R): HttpConnector<R> = HttpConnector(config = Config(connectTimeout = null, enforceHttp = true, happyEyeballsTimeout = Duration.fromMillis(300uL), linger = null, tcpKeepaliveConfig = TcpKeepaliveConfig.default(), localAddressIpv4 = null, localAddressIpv6 = null, nodelay = false, reuseAddress = false, sendBufferSize = null, recvBufferSize = null, iface = null, mark = null, tcpUserTimeout = null), resolver = resolver)
    }
}

/**
 * Extra information about the transport when an HttpConnector is used.
 *
 * # Example
 *
 * ```kotlin
 * import hyperutil.client.legacy.connect.HttpInfo
 *
 * // res = http.Response
 * res.extensions().get<HttpInfo>()?.let({ info ->
 *     println("remote addr = ${info.remoteAddr()}")
 * })
 * ```
 *
 * # Note
 *
 * If a different connector is used besides [`HttpConnector`](HttpConnector),
 * this value will not exist in the extensions. Consult that specific
 * connector to see what "extra" information it might provide to responses.
 */
public open class HttpInfo(
    internal var remoteAddr: SocketAddr,
    internal var localAddr: SocketAddr,
) {
    public open fun clone(): HttpInfo = HttpInfo(remoteAddr, localAddr)

    override fun toString(): String = "HttpInfo(remoteAddr=$remoteAddr, localAddr=$localAddr)"

    /**
     * Get the remote address of the transport used.
     */
    public open fun remoteAddr(): SocketAddr = this.remoteAddr

    /**
     * Get the local address of the transport used.
     */
    public open fun localAddr(): SocketAddr = this.localAddr

    public companion object
}

public open class Config(
    public var connectTimeout: Duration?,
    public var enforceHttp: Boolean,
    public var happyEyeballsTimeout: Duration?,
    public var linger: Duration?,
    public var tcpKeepaliveConfig: TcpKeepaliveConfig,
    public var localAddressIpv4: Ipv4Addr?,
    public var localAddressIpv6: Ipv6Addr?,
    public var nodelay: Boolean,
    public var reuseAddress: Boolean,
    public var sendBufferSize: Int?,
    public var recvBufferSize: Int?,
    public var iface: RustAllocString?,
    public var mark: UInt?,
    public var tcpUserTimeout: Duration?,
) {
    public open fun clone(): Config = Config(connectTimeout, enforceHttp, happyEyeballsTimeout, linger, tcpKeepaliveConfig, localAddressIpv4, localAddressIpv6, nodelay, reuseAddress, sendBufferSize, recvBufferSize, iface, mark, tcpUserTimeout)

    public companion object
}

public open class TcpKeepaliveConfig(
    public var time: Duration?,
    public var interval: Duration?,
    public var retries: UInt?,
) {
    public open fun clone(): TcpKeepaliveConfig = TcpKeepaliveConfig(time, interval, retries)

    override fun toString(): String = "TcpKeepaliveConfig(time=$time, interval=$interval, retries=$retries)"

    /**
     * Converts into a `socket2.TcpKeealive` if there is any keep alive configuration.
     */
    public open fun intoTcpkeepalive(): TcpKeepalive? {
        return withStackFrame { stackFrame ->
            val localStorageL107C8 = stackFrame.alloc(PrimitiveLayouts.BOOL, false)
            var ka = TcpKeepalive.new()
            when (val matchVal = this.time) {
                null -> {}
                else -> {
                    val time = matchVal
                    ka = ka.withTime(time)
                    localStorageL107C8.write(true)
                }
            }
            when (val matchVal1 = this.interval) {
                null -> {}
                else -> {
                    val interval = matchVal1
                    ka = TcpKeepaliveConfig.kaWithInterval(ka, interval, localStorageL107C8)
                }
            }
            when (val matchVal2 = this.retries) {
                null -> {}
                else -> {
                    val retries = matchVal2
                    ka = TcpKeepaliveConfig.kaWithRetries(ka, retries, localStorageL107C8)
                }
            }
            return if (localStorageL107C8.read()) {
                ka
            } else {
                null
            }
        }
    }

    public companion object {
        public fun default(): TcpKeepaliveConfig = TcpKeepaliveConfig(null, null, null)

        public fun kaWithInterval(ka: TcpKeepalive, arg1: Duration, arg2: MutRef<Boolean>): TcpKeepalive {
            return ka
            // no-op as keepalive interval is not supported on this platform
        }

        public fun kaWithRetries(ka: TcpKeepalive, arg1: UInt, arg2: MutRef<Boolean>): TcpKeepalive {
            return ka
            // no-op as keepalive retries is not supported on this platform
        }
    }
}

public val INVALID_NOT_HTTP: String = "invalid URL, scheme is not http"

public val INVALID_MISSING_SCHEME: String = "invalid URL, scheme is missing"

public val INVALID_MISSING_HOST: String = "invalid URL, host is missing"

public fun <R> HttpConnector<R>.pollReady(cx: Context): Poll<Result<Unit, ConnectError>> {
    when (val tryResult = ready(this.resolver.pollReady(cx)).mapErr({ ConnectError.dns(it) })) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err(tryResult.errValue())
    }
    return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
}

public fun <R> HttpConnector<R>.call(dst: Uri, pollReadyRFn: (R, Context) -> Poll<Result<Unit, ConnectError>>, resolveRFn: (R, Name) -> HttpConnecting<R>, pollFnFutureFn: ((Any?) -> Poll<Result<Unit, ConnectError>>) -> Any?): HttpConnecting<R> {
    val selfRef = this.clone()
    return HttpConnecting(fut = Box.pin(selfRef.callAsync(dst, pollReadyRFn, resolveRFn, pollFnFutureFn)), marker = PhantomData())
}

internal fun getHostPort(config: Config, dst: Uri): Result<Pair<String, UShort>, ConnectError> {
    trace("Http::connect; scheme={:?}, host={:?}, port={:?}", dst.scheme(), dst.host(), dst.port())
    if (config.enforceHttp) {
        if (dst.scheme() != Scheme.HTTP) {
            return Result.Err<Pair<String, UShort>, ConnectError>(ConnectError(msg = INVALID_NOT_HTTP, addr = null, cause = null))
        }
    } else if (dst.scheme() == null) {
        return Result.Err<Pair<String, UShort>, ConnectError>(ConnectError(msg = INVALID_MISSING_SCHEME, addr = null, cause = null))
    }
    val host =
        when (val matchVal = dst.host()) {
            null -> {
                return Result.Err<Pair<String, UShort>, ConnectError>(ConnectError(msg = INVALID_MISSING_HOST, addr = null, cause = null))
            }
            else -> {
                val s = matchVal
                s
            }
        }
    val port1 =
        when (val matchVal1 = dst.port()) {
            null -> {
                if (dst.scheme() == Scheme.HTTPS) {
                    443
                } else {
                    80
                }
            }
            else -> {
                val port = matchVal1
                port.asU16()
            }
        }
    return Result.Ok<Pair<String, UShort>, ConnectError>(Pair(host, port1))
}

public fun <R> HttpConnector<R>.callAsync(dst: Uri, pollReadyRFn: (R, Context) -> Poll<Result<Unit, ConnectError>>, resolveRFn: (R, Name) -> HttpConnecting<R>, pollFnFutureFn: ((Any?) -> Poll<Result<Unit, ConnectError>>) -> Any?): Result<TokioIo<TcpStream>, ConnectError> {
    val config = this.config
    val (host, port) = when (val tryResult = getHostPort(config, dst)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<TokioIo<TcpStream>, ConnectError>(tryResult.errValue()) }
    val host1 = stripIpv6Brackets(host)
    // If the host is already an IP addr (v4 or v6),
    // skip resolving the dns and start connecting right away.
    val addrs3 =
        when (val matchVal = SocketAddrs.tryParse(host1, port)) {
            null -> {
                val addrs = when (val tryResult = resolve(this.resolver, Name.new(host1), pollReadyRFn, resolveRFn, pollFnFutureFn).mapErr({ ConnectError.dns(it) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<TokioIo<TcpStream>, ConnectError>(tryResult.errValue()) }
                val addrs1 =
                    addrs
                        .map({ addr ->
                            setPort(addr, port, dst.port() != null)
                            addr
                        })
                        .collect()
                SocketAddrs.new(addrs1)
            }
            else -> {
                val addrs2 = matchVal
                addrs2
            }
        }
    val c = ConnectingTcp.new(addrs3, config)
    val sock = when (val tryResult = c.connect()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<TokioIo<TcpStream>, ConnectError>(tryResult.errValue()) }
    when (val matchVal1 = sock.setNodelay(config.nodelay)) {
        is Result.Err -> {
            val e = matchVal1.errValue()
            warn("tcp set_nodelay error: {}", e)
        }
        else -> {}
    }
    return Result.Ok<TokioIo<TcpStream>, ConnectError>(TokioIo.new(sock))
}

public fun TcpStream.connected(): Connected {
    val connected = Connected.new()
    return run {
        val matchVal = Pair(this.peerAddr(), this.localAddr())
        if (matchVal.first is Result.Ok && matchVal.second is Result.Ok) {
            val remoteAddr = matchVal.first.okValue()
            val localAddr = matchVal.second.okValue()
            connected.extra(HttpInfo(remoteAddr = remoteAddr, localAddr = localAddr))
        } else {
            connected
        }
    }
}

public fun UnixStream.connected(): Connected = Connected.new()

public fun NamedPipeClient.connected(): Connected = Connected.new()

// Implement `Connection` for generic `TokioIo<T>` so that external crates can
// implement their own `HttpConnector` with `TokioIo<CustomTcpStream>`.
public fun <T> TokioIo<T>.connected(): Connected where T : Connection = this.inner().connected()

public typealias ConnectResult = Result<TokioIo<TcpStream>, ConnectError>

public typealias BoxConnecting = Pin<Future<ConnectResult>>

public fun <R> HttpConnecting<R>.poll(cx: Context): Poll<ConnectResult> = this.project().fut.poll(cx)

// Not publicly exported (so missingDocs doesn't trigger).
public open class ConnectError(
    public var msg: String,
    public var addr: SocketAddr?,
    public var cause: StdError?,
) : StdError {
    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
        val b = debugTupleNew(f, "ConnectError")
        b.field(this.msg)
        when (val matchVal = this.addr) {
            null -> {}
            else -> {
                val addr = matchVal
                b.field(addr)
            }
        }
        when (val matchVal1 = this.cause) {
            null -> {}
            else -> {
                val cause = matchVal1
                b.field(cause)
            }
        }
        return run {
            b.finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }
    }

    public open fun fmtDisplay(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append(this.msg)
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public open fun source(): StdError? = this.cause?.let({ e -> ((e as Any?) as StdError) })

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun new(msg: String, cause: StdError): ConnectError = ConnectError(msg = msg, addr = null, cause = cause)

        public fun dns(cause: StdError): ConnectError = ConnectError.new("dns error", cause)

        public fun m(msg: String): (StdError) -> ConnectError = { cause -> ConnectError.new(msg, cause) }
    }
}

public open class ConnectingTcp(
    public var preferred: ConnectingTcpRemote,
    public var fallback: ConnectingTcpFallback?,
    public var config: Config,
) {
    public open fun connect(): Result<TcpStream, ConnectError> =
        when (val matchVal = this.fallback) {
            null -> this.preferred.connect(this.config)
            else -> {
                var fallback = matchVal
                val preferredFut = pin(this.preferred.connect(this.config))
                val fallbackFut = pin(fallback.remote.connect(this.config))
                val fallbackDelay = pin(fallback.delay)
                val (result1, future) =
                    when (val matchVal1 = select(preferredFut, fallbackDelay)) {
                        is Either.Left -> {
                            val result = matchVal1.value.first
                            Pair(result, Either.Right(fallbackFut))
                        }
                        is Either.Right -> {
                            val preferredFut1 = matchVal1.value.second
                            // Delay is done, start polling both the preferred and the fallback
                            select(preferredFut1, fallbackFut).factorFirst()
                        }
                    }
                if (result1.isErr()) {
                    // Fallback to the remaining future (could be preferred or fallback)
                    // if we get an error
                    future
                } else {
                    result1
                }
            }
        }

    public companion object {
        public fun new(remoteAddrs: SocketAddrs, config: Config): ConnectingTcp {
            return when (val matchVal = config.happyEyeballsTimeout) {
                null -> {
                    ConnectingTcp(preferred = ConnectingTcpRemote.new(remoteAddrs.filterByLocalAddress(config.localAddressIpv4, config.localAddressIpv6), config.connectTimeout), fallback = null, config = config)
                }
                else -> {
                    val fallbackTimeout = matchVal
                    val (preferredAddrs, fallbackAddrs) = remoteAddrs.splitByPreference(config.localAddressIpv4, config.localAddressIpv6)
                    if (fallbackAddrs.isEmpty()) {
                        return ConnectingTcp(preferred = ConnectingTcpRemote.new(preferredAddrs, config.connectTimeout), fallback = null, config = config)
                    }
                    ConnectingTcp(preferred = ConnectingTcpRemote.new(preferredAddrs, config.connectTimeout), fallback = ConnectingTcpFallback(delay = sleep(fallbackTimeout), remote = ConnectingTcpRemote.new(fallbackAddrs, config.connectTimeout)), config = config)
                }
            }
        }
    }
}

public open class ConnectingTcpFallback(
    public var delay: Sleep,
    public var remote: ConnectingTcpRemote,
) {
    public companion object
}

public open class ConnectingTcpRemote(
    public var addrs: SocketAddrs,
    public var connectTimeout: Duration?,
) {
    public open fun connect(config: Config): Result<TcpStream, ConnectError> {
        var err = null
        for (addr in this.addrs) {
            debug("connecting to {}", addr)
            run {
                val matchVal = when (val tryResult = io.github.kotlinmania.hyperutil.client.legacy.connect.http.connect(addr, config, this.connectTimeout)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<TcpStream, ConnectError>(tryResult.errValue()) }
                when (matchVal) { is Result.Ok<*, *> -> {
                    val tcp = matchVal.okValue()
                    debug("connected to {}", addr)
                    return Result.Ok<TcpStream, ConnectError>(tcp)
                }; is Result.Err<*, *> -> {
                    var e = matchVal.errValue()
                    trace("connect error for {}: {:?}", addr, e)
                    e.addr = addr
                    // only return the first error, we assume it's the most relevant
                    if (err == null) {
                        err = e
                    }
                } }
            }
        }
        return when (err) {
            null -> Result.Err<TcpStream, ConnectError>(ConnectError.new("tcp connect error", io.github.kotlinmania.rustlang.core.io.error.Error.new(ErrorKind.NotConnected, "Network unreachable")))
            else -> {
                val e1 = err
                Result.Err<TcpStream, ConnectError>(e1)
            }
        }
    }

    public companion object {
        public fun new(addrs: SocketAddrs, connectTimeout: Duration?): ConnectingTcpRemote {
            val connectTimeout1 = connectTimeout?.let({ t -> t.checkedDiv(addrs.len().toUInt()) })
            return ConnectingTcpRemote(addrs = addrs, connectTimeout = connectTimeout1)
        }
    }
}

internal fun bindLocalAddress(socket: Socket, dstAddr: SocketAddr, localAddrIpv4: Ipv4Addr?, localAddrIpv6: Ipv6Addr?): Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error> {
    run {
        val matchVal = Triple(dstAddr, localAddrIpv4, localAddrIpv6)
        when {
            matchVal.first is SocketAddr.V4 && matchVal.second != null -> {
                val addr = matchVal.second!!
                when (val tryResult = socket.bind(SocketAddr.new(addr.into(), 0u.toUShort()).into())) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>(tryResult.errValue())
                }
            }
            matchVal.first is SocketAddr.V6 && matchVal.third != null -> {
                val addr1 = matchVal.third!!
                when (val tryResult = socket.bind(SocketAddr.new(addr1.into(), 0u.toUShort()).into())) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>(tryResult.errValue())
                }
            }
            else -> {
                if (false) {
                    // Windows requires a socket be bound before calling connect
                    val any: SocketAddr =
                        when (dstAddr) {
                            is SocketAddr.V4 -> Pair(listOf(0, 0, 0, 0), 0).into()
                            is SocketAddr.V6 -> Pair(listOf(0, 0, 0, 0, 0, 0, 0, 0), 0).into()
                        }
                    when (val tryResult = socket.bind(any.into())) {
                        is Result.Ok<*, *> -> tryResult.okValue()
                        is Result.Err<*, *> -> return Result.Err<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>(tryResult.errValue())
                    }
                }
            }
        }
    }
    return Result.Ok<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>(Unit)
}

internal fun connect(addr: SocketAddr, config: Config, connectTimeout: Duration?): Result<Future<Result<TcpStream, ConnectError>>, ConnectError> {
    val domain = Domain.forAddress(addr)
    val socket = when (val tryResult = Socket.new(domain, Type.STREAM, Protocol.TCP).mapErr(ConnectError.m("tcp open error"))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(tryResult.errValue()) }
    when (val matchVal = config.linger) {
        null -> {}
        else -> {
            val linger = matchVal
            when (val matchVal1 = socket.setLinger(linger)) {
                is Result.Err -> {
                    val e = matchVal1.errValue()
                    warn("tcp set_linger error: {}", e)
                }
                else -> {}
            }
        }
    }
    // When constructing a Tokio `TcpSocket` from a raw fd/socket, the user is
    // responsible for ensuring O_NONBLOCK is set.
    when (val tryResult = socket.setNonblocking(true).mapErr(ConnectError.m("tcp set_nonblocking error"))) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(tryResult.errValue())
    }
    when (val matchVal2 = config.tcpKeepaliveConfig.intoTcpkeepalive()) {
        null -> {}
        else -> {
            val tcpKeepalive = matchVal2
            when (val matchVal3 = socket.setTcpKeepalive(tcpKeepalive)) {
                is Result.Err -> {
                    val e1 = matchVal3.errValue()
                    warn("tcp set_keepalive error: {}", e1)
                }
                else -> {}
            }
        }
    }
    // That this only works for some socket types, particularly AF_INET sockets.
    when (val matchVal4 = config.iface) {
        null -> {}
        else -> {
            val iface = matchVal4
            // On Linux-like systems, set the interface to bind using
            // `SO_BINDTODEVICE`.
            when (val tryResult = socket.bindDevice(iface.asBytes()).mapErr(ConnectError.m("tcp bind interface error"))) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(tryResult.errValue())
            }
            // On macOS-like and Solaris-like systems, we instead use `IP_BOUND_IF`.
            // This socket option desires an integer index for the interface, so we
            // must first determine the index of the requested interface name using
            // `ifNametoindex`.
            run {
                val idx = ifNametoindex(iface.asPtr())
                val idx1 =
                    when (val tryResult = NonZeroU32.new(idx).okOrElse({
                        // If the index is 0, check errno and return an I/O error.
                        ConnectError.new("error converting interface name to index", io.github.kotlinmania.rustlang.core.io.error.Error.lastOsError())
                    })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(tryResult.errValue()) }
                // Different setsockopt calls are necessary depending on whether the
                // address is IPv4 or IPv6.
                when (val tryResult = when (addr) {
                    is SocketAddr.V4 -> socket.bindDeviceByIndexV4(idx1)
                    is SocketAddr.V6 -> socket.bindDeviceByIndexV6(idx1)
                }.mapErr(ConnectError.m("tcp bind interface error"))) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(tryResult.errValue())
                }
            }
        }
    }
    // On Linux-like systems, set the packet mark using `SO_MARK`.
    when (val matchVal5 = config.mark) {
        null -> {}
        else -> {
            val mark = matchVal5
            when (val tryResult = socket.setMark(mark).mapErr(ConnectError.m("tcp set_mark error"))) {
                is Result.Ok<*, *> -> tryResult.okValue()
                is Result.Err<*, *> -> return Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(tryResult.errValue())
            }
        }
    }
    when (val matchVal6 = config.tcpUserTimeout) {
        null -> {}
        else -> {
            val tcpUserTimeout = matchVal6
            when (val matchVal7 = socket.setTcpUserTimeout(tcpUserTimeout)) {
                is Result.Err -> {
                    val e2 = matchVal7.errValue()
                    warn("tcp set_tcp_user_timeout error: {}", e2)
                }
                else -> {}
            }
        }
    }
    when (val tryResult = bindLocalAddress(socket, addr, config.localAddressIpv4, config.localAddressIpv6).mapErr(ConnectError.m("tcp bind local error"))) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(tryResult.errValue())
    }
    // Convert the `Socket` to a Tokio `TcpSocket`.
    val socket1 = TcpSocket.fromStdStream(socket.into())
    if (config.reuseAddress) {
        when (val matchVal8 = socket1.setReuseaddr(true)) {
            is Result.Err -> {
                val e3 = matchVal8.errValue()
                warn("tcp set_reuse_address error: {}", e3)
            }
            else -> {}
        }
    }
    when (val matchVal9 = config.sendBufferSize) {
        null -> {}
        else -> {
            val size = matchVal9
            when (val matchVal10 = socket1.setSendBufferSize(Result.Ok<Int, kotlin.Nothing>(size).unwrapOr(UInt.MAX_VALUE))) {
                is Result.Err -> {
                    val e4 = matchVal10.errValue()
                    warn("tcp set_buffer_size error: {}", e4)
                }
                else -> {}
            }
        }
    }
    when (val matchVal11 = config.recvBufferSize) {
        null -> {}
        else -> {
            val size1 = matchVal11
            when (val matchVal12 = socket1.setRecvBufferSize(Result.Ok<Int, kotlin.Nothing>(size1).unwrapOr(UInt.MAX_VALUE))) {
                is Result.Err -> {
                    val e5 = matchVal12.errValue()
                    warn("tcp set_recv_buffer_size error: {}", e5)
                }
                else -> {}
            }
        }
    }
    val connect = socket1.connect(addr)
    return Result.Ok<Future<Result<TcpStream, ConnectError>>, ConnectError>(when (connectTimeout) {
        null -> connect
        else -> {
            val dur = connectTimeout
            run {
                val matchVal13 = timeout(dur, connect)
                when {
                    matchVal13 is Result.Ok && matchVal13.okValue() is Result.Ok -> {
                        val okValueVal = matchVal13.okValue()
                        val s = okValueVal.okValue()
                        Result.Ok<Future<Result<TcpStream, ConnectError>>, ConnectError>(s)
                    }
                    matchVal13 is Result.Ok && matchVal13.okValue() is Result.Err -> {
                        val okValueVal1 = matchVal13.okValue()
                        val e6 = okValueVal1.errValue()
                        Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(e6)
                    }
                    matchVal13 is Result.Err -> {
                        val e7 = matchVal13.errValue()
                        Result.Err<Future<Result<TcpStream, ConnectError>>, ConnectError>(io.github.kotlinmania.rustlang.core.io.error.Error.new(ErrorKind.TimedOut, e7))
                    }
                    else -> error("unreachable")
                }
            }
        }
    }.mapErr(ConnectError.m("tcp connect error")))
}

/**
 * Respect explicit ports in the URI, if none, either
 * keep non `0` ports resolved from a custom dns resolver,
 * or use the default port for the scheme.
 */
internal fun setPort(addr: SocketAddr, hostPort: UShort, explicit: Boolean) {
    if (explicit || addr.port() == 0u.toUShort()) {
        addr.setPort(hostPort)
    }
}
