// port-lint: tests client/legacy/pool.rs
package io.github.kotlinmania.hyperutil.client.legacy.pool

import io.github.kotlinmania.futuresutil.Future
import io.github.kotlinmania.futuresutil.FutureExt
import io.github.kotlinmania.futuresutil.future.join
import io.github.kotlinmania.http.uri.authority.Authority
import io.github.kotlinmania.http.uri.scheme.Scheme
import io.github.kotlinmania.hyperutil.rt.TokioExecutor
import io.github.kotlinmania.hyperutil.rt.TokioTimer
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.tokio.task.yieldNow
import io.github.kotlinmania.tokio.time.sleep

public open class KeyImpl(
    public var field0: Scheme,
    public var field1: Authority,
) {
    public open fun clone(): KeyImpl = KeyImpl(field0, field1)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is KeyImpl) return false
        if (this.field0 != other.field0) return false
        if (this.field1 != other.field1) return false
        return true
    }

    override fun hashCode(): Int {
        var result = this.field0.hashCode()
        result = 31 * result + this.field1.hashCode()
        return result
    }

    override fun toString(): String = "KeyImpl(field0=$field0, field1=$field1)"

    public companion object
}

public typealias KeyTuple = Pair<Scheme, Authority>

/**
 * Test unique reservations.
 */
public open class Uniq<T>(
    public var value: T,
) : Poolable<Uniq<T>> {
    public var field0: T
        get() = value
        set(v) {
            value = v
        }

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Uniq<*>) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "Uniq(value=$value)"

    public override fun isOpen(): Boolean = true

    public override fun reserve(): Reservation<Uniq<T>> = Reservation.Unique(this)

    public override fun canShare(): Boolean = false

    public companion object
}

internal fun <T : Poolable<T>, K> c(key: K): Connecting<T, K> = Connecting(key = key, pool = WeakOpt.none<T>())

internal fun hostKey(s: String): KeyImpl = KeyImpl(Scheme.HTTP, s.parse().expect("host key"))

internal fun <T, K> poolNoTimer(): Pool<T, K> = poolMaxIdleNoTimer(Int.MAX_VALUE)

internal fun <T, K> poolMaxIdleNoTimer(maxIdle: Int): Pool<T, K> {
    val pool = Pool.new(Config(idleTimeout = Duration.fromMillis(100uL), maxIdlePerHost = maxIdle), TokioExecutor.new(), null)
    pool.noTimer()
    return pool
}

/**
 * Helper to check if the future is ready after polling once.
 */
public open class PollOnce<F>(
    public var value: F,
) : Future<Unit?> {
    public var field0: F
        get() = value
        set(v) {
            value = v
        }

    public open fun poll(cx: Context): Poll<Unit?> =
        run {
            val matchVal = Pin.new(this.value).poll(cx)
            when {
                matchVal is Poll.Ready && matchVal.value is Result.Ok -> Poll.Ready(Unit)
                matchVal is Poll.Ready && matchVal.value is Result.Err -> Poll.Ready(Unit)
                else -> Poll.Ready(null)
            }
        }

    public companion object
}

internal fun testPoolTimerRemovesExpiredInner() {
    val pool = Pool.new(Config(idleTimeout = Duration.fromMillis(10uL), maxIdlePerHost = Int.MAX_VALUE), TokioExecutor.new(), TokioTimer.new())
    val key = hostKey("foo")
    pool.pooled(c(key.clone()), Uniq(41))
    pool.pooled(c(key.clone()), Uniq(5))
    pool.pooled(c(key.clone()), Uniq(99))
    check(((pool.locked()).deref().idle).get(key)?.let({ entries -> entries.len() }) == 3)
    check((pool.locked()).deref().idleIntervalRef != null)
    // Let the timer tick passed the expiration...
    sleep(Duration.fromMillis(30uL))
    // But minimum interval is higher, so nothing should have been reaped
    check(((pool.locked()).deref().idle).get(key)?.let({ entries -> entries.len() }) == 3)
    check((pool.locked()).deref().idleIntervalRef != null)
    // Now wait passed the minimum interval more
    sleep(Duration.fromMillis(70uL))
    // Yield in case other task hasn't been able to run :shrug:
    yieldNow()
    check(!(pool.locked()).deref().idle.containsKey(key))
    check((pool.locked()).deref().idleIntervalRef == null)
    // Insert new key and check timer is recreated
    pool.pooled(c(key.clone()), Uniq(7))
    check((pool.locked()).deref().idleIntervalRef != null)
}

public open class CanClose(
    public var value: Int,
    public var closed: Boolean,
) : Poolable<CanClose> {
    override fun toString(): String = "CanClose(value=$value, closed=$closed)"

    public override fun isOpen(): Boolean = !this.closed

    public override fun reserve(): Reservation<CanClose> = Reservation.Unique(this)

    public override fun canShare(): Boolean = false

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<CanClose> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "CanClose",
                    fields = listOf(
                        FieldSpec("value", 4L, 4L),
                        FieldSpec("closed", 1L, 1L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    CanClose(
                        (PrimitiveLayouts.I32).readNative(addr),
                        (PrimitiveLayouts.BOOL).readNative(addr + 4L),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.I32).writeNative(addr, value.value)
                    (PrimitiveLayouts.BOOL).writeNative(addr + 4L, value.closed)
                },
            )

        public fun typeLayout(): StructTypeLayout<CanClose> = TYPE_LAYOUT
    }
}

public class PoolInlineTests {
    @kotlin.test.Test
    public fun testPoolCheckoutSmoke() {
        val pool = poolNoTimer()
        val key = hostKey("foo")
        val pooled = pool.pooled(c(key.clone()), Uniq(41))
        drop(pooled)
        run {
            val matchVal = pool.checkout(key)
            when (matchVal) { is Result.Ok<*, *> -> {
                val pooled1 = matchVal.okValue()
                check(pooled1 == Uniq(41))
            }; is Result.Err<*, *> -> {
                error("not ready")
            } }
        }
    }

    @kotlin.test.Test
    public fun testPoolCheckoutReturnsNoneIfExpired() {
        val pool = poolNoTimer()
        val key = hostKey("foo")
        val pooled = pool.pooled(c(key.clone()), Uniq(41))
        drop(pooled)
        sleep(((pool.locked()).deref().timeout)!!)
        val checkout = pool.checkout(key)
        val pollOnce = PollOnce(checkout)
        val isNotReady = pollOnce.isNone()
        check(isNotReady)
    }

    @kotlin.test.Test
    public fun testPoolCheckoutRemovesExpired() {
        val pool = poolNoTimer()
        val key = hostKey("foo")
        pool.pooled(c(key.clone()), Uniq(41))
        pool.pooled(c(key.clone()), Uniq(5))
        pool.pooled(c(key.clone()), Uniq(99))
        check(((pool.locked()).deref().idle).get(key)?.let({ entries -> entries.len() }) == 3)
        sleep(((pool.locked()).deref().timeout)!!)
        val checkout = pool.checkout(key.clone())
        val pollOnce = PollOnce(checkout)
        // checkout.await should clean out the expired
        pollOnce
        check(!(pool.locked()).deref().idle.containsKey(key))
    }

    @kotlin.test.Test
    public fun testPoolMaxIdlePerHost() {
        val pool = poolMaxIdleNoTimer(2)
        val key = hostKey("foo")
        pool.pooled(c(key.clone()), Uniq(41))
        pool.pooled(c(key.clone()), Uniq(5))
        pool.pooled(c(key.clone()), Uniq(99))
        // pooled and dropped 3, maxIdle should only allow 2
        check(((pool.locked()).deref().idle).get(key)?.let({ entries -> entries.len() }) == 2)
    }

    @kotlin.test.Test
    public fun testPoolTimerRemovesExpiredRealtime() {
        testPoolTimerRemovesExpiredInner()
    }

    @kotlin.test.Test
    public fun testPoolTimerRemovesExpiredFaketime() {
        testPoolTimerRemovesExpiredInner()
    }

    @kotlin.test.Test
    public fun testPoolCheckoutTaskUnparked() {
        val pool = poolNoTimer()
        val key = hostKey("foo")
        val pooled = pool.pooled(c(key.clone()), Uniq(41))
        val checkout =
            join(pool.checkout(key), run {
                drop(pooled)
            }).map({ (entry, _) -> entry })
        check(checkout.unwrap() == Uniq(41))
    }

    @kotlin.test.Test
    public fun testPoolCheckoutDropCleansUpWaiters() {
        val pool = poolNoTimer<Uniq<Int>, KeyImpl>()
        val key = hostKey("foo")
        val checkout1 = pool.checkout(key.clone())
        val checkout2 = pool.checkout(key.clone())
        val pollOnce1 = PollOnce(checkout1)
        val pollOnce2 = PollOnce(checkout2)
        // first poll needed to get into Pool's parked
        pollOnce1
        check(((pool.locked()).deref().waiters).get(key)!!.len() == 1)
        pollOnce2
        check(((pool.locked()).deref().waiters).get(key)!!.len() == 2)
        // on drop, clean up Pool
        drop(checkout1)
        check(((pool.locked()).deref().waiters).get(key)!!.len() == 1)
        drop(checkout2)
        check(!(pool.locked()).deref().waiters.containsKey(key))
    }

    @kotlin.test.Test
    public fun pooledDropIfClosedDoesntReinsert() {
        val pool = poolNoTimer()
        val key = hostKey("foo")
        pool.pooled(c(key.clone()), CanClose(value = 57, closed = true))
        check(!(pool.locked()).deref().idle.containsKey(key))
    }
}
