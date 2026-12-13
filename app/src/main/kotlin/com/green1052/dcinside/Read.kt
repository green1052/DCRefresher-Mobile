package com.green1052.dcinside

import android.net.Uri
import android.view.View
import android.webkit.WebView
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Modifier
import java.net.URLDecoder
import java.util.UUID

private val hideReadWidgets = Patch(
    key = "hide_read_widgets",
    title = "본문 하단 위젯 숨기기",
    summary = "이전글, 다음글, 추천글, 뿌미 영역을 숨깁니다.",
    default = false,
) {
    fun hide(c: Class<*>) = c.declaredConstructors.forEach { it.after { chain, _ -> collapseView(chain.thisObject as View) } }
    // 측정 훅은 onMeasure를 선언한 클래스에 걸어야 하므로 상위로 올라가 찾는다.
    fun measured(c: Class<*>) = generateSequence(c) { it.superclass }.first { s -> s.declaredMethods.any { it.name == "onMeasure" } }
    val others = listOf("com.dcinside.app.view.ReadOtherPostView").map { it.toClass() }
    val likes = listOf("view_read_like_posts", "view_read_like_posts_title").flatMap { layout ->
        Dex.cached("read_like_posts.$layout") {
            findMethod { matcher { name("<init>"); usingNumbers(res("layout", layout)) } }.map { it.className }.distinct().joinToString("\n")
        }.lines().filter(String::isNotEmpty).map { it.toClass() }
    }
    installCollapseHooks(*(others + likes).map(::measured).distinct().toTypedArray())
    (others + likes).forEach(::hide)
    // 뿌미 뷰는 글쓰기 화면도 쓰므로 본문 화면(setReadMode)에서만 접는다.
    "com.dcinside.app.view.PostReadPumView".toClass().getDeclaredMethod("setReadMode", UUID::class.java)
        .after { chain, _ -> collapseView(chain.thisObject as View) }
    likes.forEach { c ->
        // 추천글은 숨겨도 네트워크 요청을 하므로 받아오는 함수 자체를 비운다.
        c.declaredMethods.filter {
            it.returnType == Void.TYPE && !it.isBridge &&
                it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType, String::class.java, String::class.java))
        }.forEach { it.replace(null) }
    }
}

private val TRACKING = hashSetOf(
    "fbclid", "gclid", "dclid", "msclkid", "gbraid", "wbraid", "igshid", "yclid", "twclid", "ttclid", "mc_cid", "mc_eid",
    "_ga", "_gl", "mibextid", "spm", "ref_src", "ref_url",
)
private val WRAPPERS = mapOf(
    "l.facebook.com" to "u", "lm.facebook.com" to "u", "l.instagram.com" to "u", "google.com" to "q", "youtube.com" to "q",
)

/** 리다이렉트 포장을 풀고 추적 매개변수를 뺀다. 그 외 인코딩은 원문 그대로 둔다. */
internal fun cleanUrl(url: String, depth: Int = 0): String {
    if (!url.startsWith("http", ignoreCase = true)) return url
    val uri = Uri.parse(url)
    val host = uri.host?.lowercase()?.removePrefix("www.")
    val inner = WRAPPERS[host]?.takeIf {
        (host != "google.com" || uri.path == "/url") && (host != "youtube.com" || uri.path == "/redirect")
    }?.let { uri.getQueryParameter(it) }
    if (depth < 3 && inner?.startsWith("http", ignoreCase = true) == true) return cleanUrl(inner, depth + 1)
    val base = url.substringBefore('#')
    val q = base.indexOf('?')
    if (q < 0) return url
    val query = base.substring(q + 1).split('&').filterNot { part ->
        val key = runCatching { URLDecoder.decode(part.substringBefore('='), "UTF-8") }.getOrDefault(part).lowercase()
        key.startsWith("utm_") || key in TRACKING
    }.joinToString("&")
    return base.substring(0, q) + (if (query.isEmpty()) "" else "?$query") + url.substring(base.length)
}

private val cleanLinks = Patch(
    key = "clean_links",
    title = "링크 추적 매개변수 제거",
    summary = "클릭한 링크에서 추적 매개변수를 뺍니다.",
) {
    val content = "com.dcinside.app.wv.VideoEnabledWebView".toClass()
        .getDeclaredMethod("getContentClient").apply { isAccessible = true }.returnType
    val body = content.getDeclaredMethod("shouldOverrideUrlLoading", WebView::class.java, String::class.java)
    val opener = findMethod("link.opener") {
        matcher {
            modifiers(Modifier.STATIC)
            returnType("boolean")
            paramTypes(null, "java.lang.String")
            usingStrings(listOf("mailto:", "intent:", "market://details?id="))
        }
    }
    listOf(body, opener).hookAll { chain ->
        (chain.getArg(1) as? String)?.let { chain.proceedWithArg(1, cleanUrl(it)) } ?: chain.proceed()
    }
}

internal val readPatches = listOf(hideReadWidgets, cleanLinks)
