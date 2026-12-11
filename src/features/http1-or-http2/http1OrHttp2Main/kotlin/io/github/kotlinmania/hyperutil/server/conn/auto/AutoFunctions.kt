package io.github.kotlinmania.hyperutil.server.conn.auto

import io.github.kotlinmania.http.request.Request
import io.github.kotlinmania.http.response.Response
import io.github.kotlinmania.httpbody.Body
import io.github.kotlinmania.hyper.body.incoming.Incoming
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyper.service.http.HttpService
import io.github.kotlinmania.hyper.service.service.Service
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.marker.PhantomPinned
import io.github.kotlinmania.rustlang.core.task.poll.Poll
import io.github.kotlinmania.rustlang.core.task.wake.Context

/**
 * Start a graceful shutdown process for this connection.
 *
 * This `Connection` should continue to be polled until shutdown can finish.
 *
 * # Note
 *
 * This should only be called while the `Connection` future is still pending. If called after
 * `Connection.poll` has resolved, this does nothing.
 */
public fun <I, S, E, B> Connection<I, S, E>.gracefulShutdown() where S : HttpService<Incoming, B>, I : Read<I>, I : Write<I>, B : Body, E : HttpServerConnExec<Future, B> {
    when (this.project().state.project()) {
        else -> error("unreachable")
    }
}

/**
 * Make this Connection static, instead of borrowing from Builder.
 */
public fun <I, S, E, B> Connection<I, S, E>.intoOwned(): Connection<I, S, E> where S : HttpService<Incoming, B>, I : Read<I>, I : Write<I>, B : Body, E : HttpServerConnExec<Future, B> =
    Connection(pin = PhantomPinned, state = when (val matchVal = this.state) {
        is ConnState.Auto -> {
            val conn = matchVal.conn
            val builder = matchVal.builder
            ConnState.Auto(conn = conn, builder = Cow.Owned(builder.clone()))
        }
        else -> error("unreachable")
    })

public fun <I, S, E, B> Connection<I, S, E>.poll(cx: Context): Poll<Result<Unit>> where S : Service<Request<Incoming>, Response<B>>, B : Body, I : Read<I>, I : Write<I>, E : HttpServerConnExec<Future, B> {
    while (true) {
        val thisRef = this.asMut().project()
        when (thisRef.state.asMut().project()) {
            else -> error("unreachable")
        }
    }
}

/**
 * Start a graceful shutdown process for this connection.
 *
 * This `UpgradeableConnection` should continue to be polled until shutdown can finish.
 *
 * # Note
 *
 * This should only be called while the `Connection` future is still nothing. pending. If
 * called after `UpgradeableConnection.poll` has resolved, this does nothing.
 */
public fun <I, S, E, B> UpgradeableConnection<I, S, E>.gracefulShutdown() where S : HttpService<Incoming, B>, I : Read<I>, I : Write<I>, B : Body, E : HttpServerConnExec<Future, B> {
    when (this.project().state.project()) {
        else -> error("unreachable")
    }
}

/**
 * Make this Connection static, instead of borrowing from Builder.
 */
public fun <I, S, E, B> UpgradeableConnection<I, S, E>.intoOwned(): UpgradeableConnection<I, S, E> where S : HttpService<Incoming, B>, I : Read<I>, I : Write<I>, B : Body, E : HttpServerConnExec<Future, B> =
    UpgradeableConnection(pin = PhantomPinned, state = when (val matchVal = this.state) {
        is UpgradeableConnState.Auto -> {
            val conn = matchVal.conn
            val builder = matchVal.builder
            UpgradeableConnState.Auto(conn = conn, builder = Cow.Owned(builder.clone()))
        }
        else -> error("unreachable")
    })

public fun <I, S, E, B> UpgradeableConnection<I, S, E>.poll(cx: Context): Poll<Result<Unit>> where S : Service<Request<Incoming>, Response<B>>, B : Body, I : Read<I>, I : Write<I>, E : HttpServerConnExec<Future, B> {
    while (true) {
        val thisRef = this.asMut().project()
        when (thisRef.state.asMut().project()) {
            else -> error("unreachable")
        }
    }
}
