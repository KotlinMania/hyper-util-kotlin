// port-lint: source client/legacy/client.rs
package io.github.kotlinmania.hyperutil.client.legacy.client

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.futuresutil.future
import io.github.kotlinmania.futuresutil.future.Either
import io.github.kotlinmania.futuresutil.future.FutureExt
import io.github.kotlinmania.futuresutil.future.TryFutureExt
import io.github.kotlinmania.futuresutil.future.err
import io.github.kotlinmania.futuresutil.future.select
import io.github.kotlinmania.http.uri.Parts
import io.github.kotlinmania.http.uri.authority.Authority
import io.github.kotlinmania.http.uri.port.Port
import io.github.kotlinmania.http.uri.scheme.Scheme
import io.github.kotlinmania.hyper.Method
import io.github.kotlinmania.hyper.Request
import io.github.kotlinmania.hyper.Uri
import io.github.kotlinmania.hyper.Version
import io.github.kotlinmania.hyper.body.Body
import io.github.kotlinmania.hyper.body.incoming.Incoming
import io.github.kotlinmania.hyper.header.HOST
import io.github.kotlinmania.hyper.header.HeaderValue
import io.github.kotlinmania.hyper.rt.Executor
import io.github.kotlinmania.hyper.rt.timer.Timer
import io.github.kotlinmania.hyper.service.util.Response
import io.github.kotlinmania.hyperutil.client.legacy.connect.Alpn
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connect
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connected
import io.github.kotlinmania.hyperutil.client.legacy.connect.Internal
import io.github.kotlinmania.hyperutil.client.legacy.connect.capture.CaptureConnectionExtension
import io.github.kotlinmania.hyperutil.client.legacy.exec.Exec
import io.github.kotlinmania.hyperutil.client.legacy.exec.execute
import io.github.kotlinmania.hyperutil.client.legacy.lazy.hyperLazy
import io.github.kotlinmania.hyperutil.client.legacy.lazy.started
import io.github.kotlinmania.hyperutil.client.legacy.pool.Pool
import io.github.kotlinmania.hyperutil.client.legacy.pool.Poolable
import io.github.kotlinmania.hyperutil.client.legacy.pool.Pooled
import io.github.kotlinmania.hyperutil.client.legacy.pool.Reservation
import io.github.kotlinmania.hyperutil.client.legacy.pool.Ver
import io.github.kotlinmania.hyperutil.client.legacy.pool.checkout
import io.github.kotlinmania.hyperutil.client.legacy.pool.connecting
import io.github.kotlinmania.hyperutil.client.legacy.pool.pooled
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.fmt.DebugStruct
import io.github.kotlinmania.rustlang.core.fmt.DebugTuple
import io.github.kotlinmania.rustlang.core.future.future.Future
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.mem.take
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.getMut
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.future.pollFn
import io.github.kotlinmania.syncwrapper.SyncWrapper
import io.github.kotlinmania.tracing.debug
import io.github.kotlinmania.tracing.trace
import io.github.kotlinmania.tracing.warn
import io.github.kotlinmania.hyper.client.dispatch.TrySendError as ConnTrySendError
import io.github.kotlinmania.hyperutil.client.legacy.lazy.Started as Lazy
import io.github.kotlinmania.rustlang.core.error.Error as StdError

// The legacy HTTP Client from 0.14.x
//
// This `Client` will eventually be deconstructed into more composable parts.
// For now, to enable people to use hyper 1.0 quicker, this `Client` exists
// in much the same way it did in hyper 0.14.

public typealias BoxSendFuture = Pin<Future<Unit>>

/**
 * A Client to make outgoing HTTP requests.
 *
 * `Client` is cheap to clone and cloning is the recommended way to share a `Client`. The
 * underlying connection pool will be reused.
 */
public open class Client<C, B> internal constructor(
    public var config: Config,
    public var connector: C,
    public var exec: Exec,
    poolCtorArg: Pool<PoolClient<B>, PoolKey>,
) {
    public var pool: Pool<PoolClient<B>, PoolKey> = poolCtorArg
        internal set

    public open fun clone(): Client<C, B> = Client(config = this.config, exec = this.exec.clone(), connector = this.connector.clone(), pool = this.pool.clone())

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            DebugStruct(f, "Client").finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public companion object {
        public operator fun <C, B> invoke(
            config: Config,
            connector: C,
            exec: Exec,
            pool: Pool<PoolClient<B>, PoolKey>,
        ): Client<C, B> = Client<C, B>(
            config = config,
            connector = connector,
            exec = exec,
            poolCtorArg = pool,
        )
    }
}

public open class Config(
    public var retryCanceledRequests: Boolean,
    public var setHost: Boolean,
    public var ver: Ver,
) {
    public open fun clone(): Config = Config(retryCanceledRequests, setHost, ver)

    override fun toString(): String = "Config(retryCanceledRequests=$retryCanceledRequests, setHost=$setHost, ver=$ver)"

    public companion object
}

/**
 * Client errors
 */
public open class Error(
    public var kind: ErrorKind,
    internal var source: StdError?,
    internal var connectInfo: Connected?,
) : StdError {
    // ==== impl Error ====
    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> {
        val f1 = DebugTuple(f, "hyper_util::client::legacy::Error")
        f1.field(this.kind)
        when (val matchVal = this.source) {
            null -> {}
            else -> {
                val cause = matchVal
                f1.field(cause)
            }
        }
        return run {
            f1.finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }
    }

    public open fun fmtDisplay(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("client error (${this.kind})")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public open fun source(): StdError? = this.source?.let({ e -> ((e as Any?) as StdError) })

    /**
     * Returns true if this was an error from `Connect`.
     */
    public open fun isConnect(): Boolean =
        when (this.kind) {
            ErrorKind.Connect -> true
            else -> false
        }

    /**
     * Returns the info of the client connection on which this error occurred.
     */
    public open fun connectInfo(): Connected? = this.connectInfo

    public open fun withConnectInfo(connectInfo: Connected): Error = this.let { structBase0 -> Error(kind = structBase0.kind, source = structBase0.source, connectInfo = connectInfo) }

    public open fun isCanceled(): Boolean =
        when (this.kind) {
            ErrorKind.Canceled -> true
            else -> false
        }

    override fun toString(): String = StringBuilder().also { this.fmt(it) }.toString()

    public companion object {
        public fun tx(src: io.github.kotlinmania.hyper.error.Error): Error = Error(kind = ErrorKind.SendRequest, source = src.into(), connectInfo = null)
    }
}

public sealed class ErrorKind {
    public data object Canceled : ErrorKind()
    public data object Connect : ErrorKind()
    public data object UserUnsupportedRequestMethod : ErrorKind()
    public data object UserUnsupportedVersion : ErrorKind()
    public data object UserAbsoluteUriRequired : ErrorKind()
    public data object SendRequest : ErrorKind()

    private fun kmDiscriminant(): Int =
        when (this) {
            Canceled -> 0
            Connect -> 1
            UserUnsupportedRequestMethod -> 2
            UserUnsupportedVersion -> 3
            UserAbsoluteUriRequired -> 4
            SendRequest -> 5
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()
}

// We might change this... :shrug:
public typealias PoolKey = Pair<Scheme, Authority>

public sealed class TrySendError<B> {
    public data class Retryable<B>(
        public var error: Error,
        public var req: Request<B>,
        public var connectionReused: Boolean,
    ) : TrySendError<B>()
    public data class Nope<B>(
        public var value: Error,
    ) : TrySendError<B>()
}

/**
 * A `Future` that will resolve to an HTTP Response.
 *
 * This is returned by `Client.request` (and `Client.get`).
 */
public open class ResponseFuture internal constructor(
    innerCtorArg: SyncWrapper<Pin<Future<Result<Response<Incoming>, Error>>>>,
) : Future<Result<Response<Incoming>, Error>> {
    public var inner: SyncWrapper<Pin<Future<Result<Response<Incoming>, Error>>>> = innerCtorArg
        internal set

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            f.append("Future<Response>")
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public open fun poll(cx: Context): Poll<Result<Response<Incoming>, Error>> = this.inner.getMut().poll(cx)

    public companion object {
        public operator fun invoke(
            inner: SyncWrapper<Pin<Future<Result<Response<Incoming>, Error>>>>,
        ): ResponseFuture = ResponseFuture(
            innerCtorArg = inner,
        )

        // ===== impl ResponseFuture =====
        public fun <F> new(value: F): ResponseFuture where F : Future<Result<Response<Incoming>, Error>> = ResponseFuture(inner = SyncWrapper.new(Box.pin(value)))

        public fun errorVersion(ver: Version): ResponseFuture {
            warn("Request has unsupported version \"{:?}\"", ver)
            return ResponseFuture.new(Box.pin(err(Error(kind = ErrorKind.UserUnsupportedVersion, source = null, connectInfo = null))))
        }
    }
}

// ===== impl Client =====

/**
 * Create a builder to configure a new `Client`.
 *
 * # Example
 *
 * ```kotlin
 * import hyperutil.client.legacy.Client
 * import hyperutil.rt.TokioExecutor
 * import hyperutil.rt.TokioTimer
 * import io.github.kotlinmania.rustlang.core.time.Duration
 *
 * val client = Client.builder(TokioExecutor.new()).poolTimer(TokioTimer.new()).poolIdleTimeout(Duration.fromSecs(30)).http2Only(true).buildHttp()
 * ```
 */
public fun <E> Client.Companion.builder(executor: E): Builder where E : Executor<BoxSendFuture> = Builder.new(executor)

/**
 * Send a `GET` request to the supplied `Uri`.
 *
 * # Note
 *
 * This requires that the `Body` type have a `Default` implementation.
 * It *should* return an "empty" version of itself, such that
 * `Body.isEndStream` is `true`.
 *
 * # Example
 *
 * ```kotlin
 * import bytes.Bytes
 * import httpbodyutil.Full
 * import hyper.Uri
 * import hyperutil.client.legacy.Client
 * import hyperutil.rt.TokioExecutor
 *
 * val client = Client.builder(TokioExecutor.new()).buildHttp()
 * val future = client.get(Uri.fromStatic("http://httpbin.org/ip"))
 * ```
 */
public fun <C, B> Client<C, B>.get(uri: Uri, connectCFn: (C, Internal, Uri) -> Future, defaultBFn: () -> B): ResponseFuture where B : Body {
    val body = defaultBFn()
    if (!body.isEndStream()) {
        warn("default Body used for get() does not return true for is_end_stream")
    }
    val req = Request.new(body)
    req.uriMut() = uri
    return this.request(req, connectCFn)
}

/**
 * Send a constructed `Request` using this `Client`.
 *
 * # Example
 *
 * ```kotlin
 * import bytes.Bytes
 * import httpbodyutil.Full
 * import hyper.Method
 * import hyper.Request
 * import hyperutil.client.legacy.Client
 * import hyperutil.rt.TokioExecutor
 *
 * val client = Client.builder(TokioExecutor.new()).buildHttp()
 * val req: Request<Full<Bytes>> = Request.builder().method(Method.POST).uri("http://httpbin.org/post").body(Full.from("Hallo!")).expect("request builder")
 * val future = client.request(req)
 * ```
 */
public fun <C, B> Client<C, B>.request(req: Request<B>, connectCFn: (C, Internal, Uri) -> Future): ResponseFuture where B : Body {
    val isHttpConnect = req.method() == Method.Connect
    when (val matchVal = req.version()) {
        Version.HTTP_11 -> Unit
        Version.HTTP_10 -> {
            if (isHttpConnect) {
                warn("CONNECT is not allowed for HTTP/1.0")
                return ResponseFuture.new(err(Error(kind = ErrorKind.UserUnsupportedRequestMethod, source = null, connectInfo = null)))
            }
        }
        Version.Http2 -> Unit
        // completely unsupported HTTP version (like HTTP/0.9)!
        else -> {
            val other = matchVal
            return ResponseFuture.errorVersion(other)
        }
    }
    val poolKey =
        run {
            val matchVal1 = extractDomain(req.uriMut(), isHttpConnect)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val s = matchVal1.okValue()
                s
            }; is Result.Err<*, *> -> {
                val err = matchVal1.errValue()
                return ResponseFuture.new(err(err))
            } }
        }
    return ResponseFuture.new(this.clone().sendRequest(req, poolKey, connectCFn))
}

public fun <C, B> Client<C, B>.sendRequest(req: Request<B>, poolKey: PoolKey, connectCFn: (C, Internal, Uri) -> Future): Result<Response<Incoming>, Error> where B : Body {
    var req1 = req
    val uri = req1.uri().clone()
    while (true) {
        req1 = run {
            val matchVal = this.trySendRequest(req1, poolKey.clone(), connectCFn)
            when {
                matchVal is Result.Ok -> {
                    val resp = matchVal.okValue()
                    return Result.Ok<Response<Incoming>, Error>(resp)
                }
                matchVal is Result.Err && matchVal.errValue() is TrySendError.Nope -> {
                    val errValueVal = matchVal.errValue()
                    val (err) = errValueVal as TrySendError.Nope<B>
                    return Result.Err<Response<Incoming>, Error>(err)
                }
                matchVal is Result.Err && matchVal.errValue() is TrySendError.Retryable -> {
                    val errValueVal1 = matchVal.errValue()
                    var req2 = (errValueVal1 as TrySendError.Retryable<B>).req
                    val error = (errValueVal1 as TrySendError.Retryable<B>).error
                    val connectionReused = (errValueVal1 as TrySendError.Retryable<B>).connectionReused
                    if (!this.config.retryCanceledRequests || !connectionReused) {
                        // if client disabled, don't retry
                        // a fresh connection means we definitely can't retry
                        return Result.Err<Response<Incoming>, Error>(error)
                    }
                    trace("unstarted request canceled, trying again (reason={:?})", error)
                    req2.uriMut() = uri.clone()
                    req2
                }
                else -> error("unreachable")
            }
        }
    }
}

public fun <C, B> Client<C, B>.trySendRequest(req: Request<B>, poolKey: PoolKey, connectCFn: (C, Internal, Uri) -> Future): Result<Response<Incoming>, TrySendError<B>> where B : Body {
    val pooled = when (val tryResult = this.connectionFor(poolKey, connectCFn).mapErr({ TrySendError.Nope(it) })) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Response<Incoming>, TrySendError<B>>(tryResult.errValue()) }
    when (val matchVal = req.extensionsMut().getMut<CaptureConnectionExtension>()) {
        null -> {}
        else -> {
            val conn = matchVal
            conn.set(pooled.connInfo)
        }
    }
    if (pooled.deref().isHttp1()) {
        if (req.version() == Version.Http2) {
            warn("Connection is HTTP/1, but request requires HTTP/2")
            return Result.Err<Response<Incoming>, TrySendError<B>>(TrySendError.Nope(Error(kind = ErrorKind.UserUnsupportedVersion, source = null, connectInfo = null).withConnectInfo(pooled.connInfo.clone())))
        }
        if (this.config.setHost) {
            val uri = req.uri().clone()
            req.headersMut().entry(HOST).orInsertWith({
                val hostname = uri.host().expect("authority implies host")
                when (val matchVal1 = getNonDefaultPort(uri)) {
                    null -> {
                        HeaderValue.fromStr(hostname)
                    }
                    else -> {
                        val port = matchVal1
                        val s = RustAllocString.from("$hostname:$port")
                        HeaderValue.fromMaybeShared(Bytes.from(s))
                    }
                }.expect("uri host is valid header value")
            })
        }
        // CONNECT always sends authority-form, so check it first...
        if (req.method() == Method.Connect) {
            authorityForm(req.uriMut())
        } else if (pooled.connInfo.isProxied) {
            absoluteForm(req.uriMut())
        } else {
            originForm(req.uriMut())
        }
    } else if (req.method() == Method.Connect && !pooled.deref().isHttp2()) {
        authorityForm(req.uriMut())
    }
    var res1 =
        run {
            val matchVal1 = pooled.deref().trySendRequest(req)
            when (matchVal1) { is Result.Ok<*, *> -> {
                val res = matchVal1.okValue()
                res
            }; is Result.Err<*, *> -> {
                var err = matchVal1.errValue()
                return when (val matchVal2 = err.takeMessage()) {
                    null -> {
                        Result.Err<Response<Incoming>, TrySendError<B>>(TrySendError.Nope(Error(kind = ErrorKind.SendRequest, source = err.intoError().into(), connectInfo = null).withConnectInfo(pooled.connInfo.clone())))
                    }
                    else -> {
                        val req1 = matchVal2
                        Result.Err<Response<Incoming>, TrySendError<B>>(TrySendError.Retryable(connectionReused = pooled.isReused(), error = Error(kind = ErrorKind.Canceled, source = err.intoError().into(), connectInfo = null).withConnectInfo(pooled.connInfo.clone()), req = req1))
                    }
                }
            } }
        }
    // If the Connector included `extra` info, add to Response...
    when (val matchVal3 = pooled.connInfo.extra) {
        null -> {}
        else -> {
            val extra = matchVal3
            extra.set(res1.extensionsMut())
        }
    }
    // If pooled is HTTP/2, we can toss this reference immediately.
    //
    // when pooled is dropped, it will try to insert back into the
    // pool. To delay that, spawn a future that completes once the
    // sender is ready again.
    //
    // This *should* only be once the related `Connection` has polled
    // for a new request to start.
    //
    // It won't be ready if there is a body to stream.
    if (pooled.deref().isHttp2() || !pooled.isPoolEnabled() || pooled.deref().isReady()) {
        drop(pooled)
    } else {
        val onIdle = pollFn({ cx -> pooled.deref().pollReady(cx) }).map({ Unit })
        this.exec.execute(onIdle)
    }
    return Result.Ok<Response<Incoming>, TrySendError<B>>(res1)
}

public fun <C, B> Client<C, B>.connectionFor(poolKey: PoolKey, connectCFn: (C, Internal, Uri) -> Future): Result<Pooled<PoolClient<B>, PoolKey>, Error> where B : Body {
    while (true) {
        run {
            val matchVal = this.oneConnectionFor(poolKey.clone(), connectCFn)
            when {
                matchVal is Result.Ok -> {
                    val pooled = matchVal.okValue()
                    return Result.Ok<Pooled<PoolClient<B>, PoolKey>, Error>(pooled)
                }
                matchVal is Result.Err && matchVal.errValue() is ClientConnectError.Normal -> {
                    val errValueVal = matchVal.errValue()
                    val (err) = errValueVal as ClientConnectError.Normal
                    return Result.Err<Pooled<PoolClient<B>, PoolKey>, Error>(err)
                }
                matchVal is Result.Err && matchVal.errValue() is ClientConnectError.CheckoutIsClosed -> {
                    val errValueVal1 = matchVal.errValue()
                    val (reason) = errValueVal1 as ClientConnectError.CheckoutIsClosed
                    if (!this.config.retryCanceledRequests) {
                        return Result.Err<Pooled<PoolClient<B>, PoolKey>, Error>(Error(kind = ErrorKind.Connect, source = reason.into(), connectInfo = null))
                    }
                    trace("unstarted request canceled, trying again (reason={:?})", reason)
                    continue
                }
                else -> error("unreachable")
            }
        }
    }
}

public fun <C, B> Client<C, B>.oneConnectionFor(poolKey: PoolKey, connectCFn: (C, Internal, Uri) -> Future): Result<Pooled<PoolClient<B>, PoolKey>, ClientConnectError> where B : Body {
    // Return a single connection if pooling is not enabled
    if (!this.pool.isEnabled()) {
        return this.connectTo(poolKey, connectCFn).mapErr({ ClientConnectError.Normal(it) })
    }
    // This actually races 2 different futures to try to get a ready
    // connection the fastest, and to reduce connection churn.
    //
    // - If the pool has an idle connection waiting, that's used
    // immediately.
    // - Otherwise, the Connector is asked to start connecting to
    // the destination Uri.
    // - Meanwhile, the pool Checkout is watching to see if any other
    // request finishes and tries to insert an idle connection.
    // - If a new connection is started, but the Checkout wins after
    // (an idle connection became available first), the started
    // connection future is spawned into the runtime to complete,
    // and then be inserted into the pool as an idle connection.
    val checkout = this.pool.checkout(poolKey.clone())
    val connect = this.connectTo(poolKey, connectCFn)
    val isVerH2 = this.config.ver == Ver.Http2
    // The order of the `select` is depended on below...
    return run {
        val matchVal = select(checkout, connect)
        when {
            // Checkout won, connect future may have been started or not.
            //
            // If it has, let it finish and insert back into the pool,
            // so as to not waste the socket...
            matchVal is Either.Left && matchVal.value.first is Result.Ok -> {
                val checkedOut = matchVal.value.first.okValue()
                val connecting = matchVal.value.second
                // This depends on the `select` above having the correct
                // order, such that if the checkout future were ready
                // immediately, the connect future will never have been
                // started.
                //
                // If it *wasn't* ready yet, then the connect future will
                // have been started...
                if (connecting.started()) {
                    val bg =
                        connecting.mapErr({ err ->
                            trace("background connect error: {}", err)
                        }).map({ pooled ->})
                    // An execute error here isn't important, we're just trying
                    // to prevent a waste of a socket...
                    this.exec.execute(bg)
                }
                Result.Ok<Pooled<PoolClient<B>, PoolKey>, ClientConnectError>(checkedOut)
            }
            // Connect won, checkout can just be dropped.
            matchVal is Either.Right && matchVal.value.first is Result.Ok -> {
                val connected = matchVal.value.first.okValue()
                Result.Ok<Pooled<PoolClient<B>, PoolKey>, ClientConnectError>(connected)
            }
            // Either checkout or connect could get canceled:
            //
            // 1. Connect is canceled if this is HTTP/2 and there is
            // an outstanding HTTP/2 connecting task.
            // 2. Checkout is canceled if the pool cannot deliver an
            // idle connection reliably.
            //
            // In both cases, we should just wait for the other future.
            matchVal is Either.Left && matchVal.value.first is Result.Err -> {
                val err = matchVal.value.first.errValue()
                val connecting1 = matchVal.value.second
                if (err.isCanceled()) {
                    connecting1.mapErr({ ClientConnectError.Normal(it) })
                } else {
                    Result.Err<Pooled<PoolClient<B>, PoolKey>, ClientConnectError>(ClientConnectError.Normal(Error(kind = ErrorKind.Connect, source = err.into(), connectInfo = null)))
                }
            }
            matchVal is Either.Right && matchVal.value.first is Result.Err -> {
                val err1 = matchVal.value.first.errValue()
                val checkout1 = matchVal.value.second
                if (err1.isCanceled()) {
                    checkout1.mapErr({ err2 ->
                        if (isVerH2 && err2.isCanceled()) {
                            ClientConnectError.CheckoutIsClosed(err2)
                        } else {
                            ClientConnectError.Normal(Error(kind = ErrorKind.Connect, source = err2.into(), connectInfo = null))
                        }
                    })
                } else {
                    Result.Err<Pooled<PoolClient<B>, PoolKey>, ClientConnectError>(ClientConnectError.Normal(err))
                }
            }
            else -> error("unreachable")
        }
    }
}

public fun <C, B> Client<C, B>.connectTo(poolKey: PoolKey, connectCFn: (C, Internal, Uri) -> Future): Lazy<Result<Pooled<PoolClient<B>, PoolKey>, Error>> where B : Body {
    this.exec.clone()
    val pool = this.pool.clone()
    val ver = this.config.ver
    val isVerH2 = ver == Ver.Http2
    val connector = this.connector.clone()
    return hyperLazy(closure1@{
        // Try to take a "connecting lock".
        //
        // If the poolKey is for HTTP/2, and there is already a
        // connection being established, then this can't take a
        // second lock. The "connectTo" future is Canceled.
        val connecting =
            when (val matchVal = pool.connecting(poolKey, ver)) {
                null -> {
                    val canceled = Error(kind = ErrorKind.Canceled, source = null, connectInfo = null)
                    // Note
                    // Error.newCanceled().with("HTTP/2 connection in progress");
                    return@closure1 Either.Right(err(canceled))
                }
                else -> {
                    val lock = matchVal
                    lock
                }
            }
        val dst = domainAsUri(poolKey)
        Either.Left(connectCFn(connector, Internal(), dst).mapErr({ src -> Error(kind = ErrorKind.Connect, source = src.into(), connectInfo = null) }).andThen(
            closure2@{ io ->
                val connected = io.connected()
                // If ALPN is h2 and we aren't http2Only already,
                // then we need to convert our pool checkout into
                // a single HTTP2 one.
                val connecting1 =
                    if (connected.alpn == Alpn.H2 && !isVerH2) {
                        when (val matchVal1 = connecting.alpnH2(pool)) {
                            null -> {
                                // Another connection has already upgraded,
                                // the pool checkout should finish up for us.
                                val canceled1 = Error(kind = ErrorKind.Canceled, source = "ALPN upgraded to HTTP/2", connectInfo = null)
                                return@closure2 Either.Right(err(canceled1))
                            }
                            else -> {
                                val lock1 = matchVal1
                                trace("ALPN negotiated h2, updating pool")
                                lock1
                            }
                        }
                    } else {
                        connecting
                    }
                val isH2 = isVerH2 || connected.alpn == Alpn.H2
                Either.Left(Box.pin(run {
                    val tx =
                        if (isH2) {
                            error("http2 feature is not enabled")
                        } else {
                            run {
                                error("http1 feature is not enabled")
                            }
                        }
                    Result.Ok(pool.pooled(connecting1, PoolClient(connInfo = connected, tx = tx)))
                }))
            },
        ))
    })
}

public fun <C, B> Client<C, B>.pollReady(arg0: Context): Poll<Result<Unit, Error>> where B : Body = Poll.Ready(Result.Ok<Unit, Any?>(Unit))

public fun <C, B> Client<C, B>.call(req: Request<B>, connectCFn: (C, Internal, Uri) -> Future): ResponseFuture where B : Body = this.request(req, connectCFn)

public fun <C, B> Client<C, B>.pollReadyRequestB(arg0: Context): Poll<Result<Unit, Error>> where B : Body = Poll.Ready(Result.Ok<Unit, Any?>(Unit))

public fun <C, B> Client<C, B>.callRequestB(req: Request<B>, connectCFn: (C, Internal, Uri) -> Future): ResponseFuture where B : Body = this.request(req, connectCFn)

// ===== impl PoolClient =====
// Note: allow() required due to `implementation Trait` leaking types to this lint
public open class PoolClient<B>(
    public var connInfo: Connected,
    public var tx: PoolTx<B>,
) : Poolable<PoolClient<B>> {
    public open fun pollReady(cx: Context): Poll<Result<Unit, Error>> = run { this.tx; error("unreachable") }

    public open fun isHttp1(): Boolean = !this.isHttp2()

    public open fun isHttp2(): Boolean = run { this.tx; error("unreachable") }

    public open fun isPoisoned(): Boolean = this.connInfo.poisoned.poisoned()

    public open fun isReady(): Boolean = run { this.tx; error("unreachable") }

    public override fun isOpen(): Boolean = !this.isPoisoned() && this.isReady()

    public override fun reserve(): Reservation<PoolClient<B>> = run { this.tx; error("unreachable") }

    public override fun canShare(): Boolean = this.isHttp2()

    public companion object
}

public sealed class PoolTx<B> {
}

public fun <B : Body> PoolClient<B>.trySendRequest(req: Request<B>): Future<Result<Response<Incoming>, ConnTrySendError<Request<B>>>> {}

public sealed class ClientConnectError {
    public data class Normal(
        public var value: Error,
    ) : ClientConnectError()
    public data class CheckoutIsClosed(
        public var value: io.github.kotlinmania.hyperutil.client.legacy.pool.Error,
    ) : ClientConnectError()
}

internal fun originForm(uri: Uri) {
    var uri1 = uri
    val path1 =
        run {
            val matchVal = uri1.pathAndQuery()
            when {
                matchVal != null && matchVal != "/" -> {
                    val path = matchVal
                    var parts = Parts.default()
                    parts.pathAndQuery = path.clone()
                    Uri.fromParts(parts).expect("path is valid uri")
                }
                else -> {
                    check(Uri.default() == "/")
                    Uri.default()
                }
            }
        }
    uri1 = path1
}

internal fun absoluteForm(uri: Uri) {
    check(uri.scheme() != null) { "absolute_form needs a scheme" }
    check(uri.authority() != null) { "absolute_form needs an authority" }
}

internal fun authorityForm(uri: Uri) {
    var uri1 = uri
    when (val matchVal = uri1.pathAndQuery()) {
        null -> {}
        else -> {
            val path = matchVal
            // `https:` would parse with `/` path, don't
            // annoy people about that...
            if (path != "/") {
                warn("HTTP/1.1 CONNECT request stripping path: {:?}", path)
            }
        }
    }
    uri1 = when (val matchVal1 = uri1.authority()) {
        null -> {
            error("authority_form with relative uri")
        }
        else -> {
            val auth = matchVal1
            var parts = Parts.default()
            parts.authority = auth.clone()
            Uri.fromParts(parts).expect("authority is valid")
        }
    }
}

internal fun extractDomain(uri: Uri, isHttpConnect: Boolean): Result<PoolKey, Error> {
    val uriClone = uri.clone()
    return run {
        val matchVal = Pair(uriClone.scheme(), uriClone.authority())
        when {
            matchVal.first != null && matchVal.second != null -> {
                val scheme = matchVal.first!!
                val auth = matchVal.second!!
                Result.Ok<PoolKey, Error>(Pair(scheme.clone(), auth.clone()))
            }
            matchVal.first == null && matchVal.second != null && isHttpConnect -> {
                val auth1 = matchVal.second!!
                val scheme1 =
                    when (auth1.portU16()) {
                        443 -> {
                            setScheme(uri, Scheme.HTTPS)
                            Scheme.HTTPS
                        }
                        else -> {
                            setScheme(uri, Scheme.HTTP)
                            Scheme.HTTP
                        }
                    }
                Result.Ok<PoolKey, Error>(Pair(scheme1, auth1.clone()))
            }
            else -> {
                debug("Client requires absolute-form URIs, received: {:?}", uri)
                Result.Err<PoolKey, Error>(Error(kind = ErrorKind.UserAbsoluteUriRequired, source = null, connectInfo = null))
            }
        }
    }
}

internal fun domainAsUri(tupleArg0: PoolKey): Uri {
    val (scheme, auth) = tupleArg0
    return io
        .github.kotlinmania.http.uri.builder.Builder.new()
        .scheme(scheme)
        .authority(auth)
        .pathAndQuery("/")
        .build()
        .expect("domain is valid Uri")
}

internal fun setScheme(uri: Uri, scheme: Scheme) {
    var uri1 = uri
    check(uri1.scheme() == null) { "set_scheme expects no existing scheme" }
    val old = take(uri1, { Uri.default() })
    val parts: Parts = Parts.from(old)
    parts.scheme = scheme
    parts.pathAndQuery = "/".parse().expect("slash is a valid path")
    uri1 = Uri.fromParts(parts).expect("scheme is valid")
}

internal fun getNonDefaultPort(uri: Uri): Port<String>? =
    run {
        val matchVal = Pair(uri.port().map({ p -> p.asU16() }), isSchemaSecure(uri))
        when {
            matchVal.first != null && matchVal.first == 443 && matchVal.second == true -> null
            matchVal.first != null && matchVal.first == 80 && matchVal.second == false -> null
            else -> uri.port()
        }
    }

internal fun isSchemaSecure(uri: Uri): Boolean =
    (uri.schemeStr()?.let({ schemeStr -> when (schemeStr) {
        "wss", "https" -> true
        else -> false
    } }) ?: false)

/**
 * A builder to configure a new [`Client`](Client).
 *
 * # Example
 *
 * ```kotlin
 * import hyperutil.client.legacy.Client
 * import hyperutil.rt.TokioExecutor
 * import io.github.kotlinmania.rustlang.core.time.Duration
 *
 * val client = Client.builder(TokioExecutor.new()).poolIdleTimeout(Duration.fromSecs(30)).http2Only(true).buildHttp()
 * ```
 */
public open class Builder(
    public var clientConfig: Config,
    public var exec: Exec,
    public var poolConfig: io.github.kotlinmania.hyperutil.client.legacy.pool.Config,
    internal var poolTimer: io.github.kotlinmania.hyperutil.client.legacy.timer.Timer?,
) {
    public open fun clone(): Builder = Builder(clientConfig, exec, poolConfig, poolTimer)

    /**
     * Set an optional timeout for idle sockets being kept-alive.
     * A `Timer` is required for this to take effect. See `Builder.poolTimer`
     *
     * Pass `None` to disable timeout.
     *
     * Default is 90 seconds.
     *
     * # Example
     *
     * ```kotlin
     * import hyperutil.client.legacy.Client
     * import hyperutil.rt.TokioExecutor
     * import hyperutil.rt.TokioTimer
     * import io.github.kotlinmania.rustlang.core.time.Duration
     *
     * val client = Client.builder(TokioExecutor.new()).poolIdleTimeout(Duration.fromSecs(30)).poolTimer(TokioTimer.new()).buildHttp()
     * ```
     */
    public open fun poolIdleTimeout(value: Duration?): Builder {
        this.poolConfig.idleTimeout = value
        return this
    }

    public open fun maxIdlePerHost(maxIdle: Int): Builder {
        this.poolConfig.maxIdlePerHost = maxIdle
        return this
    }

    /**
     * Sets the maximum idle connection per host allowed in the pool.
     *
     * Default is `Int.MAX` (no limit).
     */
    public open fun poolMaxIdlePerHost(maxIdle: Int): Builder {
        this.poolConfig.maxIdlePerHost = maxIdle
        return this
    }

    /**
     * Provide a timer to be used for h2
     *
     * See the documentation of [hyper.client.conn.http2.Builder.timer] for more
     * details.
     *
     * [hyper.client.conn.http2.Builder.timer]: https://docs.rs/hyper/latest/hyper/client/conn/http2/struct.Builder.html#method.timer
     */
    public open fun <M> timer(timer: M): Builder where M : Timer = this

    /**
     * Provide a timer to be used for timeouts and intervals in connection pools.
     */
    public open fun <M> poolTimer(timer: M, cloneMFn: (M) -> M = { it }): Builder where M : Timer {
        this.poolTimer = cloneMFn(timer).new()
        return this
    }

    /**
     * Set whether to retry requests that get disrupted before ever starting
     * to write.
     *
     * This means a request that is queued, and gets given an idle, reused
     * connection, and then encounters an error immediately as the idle
     * connection was found to be unusable.
     *
     * When this is set to `false`, the related `ResponseFuture` would instead
     * resolve to an `Error.Cancel`.
     *
     * Default is `true`.
     */
    public open fun retryCanceledRequests(value: Boolean): Builder {
        this.clientConfig.retryCanceledRequests = value
        return this
    }

    /**
     * Set whether to automatically add the `Host` header to requests.
     *
     * If true, and a request does not include a `Host` header, one will be
     * added automatically, derived from the authority of the `Uri`.
     *
     * Default is `true`.
     */
    public open fun setHost(value: Boolean): Builder {
        this.clientConfig.setHost = value
        return this
    }

    /**
     * Combine the configuration of this builder with a connector to create a `Client`.
     */
    public open fun <C, B> build(connector: C): Client<C, B> where B : Body {
        val exec = this.exec.clone()
        val timer = this.poolTimer
        return Client(config = this.clientConfig, exec = exec.clone(), connector = connector, pool = Pool.new(this.poolConfig, exec, timer))
    }

    public open fun fmt(f: StringBuilder): Result<Unit, io.github.kotlinmania.rustlang.core.fmt.Error> =
        run {
            DebugStruct(f, "Builder")
                .field("client_config", this.clientConfig)
                .field("pool_config", this.poolConfig)
                .finish()
            Result.Ok<Unit, io.github.kotlinmania.rustlang.core.fmt.Error>(Unit)
        }

    public companion object {
        /**
         * Construct a new Builder.
         */
        public fun <E> new(executor: E): Builder where E : Executor<BoxSendFuture> {
            val exec = Exec.new(executor)
            return Builder(clientConfig = Config(retryCanceledRequests = true, setHost = true, ver = Ver.Auto), exec = exec.clone(), poolConfig = io.github.kotlinmania.hyperutil.client.legacy.pool.Config(idleTimeout = Duration.fromSecs(90uL), maxIdlePerHost = Int.MAX_VALUE), poolTimer = null)
        }
    }
}
