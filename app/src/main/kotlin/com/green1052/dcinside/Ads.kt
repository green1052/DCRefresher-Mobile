package com.green1052.dcinside

import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.LinearLayout
import org.luckypray.dexkit.query.enums.StringMatchType
import java.lang.reflect.Method
import java.lang.reflect.Modifier

// View.setTag 키는 상위 바이트가 2 이상이어야 하며 앱 리소스(0x7f)와 겹치지 않는 값 사용.
private const val TAG_COLLAPSED = 0x5dc00001
private var collapseHookInstalled = false

private fun installCollapseHook() {
    if (collapseHookInstalled) return
    collapseHookInstalled = true
    val int = Int::class.javaPrimitiveType
    listOf(LinearLayout::class.java, FrameLayout::class.java).forEach { c ->
        c.getDeclaredMethod("onMeasure", int, int).hook { chain ->
            val view = chain.thisObject as View
            if (view.getTag(TAG_COLLAPSED) != null) view.collapse() else chain.proceed()
        }
    }
}

private fun configClass() = findMethod("config.class") {
    matcher {
        returnType("java.util.List")
        paramCount(0)
        usingStrings(listOf("warning_adult_config"), StringMatchType.Equals)
    }
}.declaringClass

private fun configMethod(returnType: Class<*>): Method = configClass().declaredMethods.single {
    Modifier.isStatic(it.modifiers) && it.returnType == returnType &&
        it.parameterTypes.contentEquals(arrayOf(String::class.java))
}

@Volatile private var configFalseKeys = emptySet<String>()
private var configBoolHooked = false

private fun configFalse(vararg keys: String) {
    val getter = configMethod(Boolean::class.javaPrimitiveType!!)
    configFalseKeys = configFalseKeys + keys
    if (configBoolHooked) return
    configBoolHooked = true
    getter.hook { chain ->
        if (chain.getArg(0) in configFalseKeys) false else chain.proceed()
    }
}

private val blockAds = Patch(
    key = "block_ads",
    title = "광고 차단",
    summary = "배너 및 네이티브 광고를 차단합니다.",
) {
    findMethods("ad.renderer") {
        matcher {
            paramTypes("android.view.ViewGroup", "java.util.List", null, null)
            returnType("java.util.ArrayList")
        }
    }.filterNot { Modifier.isAbstract(it.modifiers) }.forEach {
        it.hook { chain ->
            (chain.getArg(0) as? View)?.let { c ->
                c.setTag(TAG_COLLAPSED, true)
                c.visibility = View.GONE
            }
            ArrayList<Any?>()
        }
    }
    installCollapseHook()

    configMethod(List::class.java).hook { chain ->
        val key = chain.getArg(0) as? String
        if (key != null && (key.startsWith("onestore_ad_") || key.startsWith("ad_naver_"))) ArrayList<Any?>()
        else chain.proceed()
    }

    "com.kakao.adfit.ads.ba.BannerAdView".toClass().getMethod("loadAd").replace(null)
    configFalse("onestore_read_like_bottom_ad_enable", "onestore_adrop_enable")

    val postList = res("layout", "fragment_post_list")
    val quickAdIds = intArrayOf(res("id", "list_quick_ad_wrap"), res("id", "list_quick_ad_wrap_divider"))
    LayoutInflater::class.java
        .getMethod("inflate", Int::class.javaPrimitiveType, ViewGroup::class.java, Boolean::class.javaPrimitiveType)
        .after { chain, root ->
            if (chain.getArg(0) == postList && root is View) {
                for (id in quickAdIds) root.findViewById<View>(id)?.visibility = View.GONE
            }
            root
        }
}

private val hideAdViews = Patch(
    key = "hide_ad_views",
    title = "본문 광고 영역 숨기기",
    summary = "본문과 댓글의 빈 광고 영역을 숨깁니다.",
) {
    val types = listOf(
        "PostReadImageAdView", "PostReadCommentBottomAdView",
        "PostReadCommentCenterAdView", "PostReadCommentTopAdView",
    ).map { "com.dcinside.app.view.$it".toClass() }.toTypedArray()
    val isAd = { v: Any? -> types.any { it.isInstance(v) } }
    types.flatMap { it.declaredConstructors.asList() }.hookAll { chain ->
        chain.proceed().also {
            (chain.thisObject as View).apply {
                setTag(TAG_COLLAPSED, true)
                visibility = View.GONE
            }
        }
    }
    View::class.java.getMethod("setVisibility", Int::class.javaPrimitiveType).hook { chain ->
        if (isAd(chain.thisObject)) chain.proceedWithArg(0, View.GONE) else chain.proceed()
    }
    installCollapseHook()
}

private val blockAdHosts = Patch(
    key = "block_ad_hosts",
    title = "광고 서버 차단",
    summary = "광고 SDK 서버 접속을 차단합니다.",
) {
    blockHosts(
        listOf(
            "doubleclick.net", "googlesyndication.com", "googleadservices.com", "mobileads.google.com",
            "applovin.com", "applvn.com", "moloco.com", "adsmoloco.com",
            "ad.daum.net", "ds.kakao.com", "cauly.co.kr", "fsnsys.com", "admixer.co.kr", "adpies.com",
            "adrop.io", "veta.naver.com", "ad.dcinside.com",
        )
    )
    blockWebViewHosts()
}

private val blockTrackingHosts = Patch(
    key = "block_tracking_hosts",
    title = "추적 서버 차단",
    summary = "분석·추적 서버 접속을 차단합니다.",
) {
    blockHosts(
        listOf(
            "app-measurement.com", "google-analytics.com", "firebase-settings.crashlytics.com",
            "crashlyticsreports-pa.googleapis.com", "firebaselogging-pa.googleapis.com",
            "wcs.naver.net", "nelo2-col.navercorp.com", "aem-kakao-collector.onkakao.net",
        )
    )
    blockWebViewHosts()
}

private val disableFirebaseAnalytics = Patch(
    key = "disable_firebase_analytics",
    title = "Firebase Analytics 끄기",
    summary = "이벤트 수집을 끕니다.",
) {
    "com.google.firebase.analytics.FirebaseAnalytics".toClass().declaredMethods.filter {
        !Modifier.isStatic(it.modifiers) && it.returnType == Void.TYPE &&
            it.parameterTypes.contentEquals(arrayOf(String::class.java, String::class.java))
    }.forEach { it.replace(null) }
    // 3 = 비활성 상태
    findMethod("firebase.analyticsStatus") {
        matcher {
            returnType("int")
            paramCount(0)
            usingStrings(listOf("firebase_analytics_collection_enabled"), StringMatchType.Equals)
        }
    }.replace(3)
}

private val disableCrashReports = Patch(
    key = "disable_crash_reports",
    title = "오류 보고 끄기",
    summary = "Crashlytics와 앱 오류 전송을 끕니다.",
) {
    findMethod("crashlytics.collection_enabled") {
        matcher {
            declaredClass { addMethod { usingStrings(listOf("Crashlytics automatic data collection"), StringMatchType.StartsWith) } }
            modifiers(Modifier.PUBLIC)
            returnType("boolean")
            paramCount(0)
        }
    }.replace(false)
    configFalse("report_crash_on_list", "report_crash_on_read", "report_crash_on_web")
}

private val disablePerformance = Patch(
    key = "disable_performance_monitoring",
    title = "성능 측정 끄기",
    summary = "Firebase 성능 수집을 끕니다.",
) {
    configFalse("performance_enable")
}

internal val adPatches = listOf(blockAds, hideAdViews, blockAdHosts)
internal val trackingPatches = listOf(blockTrackingHosts, disableFirebaseAnalytics, disableCrashReports, disablePerformance)
