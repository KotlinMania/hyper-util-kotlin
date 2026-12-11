// port-lint: source rt/tokio.rs
package io.github.kotlinmania.hyperutil.rt.tokio

import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.ReadBufCursor
import io.github.kotlinmania.hyper.rt.io.pollRead
import io.github.kotlinmania.hyper.rt.timer.Sleep
import io.github.kotlinmania.hyper.rt.timer.Timer
import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.time.Instant
import io.github.kotlinmania.tokio.io.AsyncRead
import io.github.kotlinmania.tokio.io.AsyncWrite
import io.github.kotlinmania.tokio.io.ReadBuf
import io.github.kotlinmania.tokio.io.pollFlush
import io.github.kotlinmania.tokio.io.pollRead
import io.github.kotlinmania.tokio.io.pollShutdown
import io.github.kotlinmania.tokio.io.pollWrite
import io.github.kotlinmania.tokio.io.pollWriteVectored

// [tokio] runtime components integration for [hyper].
//
// [hyper.rt] exposes a set of traits to allow hyper to be agnostic to
// its underlying asynchronous runtime. This submodule provides glue for
// [tokio] users to bridge those types to [hyper]s interfaces.
//
// # IO
//
// [hyper] abstracts over asynchronous readers and writers using [Read]
// and [Write], while [tokio] abstracts over this using [AsyncRead]
// and [AsyncWrite]. This submodule provides a collection of IO adaptors
// to bridge these two IO ecosystems together: [TokioIo.I],
// [WithHyperIo.I], and [WithTokioIo.I].
//
// To compare and constrast these IO adaptors and to help explain which
// is the proper choice for your needs, here is a table showing which IO
// traits these implement, given two types `T` and `H` which implement
// Tokio's and Hyper's corresponding IO traits:
//
// |                    | [AsyncRead]    | [AsyncWrite]    | [Read]     | [Write]    |
// |--------------------|------------------|-------------------|--------------|--------------|
// | `T`                | ✅ **true**      | ✅ **true**       | ❌ **false** | ❌ **false** |
// | `H`                | ❌ **false**     | ❌ **false**      | ✅ **true**  | ✅ **true**  |
// | [TokioIo.T]     | ❌ **false**     | ❌ **false**      | ✅ **true**  | ✅ **true**  |
// | [TokioIo.H]     | ✅ **true**      | ✅ **true**       | ❌ **false** | ❌ **false** |
// | [WithHyperIo.T] | ✅ **true**      | ✅ **true**       | ✅ **true**  | ✅ **true**  |
// | [WithHyperIo.H] | ❌ **false**     | ❌ **false**      | ❌ **false** | ❌ **false** |
// | [WithTokioIo.T] | ❌ **false**     | ❌ **false**      | ❌ **false** | ❌ **false** |
// | [WithTokioIo.H] | ✅ **true**      | ✅ **true**       | ✅ **true**  | ✅ **true**  |
//
// For most situations, [TokioIo.I] is the proper choice. This should be
// constructed, wrapping some underlying [hyper] or [tokio] IO, at the
// call-site of a function like [hyper.client.conn.http1.handshake].
//
// [TokioIo.I] switches across these ecosystems, but notably does not
// preserve the existing IO trait implementations of its underlying IO. If
// one wishes to _extend_ IO with additional implementations,
// [WithHyperIo.I] and [WithTokioIo.I] are the correct choice.
//
// For example, a Tokio reader/writer can be wrapped in [WithHyperIo.I].
// That will implement _both_ sets of IO traits. Conversely,
// [WithTokioIo.I] will implement both sets of IO traits given a
// reader/writer that implements Hyper's [Read] and [Write].
//
// See [tokio.io] and ["_Asynchronous IO_"][tokio-async-docs] for more
// information.
//
// [AsyncRead]: tokio.io.AsyncRead
// [AsyncWrite]: tokio.io.AsyncWrite
// [Read]: hyper.rt.Read
// [Write]: hyper.rt.Write
// [tokio-async-docs]: https://docs.rs/tokio/latest/tokio/#asynchronous-io

/**
 * A Timer that uses the tokio runtime.
 */
public open class TokioTimer : Timer {
    public open fun clone(): TokioTimer = TokioTimer()

    override fun toString(): String = "TokioTimer()"

    // ==== impl TokioTimer =====
    public open fun sleep(duration: Duration): Pin<Sleep> = Box.pin(TokioSleep(inner = io.github.kotlinmania.tokio.time.sleep(duration)))

    public open fun sleepUntil(deadline: Instant): Pin<Sleep> = Box.pin(TokioSleep(inner = io.github.kotlinmania.tokio.time.sleepUntil(deadline.into())))

    public open fun reset(sleep: Pin<Sleep>, newDeadline: Instant) {
        when (val matchVal = sleep.asMut().downcastMutPin<TokioSleep>()) {
            null -> {}
            else -> {
                val sleep1 = matchVal
                sleep1.reset(newDeadline)
            }
        }
    }

    public open fun now(): Instant = io.github.kotlinmania.tokio.time.Instant.now().into()

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<TokioTimer> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "TokioTimer",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    TokioTimer()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<TokioTimer> = TYPE_LAYOUT

        public fun default(): TokioTimer = TokioTimer()

        /**
         * Create a new TokioTimer
         */
        public fun new(): TokioTimer = TokioTimer()
    }
}

// ==== impl TokioIo =====

/**
 * Wrap a type implementing Tokio's or hyper's IO traits.
 */
public fun <T> TokioIo.Companion.new(inner: T): TokioIo<T> = TokioIo(inner = inner)

/**
 * Borrow the inner type.
 */
public fun <T> TokioIo<T>.inner(): T = this.inner

/**
 * Mut borrow the inner type.
 */
public fun <T> TokioIo<T>.innerMut(): kotlin.reflect.KMutableProperty0<T> {
    return this::inner
}

/**
 * Consume this wrapper and get the inner type.
 */
public fun <T> TokioIo<T>.intoInner(): T = this.inner

public fun <T> TokioIo<T>.pollRead(cx: Context, buf: ReadBufCursor): Poll<Result<Unit, Error>> where T : AsyncRead {
    val n =
        run {
            val tbuf = ReadBuf.uninit(buf.asMut())
            run {
                val matchVal = this.project().inner.pollRead(cx, tbuf)
                when {
                    matchVal is Poll.Ready && matchVal.value is Result.Ok -> tbuf.filled().len()
                    else -> {
                        val other = matchVal
                        return other
                    }
                }
            }
        }
    run {
        buf.advance(n)
    }
    return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
}

public fun <T> TokioIo<T>.pollWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, Error>> where T : AsyncWrite = this.project().inner.pollWrite(cx, buf)

public fun <T> TokioIo<T>.pollFlush(cx: Context): Poll<Result<Unit, Error>> where T : AsyncWrite = this.project().inner.pollFlush(cx)

public fun <T> TokioIo<T>.pollShutdown(cx: Context): Poll<Result<Unit, Error>> where T : AsyncWrite = this.project().inner.pollShutdown(cx)

public fun <T> TokioIo<T>.isWriteVectored(): Boolean where T : AsyncWrite = this.inner.isWriteVectored()

public fun <T> TokioIo<T>.pollWriteVectored(cx: Context, bufs: List<IoSlice>): Poll<Result<Int, Error>> where T : AsyncWrite = this.project().inner.pollWriteVectored(cx, bufs)

public fun <T> TokioIo<T>.pollRead(cx: Context, tbuf: ReadBuf): Poll<Result<Unit, Error>> where T : Read<T> {
    // let init = tbuf.initialized().len();
    val filled = tbuf.filled().len()
    val subFilled =
        run {
            val buf = io.github.kotlinmania.hyper.rt.io.ReadBuf.uninit(tbuf.unfilledMut())
            run {
                val matchVal = this.project().inner.pollRead(cx, buf.unfilled())
                when {
                    matchVal is Poll.Ready && matchVal.value is Result.Ok -> buf.filled().len()
                    else -> {
                        val other = matchVal
                        return other
                    }
                }
            }
        }
    val nFilled = filled + subFilled
    // At least subFilled bytes had to have been initialized.
    val nInit = subFilled
    run {
        tbuf.assumeInit(nInit)
        tbuf.setFilled(nFilled)
    }
    return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
}

public fun TokioSleep.poll(cx: Context): Poll<Unit> = this.project().inner.poll(cx)

public fun TokioSleep.reset(deadline: Instant) {
    this.project().inner.asMut().reset(deadline)
}
