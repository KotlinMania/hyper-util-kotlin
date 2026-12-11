// port-lint: source rt/tokio/with_tokio_io.rs
package io.github.kotlinmania.hyperutil.rt.tokio.withtokioio

import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.ReadBufCursor
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyper.rt.io.pollFlush
import io.github.kotlinmania.hyper.rt.io.pollRead
import io.github.kotlinmania.hyper.rt.io.pollShutdown
import io.github.kotlinmania.hyper.rt.io.pollWrite
import io.github.kotlinmania.hyper.rt.io.pollWriteVectored
import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.tokio.io.ReadBuf

// ==== impl WithTokioIo =====

/**
 * [WithTokioIo.I] is [AsyncRead] if `I` is [Read].
 *
 * [AsyncRead]: tokio.io.AsyncRead
 * [Read]: hyper.rt.Read
 */
public fun <I> WithTokioIo<I>.pollRead(cx: Context, tbuf: ReadBuf): Poll<Result<Unit, Error>> where I : Read<I> {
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

/**
 * [WithTokioIo.I] is [AsyncWrite] if `I` is [Write].
 *
 * [AsyncWrite]: tokio.io.AsyncWrite
 * [Write]: hyper.rt.Write
 */
public fun <I> WithTokioIo<I>.pollWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, Error>> where I : Write<I> = this.project().inner.pollWrite(cx, buf)

public fun <I> WithTokioIo<I>.pollFlush(cx: Context): Poll<Result<Unit, Error>> where I : Write<I> = this.project().inner.pollFlush(cx)

public fun <I> WithTokioIo<I>.pollShutdown(cx: Context): Poll<Result<Unit, Error>> where I : Write<I> = this.project().inner.pollShutdown(cx)

public fun <I> WithTokioIo<I>.isWriteVectored(): Boolean where I : Write<I> = this.inner.isWriteVectored()

public fun <I> WithTokioIo<I>.pollWriteVectored(cx: Context, bufs: List<IoSlice>): Poll<Result<Int, Error>> where I : Write<I> = this.project().inner.pollWriteVectored(cx, bufs)

/**
 * [WithTokioIo.I] exposes its inner `I`s [Write] implementation.
 *
 * [Write]: hyper.rt.Write
 */

/**
 * Wraps the inner I/O in an [WithTokioIo.I]
 */
public fun <I> WithTokioIo.Companion.new(inner: I): WithTokioIo<I> = WithTokioIo(inner = inner)

/**
 * Returns a reference to the inner type.
 */
public fun <I> WithTokioIo<I>.inner(): I = this.inner

/**
 * Returns a mutable reference to the inner type.
 */
public fun <I> WithTokioIo<I>.innerMut(): kotlin.reflect.KMutableProperty0<I> {
    return this::inner
}

/**
 * Consumes this wrapper and returns the inner type.
 */
public fun <I> WithTokioIo<I>.intoInner(): I = this.inner

/**
 * [WithTokioIo.I] exposes its inner `I`s [Read] implementation.
 *
 * [Read]: hyper.rt.Read
 */
public fun <I> WithTokioIo<I>.pollRead(cx: Context, buf: ReadBufCursor): Poll<Result<Unit, Error>> where I : Read<I> = this.project().inner.pollRead(cx, buf)
