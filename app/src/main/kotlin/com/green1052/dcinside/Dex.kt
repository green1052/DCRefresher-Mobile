package com.green1052.dcinside

import org.luckypray.dexkit.DexKitBridge
import org.luckypray.dexkit.query.FindClass
import org.luckypray.dexkit.query.FindMethod
import org.luckypray.dexkit.result.MethodData
import org.luckypray.dexkit.wrap.DexMethod
import java.io.File
import java.lang.reflect.Executable
import java.lang.reflect.Method
import java.lang.reflect.Modifier
import java.util.Properties

object Dex {
    private var bridge: DexKitBridge? = null
    private lateinit var apkPath: String
    private lateinit var cacheFile: File
    private val cache = Properties()
    private var dirty = false

    var opened = false
        private set

    private val kit: DexKitBridge
        get() = bridge ?: run {
            System.loadLibrary("dexkit")
            opened = true
            DexKitBridge.create(apkPath).also { bridge = it }
        }

    fun <T> use(apk: String, cachePath: File, block: () -> T): T {
        apkPath = apk
        cacheFile = cachePath
        cache.clear()
        dirty = false
        opened = false
        val id = File(apk).let { "${it.path}-${it.length()}-${it.lastModified()}" } +
            "-${File(xposed.moduleApplicationInfo.sourceDir).lastModified()}"
        try { cacheFile.inputStream().use(cache::load) } catch (_: Exception) {}
        if (cache.getProperty("#id") != id) {
            cache.clear()
            cache.setProperty("#id", id)
            dirty = true
        }
        try {
            return block()
        } finally {
            bridge?.close()
            bridge = null
            if (dirty) {
                val tmp = File(cacheFile.path + ".${android.os.Process.myPid()}")
                runCatching {
                    tmp.outputStream().use { cache.store(it, null) }
                    check(tmp.renameTo(cacheFile)) { "rename failed" }
                }.onFailure {
                    tmp.delete()
                    log("DexKit cache not saved: $cacheFile", it)
                }
            }
        }
    }

    /** 조회 결과를 [key]로 캐시; 실패도 "!key"로 캐시해 재스캔을 막음. */
    fun cached(key: String, compute: DexKitBridge.() -> String): String {
        cache.getProperty(key)?.let { return it }
        cache.getProperty("!$key")?.let { error("$key: $it (cached)") }
        val k = kit
        val value = try {
            k.compute()
        } catch (e: Exception) {
            cache.setProperty("!$key", e.toString())
            dirty = true
            throw e
        }
        cache.setProperty(key, value)
        dirty = true
        return value
    }
}

fun DexKitBridge.methodData(m: Method): MethodData = getMethodData(m) ?: error("no method data: $m")

fun <T> List<T>.one(key: String): T =
    singleOrNull() ?: error("$key: expected 1 match, found $size ${take(4)}")

fun String.toMethod(): Method = DexMethod(this).getMethodInstance(classLoader).apply { isAccessible = true }

fun String.toExecutable(): Executable = DexMethod(this).run {
    if (isConstructor) getConstructorInstance(classLoader) else getMethodInstance(classLoader)
}.apply { isAccessible = true }

fun findMethod(key: String, query: FindMethod.() -> Unit): Method =
    Dex.cached(key) { findMethod(query).one(key).descriptor }.toMethod()

fun cachedLines(key: String, compute: DexKitBridge.() -> List<String>): List<String> =
    Dex.cached(key) { compute().joinToString("\n") }.lines().filter(String::isNotEmpty)

fun findMethods(key: String, query: FindMethod.() -> Unit): List<Method> =
    cachedLines(key) {
        findMethod(query).filterNot { Modifier.isAbstract(it.modifiers) }.map { it.descriptor }
    }.map { it.toMethod() }

fun findClasses(key: String, query: FindClass.() -> Unit): List<Class<*>> =
    cachedLines(key) { findClass(query).map { it.name } }.map { it.toClass() }

fun findClass(key: String, query: FindClass.() -> Unit): Class<*> = findClasses(key, query).one(key)
