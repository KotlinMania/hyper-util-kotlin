// port-lint: source rt/tokio/executor.rs
package io.github.kotlinmania.hyperutil.rt.tokio.executor

import io.github.kotlinmania.hyper.rt.Executor
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.tokio.runtime.Handle
import io.github.kotlinmania.tokio.spawn
import io.github.kotlinmania.tokio.task.spawnLocal

/**
 * Future executor that utilises `tokio` threads.
 *
 * Spawned futures do not inherit the current tracing span, even when the
 * `tracing` feature is enabled. To propagate spans, wrap this executor in
 * one of the components from [`rt.tracing`](rt.tracing), such as
 * [`CurrentSpanExecutor`](rt.CurrentSpanExecutor) (available with
 * the `tracing` feature).
 *
 * See the module-level documentation of [`rt.tracing`](rt.tracing)
 * for more information about propagating [tracing] spans to spawned tasks.
 *
 * The temporary `rt - tracing - exec - force` feature restores propagation of the
 * current span for libraries that do not allow customizing their executor.
 * It is excluded from `full` and may be removed in a future breaking release.
 */
public open class TokioExecutor {
    public open fun clone(): TokioExecutor = TokioExecutor()

    override fun toString(): String = "TokioExecutor()"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<TokioExecutor> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "TokioExecutor",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    TokioExecutor()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<TokioExecutor> = TYPE_LAYOUT

        public fun default(): TokioExecutor = TokioExecutor()

        /**
         * Create new executor that relies on [tokio.spawn] to execute futures.
         */
        public fun new(): TokioExecutor = TokioExecutor()
    }
}

/**
 * Future executor that utilises local `tokio` threads.
 *
 * This executor relies on [tokio.task.spawnLocal] to execute futures.
 * This is of use when dealing with a server or client implementation that is
 * `!Send`, i.e. it must be run on the same thread.
 *
 * *Note:* This cannot be used within a task spawned with [tokio.spawn].
 *
 * # Examples
 *
 * Execute tasks within a [`LocalSet`][tokio.task.LocalSet].
 *
 * ```kotlin
 * import hyperutil.rt.tokio.TokioLocalExecutor
 * import tokio.runtime.Builder
 * import tokio.task.LocalSet
 *
 * val runtime = Builder.newCurrentThread().build().unwrap()
 * val localSet = LocalSet.new()
 * localSet.blockOn(runtime, run {
 *     val executor = TokioLocalExecutor.new()
 *     // Use the executor...
 * })
 * ```
 *
 * Execute tasks within a [`LocalRuntime`][tokio.runtime.LocalRuntime].
 *
 * ```kotlin
 * import hyperutil.rt.tokio.TokioLocalExecutor
 * import tokio.runtime.LocalRuntime
 *
 * val runtime = LocalRuntime.new().unwrap()
 * runtime.blockOn(run {
 *     val executor = TokioLocalExecutor.new()
 *     // Use the executor...
 * })
 * ```
 */
public open class TokioLocalExecutor {
    public open fun clone(): TokioLocalExecutor = TokioLocalExecutor()

    override fun toString(): String = "TokioLocalExecutor()"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<TokioLocalExecutor> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "TokioLocalExecutor",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    TokioLocalExecutor()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<TokioLocalExecutor> = TYPE_LAYOUT

        public fun default(): TokioLocalExecutor = TokioLocalExecutor()

        // ===== impl TokioLocalExecutor =====

        /**
         * Create a new executor that relies on [tokio.task.spawnLocal] to execute futures.
         */
        public fun new(): TokioLocalExecutor = TokioLocalExecutor()
    }
}

/**
 * Future executor backed by a runtime [Handle].
 *
 * This executor, like [TokioExecutor], utilises [tokio] threads. This
 * executor spawns tasks using [Handle.spawn] rather than
 * [tokio.spawn], however.
 *
 * A runtime handle may be obtained by calling [Runtime.handle].
 *
 * This is useful for situations in which you wish to run tasks on a
 * *separate* runtime. If your application only runs using a single tokio
 * runtime, [TokioExecutor] should be used instead.
 *
 * This may be applicable to those configuring hyper clients and servers in
 * applications running on NUMA (Non-Uniform Memory Awareneses) systems, or
 * if you wish to manage provision separate resources for background tasks
 * associated with a client or server.
 *
 * See the [tokio.runtime] documentation for more information about
 * choosing the correct runtime for your application.
 *
 * # Examples
 *
 * ```kotlin
 * import hyperutil.rt.tokio.TokioHandleExecutor
 * import tokio.runtime.Builder
 *
 * val runtime = Builder.newCurrentThread().build().unwrap()
 * val handle = runtime.handle().clone()
 * val executor = TokioHandleExecutor.new(handle)
 * ```
 *
 * [Handle]: tokio.runtime.Handle
 * [Handle.spawn]: tokio.runtime.Handle.spawn
 * [Runtime.handle]: tokio.runtime.Runtime.handle
 */
public open class TokioHandleExecutor(
    public var handle: Handle,
) {
    public companion object {
        // ===== impl TokioHandleExecutor =====

        /**
         * TK
         */
        public fun new(handle: Handle): TokioHandleExecutor = TokioHandleExecutor(handle = handle)
    }
}

// ===== impl TokioExecutor =====
public fun <Output, Fut> TokioExecutor.execute(fut: Fut) where Fut : Future<Output> {
    spawn(fut)
}

public fun <Output, Fut> TokioLocalExecutor.execute(fut: Fut) where Fut : Future<Output> {
    spawnLocal(fut)
}

public fun <Output, Fut> TokioHandleExecutor.execute(fut: Fut) where Fut : Future<Output> {
    this.handle.spawn(fut)
}
