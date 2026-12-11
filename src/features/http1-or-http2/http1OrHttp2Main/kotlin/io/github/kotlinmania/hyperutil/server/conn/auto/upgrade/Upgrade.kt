// port-lint: source server/conn/auto/upgrade.rs
package io.github.kotlinmania.hyperutil.server.conn.auto.upgrade

import io.github.kotlinmania.bytes.bytes.Bytes
import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.hyper.rt.io.Read
import io.github.kotlinmania.hyper.rt.io.Write
import io.github.kotlinmania.hyper.upgrade.Upgraded
import io.github.kotlinmania.hyperutil.server.conn.auto.rewind.Rewind
import io.github.kotlinmania.rustlang.core.result.Result

// Upgrade utilities.

/**
 * Tries to downcast the internal trait object to the type passed.
 *
 * On success, returns the downcasted parts. On error, returns the Upgraded back.
 * This is a kludge to work around the fact that the machinery provided by
 * [hyperUtil.server.conn.auto] wraps the inner `T` with a private type
 * that is not reachable from outside the crate.
 *
 * This kludge will be removed when this machinery is added back to the main
 * `hyper` code.
 */
public fun <T> downcast(upgraded: Upgraded): Result<Parts<T>, Upgraded> where T : Read<T>, T : Write<T> {
    val structVal = when (val tryResult = upgraded.downcast<Rewind<T>>()) { is Result.Ok<*, *> -> tryResult.okValue(); is Result.Err<*, *> -> return Result.Err<Parts<T>, Upgraded>(tryResult.errValue()) }
    val rewind = structVal.io
    var readBuf = structVal.readBuf
    when (val matchVal = rewind.pre) {
        null -> {}
        else -> {
            val pre = matchVal
            readBuf = if (readBuf.isEmpty()) {
                pre
            } else {
                val buf = BytesMut.from(readBuf)
                buf.extendFromSlice(pre)
                buf.freeze()
            }
        }
    }
    return Result.Ok<Parts<T>, Upgraded>(Parts(io = rewind.inner, readBuf = readBuf))
}

/**
 * The deconstructed parts of an [Upgraded] type.
 *
 * Includes the original IO type, and a read buffer of bytes that the
 * HTTP state machine may have already read before completing an upgrade.
 */
public open class Parts<T>(
    /**
     * The original IO object used before the upgrade.
     */
    public var io: T,
    /**
     * A buffer of bytes that have been read but not processed as HTTP.
     *
     * For instance, if the `Connection` is used for an HTTP upgrade request,
     * it is possible the server sent back the first bytes of the new protocol
     * along with the response upgrade.
     *
     * You will want to check for any existing bytes if you plan to continue
     * communicating on the IO object.
     */
    public var readBuf: Bytes,
) {
    override fun toString(): String = "Parts(io=$io, readBuf=$readBuf)"

    public companion object
}
