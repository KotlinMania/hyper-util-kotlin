// port-lint: source client/pool/map.rs
package io.github.kotlinmania.hyperutil.client.pool.map

import io.github.kotlinmania.rustlang.core.marker.PhantomData
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout

// Map pool utilities
//
// The map isn't a typical `Service`, but rather stand-alone type that can map
// requests to a key and  service factory. This is because the service is more
// of a router, and cannot determine which inner service to check for
// backpressure since it's not know until the request is made.
//
// The map implementation allows customization of extracting a key, and how to
// construct a MakeService for that key.
//
// # Example
//
// ```rust,ignore
// # async fn run() {
// # use hyperUtil.client.pool;
// # let req = http.Request.new(());
// # let someHttp1Connector = || {
// #     tower.service.serviceFn(|_req| async { Ok::<_, &static str>(()) })
// # };
// let mut map = pool.map.Map.builder()
//     .keys(|uri| (uri.scheme().clone(), uri.authority().clone()))
//     .values(|_uri| {
//         someHttp1Connector()
//     })
//     .build();
//
// let resp = map.service(req.uri()).call(req).await;
// # }
// ```

/**
 * A map caching `MakeService`s per key.
 *
 * Create one with the [Map.builder].
 */
public open class Map<T, Req, Key, Service>(
    public var map: MutableMap<Key, Service>,
    public var targeter: T,
) where T : Target<Req, Key, Service> {
    /**
     * Get a service after extracting the key from `req`.
     */
    public open fun service(req: Req): Service {
        val key = this.targeter.key(req)
        return this.map.entry(key).orInsertWith({ this.targeter.service(req) })
    }

    /**
     * Retains only the services specified by the predicate.
     */
    public open fun retain(predicate: (Key, Service) -> Boolean) {
        this.map.retain(predicate)
    }

    /**
     * Clears the map, removing all key-value pairs.
     */
    public open fun clear() {
        this.map.clear()
    }

    public companion object {
        public fun <Key, Service, T, Req> new(targeter: T): Map<T, Req, Key, Service> where T : Target<Req, Key, Service> = Map<T, Req>(map = mutableMapOf(), targeter = targeter)
    }
}

// impl Map

/**
 * Create a [Builder] to configure a new `Map`.
 */
public fun <Dst> builder(): Builder<Dst, WantsKeyer, WantsServiceMaker> = Builder.Builder.new<Dst>()

internal interface Target<Dst, out Key, out Service> {
    public fun key(dst: Dst): Key

    public fun service(dst: Dst): Service
}

/**
 * A builder to configure a `Map`.
 *
 * # Unnameable
 *
 * This type is normally unnameable, forbidding naming of the type within
 * code. The type is exposed in the documentation to show which methods
 * can be publicly called.
 */
public open class Builder<Dst, K, S> internal constructor(
    dstCtorArg: PhantomData<(Dst) -> Unit>,
    internal var keys: K,
    public var svcs: S,
) {
    public var dst: PhantomData<(Dst) -> Unit> = dstCtorArg
        internal set

    /**
     * Provide a closure that extracts a pool key for the destination.
     */
    public open fun <KK> keys(keyer: (Dst) -> KK): Builder<Dst, (Dst) -> KK, S> = Builder<Dst, (Dst) -> KK, S>(dst = PhantomData(), keys = keyer, svcs = this.svcs)

    /**
     * Provide a closure to create a new `MakeService` for the destination.
     */
    public open fun <SS> values(svcs: (Dst) -> SS): Builder<Dst, K, (Dst) -> SS> = Builder<Dst, K, (Dst) -> SS>(dst = PhantomData(), keys = this.keys, svcs = svcs)

    /**
     * Build the `Map` pool.
     */
    public open fun build(): Map<Built<K, S>, Dst, KK, SS> = Map.new(Built(keys = this.keys, svcs = this.svcs))

    public companion object {
        public operator fun <Dst, K, S> invoke(
            dst: PhantomData<(Dst) -> Unit>,
            keys: K,
            svcs: S,
        ): Builder<Dst, K, S> = Builder<Dst, K, S>(
            dstCtorArg = dst,
            keys = keys,
            svcs = svcs,
        )

        public fun <Dst, K, S> new(): Builder<Dst, K, S> = Builder<Dst, K, S>(dst = PhantomData(), keys = WantsKeyer(), svcs = WantsServiceMaker())
    }
}

public open class WantsKeyer {
    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<WantsKeyer> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "WantsKeyer",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    WantsKeyer()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<WantsKeyer> = TYPE_LAYOUT
    }
}

public open class WantsServiceMaker {
    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<WantsServiceMaker> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "WantsServiceMaker",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    WantsServiceMaker()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<WantsServiceMaker> = TYPE_LAYOUT
    }
}

public object StartHere : Target<StartHere, StartHere, StartHere> {
    public override fun key(dst: StartHere): StartHere {
        error("unreachable")
    }

    public override fun service(dst: StartHere): StartHere {
        error("unreachable")
    }
}

public open class Built<K, S>(
    public var keys: K,
    public var svcs: S,
) : Target<Dst, KK, SS> {
    public override fun key(dst: Dst): KK = (this.keys)(dst)

    public override fun service(dst: Dst): SS = (this.svcs)(dst)

    public companion object
}
