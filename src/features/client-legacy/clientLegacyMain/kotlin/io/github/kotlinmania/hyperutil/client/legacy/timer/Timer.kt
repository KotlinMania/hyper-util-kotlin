// port-lint: source client/legacy/timer.rs
package io.github.kotlinmania.hyperutil.client.legacy.timer

import io.github.kotlinmania.hyper.rt.timer.Sleep
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.rustlang.std.time.Instant

public open class Timer(
    public var value: io.github.kotlinmania.hyper.rt.timer.Timer,
) : io.github.kotlinmania.hyper.rt.timer.Timer {
    public var field0: io.github.kotlinmania.hyper.rt.timer.Timer
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): Timer = Timer(value)

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugStructNew(f, "Timer").finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public override fun sleep(duration: Duration): Pin<Sleep> = this.value.sleep(duration)

    public override fun sleepUntil(deadline: Instant): Pin<Sleep> = this.value.sleepUntil(deadline)

    public override fun now(): Instant = this.value.now()

    public companion object {
        // =====impl Timer=====
        public fun <T> new(inner: T): Timer where T : io.github.kotlinmania.hyper.rt.timer.Timer = Timer(inner)
    }
}
