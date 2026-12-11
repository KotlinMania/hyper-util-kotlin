// port-lint: source server/graceful.rs
package io.github.kotlinmania.hyperutil.server.graceful

import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.tokio.sync.watch.Receiver
import io.github.kotlinmania.tokio.sync.watch.Sender
import io.github.kotlinmania.tokio.sync.watch.channel

// Utility to gracefully shutdown a server.
//
// This module provides a [GracefulShutdown] type,
// which can be used to gracefully shutdown a server.
//
// See <https://github.com/hyperium/hyper-util/blob/master/examples/serverGraceful.rs>
// for an example of how to use this.

// Purposefully not `Clone`, see `watcher()` method for why.

/**
 * A graceful shutdown utility
 */
public open class GracefulShutdown internal constructor(
    txCtorArg: Sender<Unit>,
) {
    public var tx: Sender<Unit> = txCtorArg
        internal set

    /**
     * Wrap a future for graceful shutdown watching.
     */
    public open fun <Error, C : GracefulConnection<Error>> watch(conn: C): Future<Output> = this.watcher().watch(conn)

    // Internal: this function exists because `Clone` allows footguns.
    // If the `tx` were cloned (or the `rx`), race conditions can happens where
    // one task starting a shutdown is scheduled and interwined with a task
    // starting to watch a connection, and the "watch version" is one behind.

    /**
     * Create an owned type that can watch a connection.
     *
     * This method allows created an owned type that can be sent onto another
     * task before calling [Watcher.watch].
     */
    public open fun watcher(): Watcher {
        val rx = this.tx.subscribe()
        return Watcher(rx = rx)
    }

    /**
     * Signal shutdown for all watched connections.
     *
     * This returns a `Future` which will complete once all watched
     * connections have shutdown.
     */
    public open fun shutdown() {
        val tx = this.tx
        // signal all the watched futures about the change
        tx.send(Unit)
        // and then wait for all of them to complete
        tx.closed()
    }

    /**
     * Returns the number of the watching connections.
     */
    public open fun count(): Int = this.tx.receiverCount()

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugStructNew(f, "GracefulShutdown").finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object {
        public operator fun invoke(
            tx: Sender<Unit>,
        ): GracefulShutdown = GracefulShutdown(
            txCtorArg = tx,
        )

        /**
         * Create a new graceful shutdown helper.
         */
        public fun new(): GracefulShutdown {
            val (tx, _) = channel(Unit)
            return GracefulShutdown(tx = tx)
        }

        public fun default(): GracefulShutdown = GracefulShutdown.new()
    }
}

/**
 * A watcher side of the graceful shutdown.
 *
 * This type can only watch a connection, it cannot trigger a shutdown.
 *
 * Call [GracefulShutdown.watcher] to construct one of these.
 */
public open class Watcher internal constructor(
    rxCtorArg: Receiver<Unit>,
) {
    public var rx: Receiver<Unit> = rxCtorArg
        internal set

    /**
     * Wrap a future for graceful shutdown watching.
     */
    public open fun <Error, C : GracefulConnection<Error>> watch(conn: C): Future<Output> {
        val rx = this.rx
        return GracefulConnectionFuture.new(conn, run {
            rx.changed()
            rx
        })
    }

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugStructNew(f, "GracefulWatcher").finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object {
        public operator fun invoke(
            rx: Receiver<Unit>,
        ): Watcher = Watcher(
            rxCtorArg = rx,
        )
    }
}

public fun <Output, C, F : Future<Output>> GracefulConnectionFuture.Companion.new(conn: C, cancel: F): GracefulConnectionFuture<C, F> = GracefulConnectionFuture(conn = conn, cancel = cancel, cancelledGuard = null)

public fun <Output, C, F : Future<Output>> GracefulConnectionFuture<C, F>.fmt(f: StringBuilder): Result<Unit, Error> =
    run {
        debugStructNew(f, "GracefulConnectionFuture").finish()
        Result.Ok<Unit, Error>(Unit)
    }

public fun <Error, Output, C, F> GracefulConnectionFuture<C, F>.poll(cx: Context): Poll<Output> where C : GracefulConnection<Error>, F : Future<Output> {
    val thisRef = this.project()
    if (thisRef.cancelledGuard == null) {
        when (val matchVal = thisRef.cancel.poll(cx)) {
            is Poll.Ready -> {
                val (guard) = matchVal
                thisRef.cancelledGuard.set(guard)
                thisRef.conn.asMut().gracefulShutdown()
            }
            else -> {}
        }
    }
    return thisRef.conn.poll(cx)
}

/**
 * An internal utility trait as an umbrella target for all (hyper) connection
 * types that the [GracefulShutdown] can watch.
 */
public interface GracefulConnection<Error> : Future<Result<Unit, Error>> {
    /**
     * Start a graceful shutdown process for this connection.
     */
    public fun gracefulShutdown()
}
