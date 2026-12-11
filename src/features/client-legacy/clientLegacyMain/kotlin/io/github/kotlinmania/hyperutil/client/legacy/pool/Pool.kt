// port-lint: source client/legacy/pool.rs
package io.github.kotlinmania.hyperutil.client.legacy.pool

import io.github.kotlinmania.futureschannel.oneshot
import io.github.kotlinmania.futureschannel.oneshot.Receiver
import io.github.kotlinmania.futureschannel.oneshot.Sender
import io.github.kotlinmania.futureschannel.oneshot.channel
import io.github.kotlinmania.futuresutil.Future
import io.github.kotlinmania.hyper.rt.Executor
import io.github.kotlinmania.hyperutil.client.legacy.exec.BoxSendFuture
import io.github.kotlinmania.hyperutil.client.legacy.exec.Exec
import io.github.kotlinmania.hyperutil.client.legacy.exec.execute
import io.github.kotlinmania.hyperutil.client.legacy.timer.Timer
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.rcs.arc.Weak
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.convert.Infallible
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.fmt.fmt
import io.github.kotlinmania.rustlang.core.mem.kmCompareValues
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.rustlang.std.time.Instant
import io.github.kotlinmania.tracing.debug
import io.github.kotlinmania.tracing.trace
import io.github.kotlinmania.rustlang.core.error.Error as StdError

// Note: allow() required due to `implementation Trait` leaking types to this lint
public open class Pool<T, K> internal constructor(
    innerCtorArg: Mutex<PoolInner<T, K>>?,
) {
    // If the pool is disabled, this is None.
    public var inner: Mutex<PoolInner<T, K>>? = innerCtorArg
        internal set

    public open fun isEnabled(): Boolean = this.inner != null

    public companion object {
        public operator fun <T, K> invoke(
            inner: Mutex<PoolInner<T, K>>?,
        ): Pool<T, K> = Pool<T, K>(
            innerCtorArg = inner,
        )

        public fun <T, K, E, M> new(config: Config, executor: E, timer: M?): Pool<T, K> where E : Executor<BoxSendFuture>, M : io.github.kotlinmania.hyper.rt.timer.Timer {
            val exec = Exec.new(executor)
            val timer1 = timer?.let({ t -> t.new() })
            val inner =
                if (config.isEnabled()) {
                    Mutex.new(PoolInner(connecting = mutableSetOf(), idle = mutableMapOf(), idleIntervalRef = null, maxIdlePerHost = config.maxIdlePerHost, waiters = mutableMapOf(), exec = exec, timer = timer1, timeout = config.idleTimeout))
                } else {
                    null
                }
            return Pool(inner = inner)
        }
    }
}

// Before using a pooled connection, make sure the sender is not dead.
//
// This is a trait to allow the `client.pool.tests` to work for `Int`.
//
// See https://github.com/hyperium/hyper/issues/1429
public interface Poolable<T> {
    public fun isOpen(): Boolean

    /**
     * Reserve this connection.
     *
     * Allows for HTTP/2 to return a shared reservation.
     */
    public fun reserve(): Reservation<T>

    public fun canShare(): Boolean
}

public interface Key

/**
 * A marker to identify what version a pooled connection is.
 */
public sealed class Ver {
    public data object Auto : Ver()
    public data object Http2 : Ver()

    public fun rustEquals(other: Ver): Boolean = this == other

    private fun kmDiscriminant(): Int =
        when (this) {
            Auto -> 0
            Http2 -> 1
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()
}

// Note: allow() required due to `implementation Trait` leaking types to this lint

/**
 * When checking out a pooled connection, it might be that the connection
 * only supports a single reservation, or it might be usable for many.
 *
 * Specifically, HTTP/1 requires a unique reservation, but HTTP/2 can be
 * used for multiple requests.
 */
public sealed class Reservation<T> {
    /**
     * This connection requires unique access. It will be returned after
     * use is complete.
     */
    public data class Unique(
        public var value: T,
    ) : Reservation<T>()
}

// pub type Key = (http.uri.Scheme, http.uri.Authority); //Arc<String>;

/**
 * Simple type alias in case the key type needs to be adjusted.
 */
public open class PoolInner<T, K> internal constructor(
    // A flag that a connection is being established, and the connection
    // should be shared. This prevents making multiple HTTP/2 connections
    // to the same host.
    public var connecting: MutableSet<K>,
    idleCtorArg: MutableMap<K, Vec<Idle<T>, Global>>,
    public var maxIdlePerHost: Int,
    waitersCtorArg: MutableMap<K, VecDeque<Sender<T>, Global>>,
    idleIntervalRefCtorArg: Sender<Infallible>?,
    public var exec: Exec,
    public var timer: Timer?,
    public var timeout: Duration?,
) {
    // These are internal Conns sitting in the event loop in the KeepAlive
    // state, waiting to receive a new Request to send on the socket.
    public var idle: MutableMap<K, Vec<Idle<T>, Global>> = idleCtorArg
        internal set

    // These are outstanding Checkouts that are waiting for a socket to be
    // able to send a Request one. This is used when "racing" for a new
    // connection.
    //
    // The Client starts 2 tasks, 1 to connect a new socket, and 1 to wait
    // for the Pool to receive an idle Conn. When a Conn becomes idle,
    // this list is checked for any parked Checkouts, and tries to notify
    // them that the Conn could be used instead of waiting for a brand new
    // connection.
    public var waiters: MutableMap<K, VecDeque<Sender<T>, Global>> = waitersCtorArg
        internal set

    // A oneshot channel is used to allow the interval to be notified when
    // the Pool completely drops. That way, the interval can cancel immediately.
    public var idleIntervalRef: Sender<Infallible>? = idleIntervalRefCtorArg
        internal set

    /**
     * Any `FutureResponse`s that were created will have made a `Checkout`,
     * and possibly inserted into the pool that it is waiting for an idle
     * connection. If a user ever dropped that future, we need to clean out
     * those parked senders.
     */
    public open fun cleanWaiters(key: K) {
        var removeWaiters = false
        when (val matchVal = this.waiters.get(key)) {
            null -> {}
            else -> {
                val waiters = matchVal
                waiters.retain({ tx -> !tx.isCanceled() })
                removeWaiters = waiters.isEmpty()
            }
        }
        if (removeWaiters) {
            this.waiters.remove(key)
        }
    }

    public companion object {
        public operator fun <T, K> invoke(
            connecting: MutableSet<K>,
            idle: MutableMap<K, Vec<Idle<T>, Global>>,
            maxIdlePerHost: Int,
            waiters: MutableMap<K, VecDeque<Sender<T>, Global>>,
            idleIntervalRef: Sender<Infallible>?,
            exec: Exec,
            timer: Timer?,
            timeout: Duration?,
        ): PoolInner<T, K> = PoolInner<T, K>(
            connecting = connecting,
            idleCtorArg = idle,
            maxIdlePerHost = maxIdlePerHost,
            waitersCtorArg = waiters,
            idleIntervalRefCtorArg = idleIntervalRef,
            exec = exec,
            timer = timer,
            timeout = timeout,
        )
    }
}

// This is because `Weak.new()` *allocates* space for `T`, even if it
// doesn't need it!
public open class WeakOpt<T> internal constructor(
    valueCtorArg: Weak<T, Global>?,
) {
    public var value: Weak<T, Global>? = valueCtorArg
        internal set

    public var field0: Weak<T, Global>?
        get() = value
        set(v) {
            value = v
        }

    public open fun upgrade(): T? = this.value?.let(Weak::upgrade)

    public companion object {
        public operator fun <T> invoke(
            value: Weak<T, Global>?,
        ): WeakOpt<T> = WeakOpt<T>(
            valueCtorArg = value,
        )

        public fun <T> none(): WeakOpt<T> = WeakOpt(null)

        public fun <T> downgrade(arc: T): WeakOpt<T> = WeakOpt(Arc.downgrade(arc))
    }
}

public open class Config(
    public var idleTimeout: Duration?,
    public var maxIdlePerHost: Int,
) {
    public open fun clone(): Config = Config(idleTimeout, maxIdlePerHost)

    override fun toString(): String = "Config(idleTimeout=$idleTimeout, maxIdlePerHost=$maxIdlePerHost)"

    public open fun isEnabled(): Boolean = this.maxIdlePerHost > 0

    public companion object
}

/**
 * Returns a `Checkout` which is a future that resolves if an idle
 * connection becomes available.
 */
public fun <T : Poolable<T>, K> Pool<T, K>.checkout(key: K): Checkout<T, K> = Checkout(key = key, pool = this.clone(), waiter = null)

/**
 * Ensure that there is only ever 1 connecting task for HTTP/2
 * connections. This does nothing for HTTP/1.
 */
public fun <T : Poolable<T>, K> Pool<T, K>.connecting(key: K, ver: Ver): Connecting<T, K>? {
    if (ver == Ver.Http2) {
        when (val matchVal = this.inner) {
            null -> {}
            else -> {
                val enabled = matchVal
                val inner = enabled.lock()
                return if (((inner).deref().connecting).add(key.clone())) {
                    val connecting = Connecting(key = key.clone(), pool = WeakOpt.downgrade(enabled))
                    connecting
                } else {
                    trace("HTTP/2 connecting already in progress for {:?}", key)
                    null
                }
            }
        }
    }
    // else
    return Connecting(key = key.clone(), pool = WeakOpt.none<T>())
}

// Used in client/tests.rs...
// @cfg(test)
// pub(super) fn h1Key(&self, s: &str) -> Key (
// Arc.new(s.toString())
// )
//
// @cfg(test)
// pub(super) fn idleCount(&self, key: &Key) -> Int (
// self
// .locked()
// .idle
// .get(key)
// .map(|list| list.len())
// .unwrapOr(0)
// )
//
public fun <T : Poolable<T>, K> Pool<T, K>.pooled(connecting: Connecting<T, K>, value: T): Pooled<T, K> {
    val (value2, poolRef) =
        when (val matchVal = this.inner) {
            null -> {
                // If pool is not enabled, skip all the things...
                // The Connecting should have had no pool ref
                check(connecting.pool.upgrade() == null)
                Pair(value, WeakOpt.none<T>())
            }
            else -> {
                val enabled = matchVal
                when (val matchVal1 = value.reserve()) {
                    is Reservation.Unique -> {
                        val (value1) = matchVal1
                        // Unique reservations must take a reference to the pool
                        // since they hope to reinsert once the reservation is
                        // completed
                        Pair(value1, WeakOpt.downgrade(enabled))
                    }
                }
            }
        }
    return Pooled(key = connecting.key.clone(), isReused = false, pool = poolRef, value = value2)
}

public fun <T : Poolable<T>, K> Pool<T, K>.reuse(key: K, value: T): Pooled<T, K> {
    debug("reuse idle connection for {:?}", key)
    // Note: unhack this
    // In Pool.pooled(), which is used for inserting brand new connections,
    // there's some code that adjusts the pool reference taken depending
    // on if the Reservation can be shared or is unique. By the time
    // reuse() is called, the reservation has already been made, and
    // we just have the final value, without knowledge of if this is
    // unique or shared. So, the Note is to just assume Ver.Http2 means
    // shared... :(
    var poolRef = WeakOpt.none<T>()
    if (!value.canShare()) {
        when (val matchVal = this.inner) {
            null -> {}
            else -> {
                val enabled = matchVal
                poolRef = WeakOpt.downgrade(enabled)
            }
        }
    }
    return Pooled(isReused = true, key = key.clone(), pool = poolRef, value = value)
}

/**
 * Pop off this list, looking for a usable connection that hasn't expired.
 */
public open class IdlePopper<T, K> internal constructor(
    public var key: K,
    listCtorArg: Vec<Idle<T>, Global>,
) {
    public var list: Vec<Idle<T>, Global> = listCtorArg
        internal set

    public companion object {
        public operator fun <T, K> invoke(
            key: K,
            list: Vec<Idle<T>, Global>,
        ): IdlePopper<T, K> = IdlePopper<T, K>(
            key = key,
            listCtorArg = list,
        )
    }
}

public fun <T : Poolable<T>, K> IdlePopper<T, K>.pop(expiration: Expiration, now: Instant): Idle<T>? {
    while (true) {
        val matchVal = this.list.pop()
        if (matchVal == null) break
        val entry = matchVal
        // If the connection has been closed, or is older than our idle
        // timeout, simply drop it and keep looking...
        if (!entry.value.isOpen()) {
            trace("removing closed connection for {:?}", this.key)
            continue
        }
        // Note: Actually, since the `idle` list is pushed to the end always,
        // that would imply that if *this* entry is expired, then anything
        // "earlier" in the list would *have* to be expired also... Right?
        //
        // In that case, we could just break out of the loop and drop the
        // whole list...
        if (expiration.expires(entry.idleAt, now)) {
            trace("removing expired connection for {:?}", this.key)
            continue
        }
        val value =
            when (val matchVal1 = entry.value.reserve()) {
                is Reservation.Unique -> {
                    val (unique) = matchVal1
                    unique
                }
            }
        return Idle(idleAt = entry.idleAt, value = value)
    }
    return null
}

public fun <T : Poolable<T>, K> PoolInner<T, K>.now(): Instant = (this.timer?.let({ t -> t.now() }) ?: Instant.now())

public fun <T : Poolable<T>, K> PoolInner<T, K>.put(key: K, value: T, poolRef: Mutex<PoolInner<T, K>>) {
    val value1 = value
    if (value1.canShare() && this.idle.containsKey(key)) {
        trace("put; existing idle HTTP/2 connection for {:?}", key)
        return
    }
    trace("put; add idle connection for {:?}", key)
    var removeWaiters = false
    var value2 = value1
    when (val matchVal = this.waiters.get(key)) {
        null -> {}
        else -> {
            val waiters = matchVal
            while (true) {
                val matchVal1 = waiters.popFront()
                if (matchVal1 == null) break
                val tx = matchVal1
                if (!tx.isCanceled()) {
                    val reserved = (value2.also { value2 = null } ?: error("value already sent"))
                    val reserved1 =
                        when (val matchVal2 = reserved.reserve()) {
                            is Reservation.Unique -> {
                                val (uniq) = matchVal2
                                uniq
                            }
                        }
                    run {
                        val matchVal3 = tx.send(reserved1)
                        when (matchVal3) { is Result.Ok<*, *> -> {
                            if (value2 == null) {
                                break
                            } else {
                                continue
                            }
                        }; is Result.Err<*, *> -> {
                            val e = matchVal3.errValue()
                            value2 = e
                        } }
                    }
                }
                trace("put; removing canceled waiter for {:?}", key)
            }
            removeWaiters = waiters.isEmpty()
        }
    }
    if (removeWaiters) {
        this.waiters.remove(key)
    }
    when (value2) {
        null -> trace("put; found waiter for {:?}", key)
        else -> {
            val value3 = value2
            // borrow-check scope...
            run {
                val now = this.now()
                val idleList = this.idle.entry(key.clone()).orDefault()
                if (this.maxIdlePerHost <= idleList.len()) {
                    trace("max idle per host for {:?}, dropping connection", key)
                    return
                }
                debug("pooling idle connection for {:?}", key)
                idleList.push(Idle(value = value3, idleAt = now))
            }
            this.spawnIdleInterval(poolRef)
        }
    }
}

/**
 * A `Connecting` task is complete. Not necessarily successfully,
 * but the lock is going away, so clean up.
 */
public fun <T : Poolable<T>, K> PoolInner<T, K>.connected(key: K) {
    val existed = this.connecting.remove(key)
    check(existed) { "Connecting dropped, key not in pool.connecting" }
    // cancel any waiters. if there are any, it's because
    // this Connecting task didn't complete successfully.
    // those waiters would never receive a connection.
    this.waiters.remove(key)
}

public fun <T : Poolable<T>, K> PoolInner<T, K>.spawnIdleInterval(poolRef: Mutex<PoolInner<T, K>>) {
    // While someone might want a shorter duration, and it will be respected
    // at checkout time, there's no need to wake up and proactively evict
    // faster than this.
    val MIN_CHECK: Duration = Duration.fromMillis(90uL)
    if (this.idleIntervalRef != null) {
        return
    }
    val dur1 =
        when (val matchVal = this.timeout) {
            null -> {
                return
            }
            else -> {
                val dur = matchVal
                dur
            }
        }
    if (dur1 == Duration.ZERO) {
        return
    }
    val timer1 =
        when (val matchVal1 = this.timer) {
            null -> {
                return
            }
            else -> {
                val timer = matchVal1
                timer
            }
        }
    val dur2 = (if (kmCompareValues(dur1, MIN_CHECK) >= 0) dur1 else MIN_CHECK)
    val (tx, rx) = channel()
    this.idleIntervalRef = tx
    val interval = IdleTask(timer = timer1.clone(), duration = dur2, pool = WeakOpt.downgrade(poolRef), poolDropNotifier = rx)
    this.exec.execute(interval.run())
}

/**
 * This should *only* be called by the IdleTask
 */
public fun <T : Poolable<T>, K> PoolInner<T, K>.clearExpired() {
    val dur = (this.timeout ?: error("interval assumes timeout"))
    val now = this.now()
    // self.lastIdleCheckAt = now;
    this.idle.retain({ key, values ->
        values.retain(
            closure@{ entry ->
                if (!entry.value.isOpen()) {
                    trace("idle interval evicting closed for {:?}", key)
                    return@closure false
                }
                // Avoid `Instant.sub` to avoid issues like rust-lang/rust#86470.
                if (now.saturatingDurationSince(entry.idleAt) > dur) {
                    trace("idle interval evicting expired for {:?}", key)
                    return@closure false
                }
                // Otherwise, keep this value...
                true
            },
        )
        // returning false evicts this key/val
        !values.isEmpty()
    })
}

public fun <T, K> Pool<T, K>.clone(): Pool<T, K> = Pool(inner = this.inner)

// Note: The bounds `T: Poolable` is needed for the Drop impl.

/**
 * A wrapped poolable value that tries to reinsert to the Pool on Drop.
 */
public open class Pooled<T : Poolable<T>, K> internal constructor(
    public var value: T?,
    internal var isReused: Boolean,
    public var key: K,
    poolCtorArg: WeakOpt<Mutex<PoolInner<T, K>>>,
) {
    public var pool: WeakOpt<Mutex<PoolInner<T, K>>> = poolCtorArg
        internal set

    public open fun isReused(): Boolean = this.isReused

    public open fun isPoolEnabled(): Boolean = this.pool.value != null

    public open fun asRef(): T = (this.value ?: error("not dropped"))

    public open fun asMut(): T = (this.value ?: error("not dropped"))

    public companion object {
        public operator fun <T : Poolable<T>, K> invoke(
            value: T?,
            isReused: Boolean,
            key: K,
            pool: WeakOpt<Mutex<PoolInner<T, K>>>,
        ): Pooled<T, K> = Pooled<T, K>(
            value = value,
            isReused = isReused,
            key = key,
            poolCtorArg = pool,
        )
    }
}

public fun <T : Poolable<T>, K> Pooled<T, K>.deref(): T = this.asRef()

public fun <T : Poolable<T>, K> Pooled<T, K>.derefMut(): T = this.asMut()

public fun <T : Poolable<T>, K> Pooled<T, K>.drop() {
    when (val matchVal = this.value.also { this.value = null }) {
        null -> {}
        else -> {
            val value = matchVal
            if (!value.isOpen()) {
                // If we *already* know the connection is done here,
                // it shouldn't be re-inserted back into the pool.
                return
            }
            when (val matchVal1 = this.pool.upgrade()) {
                null -> {
                    if (!value.canShare()) {
                        trace("pool dropped, dropping pooled ({:?})", this.key)
                    }
                }
                else -> {
                    val pool = matchVal1
                    when (val matchVal2 = pool.lock()) {
                        is Result.Ok -> {
                            val inner = matchVal2.okValue()
                            inner.put(this.key.clone(), value, pool)
                        }
                        else -> {}
                    }
                }
            }
            // Ver.Http2 is already in the Pool (or dead), so we wouldn't
            // have an actual reference to the Pool.
        }
    }
}

public fun <T : Poolable<T>, K> Pooled<T, K>.fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
    run {
        debugStructNew(f, "Pooled").field("key", this.key).finish()
        Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
    }

public open class Idle<T>(
    public var idleAt: Instant,
    public var value: T,
) {
    public companion object
}

// Note: allow() required due to `implementation Trait` leaking types to this lint
public open class Checkout<T, K> internal constructor(
    public var key: K,
    poolCtorArg: Pool<T, K>,
    public var waiter: Receiver<T>?,
) {
    public var pool: Pool<T, K> = poolCtorArg
        internal set

    public companion object {
        public operator fun <T, K> invoke(
            key: K,
            pool: Pool<T, K>,
            waiter: Receiver<T>?,
        ): Checkout<T, K> = Checkout<T, K>(
            key = key,
            poolCtorArg = pool,
            waiter = waiter,
        )
    }
}

public sealed class Error : StdError {
    public data object PoolDisabled : Error()
    public data object CheckoutNoLongerWanted : Error()
    public data object CheckedOutClosedValue : Error()

    private fun kmDiscriminant(): Int =
        when (this) {
            PoolDisabled -> 0
            CheckoutNoLongerWanted -> 1
            CheckedOutClosedValue -> 2
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()

    public open fun isCanceled(): Boolean =
        when (this) {
            Error.CheckedOutClosedValue -> true
            else -> false
        }

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append(when (this) {
                Error.PoolDisabled -> "pool is disabled"
                Error.CheckedOutClosedValue -> "checked out connection was closed"
                Error.CheckoutNoLongerWanted -> "request was canceled"
            })
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    final override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()
}

public fun <T : Poolable<T>, K> Checkout<T, K>.pollWaiter(cx: Context): Poll<Result<Pooled<T, K>, Error>?> =
    when (val matchVal = this.waiter.also { this.waiter = null }) {
        null -> {
            Poll.Ready(null)
        }
        else -> {
            val rx = matchVal
            run {
                val matchVal1 = Pin.new(rx).poll(cx)
                when {
                    matchVal1 is Poll.Ready && matchVal1.value is Result.Ok -> {
                        val value = matchVal1.value.okValue()
                        if (value.isOpen()) {
                            Poll.Ready(Result.Ok(this.pool.reuse(this.key, value)))
                        } else {
                            Poll.Ready(Result.Err(Error.CheckedOutClosedValue))
                        }
                    }
                    matchVal1 == Poll.Pending -> {
                        this.waiter = rx
                        Poll.Pending
                    }
                    matchVal1 is Poll.Ready && matchVal1.value is Result.Err -> {
                        Poll.Ready(Result.Err(Error.CheckoutNoLongerWanted))
                    }
                    else -> error("unreachable")
                }
            }
        }
    }

public fun <T : Poolable<T>, K> Checkout<T, K>.checkout(cx: Context): Pooled<T, K>? {
    val entry1 = run {
        val inner = (this.pool.inner ?: return null).lock()
        val expiration = Expiration.new((inner).deref().timeout)
        val now = inner.deref().now()
        val maybeEntry =
            ((inner).deref().idle).get(this.key)?.let({ list ->
                trace("take? {:?}: expiration = {:?}", this.key, expiration.value)
                // A block to end the mutable borrow on list,
                // so the map below can check isEmpty()
                (run {
                    val popper = IdlePopper(key = this.key, list = list)
                    popper.pop(expiration, now)
                })?.let({ e -> Pair(e, list.isEmpty()) })
            })
        val (entry, empty1) =
            if (maybeEntry != null) {
                val e = maybeEntry.first
                val empty = maybeEntry.second
                Pair(e, empty)
            } else {
                // No entry found means nuke the list for sure.
                Pair(null, true)
            }
        if (empty1) {
            // Note: This could be done with the HashMap.entry API instead.
            (inner).deref().idle.remove(this.key)
        }
        if (entry == null && this.waiter == null) {
            var (tx, rx) = channel()
            trace("checkout waiting for idle connection: {:?}", this.key)
            (inner).deref().waiters.entry(this.key.clone()).orInsertWith(VecDeque::new).addLast(tx)
            // register the waker with this oneshot
            check(Pin.new(rx).poll(cx).isPending())
            this.waiter = rx
        }
        entry
    }
    return entry1.map({ e1 -> this.pool.reuse(this.key, e1.value) })
}

public fun <T : Poolable<T>, K> Checkout<T, K>.poll(cx: Context): Poll<Result<Pooled<T, K>, Error>> {
    when (val matchVal = ready(when (val tryResult = this.pollWaiter(cx)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()); else -> error("Unexpected Result variant: $tryResult") })) {
        null -> {}
        else -> {
            val pooled = matchVal
            return Poll.Ready(Result.Ok(pooled))
        }
    }
    return when (val matchVal1 = this.checkout(cx)) {
        null -> {
            if (!this.pool.isEnabled()) {
                Poll.Ready(Result.Err(Error.PoolDisabled))
            } else {
                // There's a new waiter, already registered in self.checkout()
                check(this.waiter != null)
                Poll.Pending
            }
        }
        else -> {
            val pooled1 = matchVal1
            Poll.Ready(Result.Ok(pooled1))
        }
    }
}

public fun <T, K> Checkout<T, K>.drop() {
    if (this.waiter.also { this.waiter = null } != null) {
        trace("checkout dropped for {:?}", this.key)
        when (val matchVal = this.pool.inner?.let({ i -> i.lock() })) {
            is Ok -> {
                val inner = matchVal.okValue()
                inner.cleanWaiters(this.key)
            }
            else -> {}
        }
    }
}

// Note: allow() required due to `implementation Trait` leaking types to this lint
public open class Connecting<T : Poolable<T>, K> internal constructor(
    public var key: K,
    poolCtorArg: WeakOpt<Mutex<PoolInner<T, K>>>,
) {
    public var pool: WeakOpt<Mutex<PoolInner<T, K>>> = poolCtorArg
        internal set

    public open fun alpnH2(pool: Pool<T, K>): Connecting<T, K>? {
        check(this.pool.value == null) { "Connecting::alpn_h2 but already Http2" }
        return pool.connecting(this.key, Ver.Http2)
    }

    public companion object {
        public operator fun <T : Poolable<T>, K> invoke(
            key: K,
            pool: WeakOpt<Mutex<PoolInner<T, K>>>,
        ): Connecting<T, K> = Connecting<T, K>(
            key = key,
            poolCtorArg = pool,
        )
    }
}

public fun <T : Poolable<T>, K> Connecting<T, K>.drop() {
    when (val matchVal = this.pool.upgrade()) {
        null -> {}
        else -> {
            val pool = matchVal
            // No need to panic on drop, that could abort!
            when (val matchVal1 = pool.lock()) {
                is Result.Ok -> {
                    val inner = matchVal1.okValue()
                    inner.connected(this.key)
                }
                else -> {}
            }
        }
    }
}

public open class Expiration(
    public var value: Duration?,
) {
    public var field0: Duration?
        get() = value
        set(v) {
            value = v
        }

    public open fun expires(instant: Instant, now: Instant): Boolean =
        when (val matchVal = this.value) {
            null -> false
            // Avoid `Instant.elapsed` to avoid issues like rust-lang/rust#86470.
            else -> {
                val timeout = matchVal
                now.saturatingDurationSince(instant) > timeout
            }
        }

    public companion object {
        public fun new(dur: Duration?): Expiration = Expiration(dur)
    }
}

public open class IdleTask<T, K> internal constructor(
    public var timer: Timer,
    public var duration: Duration,
    poolCtorArg: WeakOpt<Mutex<PoolInner<T, K>>>,
    poolDropNotifierCtorArg: Receiver<Infallible>,
) {
    public var pool: WeakOpt<Mutex<PoolInner<T, K>>> = poolCtorArg
        internal set

    // This allows the IdleTask to be notified as soon as the entire
    // Pool is fully dropped, and shutdown. This channel is never sent on,
    // but Err(Canceled) will be received when the Pool is dropped.
    public var poolDropNotifier: Receiver<Infallible> = poolDropNotifierCtorArg
        internal set

    public companion object {
        public operator fun <T, K> invoke(
            timer: Timer,
            duration: Duration,
            pool: WeakOpt<Mutex<PoolInner<T, K>>>,
            poolDropNotifier: Receiver<Infallible>,
        ): IdleTask<T, K> = IdleTask<T, K>(
            timer = timer,
            duration = duration,
            poolCtorArg = pool,
            poolDropNotifierCtorArg = poolDropNotifier,
        )
    }
}

public fun <T : Poolable<T>, K> IdleTask<T, K>.run() {
    val sleep = this.timer.sleepUntil(this.timer.now() + this.duration)
    val onPoolDrop = this.poolDropNotifier
    while (true) {
        when (Future.select(onPoolDrop, sleep)) {
            is Either.Left -> {
                // pool dropped, bah-bye
                break
            }
            is Either.Right -> {
                when (val matchVal1 = this.pool.upgrade()) {
                    null -> {}
                    else -> {
                        val inner = matchVal1
                        when (val matchVal2 = inner.lock()) {
                            is Result.Ok -> {
                                val inner1 = matchVal2.okValue()
                                trace("idle interval checking for expired")
                                inner1.clearExpired()
                                if (inner1.idle.isEmpty()) {
                                    inner1.idleIntervalRef = null
                                    trace("pool empty, canceling idle interval")
                                    return
                                }
                            }
                            else -> {}
                        }
                    }
                }
                val deadline = this.timer.now() + this.duration
                this.timer.reset(sleep, deadline)
            }
        }
    }
    trace("pool closed, canceling idle interval")
    return
}
