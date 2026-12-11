package io.github.kotlinmania.hyperutil.client.legacy.connect

import io.github.kotlinmania.http.extensions.Extensions
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.tracing.debug

/**
 * Extra information about the connected transport.
 *
 * This can be used to inform recipients about things like if ALPN
 * was used, or if connected to an HTTP proxy.
 */
public open class Connected(
    public var alpn: Alpn,
    internal var isProxied: Boolean,
    internal var extra: Extra?,
    public var poisoned: PoisonPill,
) {
    override fun toString(): String = "Connected(alpn=$alpn, isProxied=$isProxied, extra=$extra, poisoned=$poisoned)"

    /**
     * Set whether the connected transport is to an HTTP proxy.
     *
     * This setting will affect if HTTP/1 requests written on the transport
     * will have the request-target in absolute-form or origin-form:
     *
     * - When `proxy(false)`:
     *
     * ```kotlin
     * GET / guide HTTP / 1.1
     * ```
     *
     * - When `proxy(true)`:
     *
     * ```kotlin
     * GET http:
     * ```
     *
     * Default is `false`.
     */
    public open fun proxy(isProxied: Boolean): Connected {
        this.isProxied = isProxied
        return this
    }

    /**
     * Determines if the connected transport is to an HTTP proxy.
     */
    public open fun isProxied(): Boolean = this.isProxied

    /**
     * Set extra connection information to be set in the extensions of every `Response`.
     */
    public open fun <T> extra(extra: T): Connected {
        when (val matchVal = this.extra) {
            null -> {
                this.extra = Extra(ExtraEnvelope(extra))
            }
            else -> {
                val prev = matchVal
                this.extra = Extra(ExtraChain(prev.value, extra))
            }
        }
        return this
    }

    /**
     * Copies the extra connection information into an `Extensions` map.
     */
    public open fun getExtras(extensions: Extensions) {
        when (val matchVal = this.extra) {
            null -> {}
            else -> {
                val extra = matchVal
                extra.set(extensions)
            }
        }
    }

    /**
     * Set that the connected transport negotiated HTTP/2 as its next protocol.
     */
    public open fun negotiatedH2(): Connected {
        this.alpn = Alpn.H2
        return this
    }

    /**
     * Determines if the connected transport negotiated HTTP/2 as its next protocol.
     */
    public open fun isNegotiatedH2(): Boolean = this.alpn == Alpn.H2

    /**
     * Poison this connection
     *
     * A poisoned connection will not be reused for subsequent requests by the pool
     */
    public open fun poison() {
        this.poisoned.poison()
        debug(poisonPill, this, poisoned, "connection was poisoned. this connection will not be reused for subsequent requests")
    }

    public companion object {
        /**
         * Create new `Connected` type with empty metadata.
         */
        public fun new(): Connected = Connected(alpn = Alpn.None, isProxied = false, extra = null, poisoned = PoisonPill.healthy())
    }
}

public open class PoisonPill(
    public var poisoned: AtomicBool,
) {
    public open fun clone(): PoisonPill = PoisonPill(poisoned)

    public open fun fmt(f: StringBuilder): Result<Unit, Error> {
        // print the address of the pill—this makes debugging issues much easier
        return run {
            f.append("PoisonPill@${this.poisoned} { poisoned: ${this.poisoned.load(Ordering.Relaxed)} }")
            Result.Ok<Unit, Error>(Unit)
        }
    }

    public open fun poison() {
        this.poisoned.store(true, Ordering.Relaxed)
    }

    public companion object {
        public fun healthy(): PoisonPill = PoisonPill(poisoned = AtomicBool.new(false))
    }
}

public open class Extra(
    public var value: ExtraInner,
) {
    public var field0: ExtraInner
        get() = value
        set(v) {
            value = v
        }

    // ===== impl Extra =====
    public open fun set(res: Extensions) {
        this.value.set(res)
    }

    public open fun clone(): Extra = Extra(this.value.cloneBox())

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugStructNew(f, "Extra").finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object
}

// This indirection allows the `Connected` to have a type-erased "extra" value,
// while that type still knows its inner extra type. This allows the correct
// TypeId to be used when inserting into `res.extensionsMut()`.
public open class ExtraEnvelope<T>(
    public var value: T,
) : ExtraInner {
    public var field0: T
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): ExtraEnvelope<T> = ExtraEnvelope(value)

    public override fun cloneBox(): ExtraInner = this.clone()

    public override fun set(res: Extensions) {
        res.insert(this.value.clone())
    }

    public companion object
}

public open class ExtraChain<T>(
    public var field0: ExtraInner,
    public var field1: T,
) : ExtraInner {
    public open fun clone(): ExtraChain<T> = ExtraChain(this.field0.cloneBox(), this.field1.clone())

    public override fun cloneBox(): ExtraInner = this.clone()

    public override fun set(res: Extensions) {
        this.field0.set(res)
        res.insert(this.field1.clone())
    }

    public companion object
}
