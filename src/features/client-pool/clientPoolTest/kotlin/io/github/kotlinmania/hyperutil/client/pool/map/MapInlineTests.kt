// port-lint: tests client/pool/map.rs
package io.github.kotlinmania.hyperutil.client.pool.map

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

public class MapInlineTests {
    @kotlin.test.Test
    public fun smoke() {
        var pool =
            Map
                .builder()
                .keys({ "a" })
                .values({ "b" })
                .build()
        pool.service("hello")
    }
}
