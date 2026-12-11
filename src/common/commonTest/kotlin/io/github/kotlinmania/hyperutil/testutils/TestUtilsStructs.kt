package io.github.kotlinmania.hyperutil.testutils

import io.github.kotlinmania.futureschannel.mpsc.Sender
import io.github.kotlinmania.futureschannel.mpsc.channel
import io.github.kotlinmania.hyper.Uri
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.ReadBufCursor
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyper.rt.io.pollFlush
import io.github.kotlinmania.hyper.rt.io.pollRead
import io.github.kotlinmania.hyper.rt.io.pollShutdown
import io.github.kotlinmania.hyper.rt.io.pollWrite
import io.github.kotlinmania.hyper.rt.io.pollWriteVectored
import io.github.kotlinmania.hyper.service.service.pollReady
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connected
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connection
import io.github.kotlinmania.hyperutil.client.legacy.connect.HttpConnector
import io.github.kotlinmania.hyperutil.rt.TokioIo
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicUsize
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.fetchAdd
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.tokio.io.AsyncRead
import io.github.kotlinmania.tokio.io.AsyncWrite
import io.github.kotlinmania.tokio.io.ReadBuf
import io.github.kotlinmania.tokio.net.TcpStream
import io.github.kotlinmania.towerservice.Service

public typealias Response = DebugStream

public typealias Future = Pin<Future<Result<Response, Error>>>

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

        public fun withHttpAndCloses(http: HttpConnector, closes: Sender<Unit>): DebugConnector = DebugConnector(http = http, closes = closes, connects = AtomicUsize.new(0), isProxy = false, alpnH2 = false)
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

    public override fun pollRead(cx: Context, buf: ReadBufCursor): Poll<Result<Unit, Error>> = Pin.new(this.tcp).pollRead(cx, buf)

    public override fun pollWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, Error>> = Pin.new(this.tcp).pollWrite(cx, buf)

    public override fun pollFlush(cx: Context): Poll<Result<Unit, Error>> = Pin.new(this.tcp).pollFlush(cx)

    public override fun pollShutdown(cx: Context): Poll<Result<Unit, Error>> = Pin.new(this.tcp).pollShutdown(cx)

    public override fun isWriteVectored(): Boolean = this.tcp.isWriteVectored()

    public override fun pollWriteVectored(cx: Context, bufs: List<IoSlice>): Poll<Result<Int, Error>> = Pin.new(this.tcp).pollWriteVectored(cx, bufs)

    public open fun pollShutdownAsyncWrite(cx: Context): Poll<Result<Unit, io.github.kotlinmania.tokio.io.Error>> = Pin.new(this.tcp.innerMut()).pollShutdown(cx)

    public open fun pollFlushAsyncWrite(cx: Context): Poll<Result<Unit, io.github.kotlinmania.tokio.io.Error>> = Pin.new(this.tcp.innerMut()).pollFlush(cx)

    public open fun pollWriteAsyncWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, io.github.kotlinmania.tokio.io.Error>> = Pin.new(this.tcp.innerMut()).pollWrite(cx, buf)

    public open fun pollRead(cx: Context, buf: ReadBuf): Poll<io.github.kotlinmania.tokio.io.Result<Unit>> = Pin.new(this.tcp.innerMut()).pollRead(cx, buf)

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
