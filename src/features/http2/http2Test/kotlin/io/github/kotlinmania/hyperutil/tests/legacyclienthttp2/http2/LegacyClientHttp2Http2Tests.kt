// port-lint: tests tests/legacy_client_http2.rs
package io.github.kotlinmania.hyperutil.tests.legacyclienthttp2.http2

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.futureschannel.mpsc
import io.github.kotlinmania.futureschannel.mpsc.Sender
import io.github.kotlinmania.futureschannel.mpsc.channel
import io.github.kotlinmania.futuresutil.TryFutureExt
import io.github.kotlinmania.http.request.Request
import io.github.kotlinmania.http.request.builder
import io.github.kotlinmania.httpbodyutil.Empty
import io.github.kotlinmania.httpbodyutil.Full
import io.github.kotlinmania.hyper.Uri
import io.github.kotlinmania.hyper.Version
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.ReadBufCursor
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyper.rt.io.pollFlush
import io.github.kotlinmania.hyper.rt.io.pollRead
import io.github.kotlinmania.hyper.rt.io.pollShutdown
import io.github.kotlinmania.hyper.rt.io.pollWrite
import io.github.kotlinmania.hyper.rt.io.pollWriteVectored
import io.github.kotlinmania.hyper.service.service.pollReady
import io.github.kotlinmania.hyper.service.util.serviceFn
import io.github.kotlinmania.hyperutil.client.legacy.Client
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connected
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connection
import io.github.kotlinmania.hyperutil.client.legacy.connect.HttpConnector
import io.github.kotlinmania.hyperutil.rt.TokioExecutor
import io.github.kotlinmania.hyperutil.rt.TokioIo
import io.github.kotlinmania.prettyenvlogger.tryInit
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.tokio.io.AsyncRead
import io.github.kotlinmania.tokio.io.AsyncWrite
import io.github.kotlinmania.tokio.io.ReadBuf
import io.github.kotlinmania.tokio.net.TcpListener
import io.github.kotlinmania.tokio.net.TcpStream
import io.github.kotlinmania.tokio.runtime.Builder
import io.github.kotlinmania.tokio.runtime.Runtime
import io.github.kotlinmania.towerservice.Service

public typealias Response = DebugStream

public typealias Future = Pin<Future<Result<Response, Error>>>

public fun runtime(): Runtime {
    return Builder.newCurrentThread().enableAll().build().expect("new rt")
}

public open class DebugConnector internal constructor(
    public var http: HttpConnector,
    closesCtorArg: Sender<Unit>,
    public var connects: AtomicUsize,
    public var isProxy: Boolean,
    public var alpnH2: Boolean,
) : Service<Uri> {
    public var closes: Sender<Unit> = closesCtorArg
        internal set

    public open fun clone(): DebugConnector = DebugConnector(http, closes, connects, isProxy, alpnH2)

    public open fun pollReady(cx: Context): Poll<Result<Unit, Error>> {
        // don't forget to check inner service is ready :)
        return this.http.pollReady(cx)
    }

    public override fun call(dst: Uri): Pin<Future> {
        this.connects.fetchAdd(1, Ordering.SeqCst)
        val closes = this.closes.clone()
        val isProxy = this.isProxy
        val isAlpnH2 = this.alpnH2
        return Box.pin(this.http.call(dst).mapOk({ tcp -> DebugStream(tcp = tcp, onDrop = closes, isAlpnH2 = isAlpnH2, isProxy = isProxy) }))
    }

    public companion object {
        public operator fun invoke(
            http: HttpConnector,
            closes: Sender<Unit>,
            connects: AtomicUsize,
            isProxy: Boolean,
            alpnH2: Boolean,
        ): DebugConnector = DebugConnector(
            http = http,
            closesCtorArg = closes,
            connects = connects,
            isProxy = isProxy,
            alpnH2 = alpnH2,
        )

        public fun new(): DebugConnector {
            val http = HttpConnector.new()
            val (tx, _) = channel(10)
            return DebugConnector.withHttpAndCloses(http, tx)
        }

        public fun withHttpAndCloses(http: HttpConnector, closes: Sender<Unit>): DebugConnector {
            return DebugConnector(http = http, closes = closes, connects = AtomicUsize.new(0), isProxy = false, alpnH2 = false)
        }
    }
}

public open class DebugStream internal constructor(
    tcpCtorArg: TokioIo<TcpStream>,
    onDropCtorArg: Sender<Unit>,
    public var isAlpnH2: Boolean,
    public var isProxy: Boolean,
) : Connection,
    Read<DebugStream>,
    Write<DebugStream>,
    AsyncWrite,
    AsyncRead,
    AutoCloseable {
    public var tcp: TokioIo<TcpStream> = tcpCtorArg
        internal set

    public var onDrop: Sender<Unit> = onDropCtorArg
        internal set

    override fun close() {
        this.drop()
    }

    public override fun byRef(): DebugStream = this

    public open fun drop() {
        this.onDrop.trySend(Unit)
    }

    public open fun connected(): Connected {
        val connected = this.tcp.connected().proxy(this.isProxy)
        return if (this.isAlpnH2) {
            connected.negotiatedH2()
        } else {
            connected
        }
    }

    public override fun pollRead(cx: Context, buf: ReadBufCursor): Poll<Result<Unit, Error>> {
        return Pin.new(this.tcp).pollRead(cx, buf)
    }

    public override fun pollWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, Error>> {
        return Pin.new(this.tcp).pollWrite(cx, buf)
    }

    public override fun pollFlush(cx: Context): Poll<Result<Unit, Error>> {
        return Pin.new(this.tcp).pollFlush(cx)
    }

    public override fun pollShutdown(cx: Context): Poll<Result<Unit, Error>> {
        return Pin.new(this.tcp).pollShutdown(cx)
    }

    public override fun isWriteVectored(): Boolean {
        return this.tcp.isWriteVectored()
    }

    public override fun pollWriteVectored(cx: Context, bufs: List<IoSlice>): Poll<Result<Int, Error>> {
        return Pin.new(this.tcp).pollWriteVectored(cx, bufs)
    }

    public open fun pollShutdownAsyncWrite(cx: Context): Poll<Result<Unit, io.github.kotlinmania.tokio.io.Error>> {
        return Pin.new(this.tcp.innerMut()).pollShutdown(cx)
    }

    public open fun pollFlushAsyncWrite(cx: Context): Poll<Result<Unit, io.github.kotlinmania.tokio.io.Error>> {
        return Pin.new(this.tcp.innerMut()).pollFlush(cx)
    }

    public open fun pollWriteAsyncWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, io.github.kotlinmania.tokio.io.Error>> {
        return Pin.new(this.tcp.innerMut()).pollWrite(cx, buf)
    }

    public open fun pollRead(cx: Context, buf: ReadBuf): Poll<io.github.kotlinmania.tokio.io.Result<Unit>> {
        return Pin.new(this.tcp.innerMut()).pollRead(cx, buf)
    }

    public companion object {
        public operator fun invoke(
            tcp: TokioIo<TcpStream>,
            onDrop: Sender<Unit>,
            isAlpnH2: Boolean,
            isProxy: Boolean,
        ): DebugStream = DebugStream(
            tcpCtorArg = tcp,
            onDropCtorArg = onDrop,
            isAlpnH2 = isAlpnH2,
            isProxy = isProxy,
        )
    }
}

public class LegacyClientHttp2Http2Tests {
    @kotlin.test.Test
    public fun alpnH2() {
        tryInit()
        val rt = runtime()
        val listener = rt.blockOn(TcpListener.bind(SocketAddr.from(Pair(listOf(127, 0, 0, 1), 0)))).unwrap()
        val addr = listener.localAddr().unwrap()
        var connector = DebugConnector.new()
        connector.alpnH2 = true
        val connects = connector.connects.clone()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        rt.spawn(run {
            val (stream, _) = listener.accept().expect("accept")
            val stream1 = TokioIo.new(stream)
            io.github.kotlinmania.hyper.server.conn.http2.Builder.new(TokioExecutor.new()).serveConnection(stream1, serviceFn({ req -> run {
                check(req.headers().get("host") == null)
                Result.Ok<Any?, io.github.kotlinmania.hyper.error.Error>(Response.new(Full.from("Hello, world")))
            } })).expect("server")
        })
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
        val res5 = client.request(Request.builder().uri(url).version(Version.HTTP_2).body(Empty.new()).unwrap())
        rt.blockOn(res5).unwrap()
        check(connects.load(Ordering.SeqCst) == 3)
        drop(client)
    }
}
