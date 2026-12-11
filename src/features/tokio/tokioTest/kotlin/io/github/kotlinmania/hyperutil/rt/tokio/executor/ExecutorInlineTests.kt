// port-lint: tests rt/tokio/executor.rs
package io.github.kotlinmania.hyperutil.rt.tokio.executor

import io.github.kotlinmania.futuresutil.FutureExt
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.mem.drop
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.std.sync.nonpoison.mutex.Mutex
import io.github.kotlinmania.tokio.runtime.Builder
import io.github.kotlinmania.tokio.runtime.Handle
import io.github.kotlinmania.tokio.runtime.LocalRuntime
import io.github.kotlinmania.tokio.sync.oneshot.channel
import io.github.kotlinmania.tokio.task.LocalSet

public class ExecutorInlineTests {
    @kotlin.test.Test
    public fun simpleExecute(): Result<Unit, Error> {
        val (tx, rx) = channel()
        val executor = TokioExecutor.new()
        executor.execute(
            run {
                tx.send(Unit).unwrap()
            },
        )
        return rx.mapErr(Into::into)
    }

    @kotlin.test.Test
    public fun localExecutorWorksWithLocalSet() {
        // A future that will spawn a background task that increments a
        // (single-threaded) reference-counted integer, indicating via a
        // oneshot channel when that has been done.
        //
        // This is a `!Send` future, because it uses `Rc<T>`.
        val fut1 =
            run {
                val here = Mutex.new(0)
                val (tx, rx) = channel()
                // Spawn the background task on the local set.
                val executor = TokioLocalExecutor.new()
                val there = here.clone()
                val fut =
                    run {
                        // *there += 42;
                        there.lock().unwrap() = 42
                        tx.send(Unit).unwrap()
                    }
                executor.execute(fut)
                rx.unwrap()
                check(here.lock().unwrap() == 42)
            }
        // NOTE: We can't assert negative bounds but this can be uncommented
        // to check that `fut` above is a `!Send` future.
        // fn assertSync<T: Send>(_: &T) ()
        // assertSync(&fut);
        val runtime = Builder.newCurrentThread().build().unwrap()
        val localSet = LocalSet.new()
        localSet.blockOn(runtime, fut1)
    }

    @kotlin.test.Test
    public fun localExecutorWorksWithLocalRuntime() {
        // A future that will spawn a background task that increments a
        // (single-threaded) reference-counted integer, indicating via a
        // oneshot channel when that has been done.
        //
        // This is a `!Send` future, because it uses `Rc<T>`.
        val fut1 =
            run {
                val here = Mutex.new(0)
                val (tx, rx) = channel()
                // Spawn the background task on the local set.
                val executor = TokioLocalExecutor.new()
                val there = here.clone()
                val fut =
                    run {
                        // *there += 42;
                        there.lock().unwrap() = 42
                        tx.send(Unit).unwrap()
                    }
                executor.execute(fut)
                rx.unwrap()
                check(here.lock().unwrap() == 42)
            }
        // NOTE: We can't assert negative bounds but this can be uncommented
        // to check that `fut` above is a `!Send` future.
        // fn assertSync<T: Send>(_: &T) ()
        // assertSync(&fut);
        val runtime = LocalRuntime.new().unwrap()
        runtime.blockOn(fut1)
    }

    @kotlin.test.Test
    public fun handleExecutorCanExecuteTaskOnSeparateRuntime() {
        // Create a "foreground" runtime we will run our top-level on.
        val rt =
            Builder
                .newCurrentThread()
                .workerThreads(1)
                .name("foreground")
                .build()
                .unwrap()
        // Create a "background" runtime, whose handle will be used to spawn
        // background tasks by our executor.
        val background =
            Builder
                .newCurrentThread()
                .workerThreads(1)
                .name("background")
                .build()
                .unwrap()
        val handle = background.handle().clone()
        val executor = TokioHandleExecutor.new(handle)
        // Begin running the background runtime on a separate worker thread.
        val (shutdownTx, shutdownRx) = channel<Unit>()
        val worker =
            io
                .github.kotlinmania.rustlang.std.thread.builder.Builder.new()
                .name("execute-task-on-separate-runtime-worker").spawn({
        
                val fut = shutdownRx.map({ drop(it) })
                background.blockOn(fut)
            })
                .expect("should spawn thread")
        // Run a future that, when polled, spawns a background task onto the
        // handle executor. This background task retrieves the name of the
        // runtime that it is running on, and sends the name back to its
        // caller. The parent then asserts that the child was run on the
        // "background" runtime.
        rt.blockOn(
            run {
                val handle1 = Handle.current()
                val name = handle1.name().unwrap().toString()
                check(name == "foreground")
                val (tx, rx) = channel()
                val fut =
                    run {
                        val handle2 = Handle.current()
                        val name1 = handle2.name().unwrap().toString()
                        tx.send(name1).unwrap()
                    }
                executor.execute(fut)
                val name2 = rx.unwrap()
                check(name2 == "background")
            },
        )
        // Signal to the background runtime that it should shutdown now, and
        // then wait for the thread running it to finish.
        shutdownTx.send(Unit).expect("shutdown signal should be sent")
        worker.join().expect("worker thread should finish")
    }
}
