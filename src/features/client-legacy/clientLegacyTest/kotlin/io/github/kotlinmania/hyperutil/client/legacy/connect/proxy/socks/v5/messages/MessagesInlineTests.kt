// port-lint: tests client/legacy/connect/proxy/socks/v5/messages.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v5.messages

import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.SerializeError
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv4Addr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv6Addr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len

internal fun assertAddressRoundtrips(addr: Address) {
    val buf = BytesMut.withCapacity(64)
    val n = addr.writeToBuf(buf).unwrap()
    check(n == buf.len())
    val view = buf
    check(Address.tryFrom(view).unwrap() == addr)
    check(view.isEmpty()) { "address bytes should be fully consumed" }
}

public class MessagesInlineTests {
    @kotlin.test.Test
    public fun negotiationReqSerialization() {
        val expected = listOf(0x05, 0x01, 0x00)
        val buf = BytesMut.withCapacity(expected.len())
        val n = NegotiationReq(AuthMethod.NoAuth).writeToBuf(buf).unwrap()
        check(n == buf.len())
        check(buf == expected)
    }

    @kotlin.test.Test
    public fun negotiationResDeserialization() {
        val raw = listOf(0x05, 0x02)
        val view = raw
        val res = NegotiationRes.tryFrom(view).unwrap()
        check(res == NegotiationRes(AuthMethod.UserPass))
        check(view.isEmpty())
    }

    @kotlin.test.Test
    public fun authenticationReqSerialization() {
        val expected = ubyteArrayOf(0x01u.toUByte(), 0x04u.toUByte(), 117u.toUByte(), 115u.toUByte(), 101u.toUByte(), 114u.toUByte(), 0x04u.toUByte(), 112u.toUByte(), 97u.toUByte(), 115u.toUByte(), 115u.toUByte())
        val buf = BytesMut.withCapacity(expected.size)
        val n = AuthenticationReq("user", "pass").writeToBuf(buf).unwrap()
        check(n == buf.len())
        check(buf == expected)
    }

    @kotlin.test.Test
    public fun authenticationResDeserialization() {
        val raw = listOf(0x01, 0x00)
        check(AuthenticationRes.tryFrom(raw).unwrap() == AuthenticationRes(true))
        val raw1 = listOf(0x01, 0x01)
        check(AuthenticationRes.tryFrom(raw1).unwrap() == AuthenticationRes(false))
    }

    @kotlin.test.Test
    public fun proxyReqSerialization() {
        val expected = listOf(0x05, 0x01, 0x00, 0x01, 127, 0, 0, 1, 0x1F, 0x90)
        val addr = Address.Socket(SocketAddr.new(Ipv4Addr.LOCALHOST.into(), 8080u.toUShort()))
        val buf = BytesMut.withCapacity(expected.len())
        val n = ProxyReq(addr).writeToBuf(buf).unwrap()
        check(n == buf.len())
        check(buf == expected)
    }

    @kotlin.test.Test
    public fun proxyResDeserialization() {
        val raw = listOf(0x05, 0x00, 0x00, 0x01, 127, 0, 0, 1, 0x1F, 0x90)
        val view = raw
        val res = ProxyRes.tryFrom(view).unwrap()
        check(res == ProxyRes(Status.Success))
        check(view.isEmpty())
    }

    @kotlin.test.Test
    public fun serializationWouldOverflow() {
        val buf = BytesMut.withCapacity(2)
        val err = NegotiationReq(AuthMethod.NoAuth).writeToBuf(buf).unwrapErr()
        check(when (err) {
            SerializeError.WouldOverflow -> true
            else -> false
        })
    }

    @kotlin.test.Test
    public fun addressRoundtripIpv4() {
        assertAddressRoundtrips(Address.Socket(SocketAddr.new(Ipv4Addr.LOCALHOST.into(), 8080u.toUShort())))
    }

    @kotlin.test.Test
    public fun addressRoundtripIpv6() {
        assertAddressRoundtrips(Address.Socket(SocketAddr.new(Ipv6Addr.LOCALHOST.into(), 8080u.toUShort())))
    }

    @kotlin.test.Test
    public fun addressRoundtripDomain() {
        assertAddressRoundtrips(Address.Domain("example.com", 8080u.toUShort()))
    }
}
