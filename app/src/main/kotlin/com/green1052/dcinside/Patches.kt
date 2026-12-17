package com.green1052.dcinside

import org.luckypray.dexkit.query.enums.StringMatchType
import org.luckypray.dexkit.query.matchers.FieldMatcher
import java.lang.reflect.Method

private val hostRes by lazy {
    val am = android.content.res.AssetManager::class.java.getDeclaredConstructor().newInstance()
    android.content.res.AssetManager::class.java.getDeclaredMethod("addAssetPath", String::class.java)
        .apply { isAccessible = true }.invoke(am, hostApk)
    @Suppress("DEPRECATION") android.content.res.Resources(am, null, null)
}

internal fun res(type: String, name: String) = hostRes.getIdentifier(name, type, TARGET_PACKAGE)
    .also { check(it != 0) { "no $type resource named $name" } }

// 앱 모델의 직렬화 이름 애너테이션은 난독화되어 있으니 형태(value 원소)로만 맞춘다.
private fun FieldMatcher.serialized(value: String) {
    addAnnotation { addElement { name("value"); stringValue(value, StringMatchType.Equals) } }
}

internal fun serializedGetters(cls: Class<*>, name: String): List<Method> =
    cachedLines("getters.${cls.name}.$name") {
        findField { matcher { declaredClass(cls.name); serialized(name) } }.flatMap { f ->
            f.readers.filter { it.className == cls.name && it.paramCount == 0 && it.opCodes.size == 2 }.map { it.descriptor }
        }
    }.map { it.toMethod() }.ifEmpty { error("no getter for \"$name\" in $cls") }

/** 직렬화 필드명 조합으로 모델 클래스를 찾는다. 클래스명은 버전마다 바뀔 수 있다. */
internal fun model(key: String, vararg fields: String): Class<*> =
    findClass(key) { matcher { fields.forEach { field -> addField { serialized(field) } } } }

internal fun postInfo() = model("model.post_info", "galltitle", "user_id")

internal fun postItem() = model("model.post_item", "gall_name", "headnum", "user_id")

/**
 * 생성자 본문에서 [type]/[name] 리소스를 쓰는 XML 뷰 클래스.
 * XML 전용 (Context, AttributeSet[, int]) 생성자만 보므로 같은 리소스를 코드로 부풀리는 1인자 컨테이너는 제외된다.
 */
internal fun inflatedViews(key: String, type: String, name: String): List<Class<*>> = findClasses(key) {
    matcher { addMethod { name("<init>"); paramCount(2, 3); usingNumbers(res(type, name)) } }
}

internal fun inflatedView(key: String, type: String, name: String): Class<*> = inflatedViews(key, type, name).one(key)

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

// 갤러리, 글쓰기 경고 목록은 모두 원격 설정의 warning_* 키로 읽고 빈 값이면 팝업을 띄우지 않는다.
internal val hideWarningPopups = Patch(
    key = "hide_warning_popups",
    title = "경고 팝업 숨기기",
    summary = "갤러리, 글쓰기 경고 팝업을 숨깁니다.",
    default = false,
) {
    configMethod(String::class.java).hook { chain ->
        if ((chain.getArg(0) as? String)?.startsWith("warning_") == true) "" else chain.proceed()
    }
}

val patchGroups = listOf(
    PatchGroup("광고", adPatches),
    PatchGroup("추적 차단", trackingPatches),
    PatchGroup(
        "기능",
        listOf(showIdentifier, showIpInfo, filterContent, autoContinueSearch, searchByIdentifier, hideOfficialNotices, hidePageIndicators, hideWarningPopups, disableUpdatePopup) +
            mediaPatches + readPatches + homePatches,
    ),
)
