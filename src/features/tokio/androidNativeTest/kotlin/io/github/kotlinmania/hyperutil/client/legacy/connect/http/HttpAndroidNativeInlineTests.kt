// port-lint: tests client/legacy/connect/http.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.http

import io.github.kotlinmania.http.uri.Uri
import io.github.kotlinmania.pnetdatalink.interfaces
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.core.clone.clone
import io.github.kotlinmania.rustlang.std.net.TcpListener
import io.github.kotlinmania.socket2.Domain
import io.github.kotlinmania.socket2.Protocol
import io.github.kotlinmania.socket2.Type
import io.github.kotlinmania.socket2.socket.Socket

internal fun defaultInterface(): RustAllocString? =
    (interfaces()
        .iter()).find({ e -> e.isUp() && !e.isLoopback() && !e.ips.isEmpty() })?.let({ e -> e.name.clone() })

public class HttpAndroidNativeInlineTests {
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
