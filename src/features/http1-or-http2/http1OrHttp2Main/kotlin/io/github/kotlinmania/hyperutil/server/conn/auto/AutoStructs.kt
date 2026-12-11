package io.github.kotlinmania.hyperutil.server.conn.auto

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyperutil.server.conn.auto.rewind.Rewind
import io.github.kotlinmania.rustlang.core.marker.PhantomPinned

/**
 * Http1 or Http2 connection builder.
 */
public open class Builder<E>(
    public var version: Version?,
    public var executor: E,
) {
    public open fun clone(): Builder<E> = Builder(version, executor)

    override fun toString(): String = "Builder(version=$version, executor=$executor)"

    /**
     * Returns `true` if this builder can serve an HTTP/1.1-based connection.
     */
    public open fun isHttp1Available(): Boolean =
        when (this.version) {
            else -> true
        }

    /**
     * Returns `true` if this builder can serve an HTTP/2-based connection.
     */
    public open fun isHttp2Available(): Boolean =
        when (this.version) {
            else -> true
        }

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
        public fun <E> new(executor: E): Builder<E> = Builder(version = null, executor = executor)
    }
}

/**
 * Bind a connection together with a [Service].
 */
public fun <E, I, S> Builder<E>.serveConnection(io: I, service: S): Connection<I, S, E> where I : Read<I>, I : Write<I> {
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
public fun <E, I, S> Builder<E>.serveConnectionWithUpgrades(io: I, service: S): UpgradeableConnection<I, S, E> where I : Read<I>, I : Write<I> = UpgradeableConnection(pin = PhantomPinned, state = UpgradeableConnState.H2(conn = this.http2.serveConnection(Rewind.newBuffered(io, Bytes.new()), service)))
