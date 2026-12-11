// port-lint: tests client/pool/cache.rs
package io.github.kotlinmania.hyperutil.client.pool.cache

import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.convert.Infallible
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.rustlang.core.sync.atomic.swap
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.task.wake.Waker
import io.github.kotlinmania.rustlang.std.future.pollFn
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.towerservice.Service
import io.github.kotlinmania.towertest.assertRequestEq
import io.github.kotlinmania.towertest.mock.pair

// A cache of services
//
// The cache is a single list of cached services, bundled with a `MakeService`.
// Calling the cache returns either an existing service, or makes a new one.
// The returned `implementation Service` can be used to send requests, and when dropped,
// it will try to be returned back to the cache.

public typealias Response = Int

public typealias Error = Infallible

public typealias Future = io.github.kotlinmania.rustlang.std.future.Ready<Result<Int, Infallible>>

public open class StrictConnector internal constructor(
    public var pollReadyCount: AtomicUsize,
    public var next: AtomicUsize,
    callsCtorArg: Mutex<Vec<Int, Global>>,
    public var ready: Boolean,
) : Service<Int> {
    public var calls: Mutex<Vec<Int, Global>> = callsCtorArg
        internal set

    public open fun clone(): StrictConnector = StrictConnector(pollReadyCount = this.pollReadyCount.clone(), next = this.next.clone(), calls = this.calls.clone(), ready = false)

    public open fun pollReady(cx: Context): Poll<Result<Unit, Infallible>> {
        this.ready = true
        this.pollReadyCount.fetchAdd(1, Ordering.SeqCst)
        return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
    }

    public override fun call(target: Int): io.github.kotlinmania.rustlang.std.future.Ready<Result<Int, Infallible>> {
        check(this.ready) { "connector called without poll_ready" }
        this.ready = false
        this.calls.lock().deref().push(target)
        val id = this.next.fetchAdd(1, Ordering.SeqCst)
        return io.github.kotlinmania.rustlang.std.future.Ready(Result.Ok<Int, Infallible>(id))
    }

    public companion object {
        public operator fun invoke(
            pollReadyCount: AtomicUsize,
            next: AtomicUsize,
            calls: Mutex<Vec<Int, Global>>,
            ready: Boolean,
        ): StrictConnector = StrictConnector(
            pollReadyCount = pollReadyCount,
            next = next,
            callsCtorArg = calls,
            ready = ready,
        )

        public fun default(): StrictConnector = StrictConnector(null as AtomicUsize, null as AtomicUsize, null as Mutex<Vec<Int, Global>>, false)
    }
}

public class CacheInlineTests {
    @kotlin.test.Test
    public fun testMakesSvcWhenEmpty() {
        var (mock, handle) = pair()
        val cache = Builder().build(mock)
        handle.allow(1)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val f = cache.call(1)
        Future.join(f, run {
            assertRequestEq(handle, 1).sendResponse("one")
        }).first.expect("call")
    }

    @kotlin.test.Test
    public fun testReusesAfterIdle() {
        var (mock, handle) = pair()
        val cache = Builder().build(mock)
        // only 1 connection should ever be made
        handle.allow(1)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val f = cache.call(1)
        val cached =
            Future.join(f, run {
                assertRequestEq(handle, 1).sendResponse("one")
            }).first.expect("call")
        drop(cached)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val f1 = cache.call(1)
        val cached1 = f1.expect("call")
        drop(cached1)
    }

    // A returned connection is handed to waiters in the order they parked
    // (FIFO), so a waiter cannot be starved by later arrivals.
    @kotlin.test.Test
    public fun testWaitersWokenInFifoOrder() {
        var (mock, handle) = pair<UInt, String>()
        val cache = Builder().build(mock)
        handle.allow(16)
        // Establish one connection and hold it, so the next checkouts find no
        // idle service and park.
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val held =
            Future.join(cache.call(0), run {
                assertRequestEq(handle, 0).sendResponse("conn")
            }).first.expect("call")
        // Park three checkouts in order. Each misses and starts a connect, but
        // the connect is never completed, so each parks on its waiter.
        val cx = Context.fromWaker(Waker.noop())
        pollFn({ cx1 -> cache.pollReady(cx1) }).unwrap()
        val first = Box.pin(cache.call(1))
        check(first.asMut().poll(cx).isPending())
        pollFn({ cx1 -> cache.pollReady(cx1) }).unwrap()
        val second = Box.pin(cache.call(2))
        check(second.asMut().poll(cx).isPending())
        pollFn({ cx1 -> cache.pollReady(cx1) }).unwrap()
        val third = Box.pin(cache.call(3))
        check(third.asMut().poll(cx).isPending())
        // Returning the connection wakes the oldest waiter first.
        drop(held)
        val first1 =
            when (val matchVal = first.asMut().poll(cx)) {
                is Poll.Ready -> {
                    val (r) = matchVal
                    r.expect("first")
                }
                Poll.Pending -> error("oldest waiter was not woken first")
            }
        check(second.asMut().poll(cx).isPending())
        check(third.asMut().poll(cx).isPending())
        // Returning it again wakes the next-oldest, then the last.
        drop(first1)
        val second1 =
            when (val matchVal1 = second.asMut().poll(cx)) {
                is Poll.Ready -> {
                    val (r1) = matchVal1
                    r1.expect("second")
                }
                Poll.Pending -> error("second waiter was not woken next")
            }
        check(third.asMut().poll(cx).isPending())
        drop(second1)
        when (val matchVal2 = third.asMut().poll(cx)) {
            is Poll.Ready -> {
                val (r2) = matchVal2
                r2.expect("third")
            }
            Poll.Pending -> error("last waiter was not woken")
        }
    }

    @kotlin.test.Test
    public fun droppedRacingFutureCancelsWaiter() {
        var (mock, handle) = pair<UInt, String>()
        val cache = Builder().build(mock)
        handle.allow(16)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val held =
            Future.join(cache.call(0), run {
                assertRequestEq(handle, 0).sendResponse("conn")
            }).first.expect("call")
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val dropped = Box.pin(cache.call(1))
        val cx = Context.fromWaker(Waker.noop())
        check(dropped.asMut().poll(cx).isPending())
        drop(dropped)
        drop(held)
        pollFn({ cx1 -> cache.pollReady(cx1) }).unwrap()
        val reused = Box.pin(cache.call(2))
        run {
            val matchVal = reused.asMut().poll(cx)
            when {
                matchVal is Poll.Ready && matchVal.value is Result.Ok -> {
                    val cached = matchVal.value.okValue()
                    check(cached.inner() == "conn")
                }
                matchVal is Poll.Ready && matchVal.value is Result.Err -> {
                    val err = matchVal.value.errValue()
                    error("unexpected error: $err")
                }
                else -> error("dropped waiter blocked idle reuse")
            }
        }
    }

    @kotlin.test.Test
    public fun cloneReadinessReservesIdleService() {
        val connector = StrictConnector.default()
        val pollReadyCount = connector.pollReadyCount.clone()
        val calls = connector.calls.clone()
        val cache = Builder().build(connector)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val cached = cache.call(1).unwrap()
        check(cached.inner() == 0)
        drop(cached)
        val a = cache.clone()
        val b = cache.clone()
        pollFn({ cx -> a.pollReady(cx) }).unwrap()
        check(pollReadyCount.load(Ordering.SeqCst) == 1)
        check(!a.isEmpty())
        pollFn({ cx -> b.pollReady(cx) }).unwrap()
        check(pollReadyCount.load(Ordering.SeqCst) == 2)
        val aCached = a.call(10).unwrap()
        check(aCached.inner() == 0)
        val bCached = b.call(20).unwrap()
        check(bCached.inner() == 1)
        check(calls.lock().unwrap() == Vec.from(listOf(1, 20)))
    }

    @kotlin.test.Test
    public fun droppedReadySlotReturnsIdleService() {
        val connector = StrictConnector.default()
        val pollReadyCount = connector.pollReadyCount.clone()
        val cache = Builder().build(connector)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val cached = cache.call(1).unwrap()
        drop(cached)
        val clone = cache.clone()
        pollFn({ cx -> clone.pollReady(cx) }).unwrap()
        drop(clone)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        check(pollReadyCount.load(Ordering.SeqCst) == 1)
        val cached1 = cache.call(2).unwrap()
        check(cached1.inner() == 0)
    }

    @kotlin.test.Test
    public fun retainChecksReadySlot() {
        val connector = StrictConnector.default()
        val pollReadyCount = connector.pollReadyCount.clone()
        val cache = Builder().build(connector)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val cached = cache.call(1).unwrap()
        drop(cached)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        check(!cache.isEmpty())
        cache.retain({ svc -> svc != 0 })
        check(cache.isEmpty())
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        check(pollReadyCount.load(Ordering.SeqCst) == 2)
    }

    @kotlin.test.Test
    public fun idleReturnWakesPendingPollReady() {
        IdleReturnWakesPendingPollReadyScope.run()
    }
}

private object IdleReturnWakesPendingPollReadyScope {
    public open class PendingConnector(
        public var allowReady: AtomicBool,
        public var next: AtomicUsize,
        public var ready: Boolean,
    ) : Service<Int> {
        public open fun pollReady(cx: io.github.kotlinmania.task.Context): Poll<Result<Unit, Infallible>> =
            if (this.allowReady.swap(false, Ordering.SeqCst)) {
                this.ready = true
                Poll.Ready(Result.Ok<Unit, Any?>(Unit))
            } else {
                Poll.Pending
            }

        public override fun call(target: Int): io.github.kotlinmania.rustlang.std.future.Ready<Result<Int, Infallible>> {
            check(this.ready) { "connector called without poll_ready" }
            this.ready = false
            val id = this.next.fetchAdd(1, Ordering.SeqCst)
            return io.github.kotlinmania.rustlang.std.future.Ready(Result.Ok<Int, Infallible>(id))
        }

        public companion object {
            public fun default(): PendingConnector = PendingConnector(null as AtomicBool, null as AtomicUsize, false)
        }
    }

    internal fun run() {
        val connector = PendingConnector.default()
        val allowReady = connector.allowReady.clone()
        val cache = Builder().build(connector)
        allowReady.store(true, Ordering.SeqCst)
        pollFn({ cx -> cache.pollReady(cx) }).unwrap()
        val held = cache.call(1).unwrap()
        check(held.inner() == 0)
        val ready = Box.pin(pollFn({ cx -> cache.pollReady(cx) }))
        val cx = Context.fromWaker(Waker.noop())
        check(ready.asMut().poll(cx).isPending())
        drop(held)
        run {
            val matchVal = ready.asMut().poll(cx)
            when {
                matchVal is Poll.Ready && matchVal.value is Result.Ok -> {}
                matchVal is Poll.Ready && matchVal.value is Result.Err -> {
                    val err = matchVal.value.errValue()
                    error("unreachable")
                }
                else -> error("idle return did not wake pending poll_ready")
            }
        }
        drop(ready)
        val cached = cache.call(2).unwrap()
        check(cached.inner() == 0)
    }
}
