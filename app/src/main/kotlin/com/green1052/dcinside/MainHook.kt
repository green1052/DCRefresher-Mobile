package com.green1052.dcinside

import android.app.Application
import android.app.Instrumentation
import android.content.SharedPreferences
import android.widget.Toast
import io.github.libxposed.api.XposedModule
import io.github.libxposed.api.XposedModuleInterface.PackageReadyParam
import java.io.File

const val TARGET_PACKAGE = "com.dcinside.app.android"
const val TARGET_NAME = "디시인사이드"
const val PREFS_KEY = "dcinside"

val allPatches = patchGroups.flatMap { it.patches }
private val allPatchKeys = allPatches.flatMapTo(HashSet()) { it.keys }

fun dexCacheFile(dir: File) = File(dir, "dcrefresher_${PREFS_KEY}_dexkit.properties")

class MainHook : XposedModule() {
    // SharedPreferences는 리스너를 약하게 참조하므로 필드로 유지.
    private var prefsListener: SharedPreferences.OnSharedPreferenceChangeListener? = null
    @Volatile private var settingsChanged = false
    @Volatile private var installFinished = false

    override fun onPackageReady(param: PackageReadyParam) {
        if (!param.isFirstPackage || param.packageName != TARGET_PACKAGE) return
        xposed = this
        classLoader = param.classLoader
        prefs = getRemotePreferences(PREFS_KEY)

        val info = param.applicationInfo
        dataDir = File(info.dataDir)
        hostApk = info.sourceDir
        val main = Application.getProcessName() == TARGET_PACKAGE

        // 설치 중 설정 변경 시 캐시 저장이 끊기지 않도록 설치 후 종료.
        settingsChanged = false
        installFinished = false
        prefsListener = SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
            if (key != null && key !in allPatchKeys) return@OnSharedPreferenceChangeListener
            if (installFinished) endProcess() else settingsChanged = true
        }
        prefs.registerOnSharedPreferenceChangeListener(prefsListener)
        val failed = Dex.use(info.sourceDir, dexCacheFile(dataDir)) {
            allPatches.mapNotNull { patch ->
                runCatching(patch::install).exceptionOrNull()?.let {
                    log("$PREFS_KEY: patch failed: ${patch.key}", it)
                    patch.title
                }
            }
        }
        installFinished = true
        if (settingsChanged) endProcess()
        if (failed.isNotEmpty() && main) {
            Instrumentation::class.java.getMethod("callApplicationOnCreate", Application::class.java).after { chain, r ->
                Toast.makeText(chain.getArg(0) as Application, str(R.string.patch_failed, TAG, failed.joinToString("\n")), Toast.LENGTH_LONG).show()
                r
            }
        }
    }

    private fun endProcess() {
        log("$PREFS_KEY: settings changed, ending ${Application.getProcessName()}")
        android.os.Process.killProcess(android.os.Process.myPid())
    }
}
