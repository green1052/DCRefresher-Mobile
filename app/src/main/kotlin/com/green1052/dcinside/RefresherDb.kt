package com.green1052.dcinside

import android.app.Application
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.concurrent.thread

private const val DB_URL = "https://dcrefresher.green1052.com"

internal const val FLAG_VPN = 1
internal const val FLAG_FOREIGN = 2

@Volatile internal var bannedIn = emptyMap<String, String>()
@Volatile internal var ipLabel: (String) -> String? = { null }
@Volatile internal var ipFlags: (String) -> Int = { 0 }

internal val dbLoader by lazy {
    // IP 표시만 켠 경우에도 DB가 로드되면 화면을 다시 그리게 한다.
    watchResumedActivity()
    thread {
        if (Application.getProcessName() != TARGET_PACKAGE) return@thread
        val dir = File(dataDir, "dcrefresher").apply { mkdirs() }
        fun cached(name: String) = File(dir, name).takeIf { it.exists() }?.readText()
        val loaded = runCatching { cached("ip.json")?.let { ip -> cached("ban.json")?.let { ban -> loadDb(ip, ban); true } } == true }
            .onFailure { log("dcinside: cached DB is broken", it) }.getOrDefault(false)
        runCatching {
            fun get(path: String) = (URL("$DB_URL/$path").openConnection() as HttpURLConnection).run {
                connectTimeout = 10_000
                readTimeout = 30_000
                useCaches = false
                try { inputStream.bufferedReader().use { it.readText() } } finally { disconnect() }
            }
            val version = get("version").trim()
            if (version.isEmpty() || loaded && version == cached("version")?.trim()) return@runCatching
            val ip = get("ip.json")
            val ban = get("ban.json")
            val stored = loadDb(ip, ban).ifEmpty { version }
            // 버전은 데이터 파일 저장 후 마지막에 기록.
            mapOf("ip.json" to ip, "ban.json" to ban, "version" to stored).forEach { (name, text) ->
                val tmp = File(dir, "$name.tmp")
                try {
                    tmp.writeText(text)
                    check(tmp.renameTo(File(dir, name))) { "$name not saved" }
                } finally {
                    tmp.delete()
                }
            }
        }.onFailure { log("dcinside: DB update failed", it) }
    }
}

private fun loadDb(ip: String, ban: String): String {
    val (lookup, flags, version) = ipLookup(ip)
    val json = JSONObject(ban)
    val index = HashMap<String, String>()
    json.keys().forEach { gallery ->
        val ids = json.optJSONArray(gallery) ?: return@forEach
        for (i in 0 until ids.length()) index.merge(ids.getString(i), gallery) { a, b -> "$a, $b" }
    }
    bannedIn = index
    ipLabel = lookup
    ipFlags = flags
    mainHandler.post(redrawLists)
    return version
}

/** 2~4개 옥텟 IP 문자열에서 상위 16비트(a.b)를 추출; 형식이 아니면 -1. */
internal fun parseIpPrefix(s: String): Int {
    var octets = 0
    var cur = 0
    var digits = 0
    var a = 0
    var b = 0
    for (i in 0..s.length) {
        val c = if (i < s.length) s[i] else '.'
        if (c == '.') {
            if (digits == 0 || cur > 255) return -1
            if (octets == 0) a = cur else if (octets == 1) b = cur
            if (++octets > 4) return -1
            cur = 0
            digits = 0
        } else if (c in '0'..'9') {
            if (++digits > 3) return -1
            cur = cur * 10 + (c - '0')
        } else return -1
    }
    return if (octets in 2..4) (a shl 8) or b else -1
}

internal fun ipLookup(text: String): Triple<(String) -> String?, (String) -> Int, String> {
    val json = JSONObject(text)
    fun ints(a: JSONArray) = IntArray(a.length()) { a.getInt(it) }
    fun strings(a: JSONArray) = Array(a.length()) { a.getString(it) }
    val orgs = strings(json.getJSONArray("orgs"))
    val countries = strings(json.getJSONArray("countries"))
    val meta = ints(json.getJSONArray("meta"))
    val lists = json.getJSONArray("lists").let { a -> List(a.length()) { ints(a.getJSONArray(it)) } }
    val metaCount = meta.size / 3

    fun flags(first: Int) = (if (meta[first * 3 + 2] == 1) FLAG_VPN else 0) or
        (if (countries[meta[first * 3 + 1]].isNotEmpty()) FLAG_FOREIGN else 0)

    fun format(first: Int, shown: String): String? {
        val vpn = meta[first * 3 + 2] == 1
        val country = countries[meta[first * 3 + 1]]
        val tag = if (vpn) "VPN" else country
        val label = if (shown.isNotEmpty() && tag.isNotEmpty()) "$shown ($tag)" else shown.ifEmpty { tag }
        if (label.isEmpty()) return null
        val style = when {
            vpn -> BadgeColor.IP_VPN
            country.isEmpty() -> BadgeColor.IP_KR
            country == "일본" -> BadgeColor.IP_JP
            country == "중국" -> BadgeColor.IP_CN
            else -> BadgeColor.IP_OTHER
        }
        return badge(" $label", style)
    }
    val flagOf = IntArray(metaCount + lists.size)
    val labels = Array(metaCount + lists.size) { i ->
        if (i < metaCount) {
            flagOf[i] = flags(i)
            format(i, orgs[meta[i * 3]])
        } else {
            val c = lists[i - metaCount]
            flagOf[i] = flags(c[0])
            val names = LinkedHashSet<String>()
            for (idx in c) orgs[meta[idx * 3]].takeIf { it.isNotEmpty() }?.let(names::add)
            val shown = names.take(3).joinToString(", ") + if (names.size > 3) " 외 ${names.size - 3}" else ""
            format(c[0], shown)
        }
    }

    val runs = ByteBuffer.wrap(Base64.decode(json.getString("runs"), Base64.DEFAULT)).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
    require(runs.remaining() % 2 == 0) { "ip.json: odd runs" }
    val count = runs.remaining() / 2
    val table = ShortArray(65536)
    for (run in 0 until count) {
        val start = runs[run].toInt() and 0xffff
        val end = if (run + 1 < count) runs[run + 1].toInt() and 0xffff else 65536
        require(start < end && (runs[count + run].toInt() and 0xffff) <= labels.size) { "ip.json: bad run $run" }
        table.fill(runs[count + run], start, end)
    }

    fun slot(ip: String): Int {
        val prefix = parseIpPrefix(ip)
        return if (prefix >= 0) table[prefix].toInt() and 0xffff else 0
    }
    val lookup: (String) -> String? = { ip -> slot(ip).takeIf { it != 0 }?.let { labels[it - 1] } }
    val flag: (String) -> Int = { ip -> slot(ip).takeIf { it != 0 }?.let { flagOf[it - 1] } ?: 0 }
    return Triple(lookup, flag, json.optString("version"))
}

internal val showIpInfo = Patch(
    key = "show_ip_info",
    title = "유동 IP 정보 표시",
    summary = "IP 옆에 통신사, VPN 정보를 표시합니다.",
) {
    dbLoader
    styleBadges()
    val nameLine = findMethod("ip.name_line") {
        matcher {
            modifiers(Modifier.STATIC)
            returnType("android.text.SpannableStringBuilder")
            paramTypes(
                "android.content.Context", "java.lang.String", "boolean", "java.lang.String", "java.lang.String",
                "java.lang.Boolean", "int",
            )
        }
    }
    val trim = Dex.cached("ip.trim") {
        methodData(nameLine).invokes.filter {
            it.paramTypeNames == listOf("java.lang.String") && it.returnTypeName == "java.lang.String"
        }.map { it.descriptor }.distinct().one("ip.trim")
    }
    cachedLines("ip.trim_callers") {
        findMethod { matcher { addInvoke(trim) } }.map { it.descriptor }
    }.forEach { deoptimize(it.toExecutable()) }
    trim.toMethod().hook { chain ->
        val ip = chain.proceed()
        if (ip is String) ipLabel(ip)?.let { ip + it } ?: ip else ip
    }
}
