package com.green1052.dcinside

import android.content.Context
import android.os.SystemClock
import android.text.Html
import android.view.View
import android.view.ViewGroup
import android.widget.AdapterView
import android.widget.ArrayAdapter
import android.widget.EditText
import android.widget.Spinner
import android.widget.SpinnerAdapter
import java.lang.ref.WeakReference
import java.lang.reflect.Field
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors

private fun searchAdapter(): Class<*> = Dex.cached("search.adapter") {
    findMethod {
        matcher {
            name("onCreateViewHolder")
            paramTypes("android.view.ViewGroup", "int")
            usingNumbers(res("layout", "view_search_more"))
            usingNumbers(res("layout", "view_serpos"))
        }
    }.one("search.adapter").className
}.toClass()

private fun searchStarterWithFragment(adapter: Class<*>): Pair<Method, Class<*>> =
    cachedLines("search.starter") {
        findMethod {
            matcher {
                returnType("void")
                paramTypes("int", "boolean")
                addInvoke {
                    paramCount(11)
                    paramTypes(
                        "java.lang.String", "java.lang.String", "int", null, "java.lang.CharSequence",
                        "java.lang.String", "com.dcinside.app.response.PostHead", null, "java.lang.String",
                        null, "java.lang.String",
                    )
                }
            }
        }.map { it.descriptor }
    }.map { it.toMethod() }
        .single { m -> m.declaringClass.declaredFields.any { it.type == adapter } }
        .let { it to it.declaringClass }

private fun searchResponseFilter(adapter: Class<*>): Method = Dex.cached("search.response_filter") {
    findMethod {
        matcher {
            declaredClass(adapter.name)
            paramTypes(null, "java.lang.String", "java.lang.String", null, "int", "com.dcinside.app.response.PostHead")
        }
    }.one("search.response_filter").descriptor
}.toMethod()

internal fun listResponse(): Class<*> = searchResponseFilter(searchAdapter()).parameterTypes[0]

private var lastPress = 0L
private var presses = 0

internal val autoContinueSearch = Patch(
    key = "auto_continue_search",
    title = "자동 계속 검색",
    summary = "목록 끝에서 다음 검색 결과를 자동으로 불러옵니다.",
) {
    val adapter = searchAdapter()
    val holder = adapter.getMethod("onCreateViewHolder", ViewGroup::class.java, Int::class.javaPrimitiveType).returnType
    val bind = adapter.declaredMethods.single {
        it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(holder, Int::class.javaPrimitiveType)) && !it.isBridge
    }
    val viewType = adapter.declaredMethods.single {
        it.returnType == Int::class.javaPrimitiveType && it.parameterTypes.contentEquals(arrayOf(Int::class.javaPrimitiveType)) && !it.isBridge
    }
    bind.after { chain, r ->
        val type = runCatching { viewType.invoke(chain.thisObject, chain.getArg(1)) }.getOrNull()
        if (type != 7) {
            presses = 0
            return@after r
        }
        val now = SystemClock.elapsedRealtime()
        if (now - lastPress >= 2000 && presses < 30) {
            lastPress = now
            presses++
            itemView(chain.getArg(0)!!).performClick()
        }
        r
    }
}

private class Identifier(val kind: String, val value: String)

@Volatile private var identifier: Identifier? = null
private var resuming = false
private val nicknames = ConcurrentHashMap<String, String>()
private val gallogFetcher by lazy { Executors.newSingleThreadExecutor() }
@Volatile private var typeSpinner = WeakReference<AdapterView<*>>(null)
@Volatile private var typeCount = 0
private var typeArrays: List<Array<String>>? = null
private val clearableEditText by lazy { "com.dcinside.app.view.ClearableEditText".toClass() }
private val nickRegex = Regex("""<strong class="nick_name">(.*?)</strong>""")

private fun resolveTypeArrays(): List<Array<String>>? = runCatching {
    listOf("search_type", "search_type_nc").map { app.resources.getStringArray(res("array", it)) }
}.onFailure { log("dcinside: search type arrays") }.getOrNull()

private fun typedText(spinner: AdapterView<*>): String? {
    val cls = clearableEditText
    fun find(v: View): EditText? = if (cls.isInstance(v)) v as? EditText
        else (v as? ViewGroup)?.let { g -> (0 until g.childCount).firstNotNullOfOrNull { find(g.getChildAt(it)) } }
    return find(spinner.rootView)?.text?.toString()?.trim()
}

internal val searchByIdentifier = Patch(
    key = "search_by_identifier",
    title = "식별코드·IP 검색",
    summary = "검색 타입 선택 또는 id:/ip: 접두사로 작성자를 필터링합니다.",
) {
    val adapter = searchAdapter()
    val (starter, fragment) = searchStarterWithFragment(adapter)
    val postItem = "com.dcinside.app.response.PostItem".toClass()
    val userId = serializedGetters(postItem, "user_id").first()
    val ip = serializedGetters(postItem, "ip").first()
    val filter = searchResponseFilter(adapter)
    val gallList = serializedGetters(filter.parameterTypes[0], "gall_list").first()
    val typeS = Dex.cached("search.type_enum") {
        methodData(starter).invokes.first { it.paramCount == 11 }.paramTypeNames[3]
    }.toClass()
    val nameType = typeS.enumConstants?.first { (it as Enum<*>).name == "NAME" }!!
    val typeField = fragment.declaredFields.first { it.type == typeS }.apply { isAccessible = true }
    val keywordFields = fragment.declaredFields.filter {
        !Modifier.isStatic(it.modifiers) && it.type == String::class.java
    }.onEach { it.isAccessible = true }

    fun extended(arr: Array<String>): Array<String> = arr + "식별코드" + "IP"

    ArrayAdapter::class.java
        .getDeclaredConstructor(Context::class.java, Int::class.javaPrimitiveType, Array<Any>::class.java)
        .hook { chain ->
            val arg = chain.getArg(2) as? Array<*> ?: return@hook chain.proceed()
            val arrays = typeArrays ?: resolveTypeArrays()?.also { typeArrays = it } ?: return@hook chain.proceed()
            val base = arrays.firstOrNull { arr -> arg.size == arr.size && arr.indices.all { arg[it] == arr[it] } }
                ?: return@hook chain.proceed()
            chain.proceedWithArg(2, extended(base))
        }

    val setAdapter = Spinner::class.java.getDeclaredMethod("setAdapter", SpinnerAdapter::class.java)
    setAdapter.hook { chain ->
        val spinner = chain.thisObject as? AdapterView<*>
        val arrays = typeArrays ?: resolveTypeArrays()?.also { typeArrays = it } ?: return@hook chain.proceed()
        val incoming = chain.getArg(0) as? ArrayAdapter<*>
        val base = incoming?.let { a ->
            arrays.firstOrNull { arr -> a.count >= arr.size && arr.indices.all { a.getItem(it) == arr[it] } }
        }
        if (spinner == null || base == null) return@hook chain.proceed()
        typeSpinner = WeakReference(spinner)
        typeCount = base.size
        if (incoming.count == base.size) {
            setAdapter.invoke(spinner, ArrayAdapter(spinner.context, res("layout", "view_spinner_item"), extended(base)))
            null
        } else chain.proceed()
    }

    fun matches(item: Any) = identifier?.let { f ->
        val v = (if (f.kind == "id") userId else ip).invoke(item) as? String
        v != null && f.value.isNotEmpty() && v.contains(f.value, ignoreCase = true)
    } ?: true

    filter.before { chain ->
        val response = chain.getArg(0) ?: return@before
        if (identifier == null) return@before
        runCatching {
            @Suppress("UNCHECKED_CAST")
            (gallList.invoke(response) as? MutableList<Any?>)?.removeAll { !matches(it ?: return@removeAll true) }
        }.onFailure { log("dcinside: identifier filter", it) }
    }

    starter.hook { chain ->
        val frag = chain.thisObject
        if (frag == null || chain.getArg(0) != 1 || chain.getArg(1) != true) return@hook chain.proceed()
        if (resuming) { resuming = false; return@hook chain.proceed() }

        val prefixField = keywordFields.firstOrNull { f ->
            (f.get(frag) as? String)?.let { it.startsWith("id:", true) || it.startsWith("ip:", true) } == true
        }
        val keyword = prefixField?.get(frag) as? String
        val kind: String
        val value: String
        val nick: String?
        val fields: List<Field>
        if (keyword != null) {
            kind = keyword.substringBefore(':').lowercase()
            val body = keyword.substringAfter(':').trim()
            value = if (kind == "ip") body.substringBefore(' ') else body
            if (value.isEmpty()) {
                identifier = null
                return@hook chain.proceed()
            }
            nick = if (kind == "ip") body.substringAfter(' ', "").trim().ifEmpty { null } else null
            fields = listOf(prefixField)
        } else {
            val spinner = typeSpinner.get()
            kind = when (spinner?.selectedItemPosition ?: -1) {
                typeCount -> "id"
                typeCount + 1 -> "ip"
                else -> ""
            }
            val text = if (kind.isEmpty() || spinner == null) null else typedText(spinner)
            if (text.isNullOrEmpty()) {
                identifier = null
                return@hook chain.proceed()
            }
            value = text
            nick = null
            fields = keywordFields.filter { it.get(frag) == text }
        }

        fun searchAs(target: Any, nickToSearch: String?) {
            fields.forEach { it.set(target, nickToSearch ?: "") }
            typeField.set(target, nameType)
            identifier = Identifier(kind, value)
        }

        if (nick != null || kind == "ip") {
            searchAs(frag, nick)
            chain.proceed()
        } else {
            val cached = nicknames[value]
            if (cached != null) {
                searchAs(frag, cached)
                chain.proceed()
            } else {
                val fragRef = WeakReference(frag)
                gallogFetcher.execute {
                    val fetched = gallogNickname(value)
                    mainHandler.post {
                        if (nicknames.size > 2000) nicknames.clear()
                        nicknames[value] = fetched ?: ""
                        val target = fragRef.get() ?: return@post
                        searchAs(target, fetched)
                        resuming = true
                        try {
                            starter.invoke(target, 1, true)
                        } catch (e: Throwable) {
                            log("dcinside: resume search failed", e)
                        } finally {
                            resuming = false
                        }
                    }
                }
                null
            }
        }
    }
}

private fun gallogNickname(id: String): String? = runCatching {
    (URL("https://gallog.dcinside.com/${id.trim('/')}").openConnection() as HttpURLConnection).run {
        connectTimeout = 10_000
        readTimeout = 10_000
        setRequestProperty("User-Agent", "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36")
        try {
            inputStream.bufferedReader().use { it.readText() }
                .let { nickRegex.find(it)?.groupValues?.get(1) }
                ?.let { Html.fromHtml(it, Html.FROM_HTML_MODE_LEGACY).toString().trim() }
                ?.takeIf(String::isNotEmpty)
        } finally {
            disconnect()
        }
    }
}.onFailure { log("dcinside: gallog nickname of $id", it) }.getOrNull()
