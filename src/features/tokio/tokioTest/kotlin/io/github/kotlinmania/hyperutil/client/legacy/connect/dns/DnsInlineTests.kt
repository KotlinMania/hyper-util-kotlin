// port-lint: tests client/legacy/connect/dns.rs
package io.github.kotlinmania.hyperutil.client.legacy.connect.dns

import io.github.kotlinmania.rustlang.alloc.vec.Vec
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv4Addr
import io.github.kotlinmania.rustlang.core.net.ipaddr.Ipv6Addr

// DNS Resolution used by the `HttpConnector`.
//
// This module contains:
//
// - A [GaiResolver] that is the default resolver for the `HttpConnector`.
// - The `Name` type used as an argument to custom resolvers.
//
// # Resolvers are `Service`s
//
// A resolver is just a
// `Service<Name, Response = implementation Iterator<Item = SocketAddr >>`.
//
// A simple resolver that ignores the name and always returns a specific
// address:
//
// ```rust,ignore
// use std::{convert.Infallible, iter, net.SocketAddr};
//
// let resolver = tower.serviceFn(|_name| async {
//     Ok::<_, Infallible>(iter.once(SocketAddr.from(([127, 0, 0, 1], 8080))))
// });
// ```

public class DnsInlineTests {
    @kotlin.test.Test
    public fun testIpAddrsSplitByPreference() {
        val ipV4 = Ipv4Addr.new(127u.toUByte(), 0u.toUByte(), 0u.toUByte(), 1u.toUByte())
        val ipV6 = Ipv6Addr.new(0u.toUShort(), 0u.toUShort(), 0u.toUShort(), 0u.toUShort(), 0u.toUShort(), 0u.toUShort(), 0u.toUShort(), 1u.toUShort())
        val v4Addr = Pair(ipV4, 80).into()
        val v6Addr = Pair(ipV6, 80).into()
        var (preferred, fallback) = SocketAddrs(iter = ArrayDeque((Vec.from(listOf(v4Addr, v6Addr))).asSlice())).splitByPreference(null, null)
        check(preferred.next()!!.isIpv4())
        check(fallback.next()!!.isIpv6())
        var (preferred1, fallback1) = SocketAddrs(iter = ArrayDeque((Vec.from(listOf(v6Addr, v4Addr))).asSlice())).splitByPreference(null, null)
        check(preferred1.next()!!.isIpv6())
        check(fallback1.next()!!.isIpv4())
        var (preferred2, fallback2) = SocketAddrs(iter = ArrayDeque((Vec.from(listOf(v4Addr, v6Addr))).asSlice())).splitByPreference(ipV4, ipV6)
        check(preferred2.next()!!.isIpv4())
        check(fallback2.next()!!.isIpv6())
        var (preferred3, fallback3) = SocketAddrs(iter = ArrayDeque((Vec.from(listOf(v6Addr, v4Addr))).asSlice())).splitByPreference(ipV4, ipV6)
        check(preferred3.next()!!.isIpv6())
        check(fallback3.next()!!.isIpv4())
        var (preferred4, fallback4) = SocketAddrs(iter = ArrayDeque((Vec.from(listOf(v4Addr, v6Addr))).asSlice())).splitByPreference(ipV4, null)
        check(preferred4.next()!!.isIpv4())
        check(fallback4.isEmpty())
        var (preferred5, fallback5) = SocketAddrs(iter = ArrayDeque((Vec.from(listOf(v4Addr, v6Addr))).asSlice())).splitByPreference(null, ipV6)
        check(preferred5.next()!!.isIpv6())
        check(fallback5.isEmpty())
    }

    @kotlin.test.Test
    public fun testNameFromStr() {
        val DOMAIN: String = "test.example.com"
        val name = Name.fromStr(DOMAIN).expect("Should be a valid domain")
        check(name.asStr() == DOMAIN)
        check(name.toString() == DOMAIN)
    }
}
