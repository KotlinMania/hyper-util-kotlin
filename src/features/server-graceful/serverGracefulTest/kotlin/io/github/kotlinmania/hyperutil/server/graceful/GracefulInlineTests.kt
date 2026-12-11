// port-lint: tests server/graceful.rs
package io.github.kotlinmania.hyperutil.server.graceful

import io.github.kotlinmania.futuresutil.future.joinAll
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.future.Ready
import io.github.kotlinmania.rustlang.std.future.pending
import io.github.kotlinmania.tokio.select
import io.github.kotlinmania.tokio.spawn
import io.github.kotlinmania.tokio.sync.broadcast.channel
import io.github.kotlinmania.tokio.time.sleep

// Utility to gracefully shutdown a server.
//
// This module provides a [GracefulShutdown] type,
// which can be used to gracefully shutdown a server.
//
// See <https://github.com/hyperium/hyper-util/blob/master/examples/serverGraceful.rs>
// for an example of how to use this.

public typealias Error = Unit

public fun <Output, F : Future<Output>> DummyConnection<F>.gracefulShutdown() {
    this.shutdownCounter.fetchAdd(1, Ordering.SeqCst)
}

public fun <Output, F : Future<Output>> DummyConnection<F>.poll(cx: Context): Poll<Result<Unit, Unit>> =
    when (this.project().future.poll(cx)) {
        is Poll.Ready -> Poll.Ready(Result.Ok<Unit, Any?>(Unit))
        Poll.Pending -> Poll.Pending
    }

public class GracefulInlineTests {
    @kotlin.test.Test
    public fun testGracefulShutdownOk() {
        val graceful = GracefulShutdown.new()
        val shutdownCounter = AtomicUsize.new(0)
        val (dummyTx, _) = channel(1)
        for (i in 1..3) {
            val dummyRx = dummyTx.subscribe()
            val shutdownCounter1 = shutdownCounter.clone()
            val future =
                run {
                    sleep(Duration.fromMillis(i * 10))
                    dummyRx.recv()
                }
            val dummyConn = DummyConnection(future = future, shutdownCounter = shutdownCounter1)
            val conn = graceful.watch(dummyConn)
            spawn(run {
                conn.unwrap()
            })
        }
        check(shutdownCounter.load(Ordering.SeqCst) == 0)
        dummyTx.send(Unit)
        select(tokio, time, sleep, std, time, Duration, fromMillis, 100, panic, "timeout", graceful, shutdown, assertEq, shutdownCounter, load, Ordering, SeqCst, 3)
    }

    @kotlin.test.Test
    public fun testGracefulShutdownDelayedOk() {
        val graceful = GracefulShutdown.new()
        val shutdownCounter = AtomicUsize.new(0)
        for (i in 1..3) {
            val shutdownCounter1 = shutdownCounter.clone()
            // tokio.time.sleep(std.time.Duration.fromMillis(i * 5)).await;
            val future =
                run {
                    sleep(Duration.fromMillis(i * 50))
                }
            val dummyConn = DummyConnection(future = future, shutdownCounter = shutdownCounter1)
            val conn = graceful.watch(dummyConn)
            spawn(run {
                conn.unwrap()
            })
        }
        check(shutdownCounter.load(Ordering.SeqCst) == 0)
        select(tokio, time, sleep, std, time, Duration, fromMillis, 200, panic, "timeout", graceful, shutdown, assertEq, shutdownCounter, load, Ordering, SeqCst, 3)
    }

    @kotlin.test.Test
    public fun testGracefulShutdownMultiPerWatcherOk() {
        val graceful = GracefulShutdown.new()
        val shutdownCounter = AtomicUsize.new(0)
        for (i in 1..3) {
            val shutdownCounter1 = shutdownCounter.clone()
            val futures = Vec.new()
            for (u in 1..i) {
                val future = sleep(Duration.fromMillis(u * 50))
                val dummyConn = DummyConnection(future = future, shutdownCounter = shutdownCounter1.clone())
                val conn = graceful.watch(dummyConn)
                futures.push(conn)
            }
            spawn(run {
                joinAll(futures)
            })
        }
        check(shutdownCounter.load(Ordering.SeqCst) == 0)
        select(tokio, time, sleep, std, time, Duration, fromMillis, 200, panic, "timeout", graceful, shutdown, assertEq, shutdownCounter, load, Ordering, SeqCst, 6)
    }

    @kotlin.test.Test
    public fun testGracefulShutdownTimeout() {
        val graceful = GracefulShutdown.new()
        val shutdownCounter = AtomicUsize.new(0)
        for (i in 1..3) {
            val shutdownCounter1 = shutdownCounter.clone()
            val future =
                if (i == 1) {
                    pending<Unit>()
                } else {
                    Ready(Unit)
                }
            val dummyConn = DummyConnection(future = future, shutdownCounter = shutdownCounter1)
            val conn = graceful.watch(dummyConn)
            spawn(run {
                conn.unwrap()
            })
        }
        check(shutdownCounter.load(Ordering.SeqCst) == 0)
        select(tokio, time, sleep, std, time, Duration, fromMillis, 100, assertEq, shutdownCounter, load, Ordering, SeqCst, 3, graceful, shutdown, panic, "shutdown should not be completed: as not all our conns finish")
    }
}
