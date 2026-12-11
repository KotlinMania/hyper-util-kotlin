// port-lint: source rt/tracing.rs
package io.github.kotlinmania.hyperutil.rt.tracing

import io.github.kotlinmania.hyper.rt.Executor
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.tracing.Instrument
import io.github.kotlinmania.tracing.Instrumented
import io.github.kotlinmania.tracing.Span

// Runtime components for use with [tracing].
//
// This module provides [Executor] implementations that configure
// instrumentation of spawned futures. These [Executor]s can propagate
// tracing [Span]s to futures spawned onto the async runtime. See the
// crate-level documentation of [tracing] for [more information] about spans.
//
// # Choosing an [Executor].
//
// Hyper spawns [Future]s onto an [Executor], to avoid tightly coupling
// APIs to any particular async runtime. This includes background tasks that
// might help service I/O for the scope of a connection, for example.
//
// Some [`Subscriber`][tracing.subscriber] implementations have different
// semantics regarding the lifecycle of [Span]s. Integrations with
// OpenTelemetry collectors, for example, might not emit the events within
// the context of a span until it is closed. Conversely, subscribers that
// print traces to the terminal may not have to contend with these details when
// instrumenting long-lived tasks that run in the background.
//
// This module provides different executors to help pass tracing context in
// the manner appropriate for your application. For most typical applications,
// [CurrentSpanExecutor.E] should suffice.
//
// # Examples
//
// Run spawned tasks within a provided span.
//
// ```kotlin
// import hyperutil.rt.TokioExecutor
// import hyperutil.rt.WithSpanExecutor
// import tracing.infoSpan
//
// val span = infoSpan("example")
// val executor = WithSpanExecutor.new(TokioExecutor.new(), span)
// ```
//
// Run spawned tasks within the current span when [Executor.execute] is
// called.
//
// ```kotlin
// import hyperutil.rt.CurrentSpanExecutor
// import hyperutil.rt.TokioExecutor
//
// val executor = CurrentSpanExecutor.new(TokioExecutor.new())
// ```
//
// Run spawned tasks within distinct spans that are marked as following from
// the active span when [Executor.execute] is called.
//
// ```kotlin
// import hyperutil.rt.MkSpanExecutor
// import hyperutil.rt.TokioExecutor
// import tracing.Span
// import tracing.infoSpan
//
// val mk = {
//     val span = infoSpan("example")
//     span.followsFrom(Span.current())
//     span
// }
// val executor = MkSpanExecutor.new(TokioExecutor.new(), mk)
// ```
//
// [more information]: tracing#spans-1

/**
 * An executor that propagates the current tracing span to its futures.
 *
 * The span is captured when [`execute`](Executor.execute) is called, and is
 * entered each time the future is polled or dropped. Execution is delegated to
 * the wrapped executor, without requiring a particular runtime.
 *
 * Requires the `tracing` feature.
 *
 * # Example
 *
 * ```kotlin
 * import hyperutil.rt.CurrentSpanExecutor
 * import hyperutil.rt.TokioExecutor
 *
 * val executor = CurrentSpanExecutor.new(TokioExecutor.new())
 * ```
 */
public open class CurrentSpanExecutor<E>(
    public var inner: E,
) {
    public open fun clone(): CurrentSpanExecutor<E> = CurrentSpanExecutor(inner)

    override fun toString(): String = "CurrentSpanExecutor(inner=$inner)"

    public companion object {
        // ===== impl CurrentSpanExecutor =====

        /**
         * Wrap an executor to propagate the current tracing span to its futures.
         */
        public fun <E> new(inner: E): CurrentSpanExecutor<E> = CurrentSpanExecutor(inner = inner)
    }
}

/**
 * An executor that propagates a provided tracing span to its futures.
 *
 * The span provided to this executor is entered each time the future is
 * polled or dropped. Execution is delegated to the wrapped executor, without
 * requiring a particular runtime.
 *
 * Requires the `tracing` feature.
 *
 * # Example
 *
 * ```kotlin
 * import hyperutil.rt.TokioExecutor
 * import hyperutil.rt.WithSpanExecutor
 * import tracing.infoSpan
 *
 * val span = infoSpan("example")
 * val executor = WithSpanExecutor.new(TokioExecutor.new(), span)
 * ```
 */
public open class WithSpanExecutor<E>(
    public var inner: E,
    public var span: Span,
) {
    public open fun clone(): WithSpanExecutor<E> = WithSpanExecutor(inner, span)

    override fun toString(): String = "WithSpanExecutor(inner=$inner, span=$span)"

    public companion object {
        // ===== impl WithSpanExecutor =====

        /**
         * Wrap an executor to propagate the provided tracing span to its futures.
         */
        public fun <E> new(inner: E, span: Span): WithSpanExecutor<E> = WithSpanExecutor(inner = inner, span = span)

        /**
         * Wrap an executor to propagate the current tracing span to its futures.
         *
         * This will instrument futures with the span that is active at the call-site of _this_
         * function. Use [CurrentSpanExecutor.E] if you would prefer to propagate the current span
         * when [Executor.execute] is called, rather than span that is active when initializating
         * the executor.
         */
        public fun <E> current(inner: E): WithSpanExecutor<E> = WithSpanExecutor(inner = inner, span = Span.current())
    }
}

/**
 * An executor that uses a callback to propagate tracing span to its futures.
 *
 * The callback is invoked each time a future is spawned, creating a span that
 * will be entered each time that future is polled or dropped. Execution is
 * delegated to the wrapped executor, without requiring a particular runtime.
 *
 * Requires the `tracing` feature.
 *
 * # Example
 *
 * Spawned tasks can be marked as "following from" the execution context.
 *
 * See [tracing.Span.followsFrom] for more information about
 * indicating causal relationships between spans.
 *
 * ```kotlin
 * import hyperutil.rt.MkSpanExecutor
 * import hyperutil.rt.TokioExecutor
 * import tracing.Span
 * import tracing.infoSpan
 *
 * val mk = {
 *     val span = infoSpan("example")
 *     span.followsFrom(Span.current())
 *     span
 * }
 * val executor = MkSpanExecutor.new(TokioExecutor.new(), mk)
 * ```
 *
 * Spawned tasks can be marked as children of the execution context.
 *
 * ```kotlin
 * import hyperutil.rt.MkSpanExecutor
 * import hyperutil.rt.TokioExecutor
 * import tracing.Span
 * import tracing.infoSpan
 *
 * val mk = { infoSpan(parent, Span, current, "example") }
 * val executor = MkSpanExecutor.new(TokioExecutor.new(), mk)
 * ```
 */
public open class MkSpanExecutor<E, F>(
    public var inner: E,
    public var mk: F,
) {
    public open fun clone(): MkSpanExecutor<E, F> = MkSpanExecutor(inner, mk)

    override fun toString(): String = "MkSpanExecutor(inner=$inner, mk=$mk)"

    public companion object {
        // ===== impl MkSpanExecutor =====

        /**
         * Wrap an executor that creates new spans to instrument spawned futures.
         */
        public fun <E, F> new(inner: E, mk: F): MkSpanExecutor<E, F> = MkSpanExecutor(inner = inner, mk = mk)
    }
}

public fun <Output, E, F> CurrentSpanExecutor<E>.execute(future: F) where E : Executor<Instrumented<F>>, F : Future<Output> {
    this.inner.execute(future.inCurrentSpan())
}

public fun <Output, E, F> WithSpanExecutor<E>.execute(future: F) where E : Executor<Instrumented<F>>, F : Future<Output> {
    this.inner.execute(future.instrument(this.span.clone()))
}

public fun <Output, E, Fut> (MkSpanExecutor<E, () -> Span>).execute(future: Fut) where E : Executor<Instrumented<Fut>>, Fut : Future<Output> {
    val span = (this.mk)()
    this.inner.execute(future.instrument(span))
}
