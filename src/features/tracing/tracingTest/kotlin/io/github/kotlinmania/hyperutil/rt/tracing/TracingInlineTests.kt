// port-lint: tests rt/tracing.rs
package io.github.kotlinmania.hyperutil.rt.tracing

import io.github.kotlinmania.hyper.rt.Executor
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.boxed.pin
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.cell.RefCell
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.pin.Pin
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.std.future.pollFn
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.tokiotest.task.spawn
import io.github.kotlinmania.tracing.Attributes
import io.github.kotlinmania.tracing.Event
import io.github.kotlinmania.tracing.Id
import io.github.kotlinmania.tracing.Metadata
import io.github.kotlinmania.tracing.Record
import io.github.kotlinmania.tracing.Span
import io.github.kotlinmania.tracing.Subscriber
import io.github.kotlinmania.tracing.event
import io.github.kotlinmania.tracing.infoSpan
import io.github.kotlinmania.tracing.setDefault
import io.github.kotlinmania.tracingcore.span.Current
import io.github.kotlinmania.tracingsubscriber.registry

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
// import hyperutil.rt.TokioExecutor
//
// val executor = CurrentSpanExecutor.new(TokioExecutor.new())
// ```
//
// Run spawned tasks within distinct spans that are marked as following from
// the active span when [Executor.execute] is called.
//
// ```kotlin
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

public open class DeferredExecutor internal constructor(
    futureCtorArg: RefCell<Pin<Future<Unit>>?>,
) : Executor<F> {
    public var future: RefCell<Pin<Future<Unit>>?> = futureCtorArg
        internal set

    public open fun execute(future: F) {
        this.future.borrowMut().value = Box.pin(future)
    }

    public companion object {
        public operator fun invoke(
            future: RefCell<Pin<Future<Unit>>?>,
        ): DeferredExecutor = DeferredExecutor(
            futureCtorArg = future,
        )

        public fun default(): DeferredExecutor = DeferredExecutor(RefCell.new(null))
    }
}

/**
 * A subscriber that records causal `followsFrom` relationships.
 */
public open class FollowsFromSubscriber<S>(
    public var inner: S,
    internal var followsFrom: Mutex<Vec<FollowsFrom, Global>>,
) : Subscriber {
    /**
     * Returns a reference to the set of relationships observed.
     */
    public open fun followsFrom(): Mutex<Vec<FollowsFrom, Global>> = this.followsFrom

    public open fun recordFollowsFrom(span: Id, follows: Id) {
        this.followsFrom.lock().deref().push(Pair(span.clone(), follows.clone()))
        this.inner.recordFollowsFrom(span, follows)
    }

    public open fun currentSpan(): Current = this.inner.currentSpan()

    // Other methods delegate to `inner`...
    public override fun enabled(metadata: Metadata): Boolean = this.inner.enabled(metadata)

    public open fun enter(span: Id) {
        this.inner.enter(span)
    }

    public open fun event(event: Event) {
        this.inner.event(event)
    }

    public open fun exit(span: Id) {
        this.inner.exit(span)
    }

    public open fun newSpan(span: Attributes): Id = this.inner.newSpan(span)

    public open fun record(span: Id, values: Record) {
        this.inner.record(span, values)
    }

    public companion object {
        public fun <S> new(inner: S): FollowsFromSubscriber<S> = FollowsFromSubscriber(inner = inner, followsFrom = Mutex.default(defaultTFn = { Vec.new() }))
    }
}

/**
 * A tuple representing a causal relationship between two spans.
 *
 * This means that the span with the former id followed from the span with the latter id.
 */
public typealias FollowsFrom = Pair<Id, Id>

public class TracingInlineTests {
    @kotlin.test.Test
    public fun currentSpanExecutorPropagatesSpanFromExecuteOnEachPoll() {
        setDefault(registry())
        val constructionSpan = infoSpan("construction")
        val executionSpan = infoSpan("execution")
        val pollingSpan = infoSpan("polling")
        check(executionSpan.id() != null)
        // Borrowing a local executor and future also checks that the wrapper
        // does not impose Send or static bounds on the inner executor.
        val polls = RefCell.new(0)
        val inner = DeferredExecutor.default()
        val executor = constructionSpan.inScope({ CurrentSpanExecutor.new(inner) })
        executionSpan.inScope({
            executor.execute(
                pollFn({
                    check(Span.current().id() == executionSpan.id())
                    polls.borrowMut() += 1
                    if (polls.borrow() == 1) {
                        Poll.Pending
                    } else {
                        Poll.Ready(Unit)
                    }
                }),
            )
        })
        pollingSpan.enter()
        val task = spawn(inner.future.borrowMut().take()!!)
        check(task.poll().isPending())
        check(Span.current().id() == pollingSpan.id())
        check(task.poll().isReady())
        check(Span.current().id() == pollingSpan.id())
        check(polls.borrow() == 2)
    }

    @kotlin.test.Test
    public fun withSpanExecutorPropagatesGivenSpanOnEachPoll() {
        setDefault(registry())
        val constructionSpan = infoSpan("construction")
        val executionSpan = infoSpan("execution")
        val pollingSpan = infoSpan("polling")
        val withSpan = infoSpan("with")
        check(executionSpan.id() != null)
        // Borrowing a local executor and future also checks that the wrapper
        // does not impose Send or static bounds on the inner executor.
        val polls = RefCell.new(0)
        val inner = DeferredExecutor.default()
        val executor = constructionSpan.inScope({ WithSpanExecutor.new(inner, withSpan.clone()) })
        executionSpan.inScope({
            executor.execute(
                pollFn({
                    // Execution happens within the given span.
                    check(Span.current().id() == withSpan.id())
                    polls.borrowMut() += 1
                    if (polls.borrow() == 1) {
                        Poll.Pending
                    } else {
                        Poll.Ready(Unit)
                    }
                }),
            )
        })
        pollingSpan.enter()
        val task = spawn(inner.future.borrowMut().take()!!)
        check(task.poll().isPending())
        check(Span.current().id() == pollingSpan.id())
        check(task.poll().isReady())
        check(Span.current().id() == pollingSpan.id())
        check(polls.borrow() == 2)
    }

    @kotlin.test.Test
    public fun withSpanExecutorCurrentPropagatesConstructionSpan() {
        setDefault(registry())
        val constructionSpan = infoSpan("construction")
        val executionSpan = infoSpan("execution")
        val pollingSpan = infoSpan("polling")
        check(executionSpan.id() != null)
        // Borrowing a local executor and future also checks that the wrapper
        // does not impose Send or static bounds on the inner executor.
        val polls = RefCell.new(0)
        val inner = DeferredExecutor.default()
        val executor = constructionSpan.inScope({ WithSpanExecutor.current(inner) })
        executionSpan.inScope({
            executor.execute(
                pollFn({
                    // Execution happens within the given span.
                    check(Span.current().id() == constructionSpan.id())
                    polls.borrowMut() += 1
                    if (polls.borrow() == 1) {
                        Poll.Pending
                    } else {
                        Poll.Ready(Unit)
                    }
                }),
            )
        })
        pollingSpan.enter()
        val task = spawn(inner.future.borrowMut().take()!!)
        check(task.poll().isPending())
        check(Span.current().id() == pollingSpan.id())
        check(task.poll().isReady())
        check(Span.current().id() == pollingSpan.id())
        check(polls.borrow() == 2)
    }

    @kotlin.test.Test
    public fun mkSpanExecutorCurrentPropagatesChildSpan() {
        setDefault(registry())
        val constructionSpan = infoSpan("construction")
        val executionSpan = infoSpan("execution")
        val pollingSpan = infoSpan("polling")
        check(executionSpan.id() != null)
        // A callback that creates a new child of the given span.
        val mk = { infoSpan(parent, tracing, Span, current, "child") }
        // Borrowing a local executor and future also checks that the wrapper
        // does not impose Send or static bounds on the inner executor.
        val polls = RefCell.new(0)
        val inner = DeferredExecutor.default()
        val executor = constructionSpan.inScope({ MkSpanExecutor.new(inner, mk) })
        executionSpan.inScope({
            executor.execute(
                pollFn({
                    // Execution happens within the created child span.
                    val span = Span.current()
                    check(span.metadata().unwrap().name() == "child")
                    polls.borrowMut() += 1
                    if (polls.borrow() == 1) {
                        Poll.Pending
                    } else {
                        Poll.Ready(Unit)
                    }
                }),
            )
        })
        pollingSpan.enter()
        val task = spawn(inner.future.borrowMut().take()!!)
        check(task.poll().isPending())
        check(Span.current().id() == pollingSpan.id())
        check(task.poll().isReady())
        check(Span.current().id() == pollingSpan.id())
        check(polls.borrow() == 2)
    }

    @kotlin.test.Test
    public fun mkSpanExecutorCurrentPropagatesCausalSpanRelationships() {
        // Use a subscriber that records `followsFrom` relationships.
        val subscriber = FollowsFromSubscriber.new(registry())
        val relationships = subscriber.followsFrom()
        setDefault(subscriber)
        val constructionSpan = infoSpan("construction")
        val executionASpan = infoSpan("execution_a")
        val executionBSpan = infoSpan("execution_b")
        val pollingSpan = infoSpan("polling")
        // A callback that creates a span that `followsFrom` the execution span.
        val mk =
            {
                val span = infoSpan("spawned")
                span.followsFrom(Span.current())
                span
            }
        val polls = RefCell.new(0)
        val inner = DeferredExecutor.default()
        val executor = constructionSpan.inScope({ MkSpanExecutor.new(inner, mk) })
        executionASpan.inScope({
            executor.execute(
                pollFn({
                    // Execution happens within the created child span.
                    val span = Span.current()
                    check(span.metadata().unwrap().name() == "spawned")
                    polls.borrowMut() += 1
                    if (polls.borrow() == 1) {
                        Poll.Pending
                    } else {
                        Poll.Ready(Unit)
                    }
                }),
            )
        })
        pollingSpan.enter()
        val task = spawn(inner.future.borrowMut().take()!!)
        check(task.poll().isPending())
        check(Span.current().id() == pollingSpan.id())
        check(relationships.lock().deref().len() == 1)
        check(task.poll().isReady())
        check(Span.current().id() == pollingSpan.id())
        check(polls.borrow() == 2)
        check(relationships.lock().deref().len() == 1)
        executionBSpan.inScope({
            executor.execute(
                pollFn({
                    val span = Span.current()
                    check(span.metadata().unwrap().name() == "spawned")
                    Poll.Ready(Unit)
                }),
            )
        })
        pollingSpan.enter()
        val task1 = spawn(inner.future.borrowMut().take()!!)
        check(task1.poll().isReady())
        // The first task followed from the `executionA` span. The second task
        // followed from the `executionB` span.
        val relationships1 = relationships.lock()
        check(relationships1.deref().len() == 2)
        check(relationships1[0].second == executionASpan.id().unwrap())
        check(relationships1[1].second == executionBSpan.id().unwrap())
    }
}
