package com.green1052.dcinside

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.res.AssetManager
import android.content.res.Resources
import android.os.Bundle
import android.util.AttributeSet
import android.view.ContextThemeWrapper
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.TextView
import androidx.core.content.edit
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import dalvik.system.DexClassLoader
import io.github.libxposed.api.XposedInterface
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.lang.reflect.Executable
import java.lang.reflect.Proxy

/** 이미지 메뉴 확장이 호스트 레이아웃에 행을 겹치지 않게 붙이는지. 호스트 APK가 cache/dcinside.apk에 있어야 한다. */
@RunWith(AndroidJUnit4::class)
class ImageMenuTest {
    @Test
    fun addedRowsStackBelowOriginalRows() {
        val ctx = InstrumentationRegistry.getInstrumentation().targetContext
        val apk = File(ctx.cacheDir, "$PREFS_KEY.apk")
        assertTrue("cache/dcinside.apk not found", apk.exists())
        val host = DexClassLoader(apk.path, ctx.codeCacheDir.path, null, ClassLoader.getSystemClassLoader().parent)
        classLoader = host
        hostApk = apk.path
        dataDir = ctx.cacheDir
        prefs = ctx.getSharedPreferences("verify_$PREFS_KEY", 0).apply { edit(commit = true) { putBoolean(imageMenuTools.key, true) } }
        val hooks = ArrayList<Pair<Executable, XposedInterface.Hooker>>()
        xposed = fakeXposed(ctx.applicationInfo, hooks)

        val assets = AssetManager::class.java.getDeclaredConstructor().newInstance()
        AssetManager::class.java.getDeclaredMethod("addAssetPath", String::class.java).apply { isAccessible = true }.invoke(assets, apk.path)
        @Suppress("DEPRECATION") val hostResources = Resources(assets, null, null)
        val theme = hostResources.newTheme().apply { applyStyle(hostResources.getIdentifier("AppTheme.Color0", "style", TARGET_PACKAGE), true) }
        val hostContext = object : ContextThemeWrapper(ctx, 0) {
            override fun getResources() = hostResources
            override fun getTheme(): Resources.Theme = theme
            override fun getClassLoader(): ClassLoader = host
        }
        // 프레임워크 클래스는 이름으로 찾을 수 없어 리터럴로 만들고, 나머지는 호스트 클래스 로더로 만든다.
        val inflater = object : LayoutInflater(hostContext) {
            override fun onCreateView(name: String, attrs: AttributeSet): View? = runCatching {
                val cls = when (name) {
                    "TextView" -> TextView::class.java
                    "View" -> View::class.java
                    "FrameLayout" -> FrameLayout::class.java
                    else -> host.loadClass(name)
                }
                cls.getConstructor(Context::class.java, AttributeSet::class.java).newInstance(hostContext, attrs) as View
            }.getOrNull()
            override fun cloneInContext(newContext: Context): LayoutInflater = this
        }
        // 옵션 값은 패치 설치 때 읽으므로 설정을 바꾼 뒤 다시 설치한다.
        fun menu(copy: Boolean, url: String = "https://dcimg5.dcinside.co.kr/viewimage.php?no=abc&capture=.jpg"): List<View> {
            prefs.edit(commit = true) { putBoolean("image_menu_copy", copy) }
            hooks.clear()
            Dex.use(apk.path, dexCacheFile(ctx.cacheDir)) { imageMenuTools.install() }
            val root = inflater.inflate(res("layout", "view_setting_image_block"), null) as ViewGroup
            val (method, hooker) = hooks.single()
            val fragment = method.declaringClass.getDeclaredConstructor().apply { isAccessible = true }.newInstance()
            method.declaringClass.getMethod("setArguments", Bundle::class.java)
                .invoke(fragment, Bundle().apply { putString("url", url) })
            val chain = Proxy.newProxyInstance(XposedInterface.Chain::class.java.classLoader, arrayOf(XposedInterface.Chain::class.java)) { _, m, _ ->
                when (m.name) { "getThisObject" -> fragment; "getArg" -> root; else -> null }
            } as XposedInterface.Chain
            hooker.intercept(chain)

            root.measure(
                View.MeasureSpec.makeMeasureSpec(1080, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED),
            )
            root.layout(0, 0, 1080, root.measuredHeight)
            val wrap = root.findViewById<View>(res("id", "setting_image_block_wrap")) as ViewGroup
            return (0 until wrap.childCount).map { wrap.getChildAt(it) }
        }

        val rows = menu(copy = true)
        fun label(v: View) = "${(v as? TextView)?.text ?: v.javaClass.simpleName} ${v.left}..${v.right} x ${v.top}..${v.bottom}"
        assertEquals(listOf("이미지 검색", "이미지 주소 복사"), rows.takeLast(2).map { (it as TextView).text.toString() })
        rows.zipWithNext().forEach { (a, b) -> assertTrue("overlapping rows: ${label(a)} / ${label(b)}", a.height > 0 && b.top >= a.bottom) }
        // 주소 복사를 끄면 검색 행만 붙는다.
        val searchOnly = menu(copy = false)
        assertEquals("이미지 검색", (searchOnly.last() as TextView).text.toString())
        // 본문 이미지가 아니면 검색할 수 없어 검색 행을 붙이지 않는다.
        assertEquals(searchOnly.size - 1, menu(copy = false, url = "https://example.com/a.jpg").size)
    }

    private fun fakeXposed(module: ApplicationInfo, hooks: MutableList<Pair<Executable, XposedInterface.Hooker>>): XposedInterface {
        fun <T> proxy(type: Class<T>, handler: (String, Array<Any?>) -> Any?): T =
            type.cast(Proxy.newProxyInstance(type.classLoader, arrayOf(type)) { _, m, a -> handler(m.name, a ?: emptyArray()) })!!
        var target: Executable? = null
        lateinit var builder: XposedInterface.HookBuilder
        builder = proxy(XposedInterface.HookBuilder::class.java) { name, args ->
            if (name != "intercept") builder else {
                hooks += target!! to (args[0] as XposedInterface.Hooker)
                proxy(XposedInterface.HookHandle::class.java) { _, _ -> null }
            }
        }
        return proxy(XposedInterface::class.java) { name, args ->
            when (name) {
                "hook" -> builder.also { target = args[0] as Executable }
                "getModuleApplicationInfo" -> module
                "deoptimize", "log" -> null
                else -> error("unexpected XposedInterface.$name")
            }
        }
    }
}
