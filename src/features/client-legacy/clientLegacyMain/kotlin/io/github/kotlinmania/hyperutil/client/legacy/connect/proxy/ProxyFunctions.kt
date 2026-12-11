package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy

import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.http.uri.scheme.Scheme

/**
 * The port to ask the proxy for, defaulting by scheme like `HttpConnector`.
 */
internal fun dstPort(dst: Uri): UShort =
    (dst.portU16() ?: run {
        if (dst.scheme() == Scheme.HTTP) {
            80
        } else {
            443
        }
    })
