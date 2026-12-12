package com.green1052.dcinside

import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method

private val hostRes by lazy {
    val am = android.content.res.AssetManager::class.java.getDeclaredConstructor().newInstance()
    android.content.res.AssetManager::class.java.getDeclaredMethod("addAssetPath", String::class.java)
        .apply { isAccessible = true }.invoke(am, hostApk)
    @Suppress("DEPRECATION") android.content.res.Resources(am, null, null)
}

internal fun res(type: String, name: String) = hostRes.getIdentifier(name, type, TARGET_PACKAGE)
    .also { check(it != 0) { "no $type resource named $name" } }

internal fun serializedGetters(cls: Class<*>, name: String): List<Method> =
    cachedLines("getters.${cls.name}.$name") {
        val field = cls.declaredFields.first { f ->
            f.declaredAnnotations.any { a -> runCatching { a.annotationClass.java.getMethod("value").invoke(a) == name }.getOrDefault(false) }
        }
        getFieldData(field)!!.readers
            .filter { it.className == cls.name && it.paramCount == 0 && it.opCodes.size == 2 }
            .map { it.descriptor }
    }.map { it.toMethod() }.ifEmpty { error("no getter for \"$name\" in $cls") }

private val disableUpdatePopup = Patch(
    key = "disable_update_popup",
    title = "업데이트 팝업 숨기기",
    summary = "앱 업데이트 팝업을 숨깁니다.",
) {
    findMethod("update.is_newer") {
        matcher {
            returnType("boolean")
            paramTypes("java.lang.String")
            usingStrings(listOf("\\."), StringMatchType.Equals)
            addInvoke("Ljava/lang/System;->currentTimeMillis()J")
        }
    }.replace(false)
}

val patchGroups = listOf(
    PatchGroup("광고", adPatches),
    PatchGroup("추적 차단", trackingPatches),
    PatchGroup(
        "기능",
        listOf(showIdentifier, showIpInfo, autoContinueSearch, searchByIdentifier, hideOfficialNotices, hidePageIndicators, disableUpdatePopup) + mediaPatches,
    ),
)
