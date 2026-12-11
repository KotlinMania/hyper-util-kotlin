// port-lint: source client/legacy/connect/dns.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.dns

import io.github.kotlinmania.hyper.service.service.pollReady
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.io.error.new
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv4Addr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv6Addr
import io.github.kotlinmania.rustlang.core.net.parser.fromStrIpv4Addr
import io.github.kotlinmania.rustlang.core.net.parser.fromStrIpv6Addr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddrV4
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddrV6
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.tokio.task.JoinHandle
import io.github.kotlinmania.tokio.task.spawnBlocking
import io.github.kotlinmania.towerservice.Service

// DNS Resolution used by the `HttpConnector`.
//
// This module contains:
//
// - A [GaiResolver] that is the default resolver for the `HttpConnector`.
// - The `Name` type used as an argument to custom resolvers.
//
// # Resolvers are `Service`s
//
// A resolver is just a
// `Service<Name, Response = implementation Iterator<Item = SocketAddr >>`.
//
// A simple resolver that ignores the name and always returns a specific
// address:
//
// ```rust,ignore
// use std::{convert.Infallible, iter, net.SocketAddr};
//
// let resolver = tower.serviceFn(|_name| async {
//     Ok::<_, Infallible>(iter.once(SocketAddr.from(([127, 0, 0, 1], 8080))))
// });
// ```

public typealias Response = GaiAddrs

/**
 * A domain name to resolve into IP addresses.
 */
public open class Name(
    public var host: String,
) {
    public open fun clone(): Name = Name(host)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Name) return false
        if (this.host != other.host) return false
        return true
    }

    override fun hashCode(): Int = this.host.hashCode()

    /**
     * View the hostname as a string slice.
     */
    public open fun asStr(): String = this.host

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append(this.host)
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public open fun fmtDisplay(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append(this.host)
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun new(host: String): Name = Name(host = host)

        public fun fromStr(host: String): Result<Name, InvalidNameError> {
            // Possibly add validation later
            return Result.Ok<Name, InvalidNameError>(Name.new(host))
        }
    }
}

/**
 * A resolver using blocking `getaddrinfo` calls in a threadpool.
 */
public open class GaiResolver(
    public var priv: Unit,
) : Service<Name> {
    public open fun clone(): GaiResolver = GaiResolver(priv)

    public open fun pollReady(cx: Context): Poll<Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>> = Poll.Ready(Result.Ok<Unit, Any?>(Unit))

    public override fun call(name: Name): GaiFuture {
        val blocking =
            spawnBlocking({
                Pair(name.host, 0).toSocketAddrs().map({ i -> SocketAddrs(iter = i) })
            })
        return GaiFuture(inner = blocking)
    }

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("GaiResolver")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<GaiResolver> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "GaiResolver",
                    fields = listOf(
                        FieldSpec("priv", 0L, 1L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    GaiResolver(
                        (PrimitiveLayouts.UNIT).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.UNIT).writeNative(addr, value.priv)
                },
            )

        public fun typeLayout(): StructTypeLayout<GaiResolver> = TYPE_LAYOUT

        /**
         * Construct a new `GaiResolver`.
         */
        public fun new(): GaiResolver = GaiResolver(priv = Unit)
    }
}

/**
 * An iterator of IP addresses returned from `getaddrinfo`.
 */
public open class GaiAddrs(
    public var inner: SocketAddrs,
) : Iterable<SocketAddr> {
    override fun iterator(): Iterator<SocketAddr> =
        object : AbstractIterator<SocketAddr>() {
            override fun computeNext() {
                when (val v = this@GaiAddrs.next()) {
                    null -> done()
                    else -> setNext(v)
                }
            }
        }

    public open fun sizeHint(): Pair<Int, Int?> = Pair(0, null)

    public open fun next(): SocketAddr? = this.inner.next()

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("GaiAddrs")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public companion object
}

/**
 * A future to resolve a name returned by `GaiResolver`.
 */
public open class GaiFuture internal constructor(
    innerCtorArg: JoinHandle<Result<SocketAddrs, io.github.kotlinmania.rustlang.core.io.error.Error>>,
) : Future<Result<GaiAddrs, io.github.kotlinmania.rustlang.core.io.error.Error>>,
    AutoCloseable {
    public var inner: JoinHandle<Result<SocketAddrs, io.github.kotlinmania.rustlang.core.io.error.Error>> = innerCtorArg
        internal set

    override fun close() {
        this.drop()
    }

    public open fun poll(cx: Context): Poll<Result<GaiAddrs, io.github.kotlinmania.rustlang.core.io.error.Error>> =
        Pin.new(this.inner).poll(cx).map({ res -> when {
            res is Result.Ok && res.okValue() is Result.Ok -> {
                val okValueVal = res.okValue()
                val addrs = okValueVal.okValue()
                Result.Ok(GaiAddrs(inner = addrs))
            }
            res is Result.Ok && res.okValue() is Result.Err -> {
                val okValueVal1 = res.okValue()
                val err = okValueVal1.errValue()
                Result.Err(err)
            }
            res is Result.Err -> {
                val joinErr = res.errValue()
                if (joinErr.isCancelled()) {
                    Result.Err(io.github.kotlinmania.rustlang.core.io.error.Error.new(ErrorKind.Interrupted, joinErr))
                } else {
                    error("gai background task failed: $joinErr")
                }
            }
            else -> error("unreachable")
        } })

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("GaiFuture")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public open fun drop() {
        this.inner.abort()
    }

    public companion object {
        public operator fun invoke(
            inner: JoinHandle<Result<SocketAddrs, io.github.kotlinmania.rustlang.core.io.error.Error>>,
        ): GaiFuture = GaiFuture(
            innerCtorArg = inner,
        )
    }
}

/**
 * Error indicating a given string was not a valid domain name.
 */
public open class InvalidNameError(
    public var value: Unit,
) : Error {
    public var field0: Unit
        get() = value
        set(v) {
            value = v
        }

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("Not a valid domain name")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<InvalidNameError> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "InvalidNameError",
                    fields = listOf(
                        FieldSpec("value", 0L, 1L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    InvalidNameError(
                        (PrimitiveLayouts.UNIT).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.UNIT).writeNative(addr, value.value)
                },
            )

        public fun typeLayout(): StructTypeLayout<InvalidNameError> = TYPE_LAYOUT
    }
}

public open class SocketAddrs(
    public var iter: ArrayDeque<SocketAddr>,
) : Iterable<SocketAddr> {
    override fun iterator(): Iterator<SocketAddr> =
        object : AbstractIterator<SocketAddr>() {
            override fun computeNext() {
                when (val v = this@SocketAddrs.next()) {
                    null -> done()
                    else -> setNext(v)
                }
            }
        }

    public open fun sizeHint(): Pair<Int, Int?> = Pair(0, null)

    public open fun filter(predicate: (SocketAddr) -> Boolean): SocketAddrs = SocketAddrs.new(this.iter.filter(predicate).collect())

    public open fun filterByLocalAddress(localAddrIpv4: Ipv4Addr?, localAddrIpv6: Ipv6Addr?): SocketAddrs =
        run {
            val matchVal = Pair(localAddrIpv4, localAddrIpv6)
            when {
                matchVal.first != null && matchVal.second == null -> this.filter(SocketAddr::isIpv4)
                matchVal.first == null && matchVal.second != null -> this.filter(SocketAddr::isIpv6)
                else -> this
            }
        }

    public open fun splitByPreference(localAddrIpv4: Ipv4Addr?, localAddrIpv6: Ipv6Addr?): Pair<SocketAddrs, SocketAddrs> =
        run {
            val matchVal = Pair(localAddrIpv4, localAddrIpv6)
            when {
                matchVal.first != null && matchVal.second == null -> Pair(this.filterByLocalAddress(localAddrIpv4, localAddrIpv6), SocketAddrs.new(Vec.new()))
                matchVal.first == null && matchVal.second != null -> Pair(this.filterByLocalAddress(localAddrIpv4, localAddrIpv6), SocketAddrs.new(Vec.new()))
                else -> {
                    val preferringV6 =
                        ((this
                            .iter.toList()
                            .first())?.let(SocketAddr::isIpv6) ?: false)
                    val (preferred, fallback) = this.iter.partition<Vec>({ addr -> addr.isIpv6() == preferringV6 })
                    Pair(SocketAddrs.new(preferred), SocketAddrs.new(fallback))
                }
            }
        }

    public open fun isEmpty(): Boolean = this.iter.toList().isEmpty()

    public open fun len(): Int = this.iter.toList().len()

    public open fun next(): SocketAddr? = this.iter.removeFirstOrNull()

    public companion object {
        public fun new(addrs: Vec<SocketAddr, Global>): SocketAddrs = SocketAddrs(iter = ArrayDeque(addrs.asSlice()))

        public fun tryParse(host: String, port: UShort): SocketAddrs? {
            when (val matchVal = fromStrIpv4Addr(host)) {
                is Result.Ok -> {
                    val addr = matchVal.okValue()
                    val addr1 = SocketAddrV4.new(addr, port)
                    return SocketAddrs(iter = ArrayDeque((Vec.from(listOf(SocketAddr.V4(addr1)))).asSlice()))
                }
                else -> {}
            }
            when (val matchVal1 = fromStrIpv6Addr(host)) {
                is Result.Ok -> {
                    val addr2 = matchVal1.okValue()
                    val addr3 = SocketAddrV6.new(addr2, port, 0u, 0u)
                    return SocketAddrs(iter = ArrayDeque((Vec.from(listOf(SocketAddr.V6(addr3)))).asSlice()))
                }
                else -> {}
            }
            return null
        }
    }
}

internal interface Resolve<Addrs, Error, out Future> {
    public fun pollReady(cx: Context): Poll<Result<Unit, Error>>

    public fun resolve(name: Name): Future
}

internal fun <S> S.pollReady(cx: Context): Poll<Result<Unit, Error>> where S : Service<Name> = this.pollReady(cx)

internal fun <S> S.resolve(name: Name): Future where S : Service<Name> = this.call(name)

public fun <Addrs, Error, Future, R> resolve(resolver: R, name: Name, pollReadyRFn: (R, Context) -> Poll<Result<Unit, Error>>, resolveRFn: (R, Name) -> Future, pollFnFutureFn: ((Any?) -> Poll<Result<Unit, Error>>) -> Any?): Result<Addrs, Error> where Addrs : Iterable<SocketAddr> {
    when (val tryResult = pollFnFutureFn({ cx -> pollReadyRFn(resolver, cx) })) {
        is Result.Ok<*, *> -> tryResult.okValue()
        is Result.Err<*, *> -> return Result.Err<Addrs, Error>(tryResult.errValue())
    }
    return resolveRFn(resolver, name)
}
