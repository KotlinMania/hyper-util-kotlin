package io.github.kotlinmania.hyperutil.client.legacy.connect

import io.github.kotlinmania.http.extensions.Extensions
import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.rustlang.core.mem.FieldSpec
import io.github.kotlinmania.rustlang.core.mem.PrimitiveLayouts
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout

// Connectors used by the `Client`.
//
// This module contains:
//
// - A default [`HttpConnector`][] that does DNS resolution and establishes
//   connections over TCP. This connector is available with the `tokio`
//   feature on targets other than Wasm and Fuchsia.
// - Types to build custom connectors.
//
// # Connectors
//
// A "connector" is a [`Service`][] that takes a [`Uri`][] destination, and
// its `Response` is some type implementing [`Read`][], [`Write`][],
// and [`Connection`][].
//
// ## Custom Connectors
//
// A simple connector that ignores the `Uri` destination and always returns
// a TCP connection to the same address could be written like this:
//
// ```rust,ignore
// let connector = tower.serviceFn(|_dst| async {
//     tokio.net.TcpStream.connect("127.0.0.1:1337")
// })
// ```
//
// Or, fully written out:
//
// ```kotlin
// import http.Uri
// import io.github.kotlinmania.rustlang.core.io.error.Error
// import io.github.kotlinmania.rustlang.core.result.Result
// import io.github.kotlinmania.rustlang.core.task.Context
// import io.github.kotlinmania.rustlang.std.net.SocketAddr
// import io.github.kotlinmania.rustlang.std.pin.Pin
// import io.github.kotlinmania.rustlang.std.task.Poll
// import tokio.net.TcpStream
// import towerservice.Service
//
// public typealias Response = TcpStream
//
// public typealias Future = Pin<Future<Result<Response, Error>>>
//
// internal fun doctestEntry() {
//     open class LocalConnector : Service<Uri> {
//         public open fun clone(): LocalConnector = LocalConnector()
//
//         public open fun pollReady(arg0: Context): Poll<Result<Unit, Error>> {
//             // This connector is always ready, but others might not be.
//             return Poll.Ready(Result.Ok<Unit, Any?>(Unit))
//         }
//
//         public open fun call(arg0: Uri): Pin<Future> {
//             return Holder.pin(TcpStream.connect(SocketAddr.from(Pair(listOf(127, 0, 0, 1), 1337))))
//         }
//     }
// }
// ```
//
// It's worth noting that for `TcpStream`s, the [`HttpConnector`][] is a
// better starting place to extend from.
//
// [HttpConnector]: HttpConnector
// [Service]: towerService.Service
// [Uri]: ::http.Uri
// [Read]: hyper.rt.Read
// [Write]: hyper.rt.Write
// [Connection]: Connection

public open class Ex1(
    public var value: Int,
) {
    public var field0: Int
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): Ex1 = Ex1(value)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Ex1) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "Ex1(value=$value)"

    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Ex1> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Ex1",
                    fields = listOf(
                        FieldSpec("value", 4L, 4L),
                    ),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Ex1(
                        (PrimitiveLayouts.USIZE32).readNative(addr),
                    )
                },
                { addr, value ->
                    (PrimitiveLayouts.USIZE32).writeNative(addr, value.value)
                },
            )

        public fun typeLayout(): StructTypeLayout<Ex1> = TYPE_LAYOUT
    }
}

public open class Ex2(
    public var value: String,
) {
    public var field0: String
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): Ex2 = Ex2(value)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Ex2) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "Ex2(value=$value)"

    public companion object
}

public open class Ex3(
    public var value: String,
) {
    public var field0: String
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): Ex3 = Ex3(value)

    override fun equals(other: Any?): Boolean {
        if (this === other) return true
        if (other !is Ex3) return false
        if (this.value != other.value) return false
        return true
    }

    override fun hashCode(): Int = this.value.hashCode()

    override fun toString(): String = "Ex3(value=$value)"

    public companion object
}

public class ConnectInlineTests {
    @kotlin.test.Test
    public fun testConnectedExtra() {
        val c1 = Connected.new().extra(Ex1(41))
        val ex = Extensions.new()
        check(ex.get<Ex1>() == null)
        (c1.extra ?: error("c1 extra")).set(ex)
        check(ex.get<Ex1>() == Ex1(41))
    }

    @kotlin.test.Test
    public fun testConnectedExtraChain() {
        // If a user composes connectors and at each stage, there's "extra"
        // info to attach, it shouldn't override the previous extras.
        val c1 =
            Connected
                .new()
                .extra(Ex1(45))
                .extra(Ex2("zoom"))
                .extra(Ex3("pew pew"))
        val ex1 = Extensions.new()
        check(ex1.get<Ex1>() == null)
        check(ex1.get<Ex2>() == null)
        check(ex1.get<Ex3>() == null)
        (c1.extra ?: error("c1 extra")).set(ex1)
        check(ex1.get<Ex1>() == Ex1(45))
        check(ex1.get<Ex2>() == Ex2("zoom"))
        check(ex1.get<Ex3>() == Ex3("pew pew"))
        // Just like extensions, inserting the same type overrides previous type.
        val c2 =
            Connected
                .new()
                .extra(Ex1(33))
                .extra(Ex2("hiccup"))
                .extra(Ex1(99))
        val ex2 = Extensions.new()
        (c2.extra ?: error("c2 extra")).set(ex2)
        check(ex2.get<Ex1>() == Ex1(99))
        check(ex2.get<Ex2>() == Ex2("hiccup"))
    }
}
