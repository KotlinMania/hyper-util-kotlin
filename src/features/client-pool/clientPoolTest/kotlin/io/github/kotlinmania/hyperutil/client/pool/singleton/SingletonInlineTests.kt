// port-lint: tests client/pool/singleton.rs
package io.github.kotlinmania.hyperutil.client.pool.singleton

import io.github.kotlinmania.hyperutil.oneshot.Receiver
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.io.error.new
import io.github.kotlinmania.rustlang.alloc.io.error.other
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.future.future.Future
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.ptr.addrEq
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.std.future.Ready
import io.github.kotlinmania.rustlang.std.future.pollFn
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.slab.Slab
import io.github.kotlinmania.tokio.sync.oneshot.channel
import io.github.kotlinmania.tokiotest.task.spawn
import io.github.kotlinmania.towerservice.Service
import io.github.kotlinmania.towertest.mock.Mock
import io.github.kotlinmania.towertest.mock.pair

// Singleton pools
//
// This ensures that only one active connection is made.
//
// The singleton pool wraps a `MakeService<T, Req>` so that it only produces a
// single `Service<Req>`. It bundles all concurrent calls to it, so that only
// one connection is made. All calls to the singleton will return a clone of
// the inner service once established.
//
// This fits the HTTP/2 case well.
//
// ## Example
//
// ```rust,ignore
// let mut pool = Singleton.new(someMakeSvc);
//
// let svc1 = pool.call(someDst).await?;
//
// let svc2 = pool.call(someDst).await?;
// // svc1 == svc2
// ```

public class SingletonInlineTests {
    @kotlin.test.Test
    public fun firstCallDrivesSubsequentWait() {
        var (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        handle.allow(1)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        // First call: should go into Driving
        val fut1 = singleton.call(Unit)
        // Second call: should go into Waiting
        val fut2 = singleton.call(Unit)
        // Expect exactly one request to the inner service
        val (_, sendResponse) = handle.nextRequest().unwrap()
        sendResponse.sendResponse("svc")
        // Both futures should resolve to the same value
        fut1.unwrap()
        fut2.unwrap()
    }

    @kotlin.test.Test
    public fun madeStateReturnsImmediately() {
        var (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        handle.allow(1)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        // Drive first call to completion
        val fut1 = singleton.call(Unit)
        val (_, sendResponse) = handle.nextRequest().unwrap()
        sendResponse.sendResponse("svc")
        fut1.unwrap()
        // Second call should not hit inner service
        singleton.call(Unit).unwrap()
    }

    @kotlin.test.Test
    public fun cachedServicePollReadyErrorClearsSingleton() {
        // Outer mock returns an inner mock service
        var (outer, outerHandle) = pair<Unit, Mock<Unit, String>>()
        val singleton = Singleton.new(outer)
        // Allow the singleton to be made
        outerHandle.allow(2)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        // First call produces an inner mock service
        val fut1 = singleton.call(Unit)
        val (_, sendInner) = outerHandle.nextRequest().unwrap()
        var (inner, innerHandle) = pair<Unit, String>()
        sendInner.sendResponse(inner)
        val cached = fut1.unwrap()
        // Now: allow readiness on the inner mock, then inject error
        innerHandle.allow(1)
        // Inject error so next pollReady fails
        innerHandle.sendError(io.github.kotlinmania.rustlang.core.io.error.Error.new(ErrorKind.Other, "cached poll_ready failed"))
        // Drive pollReady on cached service
        val err = pollFn({ cx -> cached.pollReady(cx) }).err().expect("expected poll_ready error")
        check(err.toString() == "cached poll_ready failed")
        // After error, the singleton should be cleared, so a new call drives outer again
        outerHandle.allow(1)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val fut2 = singleton.call(Unit)
        val (_, sendInner2) = outerHandle.nextRequest().unwrap()
        var (inner2, innerHandle2) = pair<Unit, String>()
        sendInner2.sendResponse(inner2)
        val cached2 = fut2.unwrap()
        // The new cached service should still work
        innerHandle2.allow(1)
        pollFn({ cx -> cached2.pollReady(cx) }).expect("expected poll_ready")
        val cfut2 = cached2.call(Unit)
        val (_, sendCached2) = innerHandle2.nextRequest().unwrap()
        sendCached2.sendResponse("svc2")
        cfut2.unwrap()
    }

    @kotlin.test.Test
    public fun cancelWaiterDoesNotAffectOthers() {
        var (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val fut1 = singleton.call(Unit)
        val fut2 = singleton.call(Unit)
        drop(fut2)
        // cancel one waiter
        val (_, sendResponse) = handle.nextRequest().unwrap()
        sendResponse.sendResponse("svc")
        fut1.unwrap()
    }

    @kotlin.test.Test
    public fun makerErrorIsSharedWithWaiters() {
        var (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val fut1 = singleton.call(Unit)
        val fut2 = singleton.call(Unit)
        val fut3 = singleton.call(Unit)
        val (_, sendResponse) = handle.nextRequest().unwrap()
        sendResponse.sendError(io.github.kotlinmania.rustlang.core.io.error.Error.new(ErrorKind.Other, "maker failed"))
        val err1 = fut1.unwrapErr()
        val err2 = fut2.unwrapErr()
        val err3 = fut3.unwrapErr()
        val src1 = err1.source().expect("driver source")
        val src2 = err2.source().expect("waiter source")
        val src3 = err3.source().expect("waiter source")
        check(src1.toString() == "maker failed")
        check(addrEq(src1, src2))
        check(addrEq(src1, src3))
    }

    @kotlin.test.Test
    public fun cancelDriverHandsOffToWaiter() {
        var (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val fut1 = singleton.call(Unit)
        val fut2 = singleton.call(Unit)
        // poll driver just once, and then drop
        pollFn({ cx ->
            Pin.new(fut1).poll(cx)
            Poll.Ready(Unit)
        })
        val (_, sendResponse) = handle.nextRequest().unwrap()
        sendResponse.sendResponse("svc")
        fut2.unwrap()
    }

    @kotlin.test.Test
    public fun cancelDriverPromotesParkedWaiter() {
        var (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val fut1 = singleton.call(Unit)
        val fut2 = singleton.call(Unit)
        // Start the make future so dropping fut1 below exercises driver
        // handoff during an in-flight connection attempt.
        pollFn({ cx ->
            check(Pin.new(fut1).poll(cx).isPending())
            Poll.Ready(Unit)
        })
        // Poll the waiter once so it parks and stores a waker in the batch.
        // This covers promotion of an already-parked waiter, not just a
        // registered-but-never-polled waiter.
        val waiter = spawn(fut2)
        check(waiter.poll().isPending())
        check(!waiter.isWoken())
        // When the driver is dropped, the promoted parked waiter must be
        // woken so it can take over driving the shared make future.
        drop(fut1)
        check(waiter.isWoken())
        // Poll after promotion, before the maker responds, so the waiter
        // actually takes over as driver and stores its own waker.
        check(waiter.poll().isPending())
        val (_, sendResponse) = handle.nextRequest().unwrap()
        sendResponse.sendResponse("svc")
        check(waiter.isWoken())
        run {
            val matchVal = waiter.poll()
            when {
                matchVal is Poll.Ready && matchVal.value is Result.Ok -> {}
                else -> {
                    val other = matchVal
                    error("expected promoted waiter to complete, got $other")
                }
            }
        }
    }

    @kotlin.test.Test
    public fun staleParticipantDropDoesNotTouchNewBatch() {
        var (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        handle.allow(2)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val fut1 = singleton.call(Unit)
        val stale = singleton.call(Unit)
        val (_, sendResponse) = handle.nextRequest().unwrap()
        sendResponse.sendResponse("svc1")
        fut1.unwrap()
        singleton.retain({ false })
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val driver = singleton.call(Unit)
        val waiter = singleton.call(Unit)
        drop(stale)
        drop(driver)
        val waiter1 = spawn(waiter)
        check(waiter1.poll().isPending())
        val (_, sendResponse1) = handle.nextRequest().unwrap()
        sendResponse1.sendResponse("svc2")
        run {
            val matchVal = waiter1.poll()
            when {
                matchVal is Poll.Ready && matchVal.value is Result.Ok -> {}
                else -> {
                    val other = matchVal
                    error("expected waiter to take over and complete, got $other")
                }
            }
        }
    }

    @kotlin.test.Test
    public fun cancelAllWaitersClearsSingleton() {
        val (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val fut1 = singleton.call(Unit)
        val fut2 = singleton.call(Unit)
        drop(fut1)
        drop(fut2)
        check(singleton.isEmpty())
    }

    @kotlin.test.Test
    public fun cancelNonDriverWaiterDoesNotBlockOthers() {
        var (mockSvc, handle) = pair<Unit, String>()
        val singleton = Singleton.new(mockSvc)
        pollFn({ cx -> singleton.pollReady(cx) }).unwrap()
        val fut1 = singleton.call(Unit)
        val fut2 = singleton.call(Unit)
        val fut3 = singleton.call(Unit)
        drop(fut2)
        val (_, sendResponse) = handle.nextRequest().unwrap()
        sendResponse.sendResponse("svc")
        fut1.unwrap()
        fut3.unwrap()
    }
}

public open class Conn(
    public var value: AtomicBool,
) : Service<Unit> {
    public var field0: AtomicBool
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): Conn = Conn(value)

    public open fun pollReady(arg0: Context): Poll<Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>> =
        if (this.value.load(Ordering.SeqCst)) {
            Poll.Ready(Result.Err(io.github.kotlinmania.rustlang.core.io.error.Error.other("dead")))
        } else {
            Poll.Ready(Result.Ok<Unit, Any?>(Unit))
        }

    public override fun call(arg0: Unit): Ready<Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>> = Ready(Result.Ok<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>(Unit))

    public companion object
}

public typealias Rx = io.github.kotlinmania.tokio.sync.oneshot.Receiver<Conn>

public open class Maker internal constructor(
    valueCtorArg: Mutex<Vec<Rx, Global>>,
) : Service<Unit> {
    public var value: Mutex<Vec<Rx, Global>> = valueCtorArg
        internal set

    public var field0: Mutex<Vec<Rx, Global>>
        get() = value
        set(v) {
            value = v
        }

    public open fun pollReady(arg0: Context): Poll<Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>> = Poll.Ready(Result.Ok<Unit, Any?>(Unit))

    public override fun call(arg0: Unit): Pin<Future<Result<Conn, io.github.kotlinmania.rustlang.core.io.error.Error>>> {
        val rx =
            (this.value
                .lock().deref().pop())!!
        return Box.pin(Result.Ok(rx.unwrap()))
    }

    public companion object {
        public operator fun invoke(
            value: Mutex<Vec<Rx, Global>>,
        ): Maker = Maker(
            valueCtorArg = value,
        )
    }
}

public class SingletonStaleSingledInlineTests {
    @kotlin.test.Test
    public fun staleErrorDoesNotCancelNewConnect() {
        val (txA, rxA) = channel()
        val (txB, rxB) = channel()
        val q = Mutex.new(Vec.from(listOf(rxB, rxA)))
        val s = Singleton.new(Maker(q))
        val deadA = AtomicBool.new(false)
        txA.send(Conn(deadA.clone())).ok()
        val a1 = s.call(Unit).unwrap()
        val a2 = s.call(Unit).unwrap()
        deadA.store(true, Ordering.SeqCst)
        check(pollFn({ cx -> a1.pollReady(cx) }).isErr())
        // a new connect starts while a2 still holds the dead service
        val futB = Box.pin(s.call(Unit))
        check(pollFn({ cx -> Poll.Ready(futB.asMut().poll(cx).isPending()) }))
        check(pollFn({ cx -> a2.pollReady(cx) }).isErr())
        txB.send(Conn(AtomicBool.new(false))).ok()
        futB.unwrap()
        check(!s.isEmpty())
    }

    @kotlin.test.Test
    public fun staleErrorDoesNotClearNewService() {
        val (txA, rxA) = channel()
        val (txB, rxB) = channel()
        val q = Mutex.new(Vec.from(listOf(rxB, rxA)))
        val s = Singleton.new(Maker(q))
        val deadA = AtomicBool.new(false)
        txA.send(Conn(deadA.clone())).ok()
        val a1 = s.call(Unit).unwrap()
        val a2 = s.call(Unit).unwrap()
        deadA.store(true, Ordering.SeqCst)
        check(pollFn({ cx -> a1.pollReady(cx) }).isErr())
        txB.send(Conn(AtomicBool.new(false))).ok()
        s.call(Unit).unwrap()
        // a2 still holds the dead service, B is healthy and must stay cached
        check(pollFn({ cx -> a2.pollReady(cx) }).isErr())
        check(!s.isEmpty())
    }
}
