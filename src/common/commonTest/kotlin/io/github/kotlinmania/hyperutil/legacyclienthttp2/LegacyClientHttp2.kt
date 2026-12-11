// port-lint: tests tests/legacy_client_http2.rs
package io.github.kotlinmania.hyperutil.legacyclienthttp2

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.futuresutil.Future
import io.github.kotlinmania.http.header.name.SEC_WEBSOCKET_VERSION
import io.github.kotlinmania.http.header.value.HeaderValue
import io.github.kotlinmania.http.method.Method
import io.github.kotlinmania.http.request.Request
import io.github.kotlinmania.http.request.builder
import io.github.kotlinmania.http.response.Response
import io.github.kotlinmania.http.status.StatusCode
import io.github.kotlinmania.http.version.Version
import io.github.kotlinmania.httpbodyutil.Empty
import io.github.kotlinmania.httpbodyutil.Full
import io.github.kotlinmania.hyper.Uri
import io.github.kotlinmania.hyper.error.Error
import io.github.kotlinmania.hyper.ext.Protocol
import io.github.kotlinmania.hyper.server.conn.http2.Builder
import io.github.kotlinmania.hyper.service.util.serviceFn
import io.github.kotlinmania.hyper.upgrade.on
import io.github.kotlinmania.hyperutil.client.legacy.Client
import io.github.kotlinmania.hyperutil.legacyclienthttp2.testutils.DebugConnector
import io.github.kotlinmania.hyperutil.legacyclienthttp2.testutils.runtime
import io.github.kotlinmania.hyperutil.rt.TokioExecutor
import io.github.kotlinmania.hyperutil.rt.TokioIo
import io.github.kotlinmania.prettyenvlogger.tryInit
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.tokio.io.AsyncReadExt
import io.github.kotlinmania.tokio.io.AsyncWriteExt
import io.github.kotlinmania.tokio.net.TcpListener
import io.github.kotlinmania.tokio.spawn

public class LegacyClientHttp2Tests {
    @kotlin.test.Test
    public fun clientHttp2Upgrade() {
        tryInit()
        val rt = runtime()
        val server = rt.blockOn(TcpListener.bind(SocketAddr.from(Pair(listOf(127, 0, 0, 1), 0)))).unwrap()
        val addr = server.localAddr().unwrap()
        val connector = DebugConnector.new()
        connector.alpnH2 = true
        val client = Client.builder(TokioExecutor.new()).build(connector)
        rt.spawn(
            run {
                val (stream, _) = server.accept().expect("accept")
                val stream1 = TokioIo.new(stream)
                val builder = server.conn.auto.Builder.new(TokioExecutor.new())
                // IMPORTANT: This is required to advertise our support for HTTP/2 websockets to the client.
                builder.http2().enableConnectProtocol()
                builder.serveConnectionWithUpgrades(stream1, serviceFn({ req -> run {
                    check(req.headers().get("host") == null)
                    check(req.version() == Version.HTTP_2)
                    check(req.headers().get(SEC_WEBSOCKET_VERSION) == HeaderValue.fromStatic("13"))
                    check(req.extensions().get<Protocol>() == Protocol.fromStatic("websocket"))
                    val onUpgrade = on(req)
                    spawn(run {
                        val upgraded = onUpgrade.unwrap()
                        val io = TokioIo.new(upgraded)
                        val vec = Vec.new()
                        io.readBuf(vec).unwrap()
                        check(vec == "foo=bar".encodeToByteArray())
                        io.writeAll("bar=foo".encodeToByteArray()).unwrap()
                    })
                    Result.Ok<Any?, Error>(Response.new(Empty.new()))
                } })).expect("server")
            },
        )
        val req =
            Request
                .builder()
                .method(Method.CONNECT)
                .uri((RustAllocString.from("http://$addr/up")).asStr())
                .header(SEC_WEBSOCKET_VERSION, "13")
                .version(Version.HTTP_2)
                .extension(Protocol.fromStatic("websocket"))
                .body(Empty.new())
                .unwrap()
        val res = client.request(req)
        val res1 = rt.blockOn(res).unwrap()
        check(res1.status() == StatusCode.OK)
        check(res1.version() == Version.HTTP_2)
        val upgraded = rt.blockOn(on(res1)).expect("on_upgrade")
        val io = rt.TokioIo.new(upgraded)
        rt.blockOn(io.writeAll("foo=bar".encodeToByteArray())).unwrap()
        val vec = Vec.new()
        rt.blockOn(io.readToEnd(vec)).unwrap()
        check(vec == "bar=foo".encodeToByteArray())
    }

    @kotlin.test.Test
    public fun alpnH2() {
        tryInit()
        val rt = runtime()
        val listener = rt.blockOn(TcpListener.bind(SocketAddr.from(Pair(listOf(127, 0, 0, 1), 0)))).unwrap()
        val addr = listener.localAddr().unwrap()
        val connector = DebugConnector.new()
        connector.alpnH2 = true
        val connects = connector.connects.clone()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        rt.spawn(
            run {
                val (stream, _) = listener.accept().expect("accept")
                val stream1 = rt.TokioIo.new(stream)
                Builder.new(TokioExecutor.new()).serveConnection(stream1, serviceFn({ req -> run {
                    check(req.headers().get("host") == null)
                    Result.Ok<Any?, Error>(Response.new(Full.from("Hello, world")))
                } })).expect("server")
            },
        )
        check(connects.load(Ordering.SeqCst) == 0)
        val url = Uri.fromStr((RustAllocString.from("http://$addr/a")).asStr()).unwrap()
        val res1 = client.get(url.clone())
        val res2 = client.get(url.clone())
        val res3 = client.get(url.clone())
        rt.blockOn(Future.tryJoin3(res1, res2, res3)).unwrap()
        // Since the client doesn't know it can ALPN at first, it will have
        // started 3 connections. But, the server above will only handle 1,
        // so the unwrapped responses futures show it still worked.
        check(connects.load(Ordering.SeqCst) == 3)
        val res4 = client.get(url.clone())
        rt.blockOn(res4).unwrap()
        // HTTP/2 request allowed
        val res5 =
            client.request(
                Request
                    .builder()
                    .uri(url)
                    .version(io.github.kotlinmania.hyper.Version.HTTP_2)
                    .body(Empty.new())
                    .unwrap(),
            )
        rt.blockOn(res5).unwrap()
        check(connects.load(Ordering.SeqCst) == 3)
        drop(client)
    }
}
