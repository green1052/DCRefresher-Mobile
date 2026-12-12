package com.green1052.dcinside

import android.view.View
import java.lang.reflect.Method

private fun galleryListHandler() = findMethod("notice.gallery_handler") {
    matcher {
        returnType("void")
        paramTypes(null, "int", null)
        addInvoke {
            declaredClass(listResponse().name)
            returnType("java.util.List")
            paramCount(0)
        }
    }
}

private fun galleryPosts(handler: Method) = serializedGetters(handler.parameterTypes[0], "gall_list").first()

internal val hideOfficialNotices = Patch(
    key = "hide_official_notices",
    title = "운영자 공지 숨기기",
    summary = "갤러리 운영자 공지를 숨깁니다.",
    default = false,
) {
    val postItem = "com.dcinside.app.response.PostItem".toClass()
    val name = serializedGetters(postItem, "name").first()
    fun official(post: Any?) = postItem.isInstance(post) && name.invoke(post) == "운영자"

    val handler = galleryListHandler()
    val posts = galleryPosts(handler)
    handler.before { chain ->
        if ((chain.getArg(2) as? Enum<*>)?.name == "NOTICE") {
            @Suppress("UNCHECKED_CAST")
            try { (posts.invoke(chain.getArg(0)) as? MutableList<Any?>)?.removeAll { official(it) } } catch (_: Exception) {}
        }
    }
}

internal val hidePageIndicators = Patch(
    key = "hide_page_indicators",
    title = "페이지 구분 숨기기",
    summary = "목록의 'Page N' 표시를 숨깁니다.",
    default = false,
) {
    val id = res("string", "post_section_text")
    val text = res("id", "post_list_item_page_text")
    val holder = "androidx.recyclerview.widget.RecyclerView".toClass()
        .getMethod("findContainingViewHolder", View::class.java).returnType
    findMethods("page_indicator.binders") { matcher { usingNumbers(id) } }
        .ifEmpty { error("page_indicator.binders: no match") }
        .hookAll { chain ->
            chain.proceed().also {
                chain.args.firstOrNull { holder.isInstance(it) }?.let { itemView(it).findViewById<View>(text)?.visibility = View.GONE }
            }
        }
}
