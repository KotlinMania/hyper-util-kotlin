// port-lint: source client/legacy/connect/proxy/tunnel.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.tunnel

import io.github.kotlinmania.http.header.map.HeaderMap
import io.github.kotlinmania.http.header.name.PROXY_AUTHORIZATION
import io.github.kotlinmania.http.header.value.HeaderValue
import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.httparse.EMPTY_HEADER
import io.github.kotlinmania.httparse.Response
import io.github.kotlinmania.httparse.Status
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.dstPort
import io.github.kotlinmania.hyperutil.rt.io.read
import io.github.kotlinmania.hyperutil.rt.io.writeAll
import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.marker.PhantomData
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.towerservice.Service
import io.github.kotlinmania.rustlang.core.error.Error as StdError

/**
 * Tunnel Proxy via HTTP CONNECT
 *
 * This is a connector that can be used by the `legacy.Client`. It wraps
 * another connector, and after getting an underlying connection, it creates
 * an HTTP CONNECT tunnel over it.
 */
public open class Tunnel<C>(
    public var headers: Headers,
    public var inner: C,
    public var proxyDst: Uri,
) {
    public open fun clone(): Tunnel<C> = Tunnel(headers, inner, proxyDst)

    override fun toString(): String = "Tunnel(headers=$headers, inner=$inner, proxyDst=$proxyDst)"

    /**
     * Add `proxy - authorization` header value to the CONNECT request.
     */
    public open fun withAuth(auth: HeaderValue): Tunnel<C> {
        val selfMut = this.clone()
        // just in case the user forgot
        auth.setSensitive(true)
        when (val matchVal = selfMut.headers) {
            Headers.Empty -> {
                selfMut.headers = Headers.Auth(auth)
            }
            is Headers.Auth -> {
                var (existing) = matchVal
                try {
                    existing = auth
                } finally {
                                    matchVal.value = existing
                }
            }
            is Headers.Extra -> {
                var (extra) = matchVal
                try {
                    extra.insert(PROXY_AUTHORIZATION, auth)
                } finally {
                                    matchVal.value = extra
                }
            }
        }
        return selfMut
    }

    /**
     * Add extra headers to be sent with the CONNECT request.
     *
     * If existing headers have been set, these will be merged.
     */
    public open fun withHeaders(headers: HeaderMap): Tunnel<C> {
        val selfMut = this.clone()
        when (val matchVal = selfMut.headers) {
            Headers.Empty -> {
                selfMut.headers = Headers.Extra(headers)
            }
            is Headers.Auth -> {
                val (auth) = matchVal
                headers.entry(PROXY_AUTHORIZATION).orInsert(auth)
                selfMut.headers = Headers.Extra(headers)
            }
            is Headers.Extra -> {
                val (extra) = matchVal
                extra.extend(headers)
            }
        }
        return selfMut
    }

    public companion object {
        /**
         * Create a new Tunnel service.
         *
         * This wraps an underlying connector, and stores the address of a
         * tunneling proxy server.
         *
         * A `Tunnel` can then be called with any destination. The `dst` passed to
         * `call` will not be used to create the underlying connection, but will
         * be used in an HTTP CONNECT request sent to the proxy destination.
         */
        public fun <C> new(proxyDst: Uri, connector: C): Tunnel<C> = Tunnel(headers = Headers.Empty, inner = connector, proxyDst = proxyDst)
    }
}

public sealed class Headers {
    public data object Empty : Headers()
    public data class Auth(
        public var value: HeaderValue,
    ) : Headers()
    public data class Extra(
        public var value: HeaderMap,
    ) : Headers()
}

public sealed class TunnelError : io.github.kotlinmania.rustlang.core.error.Error {
    public data class ConnectFailed(
        public var value: StdError,
    ) : TunnelError()
    public data class Io(
        public var value: Error,
    ) : TunnelError()
    public data object MissingHost : TunnelError()
    public data object ProxyAuthRequired : TunnelError()
    public data object ProxyHeadersTooLong : TunnelError()
    public data object TunnelUnexpectedEof : TunnelError()
    public data object TunnelUnsuccessful : TunnelError()

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
        f.append("tunnel error: ")
        return run {
            f.append(when (this) {
                TunnelError.MissingHost -> "missing destination host"
                TunnelError.ProxyAuthRequired -> "proxy authorization required"
                TunnelError.ProxyHeadersTooLong -> "proxy response headers too long"
                TunnelError.TunnelUnexpectedEof -> "unexpected end of file"
                TunnelError.TunnelUnsuccessful -> "unsuccessful"
                is TunnelError.ConnectFailed -> "failed to create underlying connection"
                is TunnelError.Io -> "io error establishing tunnel"
            })
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }
    }

    public override fun source(): io.github.kotlinmania.rustlang.core.error.Error? =
        when (this) {
            is TunnelError.Io -> {
                val (e) = this
                e
            }
            is TunnelError.ConnectFailed -> {
                val (e1) = this
                e1
            }
            else -> null
        }

    final override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()
}

public typealias BoxTunneling<T> = Pin<Future<Result<T, TunnelError>>>

public fun <C> Tunnel<C>.pollReady(cx: Context): Poll<Result<Unit, TunnelError>> where C : Service<Uri> {
    when (val tryResult = ready(this.inner.pollReady(cx)).mapErr({ e -> TunnelError.ConnectFailed(e.into()) })) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err(tryResult.errValue())
    }
    return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
}

public fun <C> Tunnel<C>.call(dst: Uri): Tunneling<Future, Response> where C : Service<Uri> {
    val connecting = this.inner.call(this.proxyDst.clone())
    val headers = this.headers.clone()
    return Tunneling(fut = Box.pin(run {
        val conn = when (val tryResult = connecting.mapErr({ e -> TunnelError.ConnectFailed(e.into()) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
        tunnel(conn, when (val tryResult = (dst.host()?.let { Result.Ok<String, TunnelError>(it) } ?: Result.Err<String, TunnelError>(TunnelError.MissingHost))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }, dstPort(dst), headers)
    }), marker = PhantomData())
}

public fun <F, T, E> Tunneling<F, T>.poll(cx: Context): Poll<Result<T, TunnelError>> where F : Future<Result<T, E>> = this.project().fut.poll(cx)

internal fun <T> tunnel(conn: T, host: String, port: UShort, headers: Headers): Result<T, TunnelError> where T : Read<T>, T : Write<T> {
    val buf = RustAllocString.from("CONNECT $host:$port HTTP/1.1\r\nHost: $host:$port\r\n").intoBytes()
    when (headers) {
        is Headers.Auth -> {
            val (auth) = headers
            buf.extendFromSlice("Proxy-Authorization: ".encodeToByteArray())
            buf.extendFromSlice(auth.asBytes())
            buf.extendFromSlice("\r\n".encodeToByteArray())
        }
        is Headers.Extra -> {
            val (extra) = headers
            for ((name, value) in extra) {
                buf.extendFromSlice(name.encodeToByteArray().map { it.toUByte() })
                buf.extendFromSlice(": ".encodeToByteArray())
                buf.extendFromSlice(value.encodeToByteArray().map { it.toUByte() })
                buf.extendFromSlice("\r\n".encodeToByteArray())
            }
        }
        Headers.Empty -> Unit
    }
    // headers end
    buf.extendFromSlice("\r\n".encodeToByteArray())
    when (val tryResult = writeAll(conn, buf).mapErr({ TunnelError.Io(it) })) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<T, TunnelError>(tryResult.errValue())
    }
    val buf1 = MutableList(8192) { 0u.toUByte() }
    var pos = 0
    while (true) {
        val n = when (val tryResult = read(conn, buf1.subList(pos, buf1.size)).mapErr({ TunnelError.Io(it) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<T, TunnelError>(tryResult.errValue()) }
        if (n == 0) {
            return Result.Err<T, TunnelError>(TunnelError.TunnelUnexpectedEof)
        }
        pos += n
        val headers1 = MutableList(MAX_HEADERS) { EMPTY_HEADER }
        val res = Response.new(headers1)
        run {
            val matchVal = res.parse(((buf1).subList(0, pos)))
            when {
                matchVal is Result.Ok && matchVal.okValue() is Status.Complete -> when (res.code) {
                    200 -> {
                        return Result.Ok<T, TunnelError>(conn)
                    }
                    407 -> {
                        return Result.Err<T, TunnelError>(TunnelError.ProxyAuthRequired)
                    }
                    else -> {
                        return Result.Err<T, TunnelError>(TunnelError.TunnelUnsuccessful)
                    }
                }
                matchVal is Result.Ok && matchVal.okValue() is Status.Partial -> {
                    if (pos == buf1.size) {
                        return Result.Err<T, TunnelError>(TunnelError.ProxyHeadersTooLong)
                    }
                }
                matchVal is Result.Err -> {
                    return Result.Err<T, TunnelError>(TunnelError.TunnelUnsuccessful)
                }
                else -> error("unreachable")
            }
        }
    }
}

public val MAX_HEADERS: Int = 100
