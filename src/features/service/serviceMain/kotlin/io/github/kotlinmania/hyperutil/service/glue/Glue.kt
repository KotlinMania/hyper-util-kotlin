// port-lint: source service/glue.rs
package io.github.kotlinmania.hyperutil.service.glue

import io.github.kotlinmania.hyperutil.service.oneshot.Oneshot
import io.github.kotlinmania.pinprojectlite.pinProject
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context
import io.github.kotlinmania.towerservice.Service

/**
 * A tower [`Service`][tower-svc] converted into a hyper [`Service`][hyper-svc].
 *
 * This wraps an inner tower service `S` in a [hyper.service.Service] implementation. See
 * the module-level documentation of [`service`][service] for more information about using
 * [`tower`][tower] services and middleware with [hyper].
 *
 * [hyper-svc]: hyper.service.Service
 * [tower]: https://docs.rs/tower/latest/tower/
 * [tower-svc]: https://docs.rs/tower/latest/tower/trait.Service.html
 */
public open class TowerToHyperService<S>(
    public var service: S,
) {
    public open fun clone(): TowerToHyperService<S> = TowerToHyperService(service)

    override fun toString(): String = "TowerToHyperService(service=$service)"

    public companion object {
        /**
         * Create a new [TowerToHyperService] from a tower service.
         */
        public fun <S> new(towerService: S): TowerToHyperService<S> = TowerToHyperService(service = towerService)
    }
}

public fun <S, R> TowerToHyperService<S>.call(req: R): TowerToHyperServiceFuture<S, R> where S : Service<R> = TowerToHyperServiceFuture(future = Oneshot.new(this.service.clone(), req))

public fun <S, R> TowerToHyperServiceFuture<S, R>.poll(cx: Context): Poll<Result<Response, Error>> where S : Service<R> = this.project().future.poll(cx)
