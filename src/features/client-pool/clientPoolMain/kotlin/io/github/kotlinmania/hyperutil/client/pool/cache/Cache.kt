// port-lint: source client/pool/cache.rs
package io.github.kotlinmania.hyperutil.client.pool.cache

import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.collections.vecdeque.VecDeque
import io.github.kotlinmania.rustlang.alloc.rcs.arc.Weak
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugTupleNew
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.num.wrappingAdd
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.binarySearchByKey
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.task.wake.Waker
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.towerservice.Service

// A cache of services
//
// The cache is a single list of cached services, bundled with a `MakeService`.
// Calling the cache returns either an existing service, or makes a new one.
// The returned `implementation Service` can be used to send requests, and when dropped,
// it will try to be returned back to the cache.

/**
 * Start a builder to construct a `Cache` pool.
 */
public fun builder(): Builder<Ignore> = Builder(events = Events.Ignore)

/**
 * A cache pool of services from the inner make service.
 *
 * Created with [builder].
 *
 * # Unnameable
 *
 * This type is normally unnameable, forbidding naming of the type within
 * code. The type is exposed in the documentation to show which methods
 * can be publicly called.
 */
public open class Cache<M, Dst, Ev> internal constructor(
    public var connector: M,
    sharedCtorArg: Mutex<Shared<Response>>,
    public var events: Ev,
    readyCtorArg: Ready<Response>,
    public var readyWaiter: WaiterId?,
) : Service<Dst>,
    AutoCloseable where M : Service<Dst> {
    public var shared: Mutex<Shared<Response>> = sharedCtorArg
        internal set

    public var ready: Ready<Response> = readyCtorArg
        internal set

    override fun toString(): String = "Cache(connector=$connector, shared=$shared, events=$events, ready=$ready, readyWaiter=$readyWaiter)"

    override fun close() {
        this.drop()
    }

    // impl Cache

    /**
     * Retain all cached services indicated by the predicate.
     */
    public open fun retain(predicate: (Response) -> Boolean) {
        val predicate1 = predicate
        when (val matchVal = this.ready) {
            is Ready.Cached -> {
                val (svc) = matchVal
                if (!predicate1(svc)) {
                    this.ready = Ready.None()
                }
            }
            else -> {}
        }
        (this.shared.lock()).deref().services.retainMut(predicate1)
    }

    /**
     * Check whether this cache has no cached services.
     */
    public open fun isEmpty(): Boolean =
        when (this.ready) {
            is Ready.None -> true
            else -> false
        } && (this.shared.lock()).deref().services.isEmpty()

    public open fun pollReady(cx: Context): Poll<Result<Unit, Error>> {
        when (this.ready) {
            is Ready.Cached -> {
                return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
            }
            is Ready.None -> {}
        }
        run {
            val shared = this.shared.lock()
            when (val matchVal2 = this.readyWaiter) {
                null -> {
                    when (val matchVal1 = shared.deref().takeAvailable()) {
                        null -> {}
                        else -> {
                            val svc = matchVal1
                            this.ready = Ready.Cached(svc)
                            return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
                        }
                    }
                }
                else -> {
                    val id = matchVal2
                    when (val matchVal3 = shared.deref().takeReserved(id)) {
                        null -> {}
                        else -> {
                            val svc1 = matchVal3
                            this.readyWaiter = null
                            this.ready = Ready.Cached(svc1)
                            return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
                        }
                    }
                }
            }
            val id1 = (this.readyWaiter ?: (shared.deref().pushWaiter()).also { this.readyWaiter = it })
            shared.deref().storeWaker(id1, cx.waker())
        }
        return when (val matchVal4 = this.connector.pollReady(cx)) {
            is Poll.Ready -> {
                val (result) = matchVal4
                when (val matchVal5 = this.readyWaiter.also { this.readyWaiter = null }) {
                    null -> {}
                    else -> {
                        val id2 = matchVal5
                        this.shared.lock().deref().cancelWaiter(id2)
                    }
                }
                Poll.Ready(result)
            }
            Poll.Pending -> Poll.Pending
        }
    }

    public override fun call(target: Dst): CacheFuture<M, Dst, Ev> {
        // 1. If already cached, easy!
        when (val matchVal = (this.ready).also { this.ready = Ready.None() }) {
            is Ready.Cached -> {
                val (svc) = matchVal
                return CacheFuture.Cached(svc = Cached.new(svc, Arc.downgrade(this.shared)))
            }
            is Ready.None -> {
                when (val matchVal1 = this.readyWaiter.also { this.readyWaiter = null }) {
                    null -> {}
                    else -> {
                        val id = matchVal1
                        val shared = this.shared.lock()
                        when (val matchVal2 = shared.deref().takeReserved(id)) {
                            null -> {}
                            else -> {
                                val svc1 = matchVal2
                                return CacheFuture.Cached(svc = Cached.new(svc1, Arc.downgrade(this.shared)))
                            }
                        }
                        shared.deref().cancelWaiter(id)
                    }
                }
                when (val matchVal3 = this.shared.lock().deref().takeAvailable()) {
                    null -> {}
                    else -> {
                        val svc2 = matchVal3
                        return CacheFuture.Cached(svc = Cached.new(svc2, Arc.downgrade(this.shared)))
                    }
                }
            }
        }
        val waiter = run {
            val locked = this.shared.lock()
            locked.deref().pushWaiter()
        }
        // 2. Otherwise, we start a new connect, and also listen for
        // any newly idle.
        return CacheFuture.Racing(shared = this.shared.clone(), waiter = waiter, future = this.connector.call(target), events = this.events.clone())
    }

    public open fun clone(): Cache<M, Dst, Ev> = Cache<M, Dst, Ev>(connector = this.connector.clone(), events = this.events.clone(), shared = this.shared.clone(), ready = Ready.None(), readyWaiter = null)

    public open fun drop() {
        when (val matchVal = (this.ready).also { this.ready = Ready.None() }) {
            is Ready.Cached -> {
                val (svc) = matchVal
                when (val matchVal1 = this.shared.lock()) {
                    is Result.Ok -> {
                        val shared = matchVal1.okValue()
                        shared.put(svc)
                    }
                    else -> {}
                }
            }
            else -> {}
        }
        when (val matchVal2 = this.readyWaiter.also { this.readyWaiter = null }) {
            null -> {}
            else -> {
                val id = matchVal2
                when (val matchVal3 = this.shared.lock()) {
                    is Result.Ok -> {
                        val shared1 = matchVal3.okValue()
                        shared1.cancelWaiter(id)
                    }
                    else -> {}
                }
            }
        }
    }

    public companion object {
        public operator fun <M, Dst, Ev> invoke(
            connector: M,
            shared: Mutex<Shared<Response>>,
            events: Ev,
            ready: Ready<Response>,
            readyWaiter: WaiterId?,
        ): Cache<M, Dst, Ev> where M : Service<Dst> = Cache<M, Dst, Ev>(
            connector = connector,
            sharedCtorArg = shared,
            events = events,
            readyCtorArg = ready,
            readyWaiter = readyWaiter,
        )
    }
}

/**
 * A builder to configure a `Cache`.
 *
 * # Unnameable
 *
 * This type is normally unnameable, forbidding naming of the type within
 * code. The type is exposed in the documentation to show which methods
 * can be publicly called.
 */
public open class Builder<Ev>(
    public var events: Ev,
) {
    override fun toString(): String = "Builder(events=$events)"

    // impl Builder

    /**
     * Provide a `Future` executor to be used by the `Cache`.
     *
     * The executor is used handle some optional background tasks that
     * can improve the behavior of the cache, such as reducing connection
     * thrashing when a race is won. If not configured with an executor,
     * the default behavior is to ignore any of these optional background
     * tasks.
     *
     * The executor should implmenent [hyper.rt.Executor].
     *
     * # Example
     *
     * ```kotlin
     * import hyperutil.client.pool.cache.builder
     * import hyperutil.rt.TokioExecutor
     *
     * val builder = builder().executor(TokioExecutor.new())
     * ```
     */
    public open fun <E> executor(exec: E): Builder<WithExecutor<E>> = Builder(events = Events.WithExecutor(exec))

    /**
     * Build a `Cache` pool around the `connector`.
     */
    public open fun <M, Dst> build(connector: M): Cache<M, Dst, Ev> where M : Service<Dst> = Cache<M, Dst, Ev>(connector = connector, events = this.events, ready = Ready.None(), readyWaiter = null, shared = Mutex.new(Shared(services = Vec.new<S>(NativeHandleTypeLayout<S>()), waiters = VecDeque.new<Waiter>(NativeHandleTypeLayout<Waiter>()), reservations = Vec.new(), nextWaiter = 0uL)))

    public companion object
}

/**
 * A cached service returned from a [Cache].
 *
 * Implements `Service` by delegating to the inner service. Once dropped,
 * tries to reinsert into the `Cache`.
 *
 * # Unnameable
 *
 * This type is normally unnameable, forbidding naming of the type within
 * code. The type is exposed in the documentation to show which methods
 * can be publicly called.
 */
public open class Cached<S> internal constructor(
    public var isClosed: Boolean,
    internal var inner: S?,
    sharedCtorArg: Weak<Mutex<Shared<S>>, Global>,
) : Service<Req>,
    AutoCloseable {
    public var shared: Weak<Mutex<Shared<S>>, Global> = sharedCtorArg
        internal set

    override fun close() {
        this.drop()
    }

    // impl Cached
    // Note: inner()? looks like `tower` likes `getRef()` and `getMut()`.

    /**
     * Get a reference to the inner service.
     */
    public open fun inner(): S = (this.inner ?: error("inner only taken in drop"))

    /**
     * Get a mutable reference to the inner service.
     */
    public open fun innerMut(): S = (this.inner ?: error("inner only taken in drop"))

    public open fun pollReady(cx: Context): Poll<Result<Unit, Error>> =
        this.inner!!
            .pollReady(cx).mapErr({ err ->
            this.isClosed = true
            err
        })

    public override fun call(req: Req): Future = this.inner!!.call(req)

    public open fun drop() {
        if (this.isClosed) {
            return
        }
        when (val matchVal = this.inner.also { this.inner = null }) {
            null -> {}
            else -> {
                val value = matchVal
                when (val matchVal1 = this.shared.upgrade()) {
                    null -> {}
                    else -> {
                        val shared = matchVal1
                        when (val matchVal2 = shared.lock()) {
                            is Result.Ok -> {
                                val shared1 = matchVal2.okValue()
                                shared1.put(value)
                            }
                            else -> {}
                        }
                    }
                }
            }
        }
    }

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugTupleNew(f, "Cached").field(this.inner!!).finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object {
        public operator fun <S> invoke(
            isClosed: Boolean,
            inner: S?,
            shared: Weak<Mutex<Shared<S>>, Global>,
        ): Cached<S> = Cached<S>(
            isClosed = isClosed,
            inner = inner,
            sharedCtorArg = shared,
        )

        public fun <S> new(inner: S, shared: Weak<Mutex<Shared<S>>, Global>): Cached<S> = Cached(isClosed = false, inner = inner, shared = shared)
    }
}

public sealed class Ready<S> {
    public class None<S>() : Ready<S>()
    public data class Cached<S>(
        public var value: S,
    ) : Ready<S>()
}

public sealed class CacheFuture<M, Dst, Ev> : Future<Result<io.github.kotlinmania.hyperutil.client.pool.cache.Cached<Response>, Error>> {
    public class Racing<M, Dst, Ev> internal constructor(sharedCtorArg: Mutex<Shared<Response>>, public var waiter: WaiterId, public var future: Future?, public var events: Ev) : CacheFuture<M, Dst, Ev>() {
        public var shared: Mutex<Shared<Response>> = sharedCtorArg
            internal set

        public operator fun component1(): Mutex<Shared<Response>> = this.shared

        public operator fun component2(): WaiterId = this.waiter

        public operator fun component3(): Future? = this.future

        public operator fun component4(): Ev = this.events

        public fun copy(shared: Mutex<Shared<Response>> = this.shared, waiter: WaiterId = this.waiter, future: Future? = this.future, events: Ev = this.events): Racing<M, Dst, Ev> = Racing<M, Dst, Ev>(sharedCtorArg = shared, waiter = waiter, future = future, events = events)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Racing<*, *, *>) return false
            if (this.shared != other.shared) return false
            if (this.waiter != other.waiter) return false
            if (this.future != other.future) return false
            if (this.events != other.events) return false
            return true
        }

        override fun hashCode(): Int {
            var result = this.shared.hashCode()
            result = 31 * result + this.waiter.hashCode()
            result = 31 * result + (this.future?.hashCode() ?: 0)
            result = 31 * result + this.events.hashCode()
            return result
        }

        public companion object {
            public operator fun <M, Dst, Ev> invoke(
                shared: Mutex<Shared<Response>>,
                waiter: WaiterId,
                future: Future?,
                events: Ev,
            ): Racing<M, Dst, Ev> = Racing<M, Dst, Ev>(
                sharedCtorArg = shared,
                waiter = waiter,
                future = future,
                events = events,
            )
        }
    }
    public class Cached<M, Dst, Ev> internal constructor(svcCtorArg: io.github.kotlinmania.hyperutil.client.pool.cache.Cached<Response>?) : CacheFuture<M, Dst, Ev>() {
        public var svc: io.github.kotlinmania.hyperutil.client.pool.cache.Cached<Response>? = svcCtorArg
            internal set

        public operator fun component1(): io.github.kotlinmania.hyperutil.client.pool.cache.Cached<Response>? = this.svc

        public fun copy(svc: io.github.kotlinmania.hyperutil.client.pool.cache.Cached<Response>? = this.svc): Cached<M, Dst, Ev> = Cached<M, Dst, Ev>(svcCtorArg = svc)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Cached<*, *, *>) return false
            if (this.svc != other.svc) return false
            return true
        }

        override fun hashCode(): Int = (this.svc?.hashCode() ?: 0)

        public companion object {
            public operator fun <M, Dst, Ev> invoke(
                svc: io.github.kotlinmania.hyperutil.client.pool.cache.Cached<Response>?,
            ): Cached<M, Dst, Ev> = Cached<M, Dst, Ev>(
                svcCtorArg = svc,
            )
        }
    }

    public open fun drop() {
        if (this is CacheFuture.Racing<*, *, *>) {
            val shared = this.shared
            val waiter = this.waiter
            when (val matchVal = shared.lock()) {
                is Result.Ok -> {
                    val shared1 = matchVal.okValue()
                    shared1.cancelWaiter(waiter)
                }
                else -> {}
            }
        }
    }

    public open fun poll(cx: Context): Poll<Result<io.github.kotlinmania.hyperutil.client.pool.cache.Cached<Response>, Error>> {
        return when (val matchVal = this.asMut()) {
            is CacheFuture.Racing<*, *, *> -> {
                val shared = (matchVal as CacheFuture.Racing<M, Dst, Ev>).shared
                val waiter = (matchVal as CacheFuture.Racing<M, Dst, Ev>).waiter
                var future = (matchVal as CacheFuture.Racing<M, Dst, Ev>).future
                val events = (matchVal as CacheFuture.Racing<M, Dst, Ev>).events
                run {
                    val locked = shared.lock().unwrap()
                    when (val matchVal1 = locked.takeReserved(waiter)) {
                        null -> {}
                        else -> {
                            val poolGot = matchVal1
                            events.onRaceLost(BackgroundConnect(future = (future.take() ?: error("racing future polled after done")), shared = Arc.downgrade(shared)))
                            return Poll.Ready(Result.Ok(io.github.kotlinmania.hyperutil.client.pool.cache.Cached.new(poolGot, Arc.downgrade(shared))))
                        }
                    }
                    locked.storeWaker(waiter, cx.waker())
                }
                val connected =
                    run {
                        val matchVal2 = ready(Pin.new(future.asMut().expect("racing future polled after done")).poll(cx))
                        when (matchVal2) { is Result.Ok<*, *> -> {
                            val inner = matchVal2.okValue()
                            inner
                        }; is Result.Err<*, *> -> {
                            val err = matchVal2.errValue()
                            shared.lock().unwrap().cancelWaiter(waiter)
                            return Poll.Ready(Result.Err(err))
                        } }
                    }
                shared.lock().unwrap().cancelWaiter(waiter)
                Poll.Ready(Result.Ok(io.github.kotlinmania.hyperutil.client.pool.cache.Cached.new(connected, Arc.downgrade(shared))))
            }
            is CacheFuture.Cached<*, *, *> -> {
                var svc = (matchVal as CacheFuture.Cached<M, Dst, Ev>).svc
                Poll.Ready(Result.Ok(svc.take()!!))
            }
        }
    }
}

// shouldn't be pub
public open class Shared<S> internal constructor(
    servicesCtorArg: Vec<S, Global>,
    waitersCtorArg: VecDeque<Waiter, Global>,
    reservationsCtorArg: Vec<Pair<WaiterId, S>, Global>,
    public var nextWaiter: ULong,
) {
    public var services: Vec<S, Global> = servicesCtorArg
        internal set

    public var waiters: VecDeque<Waiter, Global> = waitersCtorArg
        internal set

    public var reservations: Vec<Pair<WaiterId, S>, Global> = reservationsCtorArg
        internal set

    override fun toString(): String = "Shared(services=$services, waiters=$waiters, reservations=$reservations, nextWaiter=$nextWaiter)"

    // impl Shared
    public open fun put(value: V) {
        when (val matchVal = this.waiters.popFront()) {
            null -> {}
            else -> {
                val waiter = matchVal
                this.reservations.push(Pair(waiter.id, value))
                when (val matchVal1 = waiter.waker.also { waiter.waker = null }) {
                    null -> {}
                    else -> {
                        val waker = matchVal1
                        waker.wake()
                    }
                }
                return
            }
        }
        this.services.push(value)
    }

    public open fun takeAvailable(): V? =
        if (this.waiters.isEmpty()) {
            this.services.pop()
        } else {
            null
        }

    public open fun pushWaiter(): WaiterId {
        val id = WaiterId(this.nextWaiter)
        this.nextWaiter = this.nextWaiter.wrappingAdd(1uL)
        this.waiters.pushBack(Waiter(id = id, waker = null))
        return id
    }

    // Ids only grow (u64, no wrap) and are pushed to the back, so the queue is sorted.
    public open fun waiterIndex(id: WaiterId): Int? = this.waiters.binarySearchByKey(id.value, { w -> w.id.first }).ok()

    public open fun storeWaker(id: WaiterId, waker: Waker) {
        when (val matchVal = this.waiterIndex(id)?.let({ i -> this.waiters[i] })) {
            null -> {}
            else -> {
                val waiter = matchVal
                if ((waiter.waker?.let({ current -> !current.willWake(waker) }) != false)) {
                    waiter.waker = waker.clone()
                }
            }
        }
    }

    public open fun takeReserved(id: WaiterId): V? {
        val index = (this.reservations.indexOfFirst({ (reservedId, _) -> reservedId == id }).takeIf { it >= 0 } ?: return null)
        return this.reservations.remove(index).second
    }

    public open fun cancelWaiter(id: WaiterId) {
        when (val matchVal = this.waiterIndex(id)) {
            null -> {}
            else -> {
                val index = matchVal
                this.waiters.remove(index)
                return
            }
        }
        when (val matchVal1 = this.takeReserved(id)) {
            null -> {}
            else -> {
                val svc = matchVal1
                this.put(svc)
            }
        }
    }

    public companion object {
        public operator fun <S> invoke(
            services: Vec<S, Global>,
            waiters: VecDeque<Waiter, Global>,
            reservations: Vec<Pair<WaiterId, S>, Global>,
            nextWaiter: ULong,
        ): Shared<S> = Shared<S>(
            servicesCtorArg = services,
            waitersCtorArg = waiters,
            reservationsCtorArg = reservations,
            nextWaiter = nextWaiter,
        )
    }
}

public open class WaiterId(
    public var value: ULong,
) {
    public var field0: ULong
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): WaiterId = WaiterId(value)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is WaiterId) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "WaiterId(value=$value)"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<WaiterId> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "WaiterId",
                    fields = listOf(
                        FieldSpec("value", 8L, 8L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    WaiterId(
                        (PrimitiveLayouts.U64).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.U64).writeNative(addr, value.value)
                },
            )

        public fun typeLayout(): StructTypeLayout<WaiterId> = TYPE_LAYOUT
    }
}

public open class Waiter(
    public var id: WaiterId,
    public var waker: Waker?,
) {
    override fun toString(): String = "Waiter(id=$id, waker=$waker)"

    public companion object
}

public open class BackgroundConnect<CF, S> internal constructor(
    public var future: CF,
    sharedCtorArg: Weak<Mutex<Shared<S>>, Global>,
) : Future<Unit> {
    public var shared: Weak<Mutex<Shared<S>>, Global> = sharedCtorArg
        internal set

    public open fun poll(cx: Context): Poll<Unit> =
        run {
            val matchVal = ready(Pin.new(this.future).poll(cx))
            when (matchVal) { is Result.Ok<*, *> -> {
                val svc = matchVal.okValue()
                when (val matchVal1 = this.shared.upgrade()) {
                    null -> {}
                    else -> {
                        val shared = matchVal1
                        when (val matchVal2 = shared.lock()) {
                            is Result.Ok -> {
                                val locked = matchVal2.okValue()
                                locked.put(svc)
                            }
                            else -> {}
                        }
                    }
                }
                Poll.Ready(Unit)
            }; is Result.Err<*, *> -> {
                val e = matchVal.errValue()
                Poll.Ready(Unit)
            } }
        }

    public companion object {
        public operator fun <CF, S> invoke(
            future: CF,
            shared: Weak<Mutex<Shared<S>>, Global>,
        ): BackgroundConnect<CF, S> = BackgroundConnect<CF, S>(
            future = future,
            sharedCtorArg = shared,
        )
    }
}

public open class Ignore : Events {
    public open fun clone(): Ignore = Ignore()

    override fun toString(): String = "Ignore()"

    public override fun onRaceLost(fut: CF) {}

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Ignore> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Ignore",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Ignore()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<Ignore> = TYPE_LAYOUT
    }
}

public open class WithExecutor<E>(
    public var value: E,
) : Events {
    public var field0: E
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): WithExecutor<E> = WithExecutor(value)

    override fun toString(): String = "WithExecutor(value=$value)"

    public override fun onRaceLost(fut: CF) {
        this.value.execute(fut)
    }

    public companion object
}

internal interface Events<CF> {
    public fun onRaceLost(fut: CF)
}
