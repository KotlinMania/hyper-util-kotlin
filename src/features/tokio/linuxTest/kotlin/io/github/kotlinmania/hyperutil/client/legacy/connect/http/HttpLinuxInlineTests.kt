// port-lint: tests client/legacy/connect/http.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.http

import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.pnetdatalink.interfaces
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.core.net.ipaddr.IpAddr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv4Addr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv6Addr
import io.github.kotlinmania.rustlang.std.net.TcpListener
import io.github.kotlinmania.socket2.Domain
import io.github.kotlinmania.socket2.Protocol
import io.github.kotlinmania.socket2.Type
import io.github.kotlinmania.socket2.socket.Socket

internal fun getLocalIps(): Pair<Ipv4Addr?, Ipv6Addr?> {
    var ipV4 = null
    var ipV6 = null
    val ips = interfaces().intoIter().flatMap({ i -> i.ips.intoIter().map({ n -> n.ip() }) })
    for (ip in ips) {
        when {
            ip is IpAddr.V4 && TcpListener.bind(Pair(ip.value, 0)).isOk() -> {
                val (ip1) = ip
                ipV4 = ip1
            }
            ip is IpAddr.V6 && TcpListener.bind(Pair(ip.value, 0)).isOk() -> {
                val (ip2) = ip
                ipV6 = ip2
            }
            else -> Unit
        }
        if (ipV4 != null && ipV6 != null) {
            break
        }
    }
    return Pair(ipV4, ipV6)
}

internal fun defaultInterface(): RustAllocString? =
    (interfaces()
        .iter()).find({ e -> e.isUp() && !e.isLoopback() && !e.ips.isEmpty() })?.let({ e -> e.name.clone() })

public class HttpLinuxInlineTests {
    // NOTE: pnet crate that we use in this test doesn't compile on Windows
    @kotlin.test.Test
    public fun localAddress() {
        val (bindIpV4, bindIpV6) = getLocalIps()
        val server4 = TcpListener.bind("127.0.0.1:0").unwrap()
        val port = server4.localAddr().unwrap().port()
        val server6 = TcpListener.bind(RustAllocString.from("[::1]:$port")).unwrap()
        val assertClientIp =
            { dst: RustAllocString, server: TcpListener, expectedIp: IpAddr -> run {
                val connector = HttpConnector.new()
                run {
                    val matchVal = Pair(bindIpV4, bindIpV6)
                    when {
                        matchVal.first != null && matchVal.second != null -> {
                            val v4 = matchVal.first!!
                            val v6 = matchVal.second!!
                            connector.setLocalAddresses(v4, v6)
                        }
                        matchVal.first != null && matchVal.second == null -> {
                            val v41 = matchVal.first!!
                            connector.setLocalAddress(IpAddr.from(v41))
                        }
                        matchVal.first == null && matchVal.second != null -> {
                            val v61 = matchVal.second!!
                            connector.setLocalAddress(v61.into())
                        }
                        else -> error("unreachable")
                    }
                }
                connect(connector, dst.parse().unwrap(), { wArg0, wArg1, wArg2 -> wArg0.connect(wArg1, wArg2) }).unwrap()
                val (_, clientAddr) = server.accept().unwrap()
                check(clientAddr.ip() == expectedIp)
            } }
        if (bindIpV4 != null) {
            val ip = bindIpV4
            assertClientIp(RustAllocString.from("http://127.0.0.1:$port"), server4, IpAddr.from(ip))
        }
        if (bindIpV6 != null) {
            val ip1 = bindIpV6
            assertClientIp(RustAllocString.from("http://[::1]:$port"), server6, ip1.into())
        }
    }

    // NOTE: pnet crate that we use in this test doesn't compile on Windows
    @kotlin.test.Test
    public fun iface() {
        val iface: RustAllocString? = defaultInterface()
        val server4 = TcpListener.bind("127.0.0.1:0").unwrap()
        val port = server4.localAddr().unwrap().port()
        val server6 = TcpListener.bind(RustAllocString.from("[::1]:$port")).unwrap()
        val assertInterfaceName =
            { dst: RustAllocString, server: TcpListener, bindIface: RustAllocString?, expectedInterface: RustAllocString? -> run {
                val connector = HttpConnector.new()
                if (bindIface != null) {
                    val iface1 = bindIface
                    connector.setInterface(iface1)
                }
                connect(connector, dst.parse().unwrap(), { wArg0, wArg1, wArg2 -> wArg0.connect(wArg1, wArg2) }).unwrap()
                val domain = Domain.forAddress(server.localAddr().unwrap())
                val socket = Socket.new(domain, Type.STREAM, Protocol.TCP).unwrap()
                check(socket.device().unwrap().asDeref() == expectedInterface.asDeref().map({ value -> value.encodeToByteArray().map { it.toUByte() } }))
            } }
        assertInterfaceName(RustAllocString.from("http://127.0.0.1:$port"), server4, iface, iface)
        assertInterfaceName(RustAllocString.from("http://[::1]:$port"), server6, iface, iface)
    }
}
