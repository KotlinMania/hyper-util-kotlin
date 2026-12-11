// port-lint: tests client/proxy/matcher.rs
package io.github.kotlinmania.hyperutil.client.proxy.matcher

import io.github.kotlinmania.base64.prelude.BASE64_STANDARD
import io.github.kotlinmania.base64.write.encoder.EncoderWriter
import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.rustlang.alloc.vec.Vec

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

internal fun intercept(p: Matcher, u: String): Intercept = p.intercept(Uri.fromStr(u).unwrap())!!

public class MatcherInlineTests {
    @kotlin.test.Test
    public fun testDomainMatcher() {
        val domains = Vec.from(listOf(".foo.bar", "bar.foo"))
        val matcher = DomainMatcher(domains)
        // domains match with leading `.`
        check(matcher.contains("foo.bar"))
        check(matcher.contains("FOO.BAR"))
        // subdomains match with leading `.`
        check(matcher.contains("www.foo.bar"))
        check(matcher.contains("WWW.FOO.BAR"))
        // domains match with no leading `.`
        check(matcher.contains("bar.foo"))
        check(matcher.contains("Bar.foo"))
        // subdomains match with no leading `.`
        check(matcher.contains("www.bar.foo"))
        check(matcher.contains("WWW.BAR.FOO"))
        // non-subdomain string prefixes don't match
        check(!matcher.contains("notfoo.bar"))
        check(!matcher.contains("notbar.foo"))
    }

    @kotlin.test.Test
    public fun testNoProxyWildcard() {
        val noProxy = NoProxy.fromString("*")
        check(noProxy.contains("any.where"))
    }

    @kotlin.test.Test
    public fun testNoProxyIpRanges() {
        val noProxy = NoProxy.fromString(".foo.bar, bar.baz,10.42.1.1/24,::1,10.124.7.8,2001::/17")
        val shouldNotMatch = listOf("hyper.rs", "notfoo.bar", "notbar.baz", "10.43.1.1", "10.124.7.7", "[ffff:db8:a0b:12f0::1]", "[2005:db8:a0b:12f0::1]")
        for (host in shouldNotMatch) {
            check(!noProxy.contains(host)) { "should not contain $host" }
        }
        val shouldMatch = listOf("hello.foo.bar", "bar.baz", "foo.bar.baz", "foo.bar", "10.42.1.100", "[::1]", "[2001:db8:a0b:12f0::1]", "10.124.7.8")
        for (host1 in shouldMatch) {
            check(noProxy.contains(host1)) { "should contain $host1" }
        }
    }

    @kotlin.test.Test
    public fun testAllProxy() {
        val p = Builder.default().let { structBase0 -> Builder(isCgi = structBase0.isCgi, all = "http://om.nom", http = structBase0.http, https = structBase0.https, no = structBase0.no) }.build()
        check("http://om.nom" == intercept(p, "http://example.com").uri())
        check("http://om.nom" == intercept(p, "https://example.com").uri())
    }

    @kotlin.test.Test
    public fun testSpecificOverridesAll() {
        val p = Builder.default().let { structBase1 -> Builder(isCgi = structBase1.isCgi, all = "http://no.pe", http = "http://y.ep", https = structBase1.https, no = structBase1.no) }.build()
        check("http://no.pe" == intercept(p, "https://example.com").uri())
        // the http rule is "more specific" than the all rule
        check("http://y.ep" == intercept(p, "http://example.com").uri())
    }

    @kotlin.test.Test
    public fun testParseNoSchemeDefaultsToHttp() {
        val p = Builder.default().let { structBase2 -> Builder(isCgi = structBase2.isCgi, all = structBase2.all, http = "127.0.0.1:8887", https = "y.ep", no = structBase2.no) }.build()
        check(intercept(p, "https://example.local").uri() == "http://y.ep")
        check(intercept(p, "http://example.local").uri() == "http://127.0.0.1:8887")
    }

    @kotlin.test.Test
    public fun testParseHttpAuth() {
        val p = Builder.default().let { structBase3 -> Builder(isCgi = structBase3.isCgi, all = "http://Aladdin:opensesame@y.ep", http = structBase3.http, https = structBase3.https, no = structBase3.no) }.build()
        val proxy = intercept(p, "https://example.local")
        check(proxy.uri() == "http://y.ep")
        check((proxy.basicAuth() ?: error("basic_auth")) == "Basic QWxhZGRpbjpvcGVuc2VzYW1l")
    }

    @kotlin.test.Test
    public fun testParseHttpAuthWithoutPassword() {
        val p = Builder.default().let { structBase4 -> Builder(isCgi = structBase4.isCgi, all = "http://Aladdin@y.ep", http = structBase4.http, https = structBase4.https, no = structBase4.no) }.build()
        val proxy = intercept(p, "https://example.local")
        check(proxy.uri() == "http://y.ep")
        check((proxy.basicAuth() ?: error("basic_auth")) == "Basic QWxhZGRpbjo=")
    }

    @kotlin.test.Test
    public fun testParseHttpAuthWithoutScheme() {
        val p = Builder.default().let { structBase5 -> Builder(isCgi = structBase5.isCgi, all = "Aladdin:opensesame@y.ep", http = structBase5.http, https = structBase5.https, no = structBase5.no) }.build()
        val proxy = intercept(p, "https://example.local")
        check(proxy.uri() == "http://y.ep")
        check((proxy.basicAuth() ?: error("basic_auth")) == "Basic QWxhZGRpbjpvcGVuc2VzYW1l")
    }

    @kotlin.test.Test
    public fun testDontParseHttpWhenIsCgi() {
        val builder = Matcher.builder()
        builder.isCgi = true
        builder.http = "http://never.gonna.let.you.go"
        val m = builder.build()
        check(m.intercept(Uri.fromStr("http://rick.roll").unwrap()) == null)
    }

    @kotlin.test.Test
    public fun testDomainMatcherCaseInsensitive() {
        val domains = Vec.from(listOf(".foo.bar"))
        val matcher = DomainMatcher(domains)
        check(matcher.contains("foo.bar"))
        check(matcher.contains("FOO.BAR"))
        check(matcher.contains("Foo.Bar"))
        check(matcher.contains("www.foo.bar"))
        check(matcher.contains("WWW.FOO.BAR"))
        check(matcher.contains("Www.Foo.Bar"))
    }

    @kotlin.test.Test
    public fun testNoProxyCaseInsensitive() {
        val p = Builder.default().let { structBase6 -> Builder(isCgi = structBase6.isCgi, all = "http://proxy.local", http = structBase6.http, https = structBase6.https, no = ".example.com") }.build()
        // should bypass proxy (case insensitive match)
        check(p.intercept(Uri.fromStr("http://example.com").unwrap()) == null)
        check(p.intercept(Uri.fromStr("http://EXAMPLE.COM").unwrap()) == null)
        check(p.intercept(Uri.fromStr("http://Example.com").unwrap()) == null)
        // subdomain should bypass proxy (case insensitive match)
        check(p.intercept(Uri.fromStr("http://www.example.com").unwrap()) == null)
        check(p.intercept(Uri.fromStr("http://WWW.EXAMPLE.COM").unwrap()) == null)
        check(p.intercept(Uri.fromStr("http://Www.Example.Com").unwrap()) == null)
    }
}
