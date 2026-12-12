package com.green1052.dcinside

import android.app.Application
import android.content.SharedPreferences
import android.content.res.Resources
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.view.View
import androidx.annotation.StringRes
import io.github.libxposed.api.XposedInterface
import io.github.libxposed.api.XposedInterface.Chain
import io.github.libxposed.api.XposedInterface.ExceptionMode
import java.io.File
import java.lang.reflect.Executable
import java.lang.reflect.Field

const val TAG = "DCRefresher"

lateinit var xposed: XposedInterface
lateinit var classLoader: ClassLoader
lateinit var prefs: SharedPreferences
lateinit var dataDir: File
lateinit var hostApk: String

private val currentApplication by lazy { Class.forName("android.app.ActivityThread").getMethod("currentApplication") }

val appOrNull: Application? get() = runCatching { currentApplication.invoke(null) as Application? }.getOrNull()
val app: Application get() = appOrNull ?: error("the host Application is not created yet")

val moduleRes: Resources by lazy {
    if (::xposed.isInitialized) app.packageManager.getResourcesForApplication(xposed.moduleApplicationInfo) else app.resources
}

fun str(@StringRes id: Int, vararg args: Any?): String = moduleRes.getString(id, *args)

fun log(msg: String, t: Throwable? = null) {
    if (::xposed.isInitialized) xposed.log(Log.INFO, TAG, msg, t) else Log.i(TAG, msg, t)
}

class Option<T : Any>(val key: String, val title: String, val default: T) {
    @Suppress("UNCHECKED_CAST")
    val value: T
        get() = when (default) {
            is Boolean -> prefs.getBoolean(key, default)
            is String -> prefs.getString(key, default)
            else -> error("unsupported option type")
        } as T
}

class Patch(
    val key: String,
    val title: String,
    val summary: String = "",
    val default: Boolean = true,
    val options: List<Option<*>> = emptyList(),
    val apply: () -> Unit,
) {
    val enabled get() = prefs.getBoolean(key, default)
    val keys get() = listOf(key) + options.map { it.key }

    fun install() {
        if (enabled) apply()
    }
}

class PatchGroup(val title: String, val patches: List<Patch>)

fun Executable.hook(mode: ExceptionMode = ExceptionMode.DEFAULT, hooker: (Chain) -> Any?): XposedInterface.HookHandle =
    xposed.hook(this).setExceptionMode(mode).intercept { hooker(it) }

fun Executable.before(f: (Chain) -> Unit) = hook { f(it); it.proceed() }

fun Executable.after(f: (Chain, Any?) -> Any?) = hook { f(it, it.proceed()) }

fun Executable.replace(value: Any?) = hook { value }

fun Iterable<Executable>.hookAll(mode: ExceptionMode = ExceptionMode.DEFAULT, hooker: (Chain) -> Any?) =
    forEach { it.hook(mode, hooker) }

fun Chain.proceedWithArg(index: Int, value: Any?): Any? =
    proceed(args.toTypedArray().also { it[index] = value })

fun String.toClass(): Class<*> = classLoader.loadClass(this)

val mainHandler by lazy { Handler(Looper.getMainLooper()) }

/** ART 인라인으로 callee 훅이 생략되지 않도록 [m]을 디옵티마이즈. */
fun deoptimize(m: Executable) {
    runCatching { xposed.deoptimize(m) }.onFailure { log("deoptimize $m failed", it) }
}

/** 실행 중 [local]에 receiver(static이면 true)를 바인딩. */
@Suppress("UNCHECKED_CAST")
fun <T> Executable.scope(local: ThreadLocal<T>) = hook { chain ->
    val prev = local.get()
    local.set((chain.thisObject ?: true) as T)
    try {
        chain.proceed()
    } finally {
        local.set(prev)
    }
}

@Volatile private var itemViewField: Field? = null

fun itemView(holder: Any): View {
    val f = itemViewField ?: generateSequence<Class<*>>(holder.javaClass) { it.superclass }
        .takeWhile { it != Any::class.java }
        .last()
        .declaredFields.first { it.type == View::class.java }
        .apply { isAccessible = true }
        .also { itemViewField = it }
    return f.get(holder) as View
}

private val setMeasuredDimension by lazy {
    View::class.java.getDeclaredMethod("setMeasuredDimension", Int::class.java, Int::class.java).apply { isAccessible = true }
}

/** RecyclerView는 GONE 항목도 측정 크기로 배치하므로 0x0으로 접음. */
fun View.collapse() {
    setMeasuredDimension.invoke(this, 0, 0)
}
