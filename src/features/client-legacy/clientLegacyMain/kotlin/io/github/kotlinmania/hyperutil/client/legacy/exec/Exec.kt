// port-lint: source client/legacy/exec.rs
package io.github.kotlinmania.hyperutil.client.legacy.exec

import io.github.kotlinmania.hyper.rt.Executor
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result

public typealias BoxSendFuture = Pin<Future<Unit>>

// Either the user provides an executor for background tasks, or we use
// `tokio.spawn`.
public sealed class Exec {
    public class Executor internal constructor(valueCtorArg: io.github.kotlinmania.hyper.rt.Executor<BoxSendFuture>) : Exec() {
        public var value: io.github.kotlinmania.hyper.rt.Executor<BoxSendFuture> = valueCtorArg
            internal set

        public operator fun component1(): io.github.kotlinmania.hyper.rt.Executor<BoxSendFuture> = this.value

        public fun copy(value: io.github.kotlinmania.hyper.rt.Executor<BoxSendFuture> = this.value): Executor = Executor(valueCtorArg = value)

        override fun equals(other: Any?): Boolean {
            if (this === other) return true
            if (other !is Executor) return false
            if (this.value != other.value) return false
            return true
        }

        override fun hashCode(): Int = this.value.hashCode()

        public companion object {
            public operator fun invoke(
                value: io.github.kotlinmania.hyper.rt.Executor<BoxSendFuture>,
            ): Executor = Executor(
                valueCtorArg = value,
            )
        }
    }

    // ===== impl Exec =====
    public open fun <F> execute(fut: F) where F : Future<Unit> {
        when (this) {
            is Exec.Executor -> {
                val (e) = this
                e.execute(Box.pin(fut))
            }
        }
    }

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugStructNew(f, "Exec").finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object {
        public fun <E> new(inner: E): Exec where E : io.github.kotlinmania.hyper.rt.Executor<BoxSendFuture> = Exec.Executor(inner)
    }
}

public fun <F> Exec.execute(fut: F) where F : Future<Unit> {
    this.execute(fut)
}
