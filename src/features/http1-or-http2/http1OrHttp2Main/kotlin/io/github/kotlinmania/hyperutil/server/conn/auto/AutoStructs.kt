package io.github.kotlinmania.hyperutil.server.conn.auto

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.http.request.Request
import io.github.kotlinmania.http.response.Response
import io.github.kotlinmania.httpbody.Body
import io.github.kotlinmania.hyper.body.incoming.Incoming
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyper.service.service.Service
import io.github.kotlinmania.hyperutil.server.conn.auto.rewind.Rewind
import io.github.kotlinmania.rustlang.core.marker.PhantomPinned

/**
 * Http1 or Http2 connection builder.
 */
public open class Builder<E>(
    public var executor: E,
) {
    public open fun clone(): Builder<E> = Builder(executor)

    override fun toString(): String = "Builder(executor=$executor)"

    /**
     * Returns `true` if this builder can serve an HTTP/1.1-based connection.
     */
    public open fun isHttp1Available(): Boolean = run { this.version; error("unreachable") }

    /**
     * Returns `true` if this builder can serve an HTTP/2-based connection.
     */
    public open fun isHttp2Available(): Boolean = run { this.version; error("unreachable") }

    public companion object {
        public fun <E> default(defaultEFn: () -> E): Builder<E> = Builder.new(defaultEFn())

        /**
         * Create a new auto connection builder.
         *
         * `executor` parameter should be a type that implements
         * [`Executor`](hyper.rt.Executor) trait.
         *
         * # Example
         *
         * ```kotlin
         * import hyperutil.rt.TokioExecutor
         * import hyperutil.server.conn.auto
         *
         * hyperutil.server.conn.auto.Builder.new(TokioExecutor.new())
         * ```
         */
        public fun <E> new(executor: E): Builder<E> = Builder(executor = executor)
    }
}

/**
 * Bind a connection together with a [Service].
 */
public fun <E, I, S, B> Builder<E>.serveConnection(io: I, service: S): Connection<I, S, E> where S : Service<Request<Incoming>, Response<B>>, B : Body, I : Read<I>, I : Write<I>, E : HttpServerConnExec<Future, B> {
    val state =
        when (this.version) {
            else -> {
                Rewind.newBuffered(io, Bytes.new())
                state
            }
        }
    return Connection(state = state, pin = PhantomPinned)
}

/**
 * Bind a connection together with a [Service], with the ability to
 * handle HTTP upgrades. This requires that the IO object implements
 * `Send`.
 *
 * Note that if you ever want to use [hyper.upgrade.Upgraded.downcast]
 * with this crate, you'll need to use [hyperUtil.server.conn.auto.upgrade.downcast]
 * instead. See the documentation of the latter to understand why.
 */
public fun <E, I, S, B> Builder<E>.serveConnectionWithUpgrades(io: I, service: S): UpgradeableConnection<I, S, E> where S : Service<Request<Incoming>, Response<B>>, B : Body, I : Read<I>, I : Write<I>, E : HttpServerConnExec<Future, B> = UpgradeableConnection(pin = PhantomPinned, state = UpgradeableConnState.H2(conn = this.http2.serveConnection(Rewind.newBuffered(io, Bytes.new()), service)))
