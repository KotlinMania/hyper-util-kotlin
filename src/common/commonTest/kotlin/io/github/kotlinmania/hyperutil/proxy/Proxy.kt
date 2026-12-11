// port-lint: tests tests/proxy.rs
@file:OptIn(ExperimentalUnsignedTypes::class)

package io.github.kotlinmania.hyperutil.proxy

import io.github.kotlinmania.hyperutil.client.legacy.connect.HttpConnector
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.SocksV4
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.SocksV5
import io.github.kotlinmania.hyperutil.client.legacy.connect.proxy.Tunnel
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.net.ipaddr.IpAddr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv6Addr
import io.github.kotlinmania.rustlang.core.net.socketaddr.SocketAddr
import io.github.kotlinmania.rustlang.core.time.Duration
import io.github.kotlinmania.tokio.io.AsyncReadExt
import io.github.kotlinmania.tokio.io.AsyncWriteExt
import io.github.kotlinmania.tokio.io.copyBidirectional
import io.github.kotlinmania.tokio.net.TcpListener
import io.github.kotlinmania.tokio.net.TcpStream
import io.github.kotlinmania.tokio.spawn
import io.github.kotlinmania.tokio.time.timeout
import io.github.kotlinmania.towerservice.Service

public class ProxyTests {
    @kotlin.test.Test
    public fun testTunnelWorks() {
        val tcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val addr = tcp.localAddr().expect("local_addr")
        val proxyDst = RustAllocString.from("http://$addr").parse().expect("uri")
        val connector = Tunnel.new(proxyDst, HttpConnector.new())
        val t1 =
            spawn(run {
                connector.call("https://hyper.rs".parse().unwrap()).expect("tunnel")
            })
        val t2 =
            spawn(run {
                var (io, _) = tcp.accept().expect("accept")
                val buf = UByteArray(64) { 0u.toUByte() }
                val n = io.read(buf).expect("read 1")
                check(((buf).sliceArray(0 until n)) == "CONNECT hyper.rs:443 HTTP/1.1\r\nHost: hyper.rs:443\r\n\r\n".encodeToByteArray())
                io.writeAll("HTTP/1.1 200 OK\r\n\r\n".encodeToByteArray()).expect("write 1")
            })
        t1.expect("task 1")
        t2.expect("task 2")
    }

    @kotlin.test.Test
    public fun testSocksV5WithoutAuthWorks() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyDst = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        val targetTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val targetAddr = targetTcp.localAddr().expect("local_addr")
        val targetDst = RustAllocString.from("http://$targetAddr").parse().expect("uri")
        val connector = SocksV5.new(proxyDst, HttpConnector.new())
        // Client
        //
        // Will use `SocksV5` to establish proxy tunnel.
        // Will send "Hello World!" to the target and receive "Goodbye!" back.
        val t1 =
            spawn(run {
                val conn = connector.call(targetDst).expect("tunnel")
                val tcp = conn.intoInner()
                tcp.writeAll("Hello World!".encodeToByteArray()).expect("write 1")
                val buf = UByteArray(64) { 0u.toUByte() }
                val n = tcp.read(buf).expect("read 1")
                check(((buf).sliceArray(0 until n)) == "Goodbye!".encodeToByteArray())
            })
        // Proxy
        //
        // Will receive CONNECT command from client.
        // Will connect to target and success code back to client.
        // Will blindly tunnel between client and target.
        val t2 =
            spawn(run {
                var (toClient, _) = proxyTcp.accept().expect("accept")
                val buf1 = UByteArray(513) { 0u.toUByte() }
                // negotiation req/res
                val n1 = toClient.read(buf1).expect("read 1")
                check(((buf1).sliceArray(0 until n1)) == ubyteArrayOf(0x05u.toUByte(), 0x01u.toUByte(), 0x00u.toUByte()))
                toClient.writeAll(listOf(0x05, 0x00)).expect("write 1")
                // command req/rs
                val (p1, p2) = targetAddr.port().toBeBytes()
                val sliceVal = listOf(0x7f, 0x00, 0x00, 0x01)
                val ip1 = sliceVal[0]
                val ip2 = sliceVal[1]
                val ip3 = sliceVal[2]
                val ip4 = sliceVal[3]
                val message = listOf(0x05, 0x01, 0x00, 0x01, ip1, ip2, ip3, ip4, p1, p2)
                val n2 = toClient.read(buf1).expect("read 2")
                check(((buf1).sliceArray(0 until n2)) == message)
                val toTarget = TcpStream.connect(targetAddr).expect("connect")
                val message1 = listOf(0x05, 0x00, 0x00, 0x01, ip1, ip2, ip3, ip4, p1, p2)
                toClient.writeAll(message1).expect("write 2")
                val (fromClient, fromTarget) = copyBidirectional(toClient, toTarget).expect("proxy")
                check(fromClient == 12)
                check(fromTarget == 8)
            })
        // Target server
        //
        // Will accept connection from proxy server
        // Will receive "Hello World!" from the client and return "Goodbye!"
        val t3 =
            spawn(run {
                var (io, _) = targetTcp.accept().expect("accept")
                val buf2 = UByteArray(64) { 0u.toUByte() }
                val n3 = io.read(buf2).expect("read 1")
                check(((buf2).sliceArray(0 until n3)) == "Hello World!".encodeToByteArray())
                io.writeAll("Goodbye!".encodeToByteArray()).expect("write 1")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
        t3.expect("task - target")
    }

    @kotlin.test.Test
    public fun testSocksV5WithAuthWorks() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyDst = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        val targetTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val targetAddr = targetTcp.localAddr().expect("local_addr")
        val targetDst = RustAllocString.from("http://$targetAddr").parse().expect("uri")
        val connector = SocksV5.new(proxyDst, HttpConnector.new()).withAuth("user", "pass")
        // Client
        //
        // Will use `SocksV5` to establish proxy tunnel.
        // Will send "Hello World!" to the target and receive "Goodbye!" back.
        val t1 =
            spawn(run {
                val conn = connector.call(targetDst).expect("tunnel")
                val tcp = conn.intoInner()
                tcp.writeAll("Hello World!".encodeToByteArray()).expect("write 1")
                val buf = UByteArray(64) { 0u.toUByte() }
                val n = tcp.read(buf).expect("read 1")
                check(((buf).sliceArray(0 until n)) == "Goodbye!".encodeToByteArray())
            })
        // Proxy
        //
        // Will receive CONNECT command from client.
        // Will connect to target and success code back to client.
        // Will blindly tunnel between client and target.
        val t2 =
            spawn(run {
                var (toClient, _) = proxyTcp.accept().expect("accept")
                val buf1 = UByteArray(513) { 0u.toUByte() }
                // negotiation req/res
                val n1 = toClient.read(buf1).expect("read 1")
                check(((buf1).sliceArray(0 until n1)) == ubyteArrayOf(0x05u.toUByte(), 0x01u.toUByte(), 0x02u.toUByte()))
                toClient.writeAll(listOf(0x05, 0x02)).expect("write 1")
                // auth req/res
                val n2 = toClient.read(buf1).expect("read 2")
                val sliceVal = "user".encodeToByteArray()
                val u1 = sliceVal[0]
                val u2 = sliceVal[1]
                val u3 = sliceVal[2]
                val u4 = sliceVal[3]
                val sliceVal1 = "pass".encodeToByteArray()
                val p1 = sliceVal1[0]
                val p2 = sliceVal1[1]
                val p3 = sliceVal1[2]
                val p4 = sliceVal1[3]
                val message = byteArrayOf(0x01, 0x04, u1, u2, u3, u4, 0x04, p1, p2, p3, p4)
                check(((buf1).sliceArray(0 until n2)) == message)
                toClient.writeAll(listOf(0x01, 0x00)).expect("write 2")
                // command req/res
                val n3 = toClient.read(buf1).expect("read 3")
                val (p11, p21) = targetAddr.port().toBeBytes()
                val sliceVal2 = listOf(0x7f, 0x00, 0x00, 0x01)
                val ip1 = sliceVal2[0]
                val ip2 = sliceVal2[1]
                val ip3 = sliceVal2[2]
                val ip4 = sliceVal2[3]
                val message1 = listOf(0x05, 0x01, 0x00, 0x01, ip1, ip2, ip3, ip4, p11, p21)
                check(((buf1).sliceArray(0 until n3)) == message1)
                val toTarget = TcpStream.connect(targetAddr).expect("connect")
                val message2 = listOf(0x05, 0x00, 0x00, 0x01, ip1, ip2, ip3, ip4, p11, p21)
                toClient.writeAll(message2).expect("write 3")
                val (fromClient, fromTarget) = copyBidirectional(toClient, toTarget).expect("proxy")
                check(fromClient == 12)
                check(fromTarget == 8)
            })
        // Target server
        //
        // Will accept connection from proxy server
        // Will receive "Hello World!" from the client and return "Goodbye!"
        val t3 =
            spawn(run {
                var (io, _) = targetTcp.accept().expect("accept")
                val buf2 = UByteArray(64) { 0u.toUByte() }
                val n4 = io.read(buf2).expect("read 1")
                check(((buf2).sliceArray(0 until n4)) == "Hello World!".encodeToByteArray())
                io.writeAll("Goodbye!".encodeToByteArray()).expect("write 1")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
        t3.expect("task - target")
    }

    @kotlin.test.Test
    public fun testSocksV5WithServerResolvedDomainWorks() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyAddr1 = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        val connector = SocksV5.new(proxyAddr1, HttpConnector.new()).withAuth("user", "pass").localDns(false)
        // Client
        //
        // Will use `SocksV5` to establish proxy tunnel.
        // Will send "Hello World!" to the target and receive "Goodbye!" back.
        val t1 =
            spawn(run {
                connector.call("https://hyper.rs:443".tryInto().unwrap()).expect("tunnel")
            })
        // Proxy
        //
        // Will receive CONNECT command from client.
        // Will connect to target and success code back to client.
        // Will blindly tunnel between client and target.
        val t2 =
            spawn(run {
                var (toClient, _) = proxyTcp.accept().expect("accept")
                val buf = UByteArray(513) { 0u.toUByte() }
                // negotiation req/res
                val n = toClient.read(buf).expect("read 1")
                check(((buf).sliceArray(0 until n)) == ubyteArrayOf(0x05u.toUByte(), 0x01u.toUByte(), 0x02u.toUByte()))
                toClient.writeAll(listOf(0x05, 0x02)).expect("write 1")
                // auth req/res
                val n1 = toClient.read(buf).expect("read 2")
                val sliceVal = "user".encodeToByteArray()
                val u1 = sliceVal[0]
                val u2 = sliceVal[1]
                val u3 = sliceVal[2]
                val u4 = sliceVal[3]
                val sliceVal1 = "pass".encodeToByteArray()
                val p1 = sliceVal1[0]
                val p2 = sliceVal1[1]
                val p3 = sliceVal1[2]
                val p4 = sliceVal1[3]
                val message = byteArrayOf(0x01, 0x04, u1, u2, u3, u4, 0x04, p1, p2, p3, p4)
                check(((buf).sliceArray(0 until n1)) == message)
                toClient.writeAll(listOf(0x01, 0x00)).expect("write 2")
                // command req/res
                val n2 = toClient.read(buf).expect("read 3")
                val host = "hyper.rs"
                val port: UShort = 443u.toUShort()
                val message1 = Vec.from(listOf(0x05, 0x01, 0x00, 0x03, host.length.toUByte()))
                message1.extend(ArrayDeque(host.encodeToByteArray().map { it.toUByte() }))
                message1.extend(run { val rawBits = port.toUInt(); ubyteArrayOf((rawBits shr 8).toUByte(), rawBits.toUByte()) })
                check(((buf).sliceArray(0 until n2)) == message1)
                val message2 = Vec.from(listOf(0x05, 0x00, 0x00, 0x03, host.length.toUByte()))
                message2.extend(ArrayDeque(host.encodeToByteArray().map { it.toUByte() }))
                message2.extend(run { val rawBits = port.toUInt(); ubyteArrayOf((rawBits shr 8).toUByte(), rawBits.toUByte()) })
                toClient.writeAll(message2).expect("write 3")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
    }

    @kotlin.test.Test
    public fun testSocksV5WithLocallyResolvedDomainWorks() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyAddr1 = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        val connector = SocksV5.new(proxyAddr1, HttpConnector.new()).withAuth("user", "pass").localDns(true)
        // Client
        //
        // Will use `SocksV5` to establish proxy tunnel.
        // Will send "Hello World!" to the target and receive "Goodbye!" back.
        val t1 =
            spawn(run {
                connector.call("https://hyper.rs:443".tryInto().unwrap()).expect("tunnel")
            })
        // Proxy
        //
        // Will receive CONNECT command from client.
        // Will connect to target and success code back to client.
        // Will blindly tunnel between client and target.
        val t2 =
            spawn(run {
                var (toClient, _) = proxyTcp.accept().expect("accept")
                val buf = UByteArray(513) { 0u.toUByte() }
                // negotiation req/res
                val n = toClient.read(buf).expect("read 1")
                check(((buf).sliceArray(0 until n)) == ubyteArrayOf(0x05u.toUByte(), 0x01u.toUByte(), 0x02u.toUByte()))
                toClient.writeAll(listOf(0x05, 0x02)).expect("write 1")
                // auth req/res
                val n1 = toClient.read(buf).expect("read 2")
                val sliceVal = "user".encodeToByteArray()
                val u1 = sliceVal[0]
                val u2 = sliceVal[1]
                val u3 = sliceVal[2]
                val u4 = sliceVal[3]
                val sliceVal1 = "pass".encodeToByteArray()
                val p1 = sliceVal1[0]
                val p2 = sliceVal1[1]
                val p3 = sliceVal1[2]
                val p4 = sliceVal1[3]
                val message = byteArrayOf(0x01, 0x04, u1, u2, u3, u4, 0x04, p1, p2, p3, p4)
                check(((buf).sliceArray(0 until n1)) == message)
                toClient.writeAll(listOf(0x01, 0x00)).expect("write 2")
                // command req/res
                val n2 = toClient.read(buf).expect("read 3")
                val message1 = listOf(0x05, 0x01, 0x00)
                check(((buf).sliceArray(0 until 3)) == message1)
                check(buf[3] == 0x01u.toUByte() || buf[3] == 0x04u.toUByte())
                // IPv4 or IPv6
                check(n2 == 4 + 4 * (buf[3].toInt()) + 2)
                val message2 = Vec.from(listOf(0x05, 0x00, 0x00, 0x01, 0, 0, 0, 0, 0, 0))
                toClient.writeAll(message2).expect("write 3")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
    }

    @kotlin.test.Test
    public fun testSocksV4Works() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyDst = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        val targetTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val targetAddr = targetTcp.localAddr().expect("local_addr")
        val targetDst = RustAllocString.from("http://$targetAddr").parse().expect("uri")
        val connector = SocksV4.new(proxyDst, HttpConnector.new())
        // Client
        //
        // Will use `SocksV4` to establish proxy tunnel.
        // Will send "Hello World!" to the target and receive "Goodbye!" back.
        val t1 =
            spawn(run {
                val conn = connector.call(targetDst).expect("tunnel")
                val tcp = conn.intoInner()
                tcp.writeAll("Hello World!".encodeToByteArray()).expect("write 1")
                val buf = UByteArray(64) { 0u.toUByte() }
                val n = tcp.read(buf).expect("read 1")
                check(((buf).sliceArray(0 until n)) == "Goodbye!".encodeToByteArray())
            })
        // Proxy
        //
        // Will receive CONNECT command from client.
        // Will connect to target and success code back to client.
        // Will blindly tunnel between client and target.
        val t2 =
            spawn(run {
                var (toClient, _) = proxyTcp.accept().expect("accept")
                val buf1 = UByteArray(512) { 0u.toUByte() }
                val (p1, p2) = targetAddr.port().toBeBytes()
                val sliceVal = listOf(127, 0, 0, 1)
                val ip1 = sliceVal[0]
                val ip2 = sliceVal[1]
                val ip3 = sliceVal[2]
                val ip4 = sliceVal[3]
                val message = listOf(4, 0x01, p1, p2, ip1, ip2, ip3, ip4, 0)
                val n1 = toClient.read(buf1).expect("read")
                check(((buf1).sliceArray(0 until n1)) == message)
                val toTarget = TcpStream.connect(targetAddr).expect("connect")
                val message1 = listOf(0, 90, p1, p2, ip1, ip2, ip3, ip4)
                toClient.writeAll(message1).expect("write")
                val (fromClient, fromTarget) = copyBidirectional(toClient, toTarget).expect("proxy")
                check(fromClient == 12)
                check(fromTarget == 8)
            })
        // Target server
        //
        // Will accept connection from proxy server
        // Will receive "Hello World!" from the client and return "Goodbye!"
        val t3 =
            spawn(run {
                var (io, _) = targetTcp.accept().expect("accept")
                val buf2 = UByteArray(64) { 0u.toUByte() }
                val n2 = io.read(buf2).expect("read 1")
                check(((buf2).sliceArray(0 until n2)) == "Hello World!".encodeToByteArray())
                io.writeAll("Goodbye!".encodeToByteArray()).expect("write 1")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
        t3.expect("task - target")
    }

    @kotlin.test.Test
    public fun testSocksV4aWithServerResolvedDomainWorks() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyDst = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        val connector = SocksV4.new(proxyDst, HttpConnector.new())
        // Client
        //
        // Will use `SocksV4` to establish a tunnel to a domain name, leaving
        // resolution to the proxy server (the SOCKS4a extension).
        val t1 =
            spawn(run {
                connector.call("https://hyper.rs:443".tryInto().unwrap()).expect("tunnel")
            })
        // Proxy
        //
        // Will receive a SOCKS4a CONNECT command carrying the domain name, and
        // reply with a success status.
        val t2 =
            spawn(run {
                var (toClient, _) = proxyTcp.accept().expect("accept")
                val buf = UByteArray(512) { 0u.toUByte() }
                val host = "hyper.rs"
                val (p1, p2) = run { val rawBits = (443u.toUShort()).toUInt(); ubyteArrayOf((rawBits shr 8).toUByte(), rawBits.toUByte()) }
                // VN, CD, DSTPORT, DSTIP (0.0.0.x marks a SOCKS4a request), then the
                // NULL terminating an empty USERID, then the NULL-terminated domain.
                val message = Vec.from(listOf(0x04, 0x01, p1, p2, 0x00, 0x00, 0x00, 0xFF, 0x00))
                message.extend(host.encodeToByteArray().map { it.toUByte() })
                message.push(0x00)
                val n = toClient.read(buf).expect("read")
                check(((buf).sliceArray(0 until n)) == message)
                val message1 = listOf(0, 90, p1, p2, 0, 0, 0, 0)
                toClient.writeAll(message1).expect("write")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
    }

    @kotlin.test.Test
    public fun testSocksV5OptimisticWorks() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyDst = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        val targetTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val targetAddr = targetTcp.localAddr().expect("local_addr")
        val targetDst = RustAllocString.from("http://$targetAddr").parse().expect("uri")
        val connector = SocksV5.new(proxyDst, HttpConnector.new()).withAuth("ABC", "XYZ").sendOptimistically(true)
        // Client
        //
        // Will use `SocksV5` to establish proxy tunnel.
        // Will send "Hello World!" to the target and receive "Goodbye!" back.
        val t1 =
            spawn(run {
                val conn = timeout(Duration.fromSecs(5uL), connector.call(targetDst)).expect("handshake timed out").expect("tunnel")
                val tcp = conn.intoInner()
                tcp.writeAll("Hello World!".encodeToByteArray()).expect("write 1")
                val buf = UByteArray(64) { 0u.toUByte() }
                val n = tcp.read(buf).expect("read 1")
                check(((buf).sliceArray(0 until n)) == "Goodbye!".encodeToByteArray())
            })
        // Proxy
        //
        // Will receive SOCKS handshake from client.
        // Will connect to target and success code back to client.
        // Will blindly tunnel between client and target.
        val t2 =
            spawn(run {
                var (toClient, _) = proxyTcp.accept().expect("accept")
                val (p1, p2) = targetAddr.port().toBeBytes()
                val buf1 = MutableList(22) { 0 }
                val request = Vec.from(listOf(5, 1, 2, 1, 3, 65, 66, 67, 3, 88, 89, 90, 5, 1, 0, 1, 127, 0, 0, 1, p1, p2))
                val response = Vec.from(listOf(5, 2, 1, 0, 5, 0, 0, 1, 127, 0, 0, 1, p1, p2))
                // Accept all handshake messages
                toClient.readExact(buf1).expect("read")
                check(request.asSlice() == buf1)
                val toTarget = TcpStream.connect(targetAddr).expect("connect")
                // Send all handshake messages back
                toClient.writeAll(response.asSlice()).expect("write")
                toClient.flush().expect("flush")
                val (fromClient, fromTarget) = copyBidirectional(toClient, toTarget).expect("proxy")
                check(fromClient == 12)
                check(fromTarget == 8)
            })
        // Target server
        //
        // Will accept connection from proxy server
        // Will receive "Hello World!" from the client and return "Goodbye!"
        val t3 =
            spawn(run {
                var (io, _) = targetTcp.accept().expect("accept")
                val buf2 = UByteArray(64) { 0u.toUByte() }
                val n1 = io.read(buf2).expect("read 1")
                check(((buf2).sliceArray(0 until n1)) == "Hello World!".encodeToByteArray())
                io.writeAll("Goodbye!".encodeToByteArray()).expect("write 1")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
        t3.expect("task - target")
    }

    @kotlin.test.Test
    public fun testSocksV5WithIpv6TargetWorks() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyDst = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        val targetTcp = TcpListener.bind("[::1]:0").expect("bind")
        val targetAddr = targetTcp.localAddr().expect("local_addr")
        val targetDst = RustAllocString.from("http://$targetAddr").parse().expect("uri")
        val connector = SocksV5.new(proxyDst, HttpConnector.new())
        // Client
        //
        // Will use `SocksV5` to establish proxy tunnel to an IPv6 target.
        // The `host()` of the target URI is a bracketed IPv6 address (e.g. "[::1]"),
        // which must be stripped of its brackets before being parsed as an IP.
        // Will send "Hello World!" to the target and receive "Goodbye!" back.
        val t1 =
            spawn(run {
                val conn = connector.call(targetDst).expect("tunnel")
                val tcp = conn.intoInner()
                tcp.writeAll("Hello World!".encodeToByteArray()).expect("write 1")
                val buf = UByteArray(64) { 0u.toUByte() }
                val n = tcp.read(buf).expect("read 1")
                check(((buf).sliceArray(0 until n)) == "Goodbye!".encodeToByteArray())
            })
        // Proxy
        //
        // Will receive CONNECT command from client with an IPv6 address (ATYP 0x04).
        // Will connect to target and success code back to client.
        // Will blindly tunnel between client and target.
        val t2 =
            spawn(run {
                var (toClient, _) = proxyTcp.accept().expect("accept")
                val buf1 = UByteArray(513) { 0u.toUByte() }
                // negotiation req/res
                val n1 = toClient.read(buf1).expect("read 1")
                check(((buf1).sliceArray(0 until n1)) == ubyteArrayOf(0x05u.toUByte(), 0x01u.toUByte(), 0x00u.toUByte()))
                toClient.writeAll(listOf(0x05, 0x00)).expect("write 1")
                // command req/res
                val n2 = toClient.read(buf1).expect("read 2")
                val (p1, p2) = targetAddr.port().toBeBytes()
                val message = Vec.from(listOf(0x05, 0x01, 0x00, 0x04))
                when (val matchVal = targetAddr.ip()) {
                    is IpAddr.V6 -> {
                        val (v6) = matchVal
                        message.extendFromSlice(v6.octets())
                    }
                    else -> error("expected IPv6 target")
                }
                message.extendFromSlice(listOf(p1, p2))
                check(((buf1).sliceArray(0 until n2)) == message)
                val toTarget = TcpStream.connect(targetAddr).expect("connect")
                val reply = Vec.from(listOf(0x05, 0x00, 0x00, 0x04))
                when (val matchVal1 = targetAddr.ip()) {
                    is IpAddr.V6 -> {
                        val (v61) = matchVal1
                        reply.extendFromSlice(v61.octets())
                    }
                    else -> error("expected IPv6 target")
                }
                reply.extendFromSlice(listOf(p1, p2))
                toClient.writeAll(reply).expect("write 2")
                val (fromClient, fromTarget) = copyBidirectional(toClient, toTarget).expect("proxy")
                check(fromClient == 12)
                check(fromTarget == 8)
            })
        // Target server
        //
        // Will accept connection from proxy server
        // Will receive "Hello World!" from the client and return "Goodbye!"
        val t3 =
            spawn(run {
                var (io, _) = targetTcp.accept().expect("accept")
                val buf2 = UByteArray(64) { 0u.toUByte() }
                val n3 = io.read(buf2).expect("read 1")
                check(((buf2).sliceArray(0 until n3)) == "Hello World!".encodeToByteArray())
                io.writeAll("Goodbye!".encodeToByteArray()).expect("write 1")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
        t3.expect("task - target")
    }

    @kotlin.test.Test
    public fun testSocksV4WithIpv6TargetFails() {
        val proxyTcp = TcpListener.bind("127.0.0.1:0").expect("bind")
        val proxyAddr = proxyTcp.localAddr().expect("local_addr")
        val proxyDst = RustAllocString.from("http://$proxyAddr").parse().expect("uri")
        // SOCKSv4 does not support IPv6. A bracketed IPv6 target URI must be
        // rejected with `SocksV4Error.IpV6` after the brackets are stripped and
        // the remaining host is parsed as an IPv6 address.
        val targetAddr = SocketAddr.new(Ipv6Addr.LOCALHOST.into(), 1234u.toUShort())
        val targetDst = RustAllocString.from("http://$targetAddr").parse().expect("uri")
        val connector = SocksV4.new(proxyDst, HttpConnector.new())
        // Client
        //
        // Will use `SocksV4` to attempt a proxy tunnel to an IPv6 target.
        // SOCKSv4 does not support IPv6, so this should fail.
        val t1 =
            spawn(run {
                val result = connector.call(targetDst)
                check(result.isErr()) { "expected SOCKSv4 to reject IPv6 target" }
                val err = result.unwrapErr().toString()
                check(err.contains("IPV6 is not supported")) { "unexpected error: $err" }
            })
        // Proxy
        //
        // Will accept the underlying connection from the client. No SOCKSv4
        // handshake is sent because the client rejects the IPv6 target before
        // serializing the request.
        val t2 =
            spawn(run {
                val (toClient, _) = proxyTcp.accept().expect("accept")
            })
        t1.expect("task - client")
        t2.expect("task - proxy")
    }
}
