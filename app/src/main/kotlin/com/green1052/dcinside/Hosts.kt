package com.green1052.dcinside

import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.io.ByteArrayInputStream
import java.net.InetAddress
import java.net.UnknownHostException

@Volatile private var blockedHosts = emptySet<String>()
private var dnsFilterInstalled = false
private var webViewFilterInstalled = false

fun isBlockedHost(host: String?): Boolean {
    val blocked = blockedHosts
    var h = host?.lowercase()?.trimEnd('.') ?: return false
    while (h.isNotEmpty()) {
        if (h in blocked) return true
        h = h.substringAfter('.', "")
    }
    return false
}

fun blockHosts(hosts: Collection<String>) {
    blockedHosts = blockedHosts + hosts.map { it.lowercase() }
    if (dnsFilterInstalled) return
    dnsFilterInstalled = true
    // shortcut: DNS 훅만 사용; Cronet 자체 resolve는 미포함
    listOf(
        InetAddress::class.java.getMethod("getAllByName", String::class.java),
        InetAddress::class.java.getMethod("getByName", String::class.java),
    ).hookAll(ExceptionMode.PASSTHROUGH) { chain ->
        val host = chain.getArg(0) as String?
        if (isBlockedHost(host)) throw UnknownHostException(host)
        chain.proceed()
    }
}

fun blockWebViewHosts() {
    if (webViewFilterInstalled) return
    WebViewClient::class.java
        .getDeclaredMethod("shouldInterceptRequest", WebView::class.java, WebResourceRequest::class.java)
        .hook { chain ->
            val host = (chain.getArg(1) as WebResourceRequest?)?.url?.host
            if (isBlockedHost(host)) WebResourceResponse("text/plain", "utf-8", ByteArrayInputStream(ByteArray(0)))
            else chain.proceed()
        }
    webViewFilterInstalled = true
}
