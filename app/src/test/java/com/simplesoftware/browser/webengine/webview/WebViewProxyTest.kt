package com.simplesoftware.browser.webengine.webview

import com.simplesoftware.browser.net.ProxySettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.File
import java.util.concurrent.TimeUnit

/** The rules only: WebView checks them itself, on a device */
@RunWith(RobolectricTestRunner::class)
class WebViewProxyTest {
    @Test
    fun everythingButLocalAddressesGoesThroughTheProxy() {
        val config = WebViewProxy.configOf(ProxySettings(ProxySettings.Type.HTTP, "proxy.example.com", 3128, "u", "p"))
        //no DIRECT rule: a proxy that fails gives an error page
        assertEquals(listOf("http://proxy.example.com:3128"), config.proxyRules.map { it.url })
        for (rule in listOf("<local>", "localhost", "*.local", "10.0.0.0/8", "fc00::/7")) {
            assertTrue(rule, config.bypassRules.contains(rule))
        }
    }

    @Test
    fun socksProxyOfAnIpv6Address() {
        val config = WebViewProxy.configOf(ProxySettings(ProxySettings.Type.SOCKS5, "2001:db8::1", 1080))
        assertEquals(listOf("socks5://[2001:db8::1]:1080"), config.proxyRules.map { it.url })
    }

    @Test
    fun webrtcProxyGuardBlocksAllPeerConnectionConstructors() {
        val asset = listOf(
            File("src/main/assets/webrtc_proxy_guard.js"),
            File("app/src/main/assets/webrtc_proxy_guard.js"),
        ).first { it.isFile }
        val script = """
            const fs = require('fs');
            const vm = require('vm');
            const assert = require('assert');
            const src = fs.readFileSync(process.argv[1], 'utf8');
            const sandbox = {
                DOMException: class extends Error { constructor(m, n) { super(m); this.name = n; } },
                RTCPeerConnection: function() {},
                webkitRTCPeerConnection: function() {},
                mozRTCPeerConnection: function() {},
            };
            sandbox.window = sandbox;
            sandbox.globalThis = sandbox;
            const ctx = vm.createContext(sandbox);
            vm.runInContext(src, ctx);
            for (const name of ['RTCPeerConnection', 'webkitRTCPeerConnection', 'mozRTCPeerConnection']) {
                assert.throws(() => new sandbox[name](), /proxy/i, name);
                assert.throws(() => { 'use strict'; sandbox[name] = function() {}; }, TypeError, name + ' overwrite');
                assert.strictEqual(delete sandbox[name], false, name + ' delete');
            }
            console.log('OK');
        """.trimIndent()
        val process = ProcessBuilder("node", "-e", script, asset.absolutePath)
            .redirectErrorStream(true)
            .start()
        val output = process.inputStream.bufferedReader().use { it.readText() }
        assertTrue("node timed out", process.waitFor(30, TimeUnit.SECONDS))
        assertEquals(output, 0, process.exitValue())
        assertTrue(output, output.contains("OK"))
    }
}
