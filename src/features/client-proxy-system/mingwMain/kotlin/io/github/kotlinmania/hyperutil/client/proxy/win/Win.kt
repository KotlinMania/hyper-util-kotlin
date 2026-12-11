// port-lint: source client/proxy/win.rs
package io.github.kotlinmania.hyperutil.client.proxy.win

import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.hyperutil.client.proxy.matcher.Builder
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.windowsregistry.CURRENT_USER

public open class WinProxyParser(
    public var http: RustAllocString?,
    public var https: RustAllocString?,
    public var all: RustAllocString?,
) {
    public companion object {
        public fun parse(proxyServerSetting: String): WinProxyParser {
            var http: RustAllocString? = null
            var https: RustAllocString? = null
            var all: RustAllocString? = null
            for (proxy in proxyServerSetting.split(';').map(String::trim).filter({ p -> !p.isEmpty() })) {
                val (schema, authority) = proxy.let { s -> val idx = s.indexOf('='); if (idx < 0) null else Pair(s.substring(0, idx), s.substring(idx + 1)) } ?: run {
                    all = proxy.into()
                    continue
                }
                var builder = Uri.builder()
                builder = builder.pathAndQuery("/")
                builder = builder.authority(authority)
                when (schema) {
                    "http" -> {
                        builder = builder.scheme("http")
                        http = builder.build().ok()?.let({ v -> v.toString() })
                    }
                    "https" -> {
                        builder = builder.scheme("https")
                        https = builder.build().ok()?.let({ v -> v.toString() })
                    }
                    "socks" -> {
                        builder = builder.scheme("socks")
                        all = builder.build().ok()?.let({ v -> v.toString() })
                    }
                    // For unknown or no scheme, ignore for now.
                    else -> Unit
                }
            }
            return WinProxyParser(http = http, https = https, all = all)
        }
    }
}

internal fun ipv4WildcardToCidr(value: String): RustAllocString? {
    val parts = Vec.from(value.split('.').toList())
    val wildcard = (ArrayDeque(parts.asSlice()).indexOfFirst({ part -> part == "*" }).takeIf { it >= 0 } ?: return null)
    if (wildcard == 0 || wildcard > 3 || ((parts).asSlice().subList(wildcard, (parts).len())).any({ part -> part != "*" })) {
        return null
    }
    val octets = MutableList(4) { 0 }
    for ((index, part) in ((parts).asSlice().subList(0, wildcard)).mapIndexed { index, item -> Pair(index, item) }) {
        octets[index] = (part.parse().ok() ?: return null)
    }
    return RustAllocString.from("${octets[0]}.${octets[1]}.${octets[2]}.${octets[3]}/${wildcard * 8}")
}

public fun normalizeProxyOverride(value: String): RustAllocString =
    Vec.from((value
        .split(';').map({ entry ->
        val entry1 = entry.trim()
        (ipv4WildcardToCidr(entry1) ?: entry1.toString())
    })).toList())
        .join(",")
        .replace("*.", "")

public fun withSystem(builder: Builder) {
    val settings1 =
        when (val matchVal = CURRENT_USER.open("Software\\Microsoft\\Windows\\CurrentVersion\\Internet Settings")) {
            is Result.Ok -> {
                val settings = matchVal.okValue()
                settings
            }
            else -> {
                return
            }
        }
    if (settings1.getU32("ProxyEnable").unwrapOr(0) == 0) {
        return
    }
    when (val matchVal1 = settings1.getString("ProxyServer")) {
        is Result.Ok -> {
            val value = matchVal1.okValue()
            val parsed = WinProxyParser.parse(value)
            when (val matchVal2 = parsed.http) {
                null -> {}
                else -> {
                    val value1 = matchVal2
                    if (builder.http.isEmpty()) {
                        builder.http = value1
                    }
                }
            }
            when (val matchVal3 = parsed.https) {
                null -> {}
                else -> {
                    val value2 = matchVal3
                    if (builder.https.isEmpty()) {
                        builder.https = value2
                    }
                }
            }
            when (val matchVal4 = parsed.all) {
                null -> {}
                else -> {
                    val value3 = matchVal4
                    if (builder.all.isEmpty()) {
                        builder.all = value3
                    }
                }
            }
        }
        else -> {}
    }
    if (builder.no.isEmpty()) {
        when (val matchVal5 = settings1.getString("ProxyOverride")) {
            is Result.Ok -> {
                val value4 = matchVal5.okValue()
                builder.no = normalizeProxyOverride(value4)
            }
            else -> {}
        }
    }
}
