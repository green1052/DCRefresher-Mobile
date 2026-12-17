package com.green1052.dcinside

import android.net.Uri
import android.view.View
import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.MethodMatcher
import java.lang.reflect.Modifier
import java.net.URLDecoder

private val hideReadWidgets = Patch(
    key = "hide_read_widgets",
    title = "본문 하단 위젯 숨기기",
    summary = "이전글, 다음글, 추천글, 펌 글 영역을 숨깁니다.",
    default = false,
) {
    fun hide(c: Class<*>) = c.declaredConstructors.forEach { it.after { chain, _ -> collapseView(chain.thisObject as View) } }
    // 측정 훅은 onMeasure를 선언한 클래스에 걸어야 하므로 상위로 올라가 찾는다.
    fun measured(c: Class<*>) = generateSequence(c) { it.superclass }.first { s -> s.declaredMethods.any { it.name == "onMeasure" } }
    val others = listOf(inflatedView("read.other_posts", "layout", "view_read_other_posts"))
    // 추천글 뷰는 코드로 만드는 (Context) 생성자라 XML 생성자 조건의 inflatedViews에는 걸리지 않는다.
    val likes = listOf("view_read_like_posts", "view_read_like_posts_title").flatMap { layout ->
        findClasses("read_like_posts.$layout") { matcher { addMethod { name("<init>"); usingNumbers(res("layout", layout)) } } }
    }
    installCollapseHooks(*(others + likes).map(::measured).distinct().toTypedArray())
    (others + likes).forEach(::hide)
    // 펌 글 뷰는 글쓰기 화면도 쓰므로 클릭 리스너를 거는 본문 화면 진입점(UUID 인자)에서만 접는다.
    findMethod("read.pum_read_mode") {
        matcher {
            declaredClass(inflatedView("read.pum_view", "layout", "view_read_pum").name)
            returnType("void")
            paramTypes("java.util.UUID")
            addInvoke { paramTypes("android.view.View", null) }
        }
    }.after { chain, _ -> collapseView(chain.thisObject as View) }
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
    // 링크를 여는 함수. 본문 WebView의 URL 처리기는 정적 헬퍼를 거쳐 이를 호출한다.
    // 중첩된 invoke 매처에서는 usingStrings가 맞지 않으므로 안쪽은 모양만 본다.
    fun MethodMatcher.linkOpener(withStrings: Boolean) {
        modifiers(Modifier.STATIC)
        returnType("boolean")
        paramTypes(null, "java.lang.String")
        if (withStrings) usingStrings(listOf("mailto:", "intent:", "market://details?id="))
    }
    val opener = findMethod("link.opener") { matcher { linkOpener(true) } }
    val body = findMethod("link.web_client") {
        matcher {
            name("shouldOverrideUrlLoading")
            paramTypes("android.webkit.WebView", "java.lang.String")
            addInvoke { addInvoke { linkOpener(false) } }
        }
    }
    listOf(body, opener).hookAll { chain ->
        (chain.getArg(1) as? String)?.let { chain.proceedWithArg(1, cleanUrl(it)) } ?: chain.proceed()
    }
}

internal val readPatches = listOf(hideReadWidgets, cleanLinks)
