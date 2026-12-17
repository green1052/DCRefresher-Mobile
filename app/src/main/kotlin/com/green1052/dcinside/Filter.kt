package com.green1052.dcinside

import android.view.View
import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method

private val filterBanned = Option("filter_banned", "차단 이력자 숨기기", false)
private val filterVpn = Option("filter_vpn", "VPN 숨기기", false)
private val filterForeign = Option("filter_foreign", "해외 IP 숨기기", false)
private val filterLowActivity = Option("filter_low_activity", "깡계 기준 (0이면 끔)", "0")
private val filterRules = Option("filter_rules", "차단 규칙", "")
private val filterDim = Option("filter_dim", "숨기는 대신 흐리게", false)

private val RULE_HEAD = Regex("(id|ip|dccon):\\s*(\\S*)(?:\\s+(.*))?")

/** 줄 한 개가 규칙 한 개: `id:코드`, `ip:대역 닉패턴`, `dccon:번호` 또는 닉네임, 내용에 맞는 정규식. */
internal class Rule(line: String) {
    private val head = RULE_HEAD.matchEntire(line)?.groupValues
    val kind = head?.getOrNull(1)
    private val value = head?.getOrNull(2).orEmpty()
    private val extra = head?.getOrNull(3).orEmpty()
    private val regex = when (kind) {
        null -> Regex(line)
        "ip" -> Regex(extra.ifEmpty { ".*" })
        else -> null
    }

    fun matches(name: String, id: String, ip: String, text: String, dccon: List<String>): Boolean = when (kind) {
        "id" -> value.isNotEmpty() && id.contains(value, ignoreCase = true)
        // 대역도 닉 패턴도 없는 ip: 규칙은 전부 숨기게 되므로 무시한다.
        "ip" -> (value.isNotEmpty() || extra.isNotEmpty()) && ip.startsWith(value) && regex!!.matches(name)
        "dccon" -> value.isNotEmpty() && dccon.any { it.contains(value) }
        else -> regex!!.containsMatchIn(name) || regex.containsMatchIn(text)
    }
}

internal fun parseRules(text: String): List<Rule> = text.lines().map(String::trim).filter(String::isNotEmpty).mapNotNull { line ->
    runCatching { Rule(line) }.onFailure { log("dcinside: bad filter rule: $line", it) }.getOrNull()
}

internal val filterContent = Patch(
    key = "filter_content",
    title = "글, 댓글 자동 숨김",
    summary = "조건에 맞는 글과 댓글을 숨깁니다. 규칙은 줄마다 id:코드, ip:대역 닉, dccon:번호 또는 정규식.",
    default = false,
    options = listOf(filterBanned, filterVpn, filterForeign, filterLowActivity, filterRules, filterDim),
) {
    val bans = filterBanned.value
    val ipMask = (if (filterVpn.value) FLAG_VPN else 0) or (if (filterForeign.value) FLAG_FOREIGN else 0)
    val low = filterLowActivity.value.trim().toIntOrNull() ?: 0
    val rules = parseRules(filterRules.value)
    if (!bans && ipMask == 0 && low <= 0 && rules.isEmpty()) return@Patch
    if (bans || ipMask != 0) dbLoader
    if (low > 0) watchResumedActivity()
    // 목록 행의 루트는 LinearLayout, FrameLayout, ConstraintLayout뿐이다.
    installCollapseHooks("androidx.constraintlayout.widget.ConstraintLayout".toClass())

    fun hidden(id: String, ip: String, name: String, text: () -> String, dccon: () -> List<String>): Boolean {
        if (id.isNotEmpty() && ((bans && id in bannedIn) || (low > 0 && activityOf(id)?.let { (it.posts + it.comments) in 1..low } == true))) {
            return true
        }
        if (ipMask != 0 && ipFlags(ip) and ipMask != 0) return true
        return rules.any { it.matches(name, id, ip, if (it.kind == null) text() else "", if (it.kind == "dccon") dccon() else emptyList()) }
    }

    val dim = filterDim.value
    // 재활용된 행에는 alpha가 남으므로 매번 다시 정한다. 앱은 행 루트에 alpha를 쓰지 않는다.
    fun mark(view: View, hit: Boolean) {
        if (dim) view.alpha = if (hit) 0.3f else 1f
        else if (hit) collapseView(view) else restoreView(view)
    }

    // 목록을 그리는 함수에만 범위를 걸어, 그 안에서 모델 getter가 읽힐 때 항목 View를 숨기거나 흐리게 한다.
    val holder = "androidx.recyclerview.widget.RecyclerView".toClass()
        .getMethod("findContainingViewHolder", View::class.java).returnType
    val binding = ThreadLocal<Any?>()
    fun scope(key: String, query: DexKitBridge.() -> List<String>) {
        cachedLines(key, query).map { it.toMethod() }.forEach { m ->
            // getter가 호출자에 인라인되면 훅이 불리지 않으므로 호출자는 전부 비최적화한다.
            deoptimize(m)
            val i = m.parameterTypes.indexOfFirst { holder.isAssignableFrom(it) }
            if (i < 0) return@forEach
            m.hook { chain ->
                val outer = binding.get()
                binding.set(chain.getArg(i))
                try { chain.proceed() } finally { binding.set(outer) }
            }
        }
    }
    fun str(getter: Method?, item: Any) = getter?.invoke(item) as? String ?: ""

    val item = postItem()
    val pName = serializedGetters(item, "name").first()
    val pId = serializedGetters(item, "user_id").first()
    val pIp = serializedGetters(item, "ip").first()
    val pText = if (rules.any { it.kind == null }) serializedGetters(item, "subject").first() else null
    scope("filter.post_callers") { findMethod { matcher { addInvoke(methodData(pName).descriptor) } }.map { it.descriptor } }
    pName.after { chain, result ->
        val view = binding.get()?.let(::itemView) ?: return@after
        val post = chain.thisObject ?: return@after
        mark(view, hidden(str(pId, post), str(pIp, post), result as? String ?: "", { str(pText, post) }, { emptyList() }))
    }

    val commentLine = findMethod("identifier.comment_line") {
        matcher {
            returnType("android.text.SpannableStringBuilder")
            paramTypes(null, "java.lang.String", "java.lang.String", "android.content.Context")
            usingStrings(listOf("owner"), StringMatchType.Equals)
        }
    }
    val reply = commentLine.parameterTypes[0]
    fun Method.open(): Method = apply { isAccessible = true }
    val rName = serializedGetters(reply, "name").first()
    val rId = serializedGetters(reply, "user_id").first()
    val rIp = serializedGetters(reply, "ipData").first()
    val rText = if (rules.any { it.kind == null }) serializedGetters(reply, "comment_memo").first() else null
    // 단콘, 더블콘 조각은 DcconPiece를 돌려주는 getter로 붙어 있다. 조각 번호 getter는 이름이 없으므로 문자열 getter를 모두 대조한다.
    val piece = if (rules.any { it.kind == "dccon" }) findClass("model.dccon_piece") { matcher { usingStrings("isDcconGroupBlocked") } } else null
    val rDccon = piece?.let { listOf(serializedGetters(reply, "dccon_detail_idx").first(), serializedGetters(reply, "dccon").first()) }
    val pieces = piece?.let { p ->
        reply.declaredMethods.filter { it.parameterTypes.isEmpty() }.flatMap { m ->
            when {
                m.returnType == p -> listOf<(Any) -> Any?>({ m.open().invoke(it) })
                else -> m.returnType.declaredMethods.filter { it.parameterTypes.isEmpty() && it.returnType == p }
                    .map<(Method), (Any) -> Any?> { n -> { o -> m.open().invoke(o)?.let(n.open()::invoke) } }
            }
        }
    } ?: emptyList()
    val pieceStrings = piece?.declaredMethods?.filter { it.parameterTypes.isEmpty() && it.returnType == String::class.java }?.map { it.open() } ?: emptyList()
    scope("filter.comment_callers") { findMethod { matcher { addInvoke(methodData(commentLine).descriptor) } }.map { it.descriptor } }
    commentLine.before { chain ->
        val view = binding.get()?.let(::itemView) ?: return@before
        val r = chain.getArg(0) ?: return@before
        val dccon = {
            rDccon.orEmpty().mapNotNull { str(it, r).takeIf(String::isNotEmpty) } +
                pieces.mapNotNull { it(r) }.flatMap { p -> pieceStrings.mapNotNull { (it.invoke(p) as? String)?.takeIf(String::isNotEmpty) } }
        }
        mark(view, hidden(str(rId, r), str(rIp, r), str(rName, r), { str(rText, r) }, dccon))
    }
}
