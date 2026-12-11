// port-lint: source client/legacy/connect/capture.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.capture

import io.github.kotlinmania.http.request.Request
import io.github.kotlinmania.hyperutil.client.legacy.connect.Connected
import io.github.kotlinmania.tokio.sync.watch.Receiver
import io.github.kotlinmania.tokio.sync.watch.Sender
import io.github.kotlinmania.tokio.sync.watch.channel

/**
 * [CaptureConnection] allows callers to capture [Connected] information
 *
 * To capture a connection for a request, use [captureConnection].
 */
public open class CaptureConnection internal constructor(
    rxCtorArg: Receiver<Connected?>,
) {
    public var rx: Receiver<Connected?> = rxCtorArg
        internal set

    public open fun clone(): CaptureConnection = CaptureConnection(rx)

    override fun toString(): String = "CaptureConnection(rx=$rx)"

    /**
     * Retrieve the connection metadata, if available
     */
    public open fun connectionMetadata(): Any = this.rx.borrow()

    /**
     * Wait for the connection to be established
     *
     * If a connection was established, this will always return `Some(...)`. If the request never
     * successfully connected (e.g. DNS resolution failure), this method will never return.
     */
    public open fun waitForConnectionMetadata(): Any {
        if (this.rx.borrow() != null) {
            return this.rx.borrow()
        }
        this.rx.changed()
        return this.rx.borrow()
    }

    public companion object {
        public operator fun invoke(
            rx: Receiver<Connected?>,
        ): CaptureConnection = CaptureConnection(
            rxCtorArg = rx,
        )

        /**
         * Internal API to create the tx and rx half of [CaptureConnection]
         */
        public fun new(): Pair<CaptureConnectionExtension, CaptureConnection> {
            val (tx, rx) = channel(null)
            return Pair(CaptureConnectionExtension(tx = tx), CaptureConnection(rx = rx))
        }
    }
}

/**
 * Capture the connection for a given request
 *
 * When making a request with Hyper, the underlying connection must implement the [Connection] trait.
 * [captureConnection] allows a caller to capture the returned [Connected] structure as soon
 * as the connection is established.
 *
 * *Note*: If establishing a connection fails, [CaptureConnection.connectionMetadata] will always return none.
 *
 * # Examples
 *
 * **Synchronous access**:
 * The [CaptureConnection.connectionMetadata] method allows callers to check if a connection has been
 * established. This is ideal for situations where you are certain the connection has already
 * been established (e.g. after the response future has already completed).
 * ```kotlin
 * import http.Request
 * import hyperutil.client.legacy.connect.captureConnection
 *
 * var request = Request.builder().uri("http://foo.com").body(Unit).unwrap()
 * val capturedConnection = captureConnection(request)
 * // some time later after the request has been sent...
 * val connectionInfo = capturedConnection.connectionMetadata()
 * println("we are connected! ${connectionInfo.asRef()}")
 * ```
 *
 * **Asynchronous access**:
 * The [CaptureConnection.waitForConnectionMetadata] method returns a future resolves as soon as the
 * connection is available.
 *
 * ```kotlin
 * import bytes.Bytes
 * import http.Request
 * import httpbodyutil.Empty
 * import hyperutil.client.legacy.Client
 * import hyperutil.client.legacy.connect.captureConnection
 * import hyperutil.rt.TokioExecutor
 * import tokio.task.spawn
 *
 * var request = Request.builder().uri("http://foo.com").body(Empty.new()).unwrap()
 * var captured = captureConnection(request)
 * spawn(run {
 *     val connectionInfo = captured.waitForConnectionMetadata()
 *     println("we are connected! ${connectionInfo.asRef()}")
 * })
 * val client = Client.builder(TokioExecutor.new()).buildHttp()
 * client.request(request).expect("request failed")
 * ```
 */
public fun <B> captureConnection(request: Request<B>): CaptureConnection {
    val (tx, rx) = CaptureConnection.new()
    request.extensionsMut().insert(tx)
    return rx
}

/**
 * TxSide for [CaptureConnection]
 *
 * This is inserted into `Extensions` to allow Hyper to back channel connection info
 */
public open class CaptureConnectionExtension internal constructor(
    txCtorArg: Sender<Connected?>,
) {
    public var tx: Sender<Connected?> = txCtorArg
        internal set

    public open fun clone(): CaptureConnectionExtension = CaptureConnectionExtension(tx)

    public companion object {
        public operator fun invoke(
            tx: Sender<Connected?>,
        ): CaptureConnectionExtension = CaptureConnectionExtension(
            txCtorArg = tx,
        )
    }
}
