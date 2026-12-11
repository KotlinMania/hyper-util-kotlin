// port-lint: tests tests/legacy_client_http1.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.hyperutil.tests.legacyclienthttp1

import io.github.kotlinmania.futureschannel.Oneshot
import io.github.kotlinmania.futureschannel.mpsc
import io.github.kotlinmania.futureschannel.mpsc.Sender
import io.github.kotlinmania.futureschannel.mpsc.channel
import io.github.kotlinmania.futuresutil.Stream
import io.github.kotlinmania.futuresutil.TryFutureExt
import io.github.kotlinmania.futuresutil.future
import io.github.kotlinmania.futuresutil.future.FutureExt
import io.github.kotlinmania.futuresutil.future.join
import io.github.kotlinmania.futuresutil.future.select
import io.github.kotlinmania.futuresutil.stream.StreamExt
import io.github.kotlinmania.httpbodyutil.BodyExt
import io.github.kotlinmania.httpbodyutil.Empty
import io.github.kotlinmania.httpbodyutil.StreamBody
import io.github.kotlinmania.hyper.Request
import io.github.kotlinmania.hyper.StatusCode
import io.github.kotlinmania.hyper.Uri
import io.github.kotlinmania.hyper.body.Bytes
import io.github.kotlinmania.hyper.body.Frame
import io.github.kotlinmania.hyper.rt.io.ReadBufCursor
import io.github.kotlinmania.hyper.rt.io.pollFlush
import io.github.kotlinmania.hyper.rt.io.pollRead
import io.github.kotlinmania.hyper.rt.io.pollShutdown
import io.github.kotlinmania.hyper.rt.io.pollWrite
import io.github.kotlinmania.hyper.rt.io.pollWriteVectored
import io.github.kotlinmania.hyper.service.service.pollReady
import io.github.kotlinmania.hyper.upgrade.on
import io.github.kotlinmania.hyperutil.client.legacy.Client
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connected
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connection
import io.github.kotlinmania.hyperutil.client.legacy.connect.HttpConnector
import io.github.kotlinmania.hyperutil.rt.TokioExecutor
import io.github.kotlinmania.hyperutil.rt.TokioIo
import io.github.kotlinmania.prettyenvlogger.tryInit
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.io.read.Read
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.io.write.Write
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.fromUtf8
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.future.pollFn
import io.github.kotlinmania.rustlang.std.net.TcpListener
import io.github.kotlinmania.rustlang.std.thread.functions.spawn
import io.github.kotlinmania.tokio.io.AsyncRead
import io.github.kotlinmania.tokio.io.AsyncReadExt
import io.github.kotlinmania.tokio.io.AsyncWrite
import io.github.kotlinmania.tokio.io.AsyncWriteExt
import io.github.kotlinmania.tokio.io.ReadBuf
import io.github.kotlinmania.tokio.net.TcpStream
import io.github.kotlinmania.tokio.runtime.Builder
import io.github.kotlinmania.tokio.runtime.Runtime
import io.github.kotlinmania.tokio.time.sleep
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

    public open fun proxy(): DebugConnector {
        val selfMut = this.clone()
        selfMut.isProxy = true
        return selfMut
    }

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
    io.github.kotlinmania.hyper.rt.io.Read<DebugStream>,
    io.github.kotlinmania.hyper.rt.io.Write<DebugStream>,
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

internal fun s(buf: List<UByte>): String {
    return fromUtf8(buf).expect("from_utf8")
}

public class LegacyClientHttp1Tests {
    @kotlin.test.Test
    public fun dropBodyBeforeEofClosesConnection() {
        // https://github.com/hyperium/hyper/issues/1353
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val rt = runtime()
        val (closesTx, closes) = channel<Unit>(10)
        val client = Client.builder(TokioExecutor.new()).build(DebugConnector.withHttpAndCloses(HttpConnector.new(), closesTx))
        val (tx1, rx1) = Oneshot.channel()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            val body = Vec.fromElem(120u.toUByte(), (1024 * 128).toInt(), PrimitiveLayouts.U8)
            sock.append("HTTP/1.1 200 OK\r\nContent-Length: ${body.len()}\r\n\r\n")
            sock.writeAll(body)
            tx1.send(Unit)
        })
        val req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req).mapOk({ res ->
            check(res.status() == StatusCode.OK)
        })
        val rx = rx1
        rt.blockOn(run {
            val (res1, _) = join(res, rx)
            res1.unwrap()
            sleep(Duration.fromSecs(1uL))
        })
        rt.blockOn(closes.intoFuture()).first.expect("closes")
    }

    @kotlin.test.Test
    public fun dropClientClosesIdleConnections() {
        tryInit()
        val server = io.github.kotlinmania.tokio.net.TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        var (closesTx, closes) = channel(10)
        val (tx1, rx1) = Oneshot.channel()
        val t1 = io.github.kotlinmania.tokio.spawn(run {
            var sock = server.accept().unwrap().first
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            val body = UByteArray(64) { 120u.toUByte() }
            val headers = RustAllocString.from("HTTP/1.1 200 OK\r\nContent-Length: ${body.size}\r\n\r\n")
            sock.writeAll(headers.asBytes()).expect("write head")
            sock.writeAll(body).expect("write body")
            tx1.send(Unit)
            // prevent this thread from closing until end of test, so the connection
            // stays open and idle until Client is dropped
            when (val matchVal = sock.read(buf)) {
                is Result.Ok -> {
                    val n = matchVal.okValue()
                    check(n == 0)
                }
                else -> {}
            }
        })
        val client = Client.builder(TokioExecutor.new()).build(DebugConnector.withHttpAndCloses(HttpConnector.new(), closesTx))
        val req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req).mapOk({ res ->
            check(res.status() == StatusCode.OK)
        })
        val rx = rx1
        val (res1, _) = join(res, rx)
        res1.unwrap()
        // not closed yet, just idle
        pollFn({ ctx ->
            check(Pin.new(closes).pollNext(ctx).isPending())
            Poll.Ready(Unit)
        })
        // drop to start the connections closing
        drop(client)
        // and wait a few ticks for the connections to close
        val t = pin(sleep(Duration.fromMillis(100uL)).map({ error("time out") }))
        val close = closes.intoFuture().map({ (opt, _) -> opt.expect("closes") })
        select(t, close)
        t1.unwrap()
    }

    @kotlin.test.Test
    public fun dropResponseFutureClosesInProgressConnection() {
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val (closesTx, closes) = channel(10)
        val (tx1, rx1) = Oneshot.channel()
        val (clientDropTx, clientDropRx) = io.github.kotlinmania.rustlang.std.sync.mpsc.channel<Unit>()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            // we never write a response head
            // simulates a slow server operation
            tx1.send(Unit)
            // prevent this thread from closing until end of test, so the connection
            // stays open and idle until Client is dropped
            clientDropRx.recv()
        })
        val res = run {
            val client = Client.builder(TokioExecutor.new()).build(DebugConnector.withHttpAndCloses(HttpConnector.new(), closesTx))
            val req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
            client.request(req).map({ error("unreachable") })
        }
        select(res, rx1)
        // res now dropped
        val t = pin(sleep(Duration.fromMillis(100uL)).map({ error("time out") }))
        val close = closes.intoFuture().map({ (opt, _) -> opt.expect("closes") })
        select(t, close)
    }

    @kotlin.test.Test
    public fun dropResponseBodyClosesInProgressConnection() {
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val (closesTx, closes) = channel(10)
        val (tx1, rx1) = Oneshot.channel()
        val (clientDropTx, clientDropRx) = io.github.kotlinmania.rustlang.std.sync.mpsc.channel<Unit>()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.append("HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n")
            tx1.send(Unit)
            // prevent this thread from closing until end of test, so the connection
            // stays open and idle until Client is dropped
            clientDropRx.recv()
        })
        val rx = rx1
        val res = run {
            val client = Client.builder(TokioExecutor.new()).build(DebugConnector.withHttpAndCloses(HttpConnector.new(), closesTx))
            val req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
            // notably, haven't read body yet
            client.request(req)
        }
        val (res1, _) = join(res, rx)
        // drop the body
        res1.unwrap()
        // and wait a few ticks to see the connection drop
        val t = pin(sleep(Duration.fromMillis(100uL)).map({ error("time out") }))
        val close = closes.intoFuture().map({ (opt, _) -> opt.expect("closes") })
        select(t, close)
    }

    @kotlin.test.Test
    public fun noKeepAliveClosesConnection() {
        // https://github.com/hyperium/hyper/issues/1383
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val (closesTx, closes) = channel(10)
        val (tx1, rx1) = Oneshot.channel()
        val (tx2, rx2) = io.github.kotlinmania.rustlang.std.sync.mpsc.channel<Unit>()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.write("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).unwrap()
            tx1.send(Unit)
            // prevent this thread from closing until end of test, so the connection
            // stays open and idle until Client is dropped
            rx2.recv()
        })
        val client = Client.builder(TokioExecutor.new()).poolMaxIdlePerHost(0).build(DebugConnector.withHttpAndCloses(HttpConnector.new(), closesTx))
        val req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req).mapOk({ res ->
            check(res.status() == StatusCode.OK)
        })
        val rx = rx1
        val (res1, _) = join(res, rx)
        res1.unwrap()
        val t = pin(sleep(Duration.fromMillis(100uL)).map({ error("time out") }))
        val close = closes.intoFuture().map({ (opt, _) -> opt.expect("closes") })
        select(close, t)
    }

    @kotlin.test.Test
    public fun socketDisconnectClosesIdleConn() {
        // notably when keep-alive is enabled
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val (closesTx, closes) = channel(10)
        val (tx1, rx1) = Oneshot.channel()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).unwrap()
            tx1.send(Unit)
        })
        val client = Client.builder(TokioExecutor.new()).build(DebugConnector.withHttpAndCloses(HttpConnector.new(), closesTx))
        val req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req).mapOk({ res ->
            check(res.status() == StatusCode.OK)
        })
        val rx = rx1
        val (res1, _) = join(res, rx)
        res1.unwrap()
        val t = pin(sleep(Duration.fromMillis(100uL)).map({ error("time out") }))
        val close = closes.intoFuture().map({ (opt, _) -> opt.expect("closes") })
        select(t, close)
    }

    @kotlin.test.Test
    public fun connectCallIsLazy() {
        // We especially don't want connects() triggered if there's
        // idle connections that the Checkout would have found
        tryInit()
        val rt = runtime()
        val connector = DebugConnector.new()
        val connects = connector.connects.clone()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        check(connects.load(Ordering.Relaxed) == 0)
        val req = Request.builder().uri("http://hyper.local/a").body(Empty.new()).unwrap()
        val fut = client.request(req)
        // internal Connect.connect should have been lazy, and not
        // triggered an actual connect yet.
        check(connects.load(Ordering.Relaxed) == 0)
    }

    @kotlin.test.Test
    public fun clientKeepAlive0() {
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val rt = runtime()
        val connector = DebugConnector.new()
        val connects = connector.connects.clone()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        val (tx1, rx1) = Oneshot.channel()
        val (tx2, rx2) = Oneshot.channel()
        spawn({
            var sock = server.accept().unwrap().first
            // drop(server);
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 1")
            tx1.send(Unit)
            val n2 = sock.read(buf).expect("read 2")
            check(n2 != 0)
            val secondGet = "GET /b HTTP/1.1\r\n"
            check(s(buf[0 until secondGet.length]) == secondGet)
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 2")
            tx2.send(Unit)
        })
        check(connects.load(Ordering.SeqCst) == 0)
        val rx = rx1
        val req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req)
        rt.blockOn(join(res, rx).map({ r -> r.first })).unwrap()
        check(connects.load(Ordering.SeqCst) == 1)
        // sleep real quick to let the threadpool put connection in ready
        // state and back into client pool
        io.github.kotlinmania.rustlang.std.thread.functions.sleep(Duration.fromMillis(50uL))
        val rx3 = rx2
        val req1 = Request.builder().uri((RustAllocString.from("http://$addr/b")).asStr()).body(Empty.new()).unwrap()
        val res1 = client.request(req1)
        rt.blockOn(join(res1, rx3).map({ r -> r.first })).unwrap()
        check(connects.load(Ordering.SeqCst) == 1)
        drop(client)
    }

    @kotlin.test.Test
    public fun clientKeepAliveExtraBody() {
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val rt = runtime()
        val connector = DebugConnector.new()
        val connects = connector.connects.clone()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        val (tx1, rx1) = Oneshot.channel()
        val (tx2, rx2) = Oneshot.channel()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 5\r\n\r\nhello".encodeToByteArray()).expect("write 1")
            // the body "hello", while ignored because its a HEAD request, should mean the connection
            // cannot be put back in the pool
            tx1.send(Unit)
            var sock2 = server.accept().unwrap().first
            val n2 = sock2.read(buf).expect("read 2")
            check(n2 != 0)
            val secondGet = "GET /b HTTP/1.1\r\n"
            check(s(buf[0 until secondGet.length]) == secondGet)
            sock2.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 2")
            tx2.send(Unit)
        })
        check(connects.load(Ordering.Relaxed) == 0)
        val rx = rx1
        val req = Request.builder().method("HEAD").uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req)
        rt.blockOn(join(res, rx).map({ r -> r.first })).unwrap()
        check(connects.load(Ordering.Relaxed) == 1)
        val rx3 = rx2
        val req1 = Request.builder().uri((RustAllocString.from("http://$addr/b")).asStr()).body(Empty.new()).unwrap()
        val res1 = client.request(req1)
        rt.blockOn(join(res1, rx3).map({ r -> r.first })).unwrap()
        check(connects.load(Ordering.Relaxed) == 2)
    }

    @kotlin.test.Test
    public fun clientKeepAliveWhenResponseBeforeRequestBodyEnds() {
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        var (closesTx, closes) = channel<Unit>(10)
        val connector = DebugConnector.withHttpAndCloses(HttpConnector.new(), closesTx)
        val connects = connector.connects.clone()
        val client = Client.builder(TokioExecutor.new()).build(connector.clone())
        val (tx1, rx1) = Oneshot.channel()
        val (tx2, rx2) = Oneshot.channel()
        val (tx3, rx3) = io.github.kotlinmania.rustlang.std.sync.mpsc.channel<Unit>()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 1")
            // after writing the response, THEN stream the body
            tx1.send(Unit)
            sock.read(buf).expect("read 2")
            tx2.send(Unit)
            // prevent this thread from closing until end of test, so the connection
            // stays open and idle until Client is dropped
            rx3.recv()
        })
        check(connects.load(Ordering.Relaxed) == 0)
        val delayedBody = rx1
            .then({ Box.pin(sleep(Duration.fromMillis(200uL))) }).map({ Result.Ok<Any?, Unit>(Frame.data("hello a".encodeToByteArray())) }).mapErr({
                return error("rx1")
            })
            .intoStream()
        val req = Request.builder().method("POST").uri((RustAllocString.from("http://$addr/a")).asStr()).body(StreamBody.new(delayedBody)).unwrap()
        val res = client.request(req).mapOk({ res ->
            check(res.status() == StatusCode.OK)
        })
        join(res, rx2).first.unwrap()
        pollFn({ ctx ->
            check(Pin.new(closes).pollNext(ctx).isPending())
            Poll.Ready(Unit)
        })
        check(connects.load(Ordering.Relaxed) == 1)
        drop(client)
        val t = pin(sleep(Duration.fromMillis(100uL)).map({ error("time out") }))
        val close = closes.intoFuture().map({ (opt, _) -> opt.expect("closes") })
        select(t, close)
    }

    @kotlin.test.Test
    public fun clientKeepAliveEagerWhenChunked() {
        // If a response body has been read to completion, with completion
        // determined by some other factor, like decompression, and thus
        // it is in't polled a final time to clear the final 0-len chunk,
        // try to eagerly clear it so the connection can still be used.
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val connector = DebugConnector.new()
        val connects = connector.connects.clone()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        val (tx1, rx1) = Oneshot.channel()
        val (tx2, rx2) = Oneshot.channel()
        spawn({
            var sock = server.accept().unwrap().first
            // drop(server);
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.writeAll("HTTP/1.1 200 OK\r\ntransfer-encoding: chunked\r\n\r\n5\r\nhello\r\n0\r\n\r\n".encodeToByteArray()).expect("write 1")
            tx1.send(Unit)
            val n2 = sock.read(buf).expect("read 2")
            check(n2 != 0)
            val secondGet = "GET /b HTTP/1.1\r\n"
            check(s(buf[0 until secondGet.length]) == secondGet)
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 2")
            tx2.send(Unit)
        })
        check(connects.load(Ordering.SeqCst) == 0)
        val rx = rx1
        val req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        val fut = client.request(req)
        val resp = join(fut, rx).map({ r -> r.first }).unwrap()
        check(connects.load(Ordering.SeqCst) == 1)
        check(resp.status() == 200)
        check(resp.headers()["transfer-encoding"] == "chunked")
        // Read the "hello" chunk...
        val chunk = resp.collect().unwrap().toBytes()
        check(chunk == "hello")
        // sleep real quick to let the threadpool put connection in ready
        // state and back into client pool
        sleep(Duration.fromMillis(50uL))
        val rx3 = rx2
        val req1 = Request.builder().uri((RustAllocString.from("http://$addr/b")).asStr()).body(Empty.new()).unwrap()
        val fut1 = client.request(req1)
        join(fut1, rx3).map({ r -> r.first }).unwrap()
        check(connects.load(Ordering.SeqCst) == 1)
        drop(client)
    }

    @kotlin.test.Test
    public fun connectProxySendsAbsoluteUri() {
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val rt = runtime()
        val connector = DebugConnector.new().proxy()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        val (tx1, rx1) = Oneshot.channel()
        spawn({
            var sock = server.accept().unwrap().first
            // drop(server);
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            val n = sock.read(buf).expect("read 1")
            val expected = RustAllocString.from("GET http://$addr/foo/bar HTTP/1.1\r\nhost: $addr\r\n\r\n")
            check(s(buf[0 until n]) == expected)
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 1")
            tx1.send(Unit)
        })
        val rx = rx1
        val req = Request.builder().uri((RustAllocString.from("http://$addr/foo/bar")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req)
        rt.blockOn(join(res, rx).map({ r -> r.first })).unwrap()
    }

    @kotlin.test.Test
    public fun connectProxyHttpConnectSendsAuthorityForm() {
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val rt = runtime()
        val connector = DebugConnector.new().proxy()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        val (tx1, rx1) = Oneshot.channel()
        spawn({
            var sock = server.accept().unwrap().first
            // drop(server);
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            val n = sock.read(buf).expect("read 1")
            val expected = RustAllocString.from("CONNECT $addr HTTP/1.1\r\nhost: $addr\r\n\r\n")
            check(s(buf[0 until n]) == expected)
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 1")
            tx1.send(Unit)
        })
        val rx = rx1
        val req = Request.builder().method("CONNECT").uri((RustAllocString.from("http://$addr/useless/path")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req)
        rt.blockOn(join(res, rx).map({ r -> r.first })).unwrap()
    }

    @kotlin.test.Test
    public fun clientUpgrade() {
        tryInit()
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val rt = runtime()
        val connector = DebugConnector.new()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        val (tx1, rx1) = Oneshot.channel()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.writeAll("HTTP/1.1 101 Switching Protocols\r\nUpgrade: foobar\r\n\r\nfoobar=ready".encodeToByteArray()).unwrap()
            tx1.send(Unit)
            val n = sock.read(buf).expect("read 2")
            check(buf[0 until n] == "foo=bar".encodeToByteArray())
            sock.writeAll("bar=foo".encodeToByteArray()).expect("write 2")
        })
        val rx = rx1
        val req = Request.builder().method("GET").uri((RustAllocString.from("http://$addr/up")).asStr()).body(Empty.new()).unwrap()
        val res = client.request(req)
        val res1 = rt.blockOn(join(res, rx).map({ r -> r.first })).unwrap()
        check(res1.status() == 101)
        val upgraded = rt.blockOn(on(res1)).expect("on_upgrade")
        val parts = upgraded.downcast<DebugStream>().unwrap()
        check(s(parts.readBuf) == "foobar=ready")
        var io = parts.io
        rt.blockOn(io.writeAll("foo=bar".encodeToByteArray())).unwrap()
        val vec = Vec.new()
        rt.blockOn(io.readToEnd(vec)).unwrap()
        check(vec == "bar=foo".encodeToByteArray())
    }

    @kotlin.test.Test
    public fun captureConnectionOnClient() {
        tryInit()
        val rt = runtime()
        val connector = DebugConnector.new()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        spawn({
            var sock = server.accept().unwrap().first
            sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
            sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
            val buf = MutableList(4096) { 0 }
            sock.read(buf).expect("read 1")
            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 1")
        })
        var req = Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        val capturedConn = captureConnection(req)
        rt.blockOn(client.request(req)).expect("200 OK")
        check(capturedConn.connectionMetadata() != null)
    }

    @kotlin.test.Test
    public fun connectionPoisoning() {
        tryInit()
        val rt = runtime()
        val connector = DebugConnector.new()
        val client = Client.builder(TokioExecutor.new()).build(connector)
        val server = TcpListener.bind("127.0.0.1:0").unwrap()
        val addr = server.localAddr().unwrap()
        val numConns: AtomicUsize = AtomicUsize.default()
        val numRequests: AtomicUsize = AtomicUsize.default()
        val numRequestsTracker = numRequests.clone()
        val numConnsTracker = numConns.clone()
        spawn({
            while (true) {
                var sock = server.accept().unwrap().first
                numConnsTracker.fetchAdd(1, Ordering.Relaxed)
                val numRequestsTracker1 = numRequestsTracker.clone()
                spawn({
                    sock.setReadTimeout(Duration.fromSecs(5uL)).unwrap()
                    sock.setWriteTimeout(Duration.fromSecs(5uL)).unwrap()
                    val buf = MutableList(4096) { 0 }
                    while (true) {
                        if (sock.read(buf).expect("read 1") > 0) {
                            numRequestsTracker1.fetchAdd(1, Ordering.Relaxed)
                            sock.writeAll("HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()).expect("write 1")
                        }
                    }
                })
            }
        })
        val makeRequest = {
            Request.builder().uri((RustAllocString.from("http://$addr/a")).asStr()).body(Empty.new()).unwrap()
        }
        var req = makeRequest()
        val capturedConn = captureConnection(req)
        rt.blockOn(client.request(req)).expect("200 OK")
        check(numConns.load(Ordering.SeqCst) == 1)
        check(numRequests.load(Ordering.SeqCst) == 1)
        rt.blockOn(client.request(makeRequest())).expect("200 OK")
        rt.blockOn(client.request(makeRequest())).expect("200 OK")
        // Before poisoning the connection is reused
        check(numConns.load(Ordering.SeqCst) == 1)
        check(numRequests.load(Ordering.SeqCst) == 3)
        capturedConn.connectionMetadata().asRef().unwrap().poison()
        rt.blockOn(client.request(makeRequest())).expect("200 OK")
        // After poisoning, a new connection is established
        check(numConns.load(Ordering.SeqCst) == 2)
        check(numRequests.load(Ordering.SeqCst) == 4)
        rt.blockOn(client.request(makeRequest())).expect("200 OK")
        // another request can still reuse:
        check(numConns.load(Ordering.SeqCst) == 2)
        check(numRequests.load(Ordering.SeqCst) == 5)
    }
}
