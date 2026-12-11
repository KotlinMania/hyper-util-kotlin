// port-lint: tests client/proxy/win.rs
package io.github.kotlinmania.hyperutil.client.proxy.win

public class WinInlineTests {
    @kotlin.test.Test
    public fun perSchemeValuesGoToTheirOwnSlots() {
        val proxy = WinProxyParser.parse("http=127.0.0.1:8080;https=127.0.0.1:8443")
        check(proxy.http == "http://127.0.0.1:8080/")
        check(proxy.https == "https://127.0.0.1:8443/")
        check(proxy.all == null)
    }

    @kotlin.test.Test
    public fun allSchemesTogether() {
        val proxy = WinProxyParser.parse("http=10.0.0.1:8080;https=10.0.0.1:8443;socks=10.0.0.1:1080")
        check(proxy.http == "http://10.0.0.1:8080/")
        check(proxy.https == "https://10.0.0.1:8443/")
        check(proxy.all == "socks://10.0.0.1:1080/")
    }

    @kotlin.test.Test
    public fun singleProxyWithoutSchemeGoesToAll() {
        val proxy = WinProxyParser.parse("127.0.0.1:8080/")
        check(proxy.http == null)
        check(proxy.https == null)
        check(proxy.all == "127.0.0.1:8080/")
    }

    @kotlin.test.Test
    public fun unknownSchemesAreIgnored() {
        val proxy = WinProxyParser.parse("ftp=127.0.0.1:8021/")
        check(proxy.http == null)
        check(proxy.https == null)
        check(proxy.all == null)
    }

    @kotlin.test.Test
    public fun whitespaceAndEmptySegmentsAreIgnored() {
        val proxy = WinProxyParser.parse("  http=127.0.0.1:8080 ; ; ")
        check(proxy.http == "http://127.0.0.1:8080/")
        check(proxy.https == null)
        check(proxy.all == null)
    }

    @kotlin.test.Test
    public fun trailingSeparator() {
        val proxy = WinProxyParser.parse("socks=127.0.0.1:1080;")
        check(proxy.all == "socks://127.0.0.1:1080/")
    }
}
