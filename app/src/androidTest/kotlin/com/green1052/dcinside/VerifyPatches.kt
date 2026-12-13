package com.green1052.dcinside

import android.content.pm.ApplicationInfo
import android.util.Log
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dalvik.system.DexClassLoader
import io.github.libxposed.api.XposedInterface
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.reflect.Executable
import java.lang.reflect.Modifier
import java.lang.reflect.Proxy

/** cache/dcinside.apk 대상으로 모든 패치의 콜드/웜 해석을 검증. */
@RunWith(AndroidJUnit4::class)
class VerifyPatches {
    @Test
    fun allPatchesResolve() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val hooks = ArrayList<Executable>()
        xposed = fakeXposed(ctx.applicationInfo, hooks)
        dataDir = ctx.cacheDir

        val failures = ArrayList<String>()
        val apk = File(ctx.cacheDir, "$PREFS_KEY.apk").apply { setReadOnly() }
        assertTrue("cache/dcinside.apk not found", apk.exists())
        classLoader = DexClassLoader(apk.path, ctx.codeCacheDir.path, null, ClassLoader.getSystemClassLoader().parent)
        prefs = ctx.getSharedPreferences("verify_$PREFS_KEY", 0).apply {
            edit(commit = true) {
                clear()
                allPatches.forEach { p ->
                    putBoolean(p.key, true)
                    p.options.forEach { if (it.default is Boolean) putBoolean(it.key, true) }
                }
                putString("filter_rules", "id:x\nip:1.2 유동\ndccon:1\n키워드")
            }
        }
        hostApk = apk.path
        val cache = dexCacheFile(ctx.cacheDir).apply { delete() }

        for (run in listOf("cold", "warm")) {
            var failed = 0
            Dex.use(apk.path, cache) {
                for (patch in allPatches) {
                    val before = hooks.size
                    val error = runCatching(patch::install).exceptionOrNull()
                    val line = "$PREFS_KEY.${patch.key} ($run): ${if (error == null) "OK, ${hooks.size - before} hooks" else "FAIL $error"}"
                    Log.i(TAG, line)
                    if (error != null) {
                        Log.w(TAG, patch.key, error)
                        failures += line
                        failed++
                    }
                }
            }
            if (run == "warm" && Dex.opened) failures += "$PREFS_KEY (warm): DexKit opened, cache incomplete"
            Log.i(TAG, "$PREFS_KEY ($run): ${allPatches.size - failed}/${allPatches.size} patches resolved")
        }
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
    }

    private fun fakeXposed(module: ApplicationInfo, hooks: MutableList<Executable>): XposedInterface {
        fun <T> proxy(type: Class<T>, handler: (String, Array<Any?>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, a -> handler(m.name, a ?: emptyArray()) })!!

        fun builder(target: Executable?): XposedInterface.HookBuilder {
            lateinit var self: XposedInterface.HookBuilder
            self = proxy(XposedInterface.HookBuilder::class.java) { name, _ ->
                when (name) {
                    "intercept" -> {
                        if (target != null) {
                            require(!Modifier.isAbstract(target.modifiers)) { "hooking abstract method $target" }
                            hooks += target
                        }
                        proxy(XposedInterface.HookHandle::class.java) { method, _ -> if (method == "getExecutable") target else null }
                    }
                    else -> self
                }
            }
            return self
        }

        return proxy(XposedInterface::class.java) { name, args ->
            when (name) {
                "hook" -> builder(args[0] as Executable)
                "hookClassInitializer" -> builder(null)
                "deoptimize" -> true
                "getModuleApplicationInfo" -> module
                "log" -> Log.i(TAG, args[2].toString(), args.getOrNull(3) as Throwable?).let { null }
                "getApiVersion" -> 102
                else -> error("unexpected XposedInterface.$name")
            }
        }
    }

    companion object {
        const val TAG = "DCVerify"
    }
}
