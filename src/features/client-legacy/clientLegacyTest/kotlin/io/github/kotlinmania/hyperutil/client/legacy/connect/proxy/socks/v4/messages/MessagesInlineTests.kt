// port-lint: tests client/legacy/connect/proxy/socks/v4/messages.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.v4.messages

import io.github.kotlinmania.bytes.bytesmut.BytesMut
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.ParsingError
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.socks.SerializeError
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv4Addr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddrV4
import io.github.kotlinmania.rustlang.core.slice.len
import io.github.kotlinmania.rustlang.core.str.len

public class MessagesInlineTests {
    @kotlin.test.Test
    public fun requestSerializationWithSocket() {
        val expected = listOf(0x04, 0x01, 0x1F, 0x90, 127, 0, 0, 1, 0x00)
        val addr = Address.Socket(SocketAddrV4.new(Ipv4Addr.LOCALHOST, 8080u.toUShort()))
        val buf = BytesMut.withCapacity(expected.len())
        val n = Request(addr).writeToBuf(buf).unwrap()
        check(n == buf.len())
        check(buf == expected)
    }

    @kotlin.test.Test
    public fun requestSerializationWithDomain() {
        val expected = ubyteArrayOf(0x04u.toUByte(), 0x01u.toUByte(), 0x1Fu.toUByte(), 0x90u.toUByte(), 0x00u.toUByte(), 0x00u.toUByte(), 0x00u.toUByte(), 0xFFu.toUByte(), 0x00u.toUByte(), 101u.toUByte(), 120u.toUByte(), 97u.toUByte(), 109u.toUByte(), 112u.toUByte(), 108u.toUByte(), 101u.toUByte(), 46u.toUByte(), 99u.toUByte(), 111u.toUByte(), 109u.toUByte(), 0x00u.toUByte())
        val addr = Address.Domain("example.com", 8080u.toUShort())
        val buf = BytesMut.withCapacity(expected.size)
        val n = Request(addr).writeToBuf(buf).unwrap()
        check(n == buf.len())
        check(buf == expected)
    }

    @kotlin.test.Test
    public fun responseDeserialization() {
        val raw = listOf(0x00, 90, 0x1F, 0x90, 127, 0, 0, 1)
        val view = raw
        val res = Response.tryFrom(view).unwrap()
        check(res == Response(Status.Success))
        check(view.isEmpty())
    }

    @kotlin.test.Test
    public fun responseIncomplete() {
        val raw = listOf(0x00u.toUByte(), 90u.toUByte(), 0x00u.toUByte())
        val err = Response.tryFrom(raw).unwrapErr()
        check(when (err) {
            ParsingError.Incomplete -> true
            else -> false
        })
    }

    @kotlin.test.Test
    public fun requestSerializationWouldOverflow() {
        val addr = Address.Socket(SocketAddrV4.new(Ipv4Addr.LOCALHOST, 8080u.toUShort()))
        val short = UByteArray(5) { 0u.toUByte() }
        val err = Request(addr).writeToBuf(short).unwrapErr()
        check(when (err) {
            SerializeError.WouldOverflow -> true
            else -> false
        })
    }
}
