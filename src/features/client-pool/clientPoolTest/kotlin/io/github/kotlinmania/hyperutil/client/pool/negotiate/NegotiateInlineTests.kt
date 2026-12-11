// port-lint: tests client/pool/negotiate.rs
package io.github.kotlinmania.hyperutil.client.pool.negotiate

import io.github.kotlinmania.futuresutil.Future
import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.std.future.pollFn
import io.github.kotlinmania.towerlayer.Layer
import io.github.kotlinmania.towerservice.Service
import io.github.kotlinmania.towertest.assertRequestEq
import io.github.kotlinmania.towertest.mock.pair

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

internal fun <F> layerFn(f: F): LayerFn<F> = LayerFn(f)

public open class LayerFn<F>(
    public var value: F,
) : Layer<S> {
    public var field0: F
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): LayerFn<F> = LayerFn(value)

    public open fun layer(inner: S): Out = (this.value)(inner)

    public companion object
}

public class NegotiateInlineTests {
    @kotlin.test.Test
    public fun notNegotiatedFallsBackToLeft() {
        var (mockSvc, handle) = pair<Unit, String>()
        var negotiate =
            Builder()
                .connect(mockSvc)
                .inspect({ false })
                .fallback(layerFn({ s -> s }))
                .upgrade(layerFn({ s -> s }))
                .build()
        pollFn({ cx -> negotiate.pollReady(cx) }).unwrap()
        val fut = negotiate.call(Unit)
        val nsvc =
            Future.join(fut, run {
                assertRequestEq(handle, Unit).sendResponse("one")
            }).first.expect("call")
        check(nsvc.isFallback())
    }

    @kotlin.test.Test
    public fun negotiatedUsesRight() {
        var (mockSvc, handle) = pair<Unit, String>()
        var negotiate =
            Builder()
                .connect(mockSvc)
                .inspect({ true })
                .fallback(layerFn({ s -> s }))
                .upgrade(layerFn({ s -> s }))
                .build()
        pollFn({ cx -> negotiate.pollReady(cx) }).unwrap()
        val fut = negotiate.call(Unit)
        val nsvc =
            Future.join(fut, run {
                assertRequestEq(handle, Unit).sendResponse("one")
            }).first.expect("call")
        check(nsvc.isUpgraded())
    }
}
