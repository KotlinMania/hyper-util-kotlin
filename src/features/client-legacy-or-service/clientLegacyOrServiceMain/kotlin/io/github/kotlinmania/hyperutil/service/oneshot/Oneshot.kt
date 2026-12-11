// port-lint: source service/oneshot.rs
package io.github.kotlinmania.hyperutil.service.oneshot

import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.towerservice.Service

public fun <S, Req> Oneshot.Companion.new(svc: S, req: Req): Oneshot<S, Req> where S : Service<Req> = Oneshot.NotReady(svc = svc, req = req)

public fun <S, Req> Oneshot<S, Req>.poll(cx: Context): Poll<Result<Response, Error>> where S : Service<Req> {
    while (true) {
        val thisRef = this.asMut().project()
        when (thisRef) {
            is OneshotProj.NotReady -> {
                val svc = thisRef.svc
                var req = thisRef.req
                when (val tryResult = ready(svc.pollReady(cx))) {
                    is Result.Ok<*, *> -> tryResult.okValue()
                    is Result.Err<*, *> -> return Result.Err(tryResult.errValue())
                }
                val fut = svc.call((req.take() ?: error("already called")))
                this.set(Oneshot.Called(fut = fut))
            }
            is OneshotProj.Called -> {
                val fut1 = thisRef.fut
                val res = when (val tryResult = ready(fut1.poll(cx))) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err(tryResult.errValue()) }
                this.set(Oneshot.Done())
                return Poll.Ready(Result.Ok(res))
            }
            is OneshotProj.Done -> error("polled after complete")
        }
    }
}
