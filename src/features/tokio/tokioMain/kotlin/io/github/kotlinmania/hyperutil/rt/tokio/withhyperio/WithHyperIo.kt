// port-lint: source rt/tokio/with_hyper_io.rs
package io.github.kotlinmania.hyperutil.rt.tokio.withhyperio

import io.github.kotlinmania.hyper.rt.io.ReadBufCursor
import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.tokio.io.AsyncRead
import io.github.kotlinmania.tokio.io.AsyncWrite
import io.github.kotlinmania.tokio.io.ReadBuf
import io.github.kotlinmania.tokio.io.pollFlush
import io.github.kotlinmania.tokio.io.pollRead
import io.github.kotlinmania.tokio.io.pollShutdown
import io.github.kotlinmania.tokio.io.pollWrite
import io.github.kotlinmania.tokio.io.pollWriteVectored

// ==== impl WithHyperIo =====

/**
 * Wraps the inner I/O in an [WithHyperIo.I]
 */
public fun <I> WithHyperIo.Companion.new(inner: I): WithHyperIo<I> = WithHyperIo(inner = inner)

/**
 * Returns a reference to the inner type.
 */
public fun <I> WithHyperIo<I>.inner(): I = this.inner

/**
 * Returns a mutable reference to the inner type.
 */
public fun <I> WithHyperIo<I>.innerMut(): kotlin.reflect.KMutableProperty0<I> {
    return this::inner
}

/**
 * Consumes this wrapper and returns the inner type.
 */
public fun <I> WithHyperIo<I>.intoInner(): I = this.inner

/**
 * [WithHyperIo.I] is [Read] if `I` is [AsyncRead].
 *
 * [AsyncRead]: tokio.io.AsyncRead
 * [Read]: hyper.rt.Read
 */
public fun <I> WithHyperIo<I>.pollRead(cx: Context, buf: ReadBufCursor): Poll<Result<Unit, Error>> where I : AsyncRead {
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

/**
 * [WithHyperIo.I] is [Write] if `I` is [AsyncWrite].
 *
 * [AsyncWrite]: tokio.io.AsyncWrite
 * [Write]: hyper.rt.Write
 */
public fun <I> WithHyperIo<I>.pollWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, Error>> where I : AsyncWrite = this.project().inner.pollWrite(cx, buf)

public fun <I> WithHyperIo<I>.pollFlush(cx: Context): Poll<Result<Unit, Error>> where I : AsyncWrite = this.project().inner.pollFlush(cx)

public fun <I> WithHyperIo<I>.pollShutdown(cx: Context): Poll<Result<Unit, Error>> where I : AsyncWrite = this.project().inner.pollShutdown(cx)

public fun <I> WithHyperIo<I>.isWriteVectored(): Boolean where I : AsyncWrite = this.inner.isWriteVectored()

public fun <I> WithHyperIo<I>.pollWriteVectored(cx: Context, bufs: List<IoSlice>): Poll<Result<Int, Error>> where I : AsyncWrite = this.project().inner.pollWriteVectored(cx, bufs)

/**
 * [WithHyperIo.I] exposes its inner `I`s [AsyncRead] implementation.
 *
 * [AsyncRead]: tokio.io.AsyncRead
 */
public fun <I> WithHyperIo<I>.pollRead(cx: Context, buf: ReadBuf): Poll<Result<Unit, Error>> where I : AsyncRead = this.project().inner.pollRead(cx, buf)

/**
 * [WithHyperIo.I] exposes its inner `I`s [AsyncWrite] implementation.
 *
 * [AsyncWrite]: tokio.io.AsyncWrite
 */
