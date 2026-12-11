// port-lint: tests tests/legacy_client_connection_regression.rs
package io.github.kotlinmania.hyperutil.legacyclientconnectionregression

import io.github.kotlinmania.httpbodyutil.Empty
import io.github.kotlinmania.hyper.Request
import io.github.kotlinmania.hyper.Uri
import io.github.kotlinmania.hyper.body.Bytes
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.ReadBufCursor
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyperutil.Rt
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.iter.sources.successors.successors
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.str.fromUtf8
import io.github.kotlinmania.rustlang.core.sync.atomic.AtomicBool
import io.github.kotlinmania.rustlang.core.sync.atomic.Ordering
import io.github.kotlinmania.rustlang.core.sync.atomic.load
import io.github.kotlinmania.rustlang.core.sync.atomic.new
import io.github.kotlinmania.rustlang.core.sync.atomic.store
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.tokio.spawn
import io.github.kotlinmania.tokio.sync.mpsc.Sender
import io.github.kotlinmania.tokio.sync.mpsc.channel
import io.github.kotlinmania.tokiotest.io.Builder
import io.github.kotlinmania.tokiotest.io.Mock
import io.github.kotlinmania.towerservice.Service

public typealias Response = io.github.kotlinmania.hyperutil.MockConnection

public typealias Error = io.github.kotlinmania.rustlang.core.io.error.Error

public typealias Future = Pin<Future<Result<Response, Error>>>

internal fun errorChain(error: Error): Iterator<Error> = successors(error, { error1 -> error1.source() })

// Helper function to debug byte slices by attempting to interpret them as UTF-8.
// If the bytes are valid UTF-8, they are printed as a string; otherwise, they are
// printed as a raw byte array. This aids in debugging tokioTest.io.Mock mismatches.
internal fun debugBytes(bytes: List<UByte>, label: String) {
    // Try to convert the byte slice to a UTF-8 string.
    // If successful, print it with the provided label for context.
    when (val matchVal = fromUtf8(bytes)) {
        is Result.Ok -> {
            val s = matchVal.okValue()
            println("$label: $s")
        }
        else -> {
            // If the bytes are not valid UTF-8, print them as a raw byte array.
            println("$label: $bytes")
        }
    }
}

// Struct representing a mock connection for testing hyper client behavior.
// Implements hyper.rt.Read, hyper.rt.Write, and hyperUtil.client.legacy.connect.Connection
// traits to simulate I/O operations. Uses tokioTest.io.Mock for controlled I/O behavior.
public open class MockConnection internal constructor(
    innerCtorArg: Rt.TokioIo<Mock>,
    // Atomic flag to signal a connection failure, controlling pollRead behavior.
    public var failed: AtomicBool,
    // The error to return when failed=true, simulating an I/O failure.
    public var error: io.github.kotlinmania.rustlang.core.io.error.Error,
    errorTxCtorArg: Sender<Unit>?,
    // Tracks total bytes written, for logging and verification.
    public var bytesWritten: Int,
) : Read<MockConnection>,
    Write<MockConnection>,
    Connection {
    // The underlying mock I/O object, wrapped in hyperUtil.rt.TokioIo for compatibility.
    public var inner: Rt.TokioIo<Mock> = innerCtorArg
        internal set

    // Optional channel to signal unexpected writes, used for debugging.
    public var errorTx: Sender<Unit>? = errorTxCtorArg
        internal set

    public override fun byRef(): MockConnection = this

    // Implement hyper.rt.Read trait to handle read operations on the mock connection.
    // Controls whether an error or mock I/O data is returned based on the failed flag.
    // Polls the connection for reading, filling the provided buffer.
    // If failed=true, returns the stored error; otherwise, delegates to the mock I/O.
    public override fun pollRead(cx: Context, buf: ReadBufCursor): Poll<Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>> {
        // Log the current state of the failed flag for debugging.
        println("poll_read: failed=${this.failed.load(Ordering.SeqCst)}")
        // Check if the connection is marked as failed.
        // If true, return the stored error immediately to simulate a connection failure.
        if (this.failed.load(Ordering.SeqCst)) {
            // Log the error being returned for traceability.
            println("poll_read: returning error: ${this.error}")
            // Create a new io.Error with the same kind and message as the stored error.
            return Poll.Ready(Result.Result.Err(io.github.kotlinmania.rustlang.core.io.error.Error.new(this.error.kind(), this.error.toString())))
        }
        // If not failed, delegate to the mock I/O to simulate normal read behavior.
        // This may return EOF (Poll.Ready(Ok(0))) for empty IoBuilder.
        val inner = Pin.new(this.inner)
        return inner.pollRead(cx, buf)
    }

    // Implement hyper.rt.Write trait to handle write operations on the mock connection.
    // Logs writes and signals unexpected writes via errorTx.
    // Polls the connection for writing, sending the provided buffer.
    // Logs the write operation and tracks total bytes written.
    public override fun pollWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, io.github.kotlinmania.rustlang.core.io.error.Error>> {
        // Log the size of the buffer being written for debugging.
        println("poll_write: ${buf.size} bytes")
        // Debug the buffer contents as UTF-8 or raw bytes.
        debugBytes(buf, "poll_write buffer")
        // Delegate the write to the mock I/O object.
        val inner = Pin.new(this.inner)
        return run {
            val matchVal = inner.pollWrite(cx, buf)
            when {
                // If the write succeeds, update the bytesWritten counter and log the result.
                matchVal is Poll.Ready && matchVal.value is Result.Ok -> {
                    val bytes = matchVal.value.okValue()
                    // Increment the total bytes written for tracking.
                    this.bytesWritten += bytes
                    // Log the number of bytes written and the running total.
                    println("poll_write: wrote $bytes bytes, total=${this.bytesWritten}")
                    // If errorTx is present, signal an unexpected write (used in error tests).
                    // This helps detect writes when the connection should fail early.
                    when (val matchVal1 = this.errorTx.also { this.errorTx = null }) {
                        null -> {}
                        else -> {
                            val tx = matchVal1
                            // Log that an unexpected write is being signaled.
                            println("poll_write: signaling unexpected write")
                            // Send a message through the channel, ignoring errors if the receiver is closed.
                            tx.trySend(Unit)
                        }
                    }
                    // Return the successful write result.
                    Poll.Ready(Result.Result.Ok(bytes))
                }
                // For pending or error results, propagate them directly.
                else -> {
                    val other = matchVal
                    other
                }
            }
        }
    }

    // Polls the connection to flush any buffered data.
    // Delegates to the mock I/O object.
    public override fun pollFlush(cx: Context): Poll<Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>> {
        // Log the flush operation for debugging.
        println("poll_flush")
        // Delegate the flush to the mock I/O object.
        val inner = Pin.new(this.inner)
        return inner.pollFlush(cx)
    }

    // Polls the connection to shut down the write side.
    // Delegates to the mock I/O object.
    public override fun pollShutdown(cx: Context): Poll<Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>> {
        // Log the shutdown operation for debugging.
        println("poll_shutdown")
        // Delegate the shutdown to the mock I/O object.
        val inner = Pin.new(this.inner)
        return inner.pollShutdown(cx)
    }

    // Implement hyperUtil.client.legacy.connect.Connection trait to provide connection metadata.
    // Required for hyper to use MockConnection as a valid connection.
    // Returns metadata about the connection.
    // In this case, a default Connected object indicating a new connection.
    public open fun connected(): Connected = client.legacy.connect.Connected.new()

    public companion object {
        public operator fun invoke(
            inner: Rt.TokioIo<Mock>,
            failed: AtomicBool,
            error: io.github.kotlinmania.rustlang.core.io.error.Error,
            errorTx: Sender<Unit>?,
            bytesWritten: Int,
        ): MockConnection = MockConnection(
            innerCtorArg = inner,
            failed = failed,
            error = error,
            errorTxCtorArg = errorTx,
            bytesWritten = bytesWritten,
        )

        // Constructor for MockConnection, initializing all fields.
        // Takes a mock I/O object, failure flag, error, and optional error channel.
        public fun new(mock: Mock, failed: AtomicBool, error: io.github.kotlinmania.rustlang.core.io.error.Error, errorTx: Sender<Unit>?): MockConnection = MockConnection(inner = Rt.TokioIo.new(mock), failed = failed, error = error, errorTx = errorTx, bytesWritten = 0)
    }
}

// Struct representing a mock connector for creating MockConnection instances.
// Implements towerService.Service to integrate with hyper’s client.
public open class MockConnector(
    // The IoBuilder used to create mock I/O objects for each connection.
    public var ioBuilder: Builder,
    // Optional error to simulate a connection failure, passed to MockConnection.
    public var connError: io.github.kotlinmania.rustlang.core.io.error.Error?,
) : Service<Uri> {
    public open fun clone(): MockConnector = MockConnector(ioBuilder, connError)

    // Implement towerService.Service for MockConnector to create MockConnection instances.
    // Takes a hyper.Uri and returns a future resolving to a MockConnection.
    // Polls the connector to check if it’s ready to handle a request.
    // Always ready, as we don’t have resource constraints.
    public open fun pollReady(cx: Context): Poll<Result<Unit, io.github.kotlinmania.rustlang.core.io.error.Error>> = Poll.Ready(Result.Result.Ok(Unit))

    // Creates a new MockConnection for the given URI.
    // Configures the connection based on ioBuilder and connError.
    public override fun call(req: Uri): Pin<io.github.kotlinmania.rustlang.core.future.future.Future> {
        // Clone the IoBuilder to create a fresh mock I/O object.
        val ioBuilder = this.ioBuilder.clone()
        // Clone the optional connection error for this call.
        val connError = this.connError
        // Return a pinned future that creates the MockConnection.
        return Box.pin(run {
            // Build the mock I/O object from the IoBuilder.
            // This defines the I/O behavior (e.g., EOF for empty builder).
            val mock = ioBuilder.build()
            // Create an atomic flag to track connection failure, initially false.
            val failed = AtomicBool.new(false)
            // Set the default error for non-failure cases.
            // Used when connError is None, simulating a clean EOF or connection close.
            val error =
                if (connError != null) {
                    val err = connError
                    err.clone()
                } else {
                    io.github.kotlinmania.rustlang.core.io.error.Error.new(ErrorKind.BrokenPipe, "connection closed")
                }
            // Create an mpsc channel for signaling unexpected writes, if connError is set.
            // This helps debug cases where writes occur despite an expected failure.
            val errorTx =
                if (connError != null) {
                    // Create a channel with a buffer of 1 for signaling writes.
                    var (tx, rx) = channel<Unit>(1)
                    // Spawn a task to log unexpected writes when received.
                    spawn(if (rx.recv() != null) {
                        // Log the unexpected write for debugging.
                        println("Unexpected write occurred")
                    })
                    tx
                } else {
                    null
                }
            // If a connection error is provided, mark the connection as failed.
            // This causes pollRead to return the error immediately.
            if (connError != null) {
                val errClone = connError
                // Set the failed flag to true atomically.
                failed.store(true, Ordering.SeqCst)
                // Log the simulated error for traceability.
                println("Simulated conn task error: $errClone")
            }
            // Create and return the MockConnection with all configured components.
            Result.Result.Ok(io.github.kotlinmania.hyperutil.MockConnection.new(mock, failed, error, errorTx))
        })
    }

    public companion object {
        // Constructor for MockConnector, initializing the IoBuilder and optional error.
        public fun new(ioBuilder: Builder, connError: io.github.kotlinmania.rustlang.core.io.error.Error?): MockConnector = MockConnector(ioBuilder = ioBuilder, connError = connError)
    }
}

public class LegacyClientConnectionRegressionTests {
    // Test for connection error propagation with PR #184.
    // Simulates a connection failure by setting failed=true and returning a custom io.Error.
    // Verifies the error propagates through hyper’s client as a hyper.Error(Io, ...).
    @kotlin.test.Test
    public fun testConnectionErrorPropagationPr184() {
        // Define the error message for the simulated connection failure.
        // Reused for creating the error and verifying the result.
        val errStr = "mock connection failure"
        // Create an io.Error with Other kind and the custom message.
        // Wrapped in Arc for sharing across threads and MockConnection.
        val ioError = io.github.kotlinmania.rustlang.core.io.error.Error.new(ErrorKind.Other, errStr)
        // Create an empty IoBuilder, as no I/O is expected.
        // The error triggers before any reads or writes occur.
        val ioBuilder = Builder.new()
        // Create a MockConnector with the error to simulate a failed connection.
        // The error will set failed=true in MockConnection.
        val connector = io.github.kotlinmania.hyperutil.MockConnector.new(ioBuilder, ioError.clone())
        // Build the hyper client with TokioExecutor and our connector.
        // poolMaxIdlePerHost(0) disables connection pooling for a fresh connection.
        val client = client.legacy.Client.builder(Rt.TokioExecutor.new()).poolMaxIdlePerHost(0).build<Empty<Bytes>>(connector)
        // Build a GET request to a mock URI with custom headers.
        // Uses mixed-case headers to match your style, ensuring case-insensitive handling.
        val request =
            Request
                .builder()
                .uri("http://mocked")
                .header("hoSt", "mocked")
                .header("conNection", "close")
                .body(Empty.new())
                .expect("failed to build request")
        // Send the request and capture the result.
        // Expect it to fail due to the simulated connection error.
        val result = client.request(request)
        // Extract the error, as the request should fail.
        val err = result.expectErr("expected request to fail")
        // Log the full error for debugging, including its structure.
        // Matches your detailed logging style for traceability.
        println("Actually gotten error is: $err")
        val ioErr = errorChain(err).findMap({ cause -> cause.downcastRef<io.github.kotlinmania.rustlang.core.io.error.Error>() }).unwrapOrElse({ error("expected io::Error in $err") })
        // Verify the io.Error has the expected kind (Other).
        check(ioErr.kind() == ErrorKind.Other)
        // Verify the io.Error’s message matches errStr.
        check(ioErr.toString() == errStr)
    }

    // Test for consistent IncompleteMessage error with or without PR #184.
    // Simulates a connection that returns EOF immediately, causing hyper’s HTTP/1.1 parser
    // to fail with IncompleteMessage due to no response data.
    // Uses MockConnector with connError=None to keep failed=false, ensuring EOF behavior.
    @kotlin.test.Test
    public fun testIncompleteMessageErrorPr184() {
        // Create an empty IoBuilder to simulate a connection with no data.
        // No write or read expectations, so pollRead returns EOF (Poll.Ready(Ok(0))).
        // This triggers IncompleteMessage in hyper’s parser.
        val ioBuilder = Builder.new()
        // Create MockConnector with no error (connError=None).
        // Keeps failed=false in MockConnection, so pollRead delegates to the mock’s EOF.
        val connector = io.github.kotlinmania.hyperutil.MockConnector.new(ioBuilder, null)
        // Build the hyper client with TokioExecutor and our connector.
        // poolMaxIdlePerHost(0) disables pooling for a fresh connection.
        val client = client.legacy.Client.builder(Rt.TokioExecutor.new()).poolMaxIdlePerHost(0).build<Empty<Bytes>>(connector)
        // Build a GET request to a mock URI with headers.
        // Uses mixed-case headers to match testConnectionErrorPropagationPr184.
        // Empty body ensures focus on response parsing failure.
        val request =
            Request
                .builder()
                .uri("http://mocked")
                .header("hoSt", "mocked")
                .header("conNection", "close")
                .body(Empty.new())
                .expect("failed to build request")
        // Send the request and capture the result.
        // Expect failure due to EOF causing IncompleteMessage.
        val result = client.request(request)
        // Extract the error, as the request should fail.
        // Without PR #184, expect ChannelClosed; with PR #184, expect IncompleteMessage.
        val err = result.expectErr("expected request to fail")
        // Log the full error for debugging, matching your style.
        println("Actually gotten error is: $err")
        check(errorChain(err).mapNotNull({ cause -> cause.downcastRef<io.github.kotlinmania.hyper.error.Error>() }).any(io.github.kotlinmania.hyper.error.Error::isIncompleteMessage)) { "expected IncompleteMessage in $err" }
        check(!errorChain(err).any({ cause -> (cause is io.github.kotlinmania.rustlang.core.io.error.Error) })) { "expected no io::Error in $err" }
    }

    // Test for a successful HTTP/1.1 connection using a mock connector.
    // Simulates a server that accepts a request and responds with a 200 OK.
    // Verifies the client correctly sends the request and receives the response.
    @kotlin.test.Test
    public fun testSuccessfulConnection() {
        // Define the expected server response: a valid HTTP/1.1 200 OK with no body.
        val response = "HTTP/1.1 200 OK\r\nContent-Length: 0\r\n\r\n".encodeToByteArray()
        // Define the expected client request, including headers and CRLF termination.
        // This ensures the client sends the correct request format.
        val expectedRequest = "GET / HTTP/1.1\r\nhost: mocked\r\nconnection: close\r\n\r\n".encodeToByteArray()
        // Create an IoBuilder to simulate the server’s I/O behavior.
        // Expect the client to write the request and read the response.
        val ioBuilder = Builder.new()
        // Configure the IoBuilder to expect the request and provide the response.
        ioBuilder.write(expectedRequest).read(response)
        // Finalize the IoBuilder for use in the connector.
        val ioBuilder1 = ioBuilder
        // Create a MockConnector with no error (connError=None).
        // Ensures failed=false, allowing normal I/O operations.
        val connector = io.github.kotlinmania.hyperutil.MockConnector.new(ioBuilder1, null)
        // Build the hyper client with TokioExecutor and our connector.
        // poolMaxIdlePerHost(0) ensures a fresh connection.
        val client = client.legacy.Client.builder(Rt.TokioExecutor.new()).poolMaxIdlePerHost(0).build<Empty<Bytes>>(connector)
        // Build a GET request to a mock URI with headers.
        // Uses mixed-case headers to match your style and verify case-insensitive handling.
        val request =
            Request
                .builder()
                .uri("http://mocked")
                .header("hOst", "mocked")
                .header("coNnection", "close")
                .body(Empty.new())
                .expect("failed to build request")
        // Send the request and capture the response.
        // Expect a successful response due to the configured IoBuilder.
        val response1 = client.request(request).expect("request should succeed")
        // Verify the response status is 200 OK.
        check(response1.status() == 200)
    }
}
