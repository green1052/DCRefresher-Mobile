package com.green1052.dcinside

import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.util.TypedValue
import android.view.View
import android.view.ViewGroup
import android.widget.TextView
import android.widget.Toast
import java.lang.reflect.Modifier
import java.net.URLEncoder

private val homeBest = Option("home_best", "추천 게시글", false)
private val homeGalleries = Option("home_galleries", "추천, 신설 갤러리", false)
private val homeCrowd = Option("home_crowd", "실북갤", false)
private val homeRecent = Option("home_recent", "최근 방문 갤러리", false)

/** 글 사이에 끼어든 여백(41, 45), 광고(4), 갤러리 블록(6, 9)은 글이나 갤러리를 숨길 때 같이 뺀다. */
internal fun hiddenHomeTypes(best: Boolean, galleries: Boolean, crowd: Boolean, recent: Boolean): Set<Int> = buildSet {
    if (best || galleries) addAll(listOf(45, 41, 4, 9, 6))
    if (best) addAll(listOf(50, 35, 36, 38, 37, 39, 7))
    // 회색 간격(43은 실북갤과 추천 글 사이, 46은 최근 방문과 실북갤 사이)은 양옆 항목이 사라지면 회색 띠만 남으므로 같이 뺀다.
    if (crowd || best) add(43)
    if (recent || crowd) add(46)
    if (crowd) add(3)
    if (recent) add(2)
}

private val hideHomeSections = Patch(
    key = "hide_home_sections",
    title = "메인 화면 항목 숨기기",
    summary = "메인 화면에서 고른 영역을 숨깁니다.",
    default = false,
    options = listOf(homeBest, homeGalleries, homeCrowd, homeRecent),
) {
    val hidden = hiddenHomeTypes(homeBest.value, homeGalleries.value, homeCrowd.value, homeRecent.value)
    if (hidden.isEmpty()) return@Patch
    val adapter = findMethod("home.adapter") {
        matcher { name("onCreateViewHolder"); usingNumbers(res("layout", "view_recommend_galleries")) }
    }.declaringClass
    val itemType = Dex.cached("home.item_type") {
        methodData(adapter.getDeclaredMethod("getItemViewType", Int::class.javaPrimitiveType)).invokes
            .filter { it.paramCount == 0 && it.returnTypeName == "int" }.map { it.descriptor }.one("home.item_type")
    }.toMethod()
    // 목록을 어댑터에 넘기는 시점에 걸러 남는 여백 없이 영역 단위로 사라지게 한다.
    adapter.declaredMethods.single {
        it.returnType == Void.TYPE && it.parameterTypes.contentEquals(arrayOf(List::class.java))
    }.hook { chain ->
        val list = chain.getArg(0) as? List<*>
        if (list == null) chain.proceed()
        else {
            val kept = list.filterNot { itemType.invoke(it) as Int in hidden }
            if (kept.size == list.size) chain.proceed() else chain.proceedWithArg(0, kept)
        }
    }
}

// 글을 읽을 때 뜨는 추천 갤러리 팝업은 표시 주기가 0이면 건너뛴다.
internal val hideGalleryPickPopup = Patch(
    key = "hide_gallery_pick_popup",
    title = "추천 갤러리 팝업 숨기기",
    summary = "글을 읽을 때 뜨는 추천 갤러리 팝업을 숨깁니다.",
) {
    configMethod(java.lang.Long.TYPE).hook { chain ->
        if (chain.getArg(0) == "galler_pick_show_interval") 0L else chain.proceed()
    }
}

// 앱은 Android 9 미만에서만 GIF를 mp4 주소로 재생한다. 숨겨둔 원격 설정 플래그를 켜 모든 버전에서 적용한다.
internal val gifAsVideo = Patch(
    key = "gif_as_video",
    title = "GIF를 동영상으로 재생",
    summary = "GIF를 이미지 대신 동영상으로 재생합니다.",
    default = false,
) {
    configMethod(java.lang.Boolean.TYPE).hook { chain ->
        if (chain.getArg(0) == "gif_video_enable") true else chain.proceed()
    }
}

private val imageMenuSearch = Option("image_menu_search", "이미지 검색", true)
private val imageSearchEngine = Option("image_search_engine", "이미지 검색 주소", "https://saucenao.com/search.php?url=")
private val imageMenuCopy = Option("image_menu_copy", "이미지 주소 복사", true)

/** 이미지 검색 주소. 본문 이미지(viewimage.php)는 이 형태로 바꿔야 검색 사이트에서 제대로 받는다. 디시 본문 이미지가 아니거나 검색 주소가 비었으면 null. */
internal fun imageSearchUrl(engine: String, src: String): String? {
    if (engine.isBlank() || !src.contains("viewimage.php")) return null
    val image = Uri.parse(src)
    val link = Uri.Builder().scheme(image.scheme).authority("image.dcinside.com").appendPath("dccon.php").encodedQuery(image.encodedQuery).build()
    return engine + URLEncoder.encode(link.toString(), "UTF-8")
}

internal val imageMenuTools = Patch(
    key = "image_menu_tools",
    title = "이미지 메뉴 확장",
    summary = "본문 이미지 길게 누름 메뉴에 이미지 검색, 주소 복사를 추가합니다.",
    default = false,
    options = listOf(imageMenuSearch, imageSearchEngine, imageMenuCopy),
) {
    val search = imageMenuSearch.value
    val copy = imageMenuCopy.value
    if (!search && !copy) return@Patch
    val fragmentClass = findMethod("image_menu.fragment") {
        matcher { name("onCreateView"); usingNumbers(res("layout", "view_setting_image_block")) }
    }.declaringClass
    val lpClass = "androidx.constraintlayout.widget.ConstraintLayout\$LayoutParams".toClass()
    val copyLp = lpClass.getConstructor(ViewGroup.LayoutParams::class.java)
    val lpInts = lpClass.declaredFields.filter { it.type == Int::class.javaPrimitiveType }.onEach { it.isAccessible = true }
    val shared = lpClass.declaredFields.filter { !Modifier.isStatic(it.modifiers) && !it.type.isPrimitive && it.type != String::class.java }
        .onEach { it.isAccessible = true }
    val rowIds = listOf("setting_image_block_show", "setting_image_block_download", "setting_image_block_download_origin", "setting_image_block_manager_wrap")
        .map { res("id", it) }.toSet()
    val getArguments = fragmentClass.getMethod("getArguments").apply { isAccessible = true }
    val dismiss = fragmentClass.getMethod("dismissAllowingStateLoss").apply { isAccessible = true }
    fragmentClass.getDeclaredMethod("onViewCreated", View::class.java, Bundle::class.java).after { chain, _ ->
        val fragment = chain.thisObject!!
        val root = chain.getArg(0) as View
        val args = getArguments.invoke(fragment) as? Bundle
        val wrap = root.findViewById<View>(res("id", "setting_image_block_wrap")) as? ViewGroup
        // 첫 행은 부모 맨 위에도 매여 있어 복사하면 새 행이 맨 위로 붙는다. 위 행에만 매인 둘째 행을 복사한다.
        val template = root.findViewById<View>(res("id", "setting_image_block_download_origin")) as? TextView
        // 이미지 주소는 인자 중 유일한 http 문자열이다.
        val url = args?.keySet()?.firstNotNullOfOrNull { args.getString(it)?.takeIf { s -> s.startsWith("http") } }
        if (wrap == null || template == null || url == null) return@after
        // 라이브러리 필드명은 난독화되므로, 값이 다른 행 id인 정수 필드로 topToBottom을 찾는다.
        fun anchorField(v: View) = v.layoutParams?.let { lp -> lpInts.filter { it.getInt(lp) in rowIds }.singleOrNull() }
        val topToBottom = (listOf(template) + rowIds.mapNotNull { root.findViewById<View>(it) }).firstNotNullOfOrNull(::anchorField)
            ?: return@after
        var anchor = res("id", "setting_image_block_manager_wrap")
        fun add(label: String, onClick: () -> Unit) {
            val row = TextView(root.context).apply {
                id = View.generateViewId()
                text = label
                setTextSize(TypedValue.COMPLEX_UNIT_PX, template.textSize)
                setTextColor(template.currentTextColor)
                typeface = template.typeface
                gravity = template.gravity
                setPadding(template.paddingLeft, template.paddingTop, template.paddingRight, template.paddingBottom)
                background = template.background?.constantState?.newDrawable()?.mutate()
                setOnClickListener { onClick() }
            }
            val lp = copyLp.newInstance(template.layoutParams)
            // 복사 생성자는 풀이 객체까지 템플릿 행과 공유해 두 행이 한 자리에 겹친다. 새 행은 자기 객체를 쓴다.
            for (f in shared) if (f.get(lp) === f.get(template.layoutParams)) f.set(lp, f.type.getDeclaredConstructor().apply { isAccessible = true }.newInstance())
            topToBottom.setInt(lp, anchor)
            wrap.addView(row, lp as ViewGroup.LayoutParams)
            anchor = row.id
        }
        if (search) imageSearchUrl(imageSearchEngine.value, url)?.let { link ->
            add("이미지 검색") {
                runCatching {
                    root.context.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(link)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                }.onFailure { Toast.makeText(root.context, "열 수 있는 브라우저가 없습니다.", Toast.LENGTH_SHORT).show() }
                dismiss.invoke(fragment)
            }
        }
        if (copy) add("이미지 주소 복사") {
            val context = root.context
            (context.getSystemService(Context.CLIPBOARD_SERVICE) as ClipboardManager)
                .setPrimaryClip(ClipData.newPlainText("image", url))
            Toast.makeText(context, "이미지 주소를 복사했습니다.", Toast.LENGTH_SHORT).show()
            dismiss.invoke(fragment)
        }
    }
}

internal val homePatches = listOf(hideHomeSections, hideGalleryPickPopup, gifAsVideo, imageMenuTools)
