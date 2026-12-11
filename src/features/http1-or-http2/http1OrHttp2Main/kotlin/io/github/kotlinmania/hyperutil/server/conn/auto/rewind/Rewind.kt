// port-lint: source server/conn/auto/rewind.rs
package io.github.kotlinmania.hyperutil.server.conn.auto.rewind

import io.github.kotlinmania.bytes.buf.bufimpl.Buf
import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.ReadBufCursor
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.ioslice.IoSlice
import io.github.kotlinmania.rustlang.core.mem.get
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context

/**
 * Combine a buffer with an IO, rewinding reads to use the buffer.
 */
public open class Rewind<T>(
    public var pre: Bytes?,
    public var inner: T,
) {
    override fun toString(): String = "Rewind(pre=$pre, inner=$inner)"

    public companion object {
        public fun <T> newBuffered(io: T, buf: Bytes): Rewind<T> = Rewind(pre = buf, inner = io)
    }
}

public fun <T> Rewind<T>.pollRead(cx: Context, buf: ReadBufCursor): Poll<Result<Unit, Error>> where T : Read<T> {
    when (val matchVal = this.pre.also { this.pre = null }) {
        null -> {}
        else -> {
            val prefix = matchVal
            // If there are no remaining bytes, let the bytes get dropped.
            if (!prefix.isEmpty()) {
                val copyLen = minOf(prefix.len(), buf.remaining())
                buf.putSlice(prefix[0 until copyLen])
                prefix.advance(copyLen)
                // Put back what's left
                if (!prefix.isEmpty()) {
                    this.pre = prefix
                }
                return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
            }
        }
    }
    return Pin.new(this.inner).pollRead(cx, buf)
}

public fun <T> Rewind<T>.pollWrite(cx: Context, buf: List<UByte>): Poll<Result<Int, Error>> where T : Write<T> = Pin.new(this.inner).pollWrite(cx, buf)

public fun <T> Rewind<T>.pollWriteVectored(cx: Context, bufs: List<IoSlice>): Poll<Result<Int, Error>> where T : Write<T> = Pin.new(this.inner).pollWriteVectored(cx, bufs)

public fun <T> Rewind<T>.pollFlush(cx: Context): Poll<Result<Unit, Error>> where T : Write<T> = Pin.new(this.inner).pollFlush(cx)

public fun <T> Rewind<T>.pollShutdown(cx: Context): Poll<Result<Unit, Error>> where T : Write<T> = Pin.new(this.inner).pollShutdown(cx)

public fun <T> Rewind<T>.isWriteVectored(): Boolean where T : Write<T> = this.inner.isWriteVectored()

//
// @cfg(test)
// mod tests (
// use Rewind;
// use bytes.Bytes;
// use tokio.io.AsyncReadExt;
//
// @cfg(not(miri))
// @Test
// async fn partialRewind() (
// let underlying = [104, 101, 108, 108, 111];
//
// let mock = tokioTest.io.Builder.new().read(&underlying).build();
//
// let mut stream = Rewind.new(mock);
//
// // Read off some bytes, ensure we filled o1
// let mut buf = [0; 2];
// stream.readExact(buf).await.expect("read1");
//
// // Rewind the stream so that it is as if we never read in the first place.
// stream.rewind(Bytes.copyFromSlice(&buf[..]));
//
// let mut buf = [0; 5];
// stream.readExact(buf).await.expect("read1");
//
// // At this point we should have read everything that was in the MockStream
// assertEq(&buf, &underlying);
// )
//
// @cfg(not(miri))
// @Test
// async fn fullRewind() (
// let underlying = [104, 101, 108, 108, 111];
//
// let mock = tokioTest.io.Builder.new().read(&underlying).build();
//
// let mut stream = Rewind.new(mock);
//
// let mut buf = [0; 5];
// stream.readExact(buf).await.expect("read1");
//
// // Rewind the stream so that it is as if we never read in the first place.
// stream.rewind(Bytes.copyFromSlice(&buf[..]));
//
// let mut buf = [0; 5];
// stream.readExact(buf).await.expect("read1");
// )
// )
//
