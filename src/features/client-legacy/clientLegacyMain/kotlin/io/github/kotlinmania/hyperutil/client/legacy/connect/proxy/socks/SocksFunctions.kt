package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks

import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyperutil.rt.io.read
import io.github.kotlinmania.rustlang.alloc.io.error.new
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.io.error.ErrorKind
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context

internal fun <T, M, C> readMessage(conn: T, buf: BytesMut, tryFromMFn: (List<UByte>) -> Result<M, *>): Result<M, SocksError<C>> where T : Read<T> {
    val tmp = MutableList(513) { 0u.toUByte() }
    while (true) {
        val view = buf
        run {
            val matchVal = tryFromMFn(view)
            when {
                matchVal is Result.Err && matchVal.errValue() == ParsingError.Incomplete -> {
                    val n = when (val tryResult = read(conn, tmp)) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<M, SocksError<C>>(SocksError.from(tryResult.errValue())) }
                    if (n == 0) {
                        if (buf.spareCapacityMut().isEmpty()) {
                            return Result.Err<M, SocksError<C>>(SocksError.Parsing(ParsingError.WouldOverflow))
                        } else {
                            return Result.Err<M, SocksError<C>>(Error.new(ErrorKind.UnexpectedEof, "unexpected eof").into())
                        }
                    }
                    buf.extendFromSlice(((tmp).subList(0, n)))
                }
                matchVal is Result.Err -> {
                    val err = matchVal.errValue()
                    return Result.Err<M, SocksError<C>>(err.into())
                }
                matchVal is Result.Ok -> {
                    val res = matchVal.okValue()
                    val consumed = buf.len() - view.len()
                    buf.advance(consumed)
                    return Result.Ok<M, SocksError<C>>(res)
                }
                else -> error("unreachable")
            }
        }
    }
}

public fun <F, T, E> Handshaking<F, T, E>.poll(cx: Context): Poll<Result<T, SocksError<E>>> where F : Future<Result<T, E>> = this.project().fut.poll(cx)
