package io.github.kotlinmania.hyperutil.server.conn.auto

import io.github.kotlinmania.httpbody.Body
import io.github.kotlinmania.rustlang.core.marker.PhantomData

public typealias Error = io.github.kotlinmania.rustlang.core.error.Error

public typealias Result<T> = io.github.kotlinmania.rustlang.core.result.Result<T, Error>

/**
 * Exactly equivalent to [Http2ServerConnExec].
 */
public interface HttpServerConnExec<A, B : Body>

public open class Version(
    public val handle: Long = -1L,
) {
    public val ptr: Long get() = handle
}

// A custom COW, since the libstd is has ToOwned bounds that are too eager.
public sealed class Cow<T> {
    public data class Borrowed<T>(
        public var value: T,
    ) : Cow<T>()
    public data class Owned<T>(
        public var value: T,
    ) : Cow<T>()

    public open fun deref(): T =
        when (this) {
            is Cow.Borrowed<*, *> -> {
                val (t) = this as Cow.Borrowed<T>
                t
            }
            is Cow.Owned<*, *> -> {
                val (t1) = this as Cow.Owned<T>
                t1
            }
        }
}

public typealias Http1Connection<I, S> = Pair<PhantomData<I>, PhantomData<S>>

public typealias Http2Connection<I, S, E> = Triple<PhantomData<I>, PhantomData<S>, PhantomData<E>>

public typealias Http1UpgradeableConnection<I, S> = Pair<PhantomData<I>, PhantomData<S>>
