// port-lint: source client/pool/singleton.rs
package io.github.kotlinmania.hyperutil.client.pool.singleton

import io.github.kotlinmania.hyperutil.client.pool.map.Target
import io.github.kotlinmania.hyperutil.oneshot.Receiver
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.rcs.arc.Weak
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugTupleNew
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.getMut
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.getMut
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.task.wake.Waker
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.slab.Slab
import io.github.kotlinmania.tokio.sync.oneshot.Sender
import io.github.kotlinmania.tokio.sync.oneshot.channel
import io.github.kotlinmania.towerservice.Service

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

public typealias BoxError = Error

/**
 * A singleton pool over an inner service.
 *
 * The singleton wraps an inner service maker, bundling all calls to ensure
 * only one service is created. Once made, it returns clones of the made
 * service.
 */
public open class Singleton<M, Dst> internal constructor(
    public var mkSvc: M,
    stateCtorArg: Mutex<State<Future, Response>>,
) where M : Service<Dst> {
    public var state: Mutex<State<Future, Response>> = stateCtorArg
        internal set

    override fun toString(): String = "Singleton(mkSvc=$mkSvc, state=$state)"

    public companion object {
        public operator fun <M, Dst> invoke(
            mkSvc: M,
            state: Mutex<State<Future, Response>>,
        ): Singleton<M, Dst> where M : Service<Dst> = Singleton<M, Dst>(
            mkSvc = mkSvc,
            stateCtorArg = state,
        )
    }
}

/**
 * Create a new singleton pool over an inner make service.
 */
public fun <M, Target> Singleton.Companion.new(mkSvc: M): Singleton<M, Target> where M : Service<Target<Any?, Any?>> = Singleton<M, Target>(mkSvc = mkSvc, state = Mutex.new(State.Empty()))

// pub fn clear? cancel?

/**
 * Retains the inner made service if specified by the predicate.
 */
public fun <M, Target> Singleton<M, Target>.retain(predicate: (Response) -> Boolean) where M : Service<Target<Any?, Any?>> {
    var locked = this.state.lock()
    when (val matchVal = locked.deref()) {
        is State.Empty<*, *> -> {}
        is State.Making<*, *> -> {}
        is State.Made<*, *> -> {
            val (svc, _) = matchVal
            if (!predicate(svc)) {
                locked = State.Empty()
            }
        }
    }
}

/**
 * Returns whether this singleton pool is empty.
 *
 * If this pool has created a shared instance, or is currently in the
 * process of creating one, this returns false.
 */
public fun <M, Target> Singleton<M, Target>.isEmpty(): Boolean where M : Service<Target<Any?, Any?>> =
    when (this.state.lock().deref()) {
        is State.Empty<*, *> -> true
        else -> false
    }

public fun <M, Target> Singleton<M, Target>.pollReady(cx: Context): Poll<Result<Unit, SingletonError>> where M : Service<Target<Any?, Any?>> {
    if (this.state.lock().deref() is State.Empty<*, *>) {
        return this.mkSvc.pollReady(cx).mapErr({ e -> SingletonError.new(e.into()) })
    }
    return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
}

public fun <M, Target> Singleton<M, Target>.call(dst: Target): SingletonFuture<Future, Response> where M : Service<Target<Any?, Any?>> {
    var locked = this.state.lock()
    return when (val matchVal = locked.deref()) {
        is State.Empty<*, *> -> {
            val fut = this.mkSvc.call(dst)
            val batch = Batch.new(fut)
            val id = batch.registerDriver()
            val generation = batch.generation
            locked = State.Making(batch)
            SingletonFuture.Participating(id = id, generation = generation, state = this.state.clone(), rx = null)
        }
        is State.Making<*, *> -> {
            val (batch1) = matchVal
            val (id1, rx) = batch1.registerWaiter()
            SingletonFuture.Participating(id = id1, generation = batch1.generation, state = this.state.clone(), rx = rx)
        }
        is State.Made<*, *> -> {
            val (svc, generation1) = matchVal
            SingletonFuture.Made(svc = svc.clone(), generation = generation1, state = Arc.downgrade(this.state))
        }
    }
}

public fun <M, Target> Singleton<M, Target>.clone(): Singleton<M, Target> where M : Service<Target<Any?, Any?>> = Singleton<M, Target>(mkSvc = this.mkSvc.clone(), state = this.state.clone())

public sealed class SingletonFuture<F, S> : Future<Result<Singled<F, S>, SingletonError>> {
    public class Participating<F, S> internal constructor(public var id: WaiterId, public var generation: Int, stateCtorArg: Mutex<State<F, S>>, rxCtorArg: io.github.kotlinmania.tokio.sync.oneshot.Receiver<Result<S, SharedError>>?) : SingletonFuture<F, S>() {
        public var state: Mutex<State<F, S>> = stateCtorArg
            internal set
        public var rx: io.github.kotlinmania.tokio.sync.oneshot.Receiver<Result<S, SharedError>>? = rxCtorArg
            internal set

        public operator fun component1(): WaiterId = this.id

        public operator fun component2(): Int = this.generation

        public operator fun component3(): Mutex<State<F, S>> = this.state

        public operator fun component4(): io.github.kotlinmania.tokio.sync.oneshot.Receiver<Result<S, SharedError>>? = this.rx

        public fun copy(id: WaiterId = this.id, generation: Int = this.generation, state: Mutex<State<F, S>> = this.state, rx: io.github.kotlinmania.tokio.sync.oneshot.Receiver<Result<S, SharedError>>? = this.rx): Participating<F, S> = Participating<F, S>(id = id, generation = generation, stateCtorArg = state, rxCtorArg = rx)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Participating<*, *>) return false
            if (this.id != other.id) return false
            if (this.generation != other.generation) return false
            if (this.state != other.state) return false
            if (this.rx != other.rx) return false
            return true
        }

        override fun hashCode(): Int {
            var result = this.id.hashCode()
            result = 31 * result + this.generation.hashCode()
            result = 31 * result + this.state.hashCode()
            result = 31 * result + (this.rx?.hashCode() ?: 0)
            return result
        }

        public companion object {
            public operator fun <F, S> invoke(
                id: WaiterId,
                generation: Int,
                state: Mutex<State<F, S>>,
                rx: io.github.kotlinmania.tokio.sync.oneshot.Receiver<Result<S, SharedError>>?,
            ): Participating<F, S> = Participating<F, S>(
                id = id,
                generation = generation,
                stateCtorArg = state,
                rxCtorArg = rx,
            )
        }
    }
    public class Made<F, S> internal constructor(public var svc: S?, public var generation: Int, stateCtorArg: Weak<Mutex<State<F, S>>, Global>) : SingletonFuture<F, S>() {
        public var state: Weak<Mutex<State<F, S>>, Global> = stateCtorArg
            internal set

        public operator fun component1(): S? = this.svc

        public operator fun component2(): Int = this.generation

        public operator fun component3(): Weak<Mutex<State<F, S>>, Global> = this.state

        public fun copy(svc: S? = this.svc, generation: Int = this.generation, state: Weak<Mutex<State<F, S>>, Global> = this.state): Made<F, S> = Made<F, S>(svc = svc, generation = generation, stateCtorArg = state)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Made<*, *>) return false
            if (this.svc != other.svc) return false
            if (this.generation != other.generation) return false
            if (this.state != other.state) return false
            return true
        }

        override fun hashCode(): Int {
            var result = (this.svc?.hashCode() ?: 0)
            result = 31 * result + this.generation.hashCode()
            result = 31 * result + this.state.hashCode()
            return result
        }

        public companion object {
            public operator fun <F, S> invoke(
                svc: S?,
                generation: Int,
                state: Weak<Mutex<State<F, S>>, Global>,
            ): Made<F, S> = Made<F, S>(
                svc = svc,
                generation = generation,
                stateCtorArg = state,
            )
        }
    }

    public open fun poll(cx: Context): Poll<Result<Singled<F, S>, SingletonError>> {
        return when (this) {
            is SingletonFuture.Participating<*, *> -> {
                val id = (this as SingletonFuture.Participating<F, S>).id
                val generation = (this as SingletonFuture.Participating<F, S>).generation
                val state = (this as SingletonFuture.Participating<F, S>).state
                var rx = (this as SingletonFuture.Participating<F, S>).rx
                when (val matchVal = rx.asMut()) {
                    null -> {}
                    else -> {
                        val receiver = matchVal
                        run {
                            val matchVal1 = Pin.new(receiver).poll(cx)
                            when {
                                matchVal1 is Poll.Ready && matchVal1.value is Result.Ok && (matchVal1.value as Result.Ok<*, *>).okValue() is Result.Ok -> {
                                    val okValueVal = matchVal1.value.okValue()
                                    val svc = okValueVal.okValue()
                                    return Poll.Ready(Result.Ok(Singled.new(svc, generation, Arc.downgrade(state))))
                                }
                                matchVal1 is Poll.Ready && matchVal1.value is Result.Ok && (matchVal1.value as Result.Ok<*, *>).okValue() is Result.Err -> {
                                    val okValueVal1 = matchVal1.value.okValue()
                                    val err = okValueVal1.errValue()
                                    return Poll.Ready(Result.Err(SingletonError(err)))
                                }
                                matchVal1 is Poll.Ready && matchVal1.value is Result.Err -> {
                                    rx = null
                                }
                                else -> {}
                            }
                        }
                    }
                }
                val stateWeak = Arc.downgrade(state)
                var locked = state.lock().unwrap()
                when (locked) {
                    is State.Making<*, *> -> {
                        val (batch) = locked as State.Making<F, S>
                        run {
                            val matchVal2 = batch.poll(id, cx)
                            when {
                                matchVal2 == Poll.Pending -> Poll.Pending
                                matchVal2 is Poll.Ready && matchVal2.value is Result.Ok -> {
                                    val svc1 = matchVal2.value.okValue()
                                    batch.sendResult(Result.Ok<S, SharedError>(svc1.clone()))
                                    locked = State.Made(svc1.clone(), generation)
                                    Poll.Ready(Result.Ok(Singled.new(svc1, generation, stateWeak)))
                                }
                                matchVal2 is Poll.Ready && matchVal2.value is Result.Err -> {
                                    val err1 = matchVal2.value.errValue()
                                    batch.sendResult(Result.Err<S, SharedError>(err1.clone()))
                                    locked = State.Empty()
                                    Poll.Ready(Result.Err(SingletonError(err1)))
                                }
                                else -> error("unreachable")
                            }
                        }
                    }
                    is State.Made<*, *> -> {
                        val (svc2, madeGen) = locked as State.Made<F, S>
                        Poll.Ready(Result.Ok(Singled.new(svc2.clone(), madeGen, stateWeak)))
                    }
                    is State.Empty<*, *> -> {
                        error("singleton participant polled after making was canceled")
                    }
                }
            }
            is SingletonFuture.Made<*, *> -> {
                var svc3 = (this as SingletonFuture.Made<F, S>).svc
                val generation1 = (this as SingletonFuture.Made<F, S>).generation
                val state1 = (this as SingletonFuture.Made<F, S>).state
                Poll.Ready(Result.Ok(Singled.new(svc3.take()!!, generation1, state1.clone())))
            }
        }
    }

    public open fun drop() {
        if (this is SingletonFuture.Participating<*, *>) {
            val id = this.id
            val generation = this.generation
            val state = this.state
            when (val matchVal = state.lock()) {
                is Result.Ok -> {
                    val locked = matchVal.okValue()
                    when (val matchVal1 = locked) {
                        is State.Making<*, *> -> {
                            val (batch) = matchVal1
                            if (batch.generation == generation && batch.remove(id)) {
                                locked = State.Empty()
                            }
                        }
                        else -> {}
                    }
                }
                else -> {}
            }
        }
    }
}

// Note: pub because of the enum SingletonFuture
public sealed class State<F, S> {
    public class Empty<F, S>() : State<F, S>()
    public data class Making<F, S>(
        public var value: Batch<F, S>,
    ) : State<F, S>()

    /**
     * The made service, and the generation of the batch that made it.
     */
    public data class Made<F, S>(
        public var field0: S,
        public var field1: Int,
    ) : State<F, S>()

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        when (this) {
            is State.Empty<*, *> -> run {
                f.append("Empty")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is State.Making<*, *> -> run {
                f.append("Making")
                Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
            }
            is State.Made<*, *> -> {
                val (svc, _) = this as State.Made<F, S>
                run {
                    debugTupleNew(f, "Made").field(svc).finish()
                    Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
                }
            }
        }
}

// Note: pub because of the enum SingletonFuture
public open class Batch<F, S> internal constructor(
    public var generation: Int,
    public var future: Pin<F>?,
    public var driver: WaiterId?,
    participantsCtorArg: Slab<Participant<S>>,
) {
    public var participants: Slab<Participant<S>> = participantsCtorArg
        internal set

    public open fun registerDriver(): WaiterId {
        val id = WaiterId(this.participants.insert(Participant(waker = null, tx = null)))
        this.driver = id
        return id
    }

    public open fun registerWaiter(): Pair<WaiterId, io.github.kotlinmania.tokio.sync.oneshot.Receiver<Result<S, SharedError>>> {
        val (tx, rx) = channel()
        val id = WaiterId(this.participants.insert(Participant(waker = null, tx = tx)))
        return Pair(id, rx)
    }

    public open fun remove(id: WaiterId): Boolean {
        this.participants.tryRemove(id.value)
        if (this.driver != id) {
            return false
        }
        when (val matchVal = this.participants.iterMut().next()) {
            null -> {}
            else -> {
                val key = matchVal.first
                val next = matchVal.second
                next.tx = null
                this.driver = WaiterId(key)
                this.wakeDriver()
                return false
            }
        }
        this.driver = null
        this.future = null
        return true
    }

    public open fun poll(id: WaiterId, cx: Context): Poll<Result<S, SharedError>> {
        if (this.driver != id) {
            this.storeWaker(id, cx.waker())
            return Poll.Pending
        }
        val future = (this.future ?: error("batch future missing"))
        return run {
            val matchVal = future.asMut().poll(cx)
            when {
                matchVal == Poll.Pending -> {
                    this.storeWaker(id, cx.waker())
                    Poll.Pending
                }
                matchVal is Poll.Ready && matchVal.value is Result.Ok -> {
                    val svc = matchVal.value.okValue()
                    this.future = null
                    Poll.Ready(Result.Ok(svc))
                }
                matchVal is Poll.Ready && matchVal.value is Result.Err -> {
                    val err = matchVal.value.errValue()
                    val err1 = boxErrorIntoShared(err.into())
                    this.future = null
                    Poll.Ready(Result.Err(err1))
                }
                else -> error("unreachable")
            }
        }
    }

    public open fun sendResult(result: Result<S, SharedError>) {
        for (participant in this.participants.drain()) {
            when (val matchVal = participant.tx) {
                null -> {}
                else -> {
                    val tx = matchVal
                    tx.send(result.clone())
                }
            }
        }
    }

    public open fun storeWaker(id: WaiterId, waker: Waker) {
        when (val matchVal = this.participants.getMut(id.value)) {
            null -> {}
            else -> {
                val participant = matchVal
                if ((participant.waker?.let({ current -> !current.willWake(waker) }) != false)) {
                    participant.waker = waker.clone()
                }
            }
        }
    }

    public open fun wakeDriver() {
        val driver = this.driver?.let({ id -> this.participants.getMut(id.value) })
        when (val matchVal = driver?.let({ driver1 -> driver1.waker.take() })) {
            null -> {}
            else -> {
                val waker = matchVal
                waker.wake()
            }
        }
    }

    public companion object {
        public operator fun <F, S> invoke(
            generation: Int,
            future: Pin<F>?,
            driver: WaiterId?,
            participants: Slab<Participant<S>>,
        ): Batch<F, S> = Batch<F, S>(
            generation = generation,
            future = future,
            driver = driver,
            participantsCtorArg = participants,
        )

        public fun <F, S> new(future: F): Batch<F, S> {
            // Only compared for equality, so wrapping around is harmless.
            val NEXT_GENERATION: AtomicUsize = AtomicUsize.new(0)
            return Batch(generation = NEXT_GENERATION.fetchAdd(1, Ordering.Relaxed), future = Box.pin(future), driver = null, participants = Slab.new())
        }
    }
}

public open class WaiterId(
    public var value: Int,
) {
    public var field0: Int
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
                        FieldSpec("value", 4L, 4L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    WaiterId(
                        (PrimitiveLayouts.USIZE32).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.USIZE32).writeNative(addr, value.value)
                },
            )

        public fun typeLayout(): StructTypeLayout<WaiterId> = TYPE_LAYOUT
    }
}

public open class Participant<S> internal constructor(
    public var waker: Waker?,
    txCtorArg: Sender<Result<S, SharedError>>?,
) {
    public var tx: Sender<Result<S, SharedError>>? = txCtorArg
        internal set

    public companion object {
        public operator fun <S> invoke(
            waker: Waker?,
            tx: Sender<Result<S, SharedError>>?,
        ): Participant<S> = Participant<S>(
            waker = waker,
            txCtorArg = tx,
        )
    }
}

/**
 * A cached service returned from a [Singleton].
 *
 * Implements `Service` by delegating to the inner service. If
 * `pollReady` returns an error, this will clear the cache in the related
 * `Singleton`.
 *
 * # Unnameable
 *
 * This type is normally unnameable, forbidding naming of the type within
 * code. The type is exposed in the documentation to show which methods
 * can be publicly called.
 */
public open class Singled<F, S> internal constructor(
    public var inner: S,
    public var generation: Int,
    stateCtorArg: Weak<Mutex<State<F, S>>, Global>,
) : Service<Req> {
    public var state: Weak<Mutex<State<F, S>>, Global> = stateCtorArg
        internal set

    override fun toString(): String = "Singled(inner=$inner, generation=$generation, state=$state)"

    public open fun pollReady(cx: Context): Poll<Result<Unit, Error>> {
        // We notice if the cached service dies, and clear the singleton cache.
        return run {
            val matchVal = this.inner.pollReady(cx)
            when {
                matchVal is Poll.Ready && matchVal.value is Result.Err -> {
                    val err = matchVal.value.errValue()
                    when (val matchVal1 = this.state.upgrade()) {
                        null -> {}
                        else -> {
                            val state = matchVal1
                            var locked = state.lock().unwrap()
                            // Only clear our own service; it may already be replaced by a newer one.
                            if (
                                when {
                                    locked is State.Made<*, *> && locked.field1 == this.generation -> true
                                    else -> false
                                }
                            ) {
                                locked = State.Empty()
                            }
                        }
                    }
                    Poll.Ready(Result.Err(err))
                }
                else -> {
                    val other = matchVal
                    other
                }
            }
        }
    }

    public override fun call(req: Req): Future = this.inner.call(req)

    public companion object {
        public operator fun <F, S> invoke(
            inner: S,
            generation: Int,
            state: Weak<Mutex<State<F, S>>, Global>,
        ): Singled<F, S> = Singled<F, S>(
            inner = inner,
            generation = generation,
            stateCtorArg = state,
        )

        public fun <F, S> new(inner: S, generation: Int, state: Weak<Mutex<State<F, S>>, Global>): Singled<F, S> = Singled(inner = inner, generation = generation, state = state)
    }
}

// An opaque error type. By not exposing the type, nor being specifically
// Holder<dynamic Error>, we can change the inner representation later.
public open class SingletonError(
    public var value: SharedError,
) : Error {
    public var field0: SharedError
        get() = value
        set(v) {
            value = v
        }

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("singleton connection error")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public override fun source(): Error? = this.value

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun new(error: BoxError): SingletonError = SingletonError(boxErrorIntoShared(error))
    }
}

public typealias SharedError = Error

internal fun boxErrorIntoShared(error: BoxError): SharedError = error.into()
