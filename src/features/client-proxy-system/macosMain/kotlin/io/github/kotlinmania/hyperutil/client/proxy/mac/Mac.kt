// port-lint: source client/proxy/mac.rs
package io.github.kotlinmania.hyperutil.client.proxy.mac

import io.github.kotlinmania.hyperutil.client.proxy.matcher.Builder
import io.github.kotlinmania.rustlang.alloc.string.RustAllocString
import io.github.kotlinmania.systemconfiguration.corefoundation.base.CFType
import io.github.kotlinmania.systemconfiguration.corefoundation.dictionary.CFDictionary
import io.github.kotlinmania.systemconfiguration.corefoundation.number.CFNumber
import io.github.kotlinmania.systemconfiguration.corefoundation.string.CFString
import io.github.kotlinmania.systemconfiguration.corefoundation.string.CFStringRef
import io.github.kotlinmania.systemconfiguration.dynamicstore.SCDynamicStoreBuilder
import io.github.kotlinmania.systemconfiguration.sys.schemadefinitions.kSCPropNetProxiesHTTPEnable
import io.github.kotlinmania.systemconfiguration.sys.schemadefinitions.kSCPropNetProxiesHTTPPort
import io.github.kotlinmania.systemconfiguration.sys.schemadefinitions.kSCPropNetProxiesHTTPProxy
import io.github.kotlinmania.systemconfiguration.sys.schemadefinitions.kSCPropNetProxiesHTTPSEnable
import io.github.kotlinmania.systemconfiguration.sys.schemadefinitions.kSCPropNetProxiesHTTPSPort
import io.github.kotlinmania.systemconfiguration.sys.schemadefinitions.kSCPropNetProxiesHTTPSProxy

public fun withSystem(builder: Builder) {
    val store1 =
        when (val matchVal = SCDynamicStoreBuilder.new("hyper-util").build()) {
            null -> {
                return
            }
            else -> {
                val store = matchVal
                store
            }
        }
    val proxiesMap1 =
        when (val matchVal1 = store1.getProxies()) {
            null -> {
                return
            }
            else -> {
                val proxiesMap = matchVal1
                proxiesMap
            }
        }
    if (builder.http.isEmpty()) {
        val httpProxyConfig = parseSettingFromDynamicStore(proxiesMap1, kSCPropNetProxiesHTTPEnable, kSCPropNetProxiesHTTPProxy, kSCPropNetProxiesHTTPPort)
        if (httpProxyConfig != null) {
            val http = httpProxyConfig
            builder.http = http
        }
    }
    if (builder.https.isEmpty()) {
        val httpsProxyConfig = parseSettingFromDynamicStore(proxiesMap1, kSCPropNetProxiesHTTPSEnable, kSCPropNetProxiesHTTPSProxy, kSCPropNetProxiesHTTPSPort)
        if (httpsProxyConfig != null) {
            val https = httpsProxyConfig
            builder.https = https
        }
    }
}

internal fun parseSettingFromDynamicStore(proxiesMap: CFDictionary<CFString, CFType>, enabledKey: CFStringRef, hostKey: CFStringRef, portKey: CFStringRef): RustAllocString? {
    val proxyEnabled =
        ((proxiesMap
            .find(enabledKey))?.let({ flag -> flag.downcast<CFNumber>() })?.let({ flag -> flag.toI32() }) ?: 0) == 1
    if (proxyEnabled) {
        val proxyHost = proxiesMap.find(hostKey)?.let({ host -> host.downcast<CFString>() })?.let({ host -> host.toString() })
        val proxyPort = proxiesMap.find(portKey)?.let({ port -> port.downcast<CFNumber>() })?.let({ port -> port.toI32() })
        return run {
            val matchVal = Pair(proxyHost, proxyPort)
            when {
                matchVal.first != null && matchVal.second != null -> {
                    val proxyHost1 = matchVal.first!!
                    val proxyPort1 = matchVal.second!!
                    RustAllocString.from("$proxyHost1:$proxyPort1")
                }
                matchVal.first != null && matchVal.second == null -> {
                    val proxyHost2 = matchVal.first!!
                    proxyHost2
                }
                matchVal.first == null && matchVal.second != null -> null
                else -> null
            }
        }
    }
    return null
}
