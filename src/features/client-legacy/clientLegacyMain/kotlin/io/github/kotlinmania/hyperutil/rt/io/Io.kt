// port-lint: source rt/io.rs
package io.github.kotlinmania.hyperutil.rt.io

import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.ReadBuf
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.rustlang.core.io.error.Error
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.std.future.pollFn

public fun <T> read(io: T, buf: MutableList<UByte>): Result<Int, Error> where T : Read<T> {
    return pollFn(closure@{ cx ->
        var buf1 = ReadBuf.new(buf)
        when (val tryResult = ready(Pin.new(io).pollRead(cx, buf1.unfilled()))) {
            is Result.Ok<*, *> -> tryResult.okValue()
            is Result.Err<*, *> -> return@closure Result.Err(tryResult.errValue())
        }
        Poll.Ready(Result.Ok<Int, Error>(buf1.filled().len()))
    })
}

public fun <T> writeAll(io: T, buf: List<UByte>): Result<Unit, Error> where T : Write<T> {
    var n = 0
    return pollFn({ cx ->
        while (n < buf.size) {
            n += ready(when (val tryResult = Pin.new(io).pollWrite(cx, ((buf).subList(n, (buf).size)))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) })
        }
        Poll.Ready(Result.Ok<Unit, Error>(Unit))
    })
}
