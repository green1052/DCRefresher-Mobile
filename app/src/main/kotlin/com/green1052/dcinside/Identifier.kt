package com.green1052.dcinside

import android.text.SpannableString
import android.text.SpannableStringBuilder
import android.text.Spanned
import android.text.TextUtils
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.ref.WeakReference
import java.lang.reflect.Method
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private val authorLine = ThreadLocal<Any?>()

private val showBans = Option("show_identifier_bans", "차단 갤러리 표시", true)
private val colorBans = Option("show_identifier_color_bans", "차단 갤러리 색", BadgeColor.BAN.color)
private val showActivity = Option("show_identifier_activity", "글댓비 표시", true)
private val lowActivity = Option("show_identifier_low_activity", "깡계 기준 (0이면 끔)", "100")
private val colorLow = Option("show_identifier_color_low_activity", "깡계 색", BadgeColor.LOW_ACTIVITY.color)

internal val showIdentifier = Patch(
    key = "show_identifier",
    title = "식별코드 표시",
    summary = "닉네임 옆에 식별코드를 표시합니다.",
    options = listOf(showBans, colorBans, showActivity, lowActivity, colorLow),
) {
    val bans = showBans.value
    val activity = showActivity.value
    val low = lowActivity.value.trim().toIntOrNull() ?: 0
    // 색은 뱃지가 span을 만들 때 읽는 열거형에 담는다. 설정을 바꾸면 앱이 다시 켜지므로 여기서 한 번만 정한다.
    BadgeColor.BAN.color = colorBans.value
    BadgeColor.LOW_ACTIVITY.color = colorLow.value
    if (bans) dbLoader
    styleBadges()
    if (activity) watchResumedActivity()
    fun suffix(id: String) = badge(" ($id)", BadgeColor.ID) +
        (if (bans) bannedIn[id]?.let { badge(" [$it]", BadgeColor.BAN) } ?: "" else "") +
        (if (activity) activityBadge(id, low) else "")

    fun idOf(getter: Method, model: Any?) = (model?.let { getter.invoke(it) } as? String)?.trim()?.takeIf { it.isNotEmpty() }

    val models = listOf(postInfo(), postItem())
    val nameGetters = models.associateWith { serializedGetters(it, "name") }
    // 글쓴이 줄을 꾸미는 함수(TextView를 받아 SpannableStringBuilder를 만든다)와 이름 getter를 같이 부르는 함수.
    // 머리글 bind 함수를 거치면 버전마다 인자가 늘어 찾기가 깨지므로 모양으로 직접 찾는다.
    cachedLines("identifier.author_lines") {
        nameGetters.values.flatten().flatMap { getter ->
            findMethod { matcher { addInvoke(methodData(getter).descriptor) } }
                .filter { m ->
                    m.invokes.any {
                        it.returnTypeName == "android.text.SpannableStringBuilder" && it.paramTypeNames.firstOrNull() == "android.widget.TextView"
                    }
                }.map { it.descriptor }
        }.distinct().ifEmpty { error("identifier.author_lines: no match") }
    }.forEach { line ->
        val method = line.toMethod()
        method.scope(authorLine)
        deoptimize(method)
    }

    nameGetters.forEach { (model, getters) ->
        val userId = serializedGetters(model, "user_id").first()
        getters.hookAll { chain ->
            val name = chain.proceed() as? String ?: return@hookAll null
            val id = if (authorLine.get() != null) idOf(userId, chain.thisObject) else null
            if (id == null || " ($id)" in name) name else name + suffix(id)
        }
    }

    val commentLine = findMethod("identifier.comment_line") {
        matcher {
            returnType("android.text.SpannableStringBuilder")
            paramTypes(null, "java.lang.String", "java.lang.String", "android.content.Context")
            usingStrings(listOf("owner"), StringMatchType.Equals)
        }
    }
    val commentUserId = serializedGetters(commentLine.parameterTypes[0], "user_id").first()
    commentLine.after { chain, line ->
        val id = idOf(commentUserId, chain.getArg(0))
        if (line is SpannableStringBuilder && id != null && " ($id)" !in line) {
            line.insert(if (line.endsWith('\u200A')) line.length - 1 else line.length, suffix(id))
        }
    }
}

internal enum class BadgeColor(var color: Int) {
    ID(0xFF999999.toInt()),
    BAN(0xFFE8645F.toInt()),
    LOW_ACTIVITY(0xFFFF0000.toInt()),
    IP_VPN(0xFF8E4EC6.toInt()),
    IP_KR(0xFF6495ED.toInt()),
    IP_JP(0xFFE5484D.toInt()),
    IP_CN(0xFFF76B15.toInt()),
    IP_OTHER(0xFF12A594.toInt()),
}

private const val BADGE_MARKS = "\u2060\u2061\u2062\u2063"

// FSI(\u2068) + 2자리 비가시 색상 코드 + 텍스트 + PDI(\u2069).
internal fun badge(text: String, style: BadgeColor): String {
    val i = style.ordinal
    return "\u2068${BADGE_MARKS[i shr 2]}${BADGE_MARKS[i and 3]}$text\u2069"
}

internal fun applyBadgeSpans(text: CharSequence): SpannableString? {
    var start = TextUtils.indexOf(text, '\u2068')
    if (start < 0) return null
    var styled: SpannableString? = null
    val entries = BadgeColor.entries
    while (start >= 0) {
        val end = TextUtils.indexOf(text, '\u2069', start)
        if (end < 0) break
        if (end >= start + 3) {
            val hi = BADGE_MARKS.indexOf(text[start + 1])
            val lo = BADGE_MARKS.indexOf(text[start + 2])
            val idx = (hi shl 2) or lo
            if (hi >= 0 && lo >= 0 && idx < entries.size) {
                val s = styled ?: SpannableString(text).also { styled = it }
                s.setSpan(ForegroundColorSpan(entries[idx].color), start + 3, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                s.setSpan(RelativeSizeSpan(0.85f), start + 3, end, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        start = TextUtils.indexOf(text, '\u2068', end + 1)
    }
    return styled
}

private var badgesStyled = false

internal fun styleBadges() {
    if (badgesStyled) return
    badgesStyled = true
    val replyIp = res("id", "reply_ip")
    val replyMoreIp = res("id", "reply_more_user_ip")
    TextView::class.java.getMethod("setText", CharSequence::class.java, TextView.BufferType::class.java).hook { chain ->
        val text = chain.getArg(0) as? CharSequence ?: return@hook chain.proceed()
        val styled = applyBadgeSpans(text) ?: return@hook chain.proceed()
        val tv = chain.thisObject as TextView
        if (tv.id == replyIp || tv.id == replyMoreIp) {
            // 화면 절반까지 허용하면 긴 통신사명이 닉네임 칸을 밀어내 행을 넘긴다. 140dp까지만 넓어지고 나머지는 말줄임한다.
            val metrics = tv.resources.displayMetrics
            tv.maxWidth = minOf(metrics.widthPixels / 2, (140 * metrics.density).toInt())
            tv.ellipsize = TextUtils.TruncateAt.END
        }
        chain.proceedWithArg(0, styled)
    }
}

private const val GALLOG_API = "https://gall.dcinside.com/api/gallog_user_layer/gallog_content_reple"

internal class Activity(val posts: Int, val comments: Int, val at: Long)

private val activities = ConcurrentHashMap<String, Activity>()
private val activityFetcher by lazy { Executors.newSingleThreadExecutor() }

/** 글댓비 캐시를 갱신하고, 이미 알고 있는 값(모르면 null)을 돌려준다. */
internal fun activityOf(id: String): Activity? {
    val now = System.currentTimeMillis()
    val cached = activities[id]
    if (cached == null || now - cached.at > if (cached.posts < 0) 300_000 else 3_600_000) {
        if (activities.size > 2000) activities.entries.removeAll { now - it.value.at > 3_600_000 }
        activities[id] = Activity(cached?.posts ?: -1, cached?.comments ?: 0, now)
        activityFetcher.execute {
            val fetched = fetchActivity(id)
            activities[id] = fetched ?: Activity(-1, 0, System.currentTimeMillis())
            if (fetched != null && fetched.posts + fetched.comments > 0) mainHandler.run {
                removeCallbacks(redrawLists)
                postDelayed(redrawLists, 500)
            }
        }
    }
    return cached?.takeIf { it.posts >= 0 }
}

private fun activityBadge(id: String, low: Int): String {
    val cached = activityOf(id) ?: return ""
    val total = cached.posts + cached.comments
    if (total <= 0) return ""
    val style = if (low > 0 && total <= low) BadgeColor.LOW_ACTIVITY else BadgeColor.ID
    return badge(" [${cached.posts}/${cached.comments}]", style)
}

@Volatile private var resumedActivity: WeakReference<android.app.Activity>? = null
private var resumeWatched = false

internal fun watchResumedActivity() {
    if (resumeWatched) return
    resumeWatched = true
    android.app.Activity::class.java.getDeclaredMethod("onResume").after { chain, _ ->
        resumedActivity = WeakReference(chain.thisObject as android.app.Activity)
    }
}

private val recyclerView by lazy { "androidx.recyclerview.widget.RecyclerView".toClass() }
private val getAdapter by lazy { recyclerView.getMethod("getAdapter") }
private val adapterType by lazy { getAdapter.returnType }
private val getItemCount by lazy { adapterType.getMethod("getItemCount") }
private val notifyItemRangeChanged by lazy {
    adapterType.getMethod("notifyItemRangeChanged", Int::class.javaPrimitiveType, Int::class.javaPrimitiveType)
}

internal val redrawLists = Runnable {
    resumedActivity?.get()?.window?.decorView?.let(::rebindLists)
}

private fun rebindLists(view: View) {
    if (recyclerView.isInstance(view)) {
        runCatching {
            getAdapter.invoke(view)?.takeIf { a ->
                generateSequence<Class<*>>(a.javaClass) { it.superclass }.none { it.name.startsWith("androidx.viewpager2.") }
            }?.let { adapter ->
                val count = getItemCount.invoke(adapter) as Int
                if (count > 0) notifyItemRangeChanged.invoke(adapter, 0, count)
            }
        }.onFailure { log("dcinside: list redraw", it) }
    }
    if (view is ViewGroup) for (i in 0 until view.childCount) rebindLists(view.getChildAt(i))
}

private fun fetchActivity(id: String): Activity? = runCatching {
    (URL(GALLOG_API).openConnection() as HttpURLConnection).run {
        connectTimeout = 10_000
        readTimeout = 10_000
        requestMethod = "POST"
        doOutput = true
        setRequestProperty("X-Requested-With", "XMLHttpRequest")
        try {
            outputStream.use { it.write("user_id=${URLEncoder.encode(id, "UTF-8")}".toByteArray()) }
            val parts = inputStream.bufferedReader().use { it.readText() }.split(',')
            Activity(parts[0].trim().toInt(), parts[1].trim().toInt(), System.currentTimeMillis())
        } finally {
            disconnect()
        }
    }
}.onFailure { log("dcinside: gallog activity of $id", it) }.getOrNull()
