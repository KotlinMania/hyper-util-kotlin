// port-lint: source client/proxy/matcher.rs
package io.github.kotlinmania.hyperutil.client.proxy.matcher

import io.github.kotlinmania.base64.prelude.BASE64_STANDARD
import io.github.kotlinmania.base64.write.encoder.EncoderWriter
import io.github.kotlinmania.http.header.value.HeaderValue
import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.http.uri.scheme.Scheme
import io.github.kotlinmania.hyperutil.client.stripIpv6Brackets
import io.github.kotlinmania.ipnet.IpNet
import io.github.kotlinmania.percentencoding.percentDecodeStr
import io.github.kotlinmania.rustlang.alloc.alloc.Global
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.alloc.vec.new
import io.github.kotlinmania.rustlang.core.char.methods.eqIgnoreAsciiCase
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.fmt.Error
import io.github.kotlinmania.rustlang.core.fmt.builders.debugStructNew
import io.github.kotlinmania.rustlang.core.io.write.Write
import io.github.kotlinmania.rustlang.core.mem.NativeHandleTypeLayout
import io.github.kotlinmania.rustlang.core.net.ipaddr.IpAddr
import io.github.kotlinmania.rustlang.core.net.parser.fromStrIpAddr
import io.github.kotlinmania.rustlang.core.num.saturatingSub
import io.github.kotlinmania.rustlang.core.result.Result
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len
import io.github.kotlinmania.rustlang.std.env.varOs
import io.github.kotlinmania.rustlang.std.env.variable
import io.github.kotlinmania.rustlang.std.ffi.OsStr

// Proxy matchers
//
// This module contains different matchers to configure rules for when a proxy
// should be used, and if so, with what arguments.
//
// A [Matcher] can be constructed either using environment variables, or
// a [Matcher.builder].
//
// Once constructed, the `Matcher` can be asked if it intercepts a `Uri` by
// calling [Matcher.intercept].
//
// An [Intercept] includes the destination for the proxy, and any parsed
// authentication to be used.

/**
 * A proxy matcher, usually built from environment variables.
 */
public open class Matcher(
    public var http: Intercept?,
    public var https: Intercept?,
    public var no: NoProxy,
) {
    // ===== impl Matcher =====

    /**
     * Check if the destination should be intercepted by a proxy.
     *
     * If the proxy rules match the destination, a new `Uri` will be returned
     * to connect to.
     */
    public open fun intercept(dst: Uri): Intercept? {
        // Note(perf): don't need to check `no` if below doesn't match...
        if (this.no.contains((dst.host() ?: return null))) {
            return null
        }
        return when (dst.schemeStr()) {
            "http" -> this.http
            "https" -> this.https
            else -> null
        }
    }

    public open fun fmt(f: StringBuilder): Result<Unit, Error> {
        val b = debugStructNew(f, "Matcher")
        when (val matchVal = this.http) {
            null -> {}
            else -> {
                val http = matchVal
                b.field("http", http)
            }
        }
        when (val matchVal1 = this.https) {
            null -> {}
            else -> {
                val https = matchVal1
                b.field("https", https)
            }
        }
        if (!this.no.isEmpty()) {
            b.field("no", this.no)
        }
        return run {
            b.finish()
            Result.Ok<Unit, Error>(Unit)
        }
    }

    public companion object {
        /**
         * Create a matcher reading the current environment variables.
         *
         * This checks for values in the following variables, treating them the
         * same as curl does:
         *
         * - `ALL_PROXY`/`allProxy`
         * - `HTTPS_PROXY`/`httpsProxy`
         * - `HTTP_PROXY`/`httpProxy`
         * - `NO_PROXY`/`noProxy`
         */
        public fun fromEnv(): Matcher = Builder.fromEnv().build()

        /**
         * Create a matcher from the environment or system.
         *
         * This checks the same environment variables as `fromEnv()`, and if not
         * set, checks the system configuration for values for the OS.
         *
         * This constructor is always available, but if the `client - proxy - system`
         * feature is enabled, it will check more configuration. Use this
         * constructor if you want to allow users to optionally enable more, or
         * use `fromEnv` if you do not want the values to change based on an
         * enabled feature.
         */
        public fun fromSystem(): Matcher = Builder.fromSystem().build()

        /**
         * Start a builder to configure a matcher.
         */
        public fun builder(): Builder = Builder.default()
    }
}

/**
 * A matched proxy,
 *
 * This is returned by a matcher if a proxy should be used.
 */
public open class Intercept(
    internal var uri: Uri,
    public var auth: Auth,
) {
    public open fun clone(): Intercept = Intercept(uri, auth)

    // ===== impl Intercept =====

    /**
     * Get the `http.Uri` for the target proxy.
     */
    public open fun uri(): Uri = this.uri

    /**
     * Get any configured basic authorization.
     *
     * This should usually be used with a `Proxy - Authorization` header, to
     * send in Basic format.
     *
     * # Example
     *
     * ```kotlin
     * val m = Matcher.builder().all("https://Aladdin:opensesame@localhost:8887").build()
     * val proxy = m.intercept(uri).expect("example")
     * val auth = proxy.basicAuth().expect("example")
     * check(auth == "Basic QWxhZGRpbjpvcGVuc2VzYW1l")
     * ```
     */
    public open fun basicAuth(): HeaderValue? =
        when (val matchVal = this.auth) {
            is Auth.Basic -> {
                val (value) = matchVal
                value
            }
            else -> {
                null
            }
        }

    /**
     * Get any configured raw authorization.
     *
     * If not detected as another scheme, this is the username and password
     * that should be sent with whatever protocol the proxy handshake uses.
     *
     * # Example
     *
     * ```kotlin
     * val m = Matcher.builder().all("socks5h://Aladdin:opensesame@localhost:8887").build()
     * val proxy = m.intercept(uri).expect("example")
     * val auth = proxy.rawAuth().expect("example")
     * check(auth == Pair("Aladdin", "opensesame"))
     * ```
     */
    public open fun rawAuth(): Pair<String, String>? =
        when (val matchVal = this.auth) {
            is Auth.Raw -> {
                val (u, p) = matchVal
                Pair(u.asStr(), p.asStr())
            }
            else -> {
                null
            }
        }

    public open fun fmt(f: StringBuilder): Result<Unit, Error> =
        run {
            debugStructNew(f, "Intercept").field("uri", this.uri).finish()
            Result.Ok<Unit, Error>(Unit)
        }

    public companion object
}

/**
 * A builder to create a [Matcher].
 *
 * Construct with [Matcher.builder].
 */
public open class Builder(
    public var isCgi: Boolean,
    internal var all: RustAllocString,
    internal var http: RustAllocString,
    internal var https: RustAllocString,
    internal var no: RustAllocString,
) {
    // ===== impl Builder =====

    /**
     * Set the target proxy for all destinations.
     */
    public open fun <S> all(value: S): Builder where S : IntoValue {
        this.all = value.intoValue()
        return this
    }

    /**
     * Set the target proxy for HTTP destinations.
     */
    public open fun <S> http(value: S): Builder where S : IntoValue {
        this.http = value.intoValue()
        return this
    }

    /**
     * Set the target proxy for HTTPS destinations.
     */
    public open fun <S> https(value: S): Builder where S : IntoValue {
        this.https = value.intoValue()
        return this
    }

    /**
     * Set the "no" proxy filter.
     *
     * The rules are as follows:
     * * Entries are expected to be comma-separated (whitespace between entries is ignored)
     * * IP addresses (both IPv4 and IPv6) are allowed, as are optional subnet masks (by adding /size,
     *   for example "`192.168.1.0 / 24`").
     * * An entry "`*`" matches all hostnames (this is the only wildcard allowed)
     * * Any other entry is considered a domain name (and may contain a leading dot, for example `google.com`
     *   and `.google.com` are equivalent) and would match both that domain AND all subdomains.
     *
     * For example, if `"NO_PROXY=google.com, 192.168.1.0/24"` was set, all of the following would match
     * (and therefore would bypass the proxy):
     * * `http:`
     * * `http:`
     * * `http:`
     *
     * The URL `http:` would not match.
     */
    public open fun <S> no(value: S): Builder where S : IntoValue {
        this.no = value.intoValue()
        return this
    }

    /**
     * Construct a [Matcher] using the configured values.
     */
    public open fun build(): Matcher {
        if (this.isCgi) {
            return Matcher(http = null, https = null, no = NoProxy.empty())
        }
        val all = parseEnvUri(this.all.asStr())
        return Matcher(http = (parseEnvUri(this.http.asStr()) ?: all), https = (parseEnvUri(this.https.asStr()) ?: all), no = NoProxy.fromString(this.no.asStr()))
    }

    public companion object {
        public fun default(): Builder = Builder(false, null as RustAllocString, null as RustAllocString, null as RustAllocString, null as RustAllocString)

        public fun fromEnv(): Builder = Builder(isCgi = varOs(OsStr.new("REQUEST_METHOD")) != null, all = getFirstEnv(listOf("ALL_PROXY", "all_proxy")), http = getFirstEnv(listOf("HTTP_PROXY", "http_proxy")), https = getFirstEnv(listOf("HTTPS_PROXY", "https_proxy")), no = getFirstEnv(listOf("NO_PROXY", "no_proxy")))

        public fun fromSystem(): Builder {
            val builder = Builder.fromEnv()
            return builder
        }
    }
}

public sealed class Auth {
    public data object Empty : Auth()
    public data class Basic(
        public var value: HeaderValue,
    ) : Auth()
    public data class Raw(
        public var field0: RustAllocString,
        public var field1: RustAllocString,
    ) : Auth()
}

/**
 * A filter for proxy matchers.
 *
 * This type is based off the `NO_PROXY` rules used by curl.
 */
public open class NoProxy(
    public var ips: IpMatcher,
    public var domains: DomainMatcher,
) {
    public open fun clone(): NoProxy = NoProxy(ips, domains)

    override fun toString(): String = "NoProxy(ips=$ips, domains=$domains)"

    /**
     * Return true if this matches the host (domain or IP).
     */
    public open fun contains(host: String): Boolean {
        // According to RFC3986, raw IPv6 hosts will be wrapped in []. So we need to strip those off
        // the end in order to parse correctly
        val host1 = stripIpv6Brackets(host)
        return run {
            val matchVal = fromStrIpAddr(host1)
            when (matchVal) { is Result.Ok<*, *> -> {
                val ip = matchVal.okValue()
                this.ips.contains(ip)
            }; is Result.Err<*, *> -> {
                this.domains.contains(host1)
            } }
        }
    }

    public open fun isEmpty(): Boolean = this.ips.value.isEmpty() && this.domains.value.isEmpty()

    public companion object {
        public fun default(): NoProxy = NoProxy(null as IpMatcher, null as DomainMatcher)

        //
        // fn fromEnv() -> NoProxy (
        // let raw = std.env.variable("NO_PROXY")
        // .orElse(|_| std.env.variable("noProxy"))
        // .unwrapOrDefault();
        //
        // Self.fromString(&raw)
        // )
        //
        public fun empty(): NoProxy = NoProxy(ips = IpMatcher(Vec.new<Ip>(NativeHandleTypeLayout<Ip>())), domains = DomainMatcher(Vec.new<RustAllocString>(RustAllocString.TYPE_LAYOUT)))

        /**
         * Returns a new no-proxy configuration based on a `noProxy` string (or `None` if no variables
         * are set)
         * The rules are as follows:
         * * The environment variable `NO_PROXY` is checked, if it is not set, `noProxy` is checked
         * * If neither environment variable is set, `None` is returned
         * * Entries are expected to be comma-separated (whitespace between entries is ignored)
         * * IP addresses (both IPv4 and IPv6) are allowed, as are optional subnet masks (by adding /size,
         *   for example "`192.168.1.0 / 24`").
         * * An entry "`*`" matches all hostnames (this is the only wildcard allowed)
         * * Any other entry is considered a domain name (and may contain a leading dot, for example `google.com`
         *   and `.google.com` are equivalent) and would match both that domain AND all subdomains.
         *
         * For example, if `"NO_PROXY=google.com, 192.168.1.0/24"` was set, all of the following would match
         * (and therefore would bypass the proxy):
         * * `http:`
         * * `http:`
         * * `http:`
         *
         * The URL `http:` would not match.
         */
        public fun fromString(noProxyList: String): NoProxy {
            val ips = Vec.new<Ip>(NativeHandleTypeLayout<Ip>())
            val domains = Vec.new<RustAllocString>(RustAllocString.TYPE_LAYOUT)
            val parts = noProxyList.split(',').map(String::trim)
            for (part in parts) {
                run {
                    val matchVal = part.parse<IpNet>()
                    when (matchVal) { is Result.Ok<*, *> -> {
                        val ip = matchVal.okValue()
                        ips.push(Ip.Network(ip))
                    }; is Result.Err<*, *> -> {
                        run {
                            val matchVal1 = fromStrIpAddr(part)
                            when (matchVal1) { is Result.Ok<*, *> -> {
                                val addr = matchVal1.okValue()
                                ips.push(Ip.Address(addr))
                            }; is Result.Err<*, *> -> {
                                if (!part.trim().isEmpty()) {
                                    domains.push(part.toOwned())
                                }
                            } }
                        }
                    } }
                }
            }
            return NoProxy(ips = IpMatcher(ips), domains = DomainMatcher(domains))
        }
    }
}

public open class DomainMatcher internal constructor(
    valueCtorArg: Vec<RustAllocString, Global>,
) {
    public var value: Vec<RustAllocString, Global> = valueCtorArg
        internal set

    public var field0: Vec<RustAllocString, Global>
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): DomainMatcher = DomainMatcher(value)

    override fun toString(): String = "DomainMatcher(value=$value)"

    // The following links may be useful to understand the origin of these rules:
    // * https://curl.se/libcurl/c/CURLOPT_NOPROXY.html
    // * https://github.com/curl/curl/issues/1208
    public open fun contains(domain: String): Boolean {
        val domainLen = domain.length
        for (d in this.value) {
            if (d.eqIgnoreAsciiCase(domain) || (d.stripPrefix('.')?.let({ s -> s.eqIgnoreAsciiCase(domain) }) ?: false)) {
                return true
            } else if ((domain.get(domainLen.saturatingSub(d.len()) until Int.MAX_VALUE)?.let({ s -> s.eqIgnoreAsciiCase(d) }) ?: false)) {
                if (d.asStr().startsWith('.')) {
                    // If the first character of d is a dot, that means the first character of domain
                    // must also be a dot, so we are looking at a subdomain of d and that matches
                    return true
                } else if ((domain.encodeToByteArray().map { it.toUByte() }).getOrNull(domainLen - d.len() - 1) == 46u.toUByte()) {
                    // Given that d is a prefix of domain, if the prior character in domain is a dot
                    // then that means we must be matching a subdomain of d, and that matches
                    return true
                }
            } else if (d.asStr() == "*") {
                return true
            }
        }
        return false
    }

    public companion object {
        public operator fun invoke(
            value: Vec<RustAllocString, Global>,
        ): DomainMatcher = DomainMatcher(
            valueCtorArg = value,
        )

        public fun default(): DomainMatcher = DomainMatcher(Vec.new())
    }
}

public open class IpMatcher internal constructor(
    valueCtorArg: Vec<Ip, Global>,
) {
    public var value: Vec<Ip, Global> = valueCtorArg
        internal set

    public var field0: Vec<Ip, Global>
        get() = value
        set(v) {
            value = v
        }

    public open fun clone(): IpMatcher = IpMatcher(value)

    override fun toString(): String = "IpMatcher(value=$value)"

    public open fun contains(addr: IpAddr): Boolean {
        for (ip in this.value) {
            when (ip) {
                is Ip.Address -> {
                    val (address) = ip
                    if (addr == address) {
                        return true
                    }
                }
                is Ip.Network -> {
                    val (net) = ip
                    if (net.contains(addr)) {
                        return true
                    }
                }
            }
        }
        return false
    }

    public companion object {
        public operator fun invoke(
            value: Vec<Ip, Global>,
        ): IpMatcher = IpMatcher(
            valueCtorArg = value,
        )

        public fun default(): IpMatcher = IpMatcher(Vec.new())
    }
}

public sealed class Ip {
    public data class Address(
        public var value: IpAddr,
    ) : Ip()
    public data class Network(
        public var value: IpNet,
    ) : Ip()
}

internal fun getFirstEnv(names: List<String>): RustAllocString {
    for (name in names) {
        when (val matchVal = variable(OsStr.new(name))) {
            is Result.Ok -> {
                val value = matchVal.okValue()
                return value
            }
            else -> {}
        }
    }
    return RustAllocString.new()
}

internal fun parseEnvUri(value: String): Intercept? {
    val uri = (Uri.fromStr(value).ok() ?: return null)
    var builder = Uri.builder()
    var isHttpish = false
    var auth: Auth = Auth.Empty
    builder = builder.scheme(
        when (val matchVal = uri.scheme()) {
            // if no scheme provided, assume they meant `http`
            null -> {
                isHttpish = true
                Scheme.HTTP
            }
            else -> {
                val s = matchVal
                if (s == Scheme.HTTP || s == Scheme.HTTPS) {
                    isHttpish = true
                    s.clone()
                } else if (
                    when (s) {
                        "socks4", "socks4a", "socks5", "socks5h" -> true
                        else -> false
                    }
                ) {
                    s.clone()
                } else {
                    // can't use this proxy scheme
                    return null
                }
            }
        },
    )
    val authority = (uri.authority() ?: return null)
    when (val matchVal1 = authority.let { s -> val idx = s.indexOf('@'); if (idx < 0) null else Pair(s.substring(0, idx), s.substring(idx + 1)) }) {
        null -> {
            builder = builder.authority(authority.clone())
        }
        else -> {
            val userinfo = matchVal1.first
            val hostPort = matchVal1.second
            val (user1, pass1) =
                when (val matchVal2 = userinfo.let { s -> val idx = s.indexOf(':'); if (idx < 0) null else Pair(s.substring(0, idx), s.substring(idx + 1)) }) {
                    null -> Pair(userinfo, null)
                    else -> {
                        val user = matchVal2.first
                        val pass = matchVal2.second
                        Pair(user, pass)
                    }
                }
            val user2 = percentDecodeStr(user1).decodeUtf8Lossy()
            val pass2 = pass1?.let({ pass2 -> percentDecodeStr(pass2).decodeUtf8Lossy() })
            if (isHttpish) {
                auth = Auth.Basic(encodeBasicAuth(user2, pass2))
            } else {
                auth = Auth.Raw(user2.intoOwned(), (pass2?.let(Cow::intoOwned) ?: RustAllocString.new()))
            }
            builder = builder.authority(hostPort)
        }
    }
    // removing any path, but we MUST specify one or the builder errors
    builder = builder.pathAndQuery("/")
    val dst = (builder.build().ok() ?: return null)
    return Intercept(uri = dst, auth = auth)
}

internal fun encodeBasicAuth(user: String, pass: String?): HeaderValue {
    val buf = "Basic ".encodeToByteArray().toVec()
    run {
        val encoder = EncoderWriter.new(buf, BASE64_STANDARD)
        encoder.append("$user:")
        if (pass != null) {
            val password = pass
            encoder.append("$password")
        }
    }
    val header = HeaderValue.fromBytes(buf).expect("base64 is always valid HeaderValue")
    header.setSensitive(true)
    return header
}

/**
 * A type that can used as a `Builder` value.
 *
 * Private and sealed, only visible in docs.
 */
public interface IntoValue {
    public fun intoValue(): RustAllocString
}

public fun RustAllocString.intoValue(): RustAllocString = this

public fun String.intoValue(): RustAllocString = this
