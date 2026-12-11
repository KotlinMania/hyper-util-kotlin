// port-lint: source client/pool/negotiate.rs
package io.github.kotlinmania.hyperutil.client.pool.negotiate

import io.github.kotlinmania.hyperutil.client.pool.map.Target
import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.error.isMatch
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.std.future.Ready
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.towerlayer.Layer
import io.github.kotlinmania.towerservice.Service

// Negotiate a pool of services
//
// The negotiate pool allows for a service that can decide between two service
// types based on an intermediate return value. It differs from typical
// routing since it doesn't depend on the request, but the response.
//
// The original use case is support ALPN upgrades to HTTP/2, with a fallback
// to HTTP/1.
//
// # Example
//
// ```rust,ignore
// # async fn run() -> Result<(), Holder<dynamic std.error.Error>> {
// # struct Conn;
// # impl Conn { fn negotiatedProtocol(&self) -> &[u8] { b"h2" } }
// # let someTlsConnector = tower.service.serviceFn(|_| async move {
// #     Ok::<_, std.convert.Infallible>(Conn)
// # });
// # let http1Layer = tower.layer.layerFn(|s| s);
// # let http2Layer = tower.layer.layerFn(|s| s);
// let mut pool = hyperUtil.client.pool.negotiate.builder()
//     .connect(someTlsConnector)
//     .inspect(|c| c.negotiatedProtocol() == b"h2")
//     .fallback(http1Layer)
//     .upgrade(http2Layer)
//     .build();
//
// // connect
// let mut svc = pool.call(http.Uri.fromStatic("https://hyper.rs")).await?;
// svc.ready().await;
//
// // http1 or http2 is now set up
// # let someHttpReq = http.Request.new(());
// let resp = svc.call(someHttpReq).await?;
// # Ok(())
// # }
// ```

public typealias BoxError = Error

/**
 * A negotiating pool over an inner make service.
 *
 * Created with [builder].
 *
 * # Unnameable
 *
 * This type is normally unnameable, forbidding naming of the type within
 * code. The type is exposed in the documentation to show which methods
 * can be publicly called.
 */
public open class Negotiate<L, R>(
    public var left: L,
    public var right: R,
) : Service<Target> {
    public open fun clone(): Negotiate<L, R> = Negotiate(left, right)

    /**
     * Get a mutable reference to the fallback service.
     */
    public open fun fallbackMut(): L = this.left

    /**
     * Get a mutable reference to the upgrade service.
     */
    public open fun upgradeMut(): R = this.right

    public open fun pollReady(cx: Context): Poll<Result<Unit, BoxError>> = this.left.pollReady(cx).mapErr(Into::into)

    public override fun call(dst: Target): Negotiating<Target, L, R> {
        val left = this.left.clone()
        return Negotiating(state = State.Eager(future = this.right.call(Unit), dst = dst), left = (this.left).also { this.left = left }, right = this.right.clone())
    }

    public companion object
}

/**
 * A negotiated service returned by [Negotiate].
 *
 * # Unnameable
 *
 * This type is normally unnameable, forbidding naming of the type within
 * code. The type is exposed in the documentation to show which methods
 * can be publicly called.
 */
public sealed class Negotiated<L, R> : Service<Req> {
    public data class Fallback<L, R>(
        public var value: L,
    ) : Negotiated<L, R>()
    public data class Upgraded<L, R>(
        public var value: R,
    ) : Negotiated<L, R>()

    // Note: are these the correct methods? Or .asRef().fallback(), etc?

    /**
     * Get a reference to the fallback service if this is it.
     */
    public open fun fallbackRef(): L? =
        if (this is Negotiated.Fallback<*, *>) {
            val (left) = this
            left
        } else {
            null
        }

    /**
     * Get a mutable reference to the fallback service if this is it.
     */
    public open fun fallbackMut(): L? =
        if (this is Negotiated.Fallback<*, *>) {
            val (left) = this
            left
        } else {
            null
        }

    /**
     * Get a reference to the upgraded service if this is it.
     */
    public open fun upgradedRef(): R? =
        if (this is Negotiated.Upgraded<*, *>) {
            val (right) = this
            right
        } else {
            null
        }

    /**
     * Get a mutable reference to the upgraded service if this is it.
     */
    public open fun upgradedMut(): R? =
        if (this is Negotiated.Upgraded<*, *>) {
            val (right) = this
            right
        } else {
            null
        }

    public open fun pollReady(cx: Context): Poll<Result<Unit, E>> =
        when (this) {
            is Negotiated.Fallback<*, *> -> {
                val (s) = this as Negotiated.Fallback<L, R>
                s.pollReady(cx)
            }
            is Negotiated.Upgraded<*, *> -> {
                val (s1) = this as Negotiated.Upgraded<L, R>
                s1.pollReady(cx)
            }
        }

    public override fun call(req: Req): NegotiatedFuture<Future, Future> =
        when (this) {
            is Negotiated.Fallback<*, *> -> {
                val (s) = this as Negotiated.Fallback<L, R>
                NegotiatedFuture.Fallback(future = s.call(req))
            }
            is Negotiated.Upgraded<*, *> -> {
                val (s1) = this as Negotiated.Upgraded<L, R>
                NegotiatedFuture.Upgraded(future = s1.call(req))
            }
        }
}

/**
 * A builder to configure a `Negotiate`.
 *
 * # Unnameable
 *
 * This type is normally unnameable, forbidding naming of the type within
 * code. The type is exposed in the documentation to show which methods
 * can be publicly called.
 */
public open class Builder<C, I, L, R>(
    internal var connect: C,
    internal var inspect: I,
    internal var fallback: L,
    internal var upgrade: R,
) {
    override fun toString(): String = "Builder(connect=$connect, inspect=$inspect, fallback=$fallback, upgrade=$upgrade)"

    /**
     * Provide the initial connector.
     */
    public open fun <CC> connect(connect: CC): Builder<CC, I, L, R> = Builder(connect = connect, inspect = this.inspect, fallback = this.fallback, upgrade = this.upgrade)

    /**
     * Provide the inspector that determines the result of the negotiation.
     */
    public open fun <II> inspect(inspect: II): Builder<C, II, L, R> = Builder(connect = this.connect, inspect = inspect, fallback = this.fallback, upgrade = this.upgrade)

    /**
     * Provide the layer to fallback to if negotiation fails.
     */
    public open fun <LL> fallback(fallback: LL): Builder<C, I, LL, R> = Builder(connect = this.connect, inspect = this.inspect, fallback = fallback, upgrade = this.upgrade)

    /**
     * Provide the layer to upgrade to if negotiation succeeds.
     */
    public open fun <RR> upgrade(upgrade: RR): Builder<C, I, L, RR> = Builder(connect = this.connect, inspect = this.inspect, fallback = this.fallback, upgrade = upgrade)

    /**
     * Build the `Negotiate` pool.
     */
    public open fun <Dst> build(): Negotiate<Service, Service> {
        val connect = this.connect
        val inspect = this.inspect
        val fallback = this.fallback
        val upgrade = this.upgrade
        val slot = Mutex.new(null)
        val wrapped = Inspector(svc = connect, inspect = inspect, slot = slot.clone())
        val left = fallback.layer(wrapped)
        val right = upgrade.layer(Inspected(slot = slot))
        return Negotiate(left = left, right = right)
    }

    public companion object
}

public open class WantsConnect {
    override fun toString(): String = "WantsConnect()"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<WantsConnect> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "WantsConnect",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    WantsConnect()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<WantsConnect> = TYPE_LAYOUT
    }
}

public open class WantsInspect {
    override fun toString(): String = "WantsInspect()"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<WantsInspect> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "WantsInspect",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    WantsInspect()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<WantsInspect> = TYPE_LAYOUT
    }
}

public open class WantsFallback {
    override fun toString(): String = "WantsFallback()"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<WantsFallback> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "WantsFallback",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    WantsFallback()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<WantsFallback> = TYPE_LAYOUT
    }
}

public open class WantsUpgrade {
    override fun toString(): String = "WantsUpgrade()"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<WantsUpgrade> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "WantsUpgrade",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    WantsUpgrade()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<WantsUpgrade> = TYPE_LAYOUT
    }
}

/**
 * Start a builder to construct a `Negotiate` pool.
 */
public fun builder(): Builder<WantsConnect, WantsInspect, WantsFallback, WantsUpgrade> = Builder(connect = WantsConnect(), inspect = WantsInspect(), fallback = WantsFallback(), upgrade = WantsUpgrade())

public fun <Dst, L, R> Negotiating<Dst, L, R>.poll(cx: Context): Poll<Result<Negotiated<Response, Response>, BoxError>> where L : Service<Dst>, R : Service<Unit> {
    // States:
    // - `Eager`: try the "right" path first; on `UseOther` sentinel, fall back to left.
    // - `Fallback`: try the left path; on `UseOther` sentinel, upgrade back to right.
    // - `Upgrade`: retry the right path after a fallback.
    // If all fail, give up.
    val me = this.project()
    while (true) {
        when (val matchVal = me.state.asMut().project()) {
            is StateProj.Eager -> {
                val future = matchVal.future
                var dst = matchVal.dst
                run {
                    val matchVal1 = ready(future.poll(cx))
                    when (matchVal1) { is Result.Ok<*, *> -> {
                        val out = matchVal1.okValue()
                        return Poll.Ready(Result.Ok(Negotiated.Upgraded(out)))
                    }; is Result.Err<*, *> -> {
                        val err = matchVal1.errValue()
                        val err1 = err.into()
                        if (UseOther.isMatch(err1)) {
                            val dst1 = dst.take()!!
                            val f = me.left.call(dst1)
                            me.state.set(State.Fallback(future = f))
                            continue
                        } else {
                            return Poll.Ready(Result.Err(err1))
                        }
                    } }
                }
            }
            is StateProj.Fallback -> {
                val future1 = matchVal.future
                run {
                    val matchVal2 = ready(future1.poll(cx))
                    when (matchVal2) { is Result.Ok<*, *> -> {
                        val out1 = matchVal2.okValue()
                        return Poll.Ready(Result.Ok(Negotiated.Fallback(out1)))
                    }; is Result.Err<*, *> -> {
                        val err2 = matchVal2.errValue()
                        val err3 = err2.into()
                        if (UseOther.isMatch(err3)) {
                            val f1 = me.right.call(Unit)
                            me.state.set(State.Upgrade(future = f1))
                            continue
                        } else {
                            return Poll.Ready(Result.Err(err3))
                        }
                    } }
                }
            }
            is StateProj.Upgrade -> {
                val future2 = matchVal.future
                run {
                    val matchVal3 = ready(future2.poll(cx))
                    when (matchVal3) { is Result.Ok<*, *> -> {
                        val out2 = matchVal3.okValue()
                        return Poll.Ready(Result.Ok(Negotiated.Upgraded(out2)))
                    }; is Result.Err<*, *> -> {
                        val err4 = matchVal3.errValue()
                        return Poll.Ready(Result.Err(err4.into()))
                    } }
                }
            }
        }
    }
}

public fun <L, R, Out> NegotiatedFuture<L, R>.poll(cx: Context): Poll<Out> where L : Future<Out>, R : Future<Out> =
    when (val matchVal = this.project()) {
        is NegotiatedProj.Fallback -> {
            val future = matchVal.future
            future.poll(cx)
        }
        is NegotiatedProj.Upgraded -> {
            val future1 = matchVal.future
            future1.poll(cx)
        }
    }

// ===== internal =====
public open class Inspector<M, S, I>(
    public var svc: M,
    public var inspect: I,
    public var slot: Mutex<S?>,
) : Service<Target> {
    public open fun clone(): Inspector<M, S, I> = Inspector(svc = this.svc.clone(), inspect = this.inspect.clone(), slot = this.slot.clone())

    public open fun pollReady(cx: Context): Poll<Result<Unit, BoxError>> = this.svc.pollReady(cx).mapErr(Into::into)

    public override fun call(dst: Target): InspectFuture<Future, S, (S) -> Boolean> = InspectFuture(future = this.svc.call(dst), inspect = this.inspect.clone(), slot = this.slot.clone())

    public companion object
}

public fun <F, S> (InspectFuture<F, S, (S) -> Boolean>).poll(cx: Context): Poll<Result<S, BoxError>> where F : Future<Result<S, BoxError>> {
    val me = this.project()
    val s = when (val tryResult = ready(me.future.poll(cx)).mapErr(Into::into)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
    return Poll.Ready(if ((me.inspect)(s)) {
        me.slot.lock().unwrap() = s
        Result.Err(UseOther().into())
    } else {
        Result.Ok(s)
    })
}

public open class Inspected<S>(
    public var slot: Mutex<S?>,
) : Service<Target> {
    public open fun pollReady(cx: Context): Poll<Result<Unit, BoxError>> =
        if (this.slot.lock().isSome()) {
            Poll.Ready(Result.Ok<Unit, Any?>(Unit))
        } else {
            Poll.Ready(Result.Err(UseOther().into()))
        }

    public override fun call(dst: Target): Ready<Result<S, BoxError>> {
        val s =
            ((this.slot
                .lock()
                .take())?.let { Result.Ok(it) } ?: Result.Err(UseOther().into()))
        return Ready(s)
    }

    public open fun clone(): Inspected<S> = Inspected(slot = this.slot.clone())

    public companion object
}

public open class UseOther : Error {
    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("sentinel error; using other")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<UseOther> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "UseOther",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    UseOther()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<UseOther> = TYPE_LAYOUT

        public fun isMatch(err: Error): Boolean {
            var source: Error? = err
            while (source != null) {
                val err1 = source
                if ((err1 is UseOther)) {
                    return true
                }
                source = err1.source()
            }
            return false
        }
    }
}
