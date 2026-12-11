// port-lint: source client/legacy/lazy.rs
package io.github.kotlinmania.hyperutil.client.legacy.lazy

import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context

public interface Started : Future<Any?> {
    public fun started(): Boolean
}

public fun <Output, R> lazy(func: () -> R): Lazy<() -> R, R> where R : Future<Output> = Lazy(inner = Inner.Init(func = func))

public fun <Output, R> (Lazy<() -> R, R>).started(): Boolean where R : Future<Output> =
    when (this.inner) {
        is Inner.Init -> false
        is Inner.Fut, Inner.Empty -> true
    }

public fun <Output, R> (Lazy<() -> R, R>).poll(cx: Context): Poll<Output> where R : Future<Output> {
    val thisRef = this.project()
    when (val matchVal = thisRef.inner.asMut().project()) {
        is InnerProj.Fut -> {
            val fut = matchVal.fut
            return fut.poll(cx)
        }
        else -> {}
    }
    return when (val matchVal1 = thisRef.inner.asMut().projectReplace(Inner.Empty)) {
        is InnerProjReplace.Init -> {
            val func = matchVal1.func
            thisRef.inner.set(Inner.Fut(fut = func()))
            when (val matchVal2 = thisRef.inner.project()) {
                is InnerProj.Fut -> {
                    val fut1 = matchVal2.fut
                    return fut1.poll(cx)
                }
                else -> {}
            }
            error("unreachable")
        }
        else -> error("lazy state wrong")
    }
}
