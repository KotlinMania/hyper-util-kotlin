package io.github.kotlinmania.hyperutil.client.legacy.connect

import io.github.kotlinmania.http.extensions.Extensions
import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyperutil.service.oneshot.Oneshot
import io.github.kotlinmania.rustlang.core.error.Error
import io.github.kotlinmania.rustlang.core.mem.ReprKind
import io.github.kotlinmania.rustlang.core.mem.StructLayout
import io.github.kotlinmania.rustlang.core.mem.StructTypeLayout
import io.github.kotlinmania.towerservice.Service

public typealias Future<S> = Oneshot<S, Uri>

/**
 * Describes a type returned by a connector.
 */
public interface Connection {
    /**
     * Return metadata describing the connection.
     */
    public fun connected(): Connected
}

public sealed class Alpn {
    public data object H2 : Alpn()
    public data object None : Alpn()

    public fun rustEquals(other: Alpn): Boolean = this == other

    private fun kmDiscriminant(): Int =
        when (this) {
            H2 -> 0
            None -> 1
        }

    public fun toByte(): Byte = kmDiscriminant().toByte()

    public fun toUByte(): UByte = kmDiscriminant().toUByte()

    public fun toShort(): Short = kmDiscriminant().toShort()

    public fun toUShort(): UShort = kmDiscriminant().toUShort()

    public fun toInt(): Int = kmDiscriminant()

    public fun toUInt(): UInt = kmDiscriminant().toUInt()

    public fun toLong(): Long = kmDiscriminant().toLong()

    public fun toULong(): ULong = kmDiscriminant().toULong()
}

public interface ExtraInner {
    public fun cloneBox(): ExtraInner

    public fun set(res: Extensions)
}

/**
 * Connect to a destination, returning an IO transport.
 *
 * A connector receives a [`Uri`](::http.Uri) and returns a `Future` of the
 * ready connection.
 *
 * # Trait Alias
 *
 * This is really just an *alias* for the `tower.Service` trait, with
 * additional bounds set for convenience *inside* hyper. You don't actually
 * implement this trait, but `tower.Service<Uri>` instead.
 */
internal interface Connect<Svc> {
    public fun connect(internalOnly: Internal, dst: Uri): Future
}

internal interface ConnectSvc<Connection, Error, out Future> {
    public fun connect(internalOnly: Internal, dst: Uri): Future
}

internal fun <S, T> S.connect(arg0: Internal, dst: Uri): Oneshot<S, Uri> where S : Service<Uri, T>, T : Read<T>, T : Write<T>, T : Connection = Oneshot.new(this, dst)

internal interface Sealed

public open class Internal {
    public companion object {
        public val TYPE_LAYOUT: StructTypeLayout<Internal> =
            StructTypeLayout(
                StructLayout.compute(
                    name = "Internal",
                    fields = emptyList(),
                    repr = ReprKind.RUST,
                ),
                { addr ->
                    Internal()
                },
                { addr, value ->
                },
            )

        public fun typeLayout(): StructTypeLayout<Internal> = TYPE_LAYOUT
    }
}
