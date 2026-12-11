package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy

// Proxy helpers

public class ProxyInlineTests {
    @kotlin.test.Test
    public fun dstPortDefaultsByScheme() {
        check(dstPort("http://example.com/".parse().unwrap()) == 80u.toUShort())
        check(dstPort("https://example.com/".parse().unwrap()) == 443u.toUShort())
        check(dstPort("http://example.com:8080/".parse().unwrap()) == 8080u.toUShort())
        check(dstPort("example.com:8443".parse().unwrap()) == 8443u.toUShort())
    }
}
