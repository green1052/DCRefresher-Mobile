package com.green1052.dcinside

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.media.ExifInterface
import android.os.Build
import org.luckypray.dexkit.query.enums.StringMatchType
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.RandomAccessFile
import java.lang.reflect.Modifier
import java.util.UUID

private val readBody = ThreadLocal<Any?>()

private val gifControls = Option("post_media_gif_controls", "움짤 재생 컨트롤 표시", true)
private val allowDownload = Option("post_media_allow_download", "동영상 다운로드 허용", true)

private val postMedia = Patch(
    key = "post_media",
    title = "움짤, 동영상 제어",
    summary = "움짤 재생 제어와 동영상 저장을 허용합니다.",
    options = listOf(gifControls, allowDownload),
) {
    val gif = gifControls.value
    val download = allowDownload.value
    if (!gif && !download) return@Patch
    val builder = findMethod("media.read_builder") {
        matcher {
            paramTypes(null, "com.dcinside.app.model.PostInfo")
            usingStrings(listOf("inactive activity"), StringMatchType.Equals)
        }
    }
    val soup = Dex.cached("media.soup") {
        methodData(builder).invokes.filter {
            it.paramTypeNames == listOf("java.lang.String") && it.returnTypeName.startsWith("org.jsoup.")
        }.map { it.descriptor }.distinct().one("media.soup")
    }.toMethod()
    builder.scope(readBody)
    deoptimize(builder)
    soup.hook { chain ->
        val html = chain.getArg(0) as? String
        if (readBody.get() == null || html == null) chain.proceed()
        else chain.proceedWithArg(0, postMediaHtml(html, gif, download))
    }
}

private val imgTag = Regex("<img\\b[^>]*>", RegexOption.IGNORE_CASE)
private val attrMp4 = Regex("""\sdata-mp4\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
private val attrClass = Regex("""\sclass\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
private val attrSrc = Regex("""\ssrc\s*=\s*"([^"]*)"""", RegexOption.IGNORE_CASE)
private val noDownload = Regex("""(controlslist\s*=\s*"[^"]*?)\s*\bnodownload\b""", RegexOption.IGNORE_CASE)
private val playerNoCopy = Regex("""(app\.dcinside\.com/movie/player[^"']*?[?&;]is_copy=)0""")

internal fun postMediaHtml(html: String, gif: Boolean, download: Boolean): String {
    var out = html
    if (gif && out.contains("data-mp4", ignoreCase = true)) {
        out = imgTag.replace(out) { m ->
            val tag = m.value
            val mp4 = attrMp4.find(tag)?.groupValues?.get(1)
            if (mp4.isNullOrEmpty()) return@replace tag
            if (attrClass.find(tag)?.groupValues?.get(1)?.split(' ')?.contains("gif") != true) tag
            else """<video controls playsinline autoplay muted loop poster="${attrSrc.find(tag)?.groupValues?.get(1).orEmpty()}" src="$mp4"></video>"""
        }
    }
    if (download) {
        if (out.contains("nodownload", ignoreCase = true)) out = noDownload.replace(out, "$1")
        if ("is_copy=0" in out) out = playerNoCopy.replace(out) { it.groupValues[1] + "1" }
    }
    return out
}

internal val uploadWebp = Option("clean_uploads_webp", "정지 사진 WebP 변환", false)
internal val uploadWebpQuality = Option("clean_uploads_webp_quality", "WebP 품질 (10~100)", "80")

private val uploadExtension = ThreadLocal<String?>()

private val cleanUploads = Patch(
    key = "clean_uploads",
    title = "업로드 파일 정리",
    summary = "파일명 무작위화 및 메타데이터를 제거합니다.",
    options = listOf(uploadWebp, uploadWebpQuality),
) {
    val webpQuality = webpQuality()
    findMethod("upload.file_part") {
        matcher {
            paramTypes(null, "java.lang.String", "java.lang.String", "okhttp3.RequestBody")
            usingStrings(listOf("UTF-8"), StringMatchType.Equals)
        }
    }.hook { chain ->
        val carried = uploadExtension.get()
        uploadExtension.remove()
        val name = chain.getArg(2) as? String ?: return@hook chain.proceed()
        val ext = carried ?: name.substringAfterLast('.', "").lowercase()
        chain.proceedWithArg(2, UUID.randomUUID().toString() + if (ext.isEmpty()) "" else ".$ext")
    }

    listOf(
        "image/jpg" to arrayOf("java.io.File", null),
        "audio/m4a" to arrayOf("java.io.File"),
    ).forEach { (type, params) ->
        findMethod("upload.body.$type") {
            matcher {
                modifiers(Modifier.STATIC)
                returnType("okhttp3.RequestBody")
                paramTypes(*params)
                usingStrings(listOf(type), StringMatchType.Equals)
            }
        }.hook { chain ->
            val file = chain.getArg(0) as? File ?: return@hook chain.proceed()
            val clean = runCatching { cleanUpload(file, File(app.cacheDir, "dcrefresher_uploads"), webpQuality.takeIf { type == "image/jpg" }) }
                .onFailure { log("upload metadata not removed: $file", it) }.getOrNull()
            uploadExtension.set((clean ?: file).extension.lowercase().ifEmpty { null })
            if (clean == null) chain.proceed() else chain.proceedWithArg(0, clean)
        }
    }
}

private const val MAX_IMAGE_BYTES = 64L shl 20
// HEIF/AVIF는 meta 박스에 이미지 구조가 포함되므로 그대로 전송.
private val IMAGE_BRANDS = setOf("heic", "heix", "hevc", "heim", "heis", "mif1", "msf1", "avif", "avis")

internal fun webpQuality(): Int? =
    if (uploadWebp.value) (uploadWebpQuality.value.trim().toIntOrNull() ?: 80).coerceIn(10, 100) else null

internal fun cleanUpload(src: File, dir: File, webpQuality: Int? = null): File? {
    if (webpQuality != null) {
        val webp = runCatching { toWebp(src, dir, webpQuality) }.onFailure { log("WebP not made: $src", it) }.getOrNull()
        if (webp != null) return webp
    }
    return stripUpload(src, dir)
}

private fun prepareOutDir(dir: File) {
    dir.mkdirs()
    val now = System.currentTimeMillis()
    dir.listFiles()?.forEach { if (now - it.lastModified() > 86_400_000) it.delete() }
}

@Suppress("DEPRECATION")
private val WEBP_LOSSY = if (Build.VERSION.SDK_INT >= 30) Bitmap.CompressFormat.WEBP_LOSSY else Bitmap.CompressFormat.WEBP

private const val PNG_SIGNATURE = "\u0089PNG\r\n\u001a\n"

private fun toWebp(src: File, dir: File, quality: Int): File? {
    val head = ByteArray(8)
    if (src.inputStream().use { it.read(head) } < 8) return null
    val jpeg = head.u8(0) == 0xFF && head.u8(1) == 0xD8
    val png = String(head, Charsets.ISO_8859_1) == PNG_SIGNATURE
    if (!jpeg && !png || src.length() > MAX_IMAGE_BYTES) return null
    val data = src.readBytes()
    if (png && isApng(data)) return null
    val decoded = BitmapFactory.decodeByteArray(data, 0, data.size) ?: return null
    var bitmap = decoded
    val webp = try {
        if (jpeg) bitmap = upright(decoded, ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, 1))
        ByteArrayOutputStream().also { bitmap.compress(WEBP_LOSSY, quality, it) }.toByteArray()
    } finally {
        if (bitmap !== decoded) bitmap.recycle()
        decoded.recycle()
    }
    if (webp.size >= data.size) return null
    prepareOutDir(dir)
    return File(dir, "${UUID.randomUUID()}.webp").apply { writeBytes(webp) }
}

private fun isApng(png: ByteArray): Boolean {
    var i = 8
    while (i + 8 <= png.size) {
        val type = String(png, i + 4, 4, Charsets.ISO_8859_1)
        if (type == "acTL") return true
        if (type == "IDAT" || type == "IEND") return false
        val len = png.be32(i)
        if (len < 0 || len > png.size - i - 12) return false
        i += 12 + len
    }
    return false
}

private fun upright(bitmap: Bitmap, orientation: Int): Bitmap {
    val m = Matrix()
    when (orientation) {
        2 -> m.setScale(-1f, 1f)
        3 -> m.setRotate(180f)
        4 -> m.apply { setRotate(180f); postScale(-1f, 1f) }
        5 -> m.apply { setRotate(90f); postScale(-1f, 1f) }
        6 -> m.setRotate(90f)
        7 -> m.apply { setRotate(-90f); postScale(-1f, 1f) }
        8 -> m.setRotate(-90f)
        else -> return bitmap
    }
    return Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, m, true)
}

private fun stripUpload(src: File, dir: File): File? {
    val head = ByteArray(12)
    if (src.inputStream().use { it.read(head) } < 12) return null
    val iso = String(head, 4, 4, Charsets.ISO_8859_1) == "ftyp"
    if (iso && String(head, 8, 4, Charsets.ISO_8859_1) in IMAGE_BRANDS) return null.also { log("HEIF/AVIF upload sent as is: $src") }
    val stripped = when {
        iso -> null
        src.length() > MAX_IMAGE_BYTES -> return null.also { log("upload too large to strip, sent as is: $src") }
        else -> stripMetadata(src.readBytes()) ?: return null.also { log("upload format not stripped, sent as is: $src") }
    }

    prepareOutDir(dir)
    val ext = src.extension
    val out = File(dir, UUID.randomUUID().toString() + if (ext.isEmpty()) "" else ".$ext")
    if (stripped == null) {
        try { src.copyTo(out) } catch (e: Exception) { out.delete(); throw e }
        if (!hideIsoMetadata(out)) return null.also { out.delete(); log("media boxes not parsed, sent as is: $src") }
        return out
    }
    out.writeBytes(stripped)
    if (head.u8(0) == 0xFF && head.u8(1) == 0xD8) {
        val orientation = ExifInterface(src.path).getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)
        if (orientation != ExifInterface.ORIENTATION_NORMAL) ExifInterface(out.path).run {
            setAttribute(ExifInterface.TAG_ORIENTATION, orientation.toString())
            saveAttributes()
        }
    }
    return out
}

internal fun stripMetadata(data: ByteArray): ByteArray? = runCatching {
    fun ascii(at: Int, n: Int) = String(data, at, n, Charsets.ISO_8859_1)
    when {
        data.u8(0) == 0xFF && data.u8(1) == 0xD8 -> stripJpeg(data)
        ascii(0, 8) == PNG_SIGNATURE -> stripPng(data)
        ascii(0, 4) == "RIFF" && ascii(8, 4) == "WEBP" -> stripWebp(data)
        ascii(0, 4) == "GIF8" -> stripGif(data)
        else -> null
    }
}.getOrNull()

private fun ByteArray.u8(i: Int) = this[i].toInt() and 0xff
private fun ByteArray.be32(i: Int) = (u8(i) shl 24) or (u8(i + 1) shl 16) or (u8(i + 2) shl 8) or u8(i + 3)

private fun stripJpeg(jpeg: ByteArray): ByteArray? {
    val out = ByteArrayOutputStream(jpeg.size)
    out.write(jpeg, 0, 2)
    var i = 2
    while (i < jpeg.size) {
        if (jpeg.u8(i) != 0xFF) return null
        val marker = jpeg.u8(i + 1)
        if (marker == 0xFF) { i++; continue }
        if (marker == 0xD9) { out.write(jpeg, i, 2); break }
        val end = i + 2 + ((jpeg.u8(i + 2) shl 8) or jpeg.u8(i + 3))
        if (end < i + 4 || end > jpeg.size) return null
        fun tag(s: String) = end - i >= 4 + s.length && String(jpeg, i + 4, s.length, Charsets.ISO_8859_1) == s
        val keep = when (marker) {
            0xFE -> false
            0xE0 -> true
            0xE2 -> tag("ICC_PROFILE\u0000")
            0xEE -> tag("Adobe")
            in 0xE1..0xEF -> false
            else -> true
        }
        if (keep) out.write(jpeg, i, end - i)
        i = end
        if (marker == 0xDA) {
            var p = i
            while (p + 1 < jpeg.size) {
                if (jpeg.u8(p) == 0xFF) {
                    val next = jpeg.u8(p + 1)
                    if (next != 0x00 && next != 0xFF && next !in 0xD0..0xD7) break
                    p += if (next == 0xFF) 1 else 2
                } else p++
            }
            if (p + 1 >= jpeg.size) p = jpeg.size
            out.write(jpeg, i, p - i)
            i = p
        }
    }
    return out.toByteArray()
}

private val PNG_METADATA = setOf("tEXt", "zTXt", "iTXt", "eXIf", "tIME")

private fun stripPng(png: ByteArray): ByteArray? {
    val out = ByteArrayOutputStream(png.size)
    out.write(png, 0, 8)
    var i = 8
    while (true) {
        val len = png.be32(i)
        if (len < 0 || len > png.size - i - 12) return null
        val end = i + 12 + len
        val type = String(png, i + 4, 4, Charsets.ISO_8859_1)
        if (type !in PNG_METADATA) out.write(png, i, end - i)
        if (type == "IEND") return out.toByteArray()
        i = end
    }
}

private fun stripWebp(webp: ByteArray): ByteArray? {
    fun le32(at: Int) = webp.u8(at) or (webp.u8(at + 1) shl 8) or (webp.u8(at + 2) shl 16) or (webp.u8(at + 3) shl 24)
    val out = ByteArrayOutputStream(webp.size)
    out.write(webp, 0, 12)
    var i = 12
    while (i + 8 <= webp.size) {
        val size = le32(i + 4)
        if (size < 0 || size > webp.size - i - 8) return null
        val end = minOf(i + 8 + size + (size and 1), webp.size)
        val type = String(webp, i, 4, Charsets.ISO_8859_1)
        if (type != "EXIF" && type != "XMP ") out.write(webp, i, end - i)
        i = end
    }
    val bytes = out.toByteArray()
    val riff = bytes.size - 8
    for (k in 0..3) bytes[4 + k] = (riff ushr (8 * k)).toByte()
    if (String(bytes, 12, 4, Charsets.ISO_8859_1) == "VP8X") bytes[20] = (bytes.u8(20) and 0x0C.inv()).toByte()
    return bytes
}

private fun stripGif(gif: ByteArray): ByteArray? {
    fun colorTable(flags: Int) = if (flags and 0x80 != 0) 3 * (1 shl ((flags and 7) + 1)) else 0
    fun blocksEnd(from: Int): Int {
        var p = from
        while (gif.u8(p) != 0) p += 1 + gif.u8(p)
        return p + 1
    }
    val out = ByteArrayOutputStream(gif.size)
    var i = 13 + colorTable(gif.u8(10))
    out.write(gif, 0, i)
    while (true) {
        when (gif.u8(i)) {
            0x3B -> { out.write(0x3B); return out.toByteArray() }
            0x21 -> {
                val end = blocksEnd(i + 2)
                val keep = when (gif.u8(i + 1)) {
                    0xFE -> false
                    0xFF -> String(gif, i + 3, 11, Charsets.ISO_8859_1).let { it == "NETSCAPE2.0" || it == "ANIMEXTS1.0" }
                    else -> true
                }
                if (keep) out.write(gif, i, end - i)
                i = end
            }
            0x2C -> {
                val end = blocksEnd(i + 10 + colorTable(gif.u8(i + 9)) + 1)
                out.write(gif, i, end - i)
                i = end
            }
            else -> return null
        }
    }
}

private val ISO_METADATA = setOf("udta", "meta", "uuid")
private val ISO_CONTAINERS = setOf("moov", "trak", "mdia")
private val ISO_TIMED = setOf("mvhd", "tkhd", "mdhd")
private val ISO_FREE = "free".toByteArray()
private val ZERO_16 = ByteArray(16)

internal fun hideIsoMetadata(file: File): Boolean = RandomAccessFile(file, "rw").use { raf ->
    val typeBuf = ByteArray(4)
    fun walk(start: Long, end: Long): Boolean {
        var p = start
        while (p + 8 <= end) {
            raf.seek(p)
            var size = raf.readInt().toLong() and 0xffffffffL
            raf.readFully(typeBuf)
            val type = String(typeBuf, Charsets.ISO_8859_1)
            var header = 8L
            if (size == 1L) {
                if (end - p < 16) return false
                size = raf.readLong()
                header = 16
            } else if (size == 0L) size = end - p
            if (size < header || size > end - p) return false
            when (type) {
                in ISO_METADATA -> {
                    raf.seek(p + 4)
                    raf.write(ISO_FREE)
                    // 종류만 바꾸면 위치, 카메라 정보가 그대로 남으므로 본문도 지운다.
                    val zero = ByteArray(64 * 1024)
                    var left = size - header
                    while (left > 0) {
                        val n = minOf(left, zero.size.toLong()).toInt()
                        raf.seek(p + size - left)
                        raf.write(zero, 0, n)
                        left -= n
                    }
                }
                in ISO_TIMED -> {
                    raf.seek(p + header)
                    val times = if (raf.read() == 1) 16 else 8
                    if (size < header + 4 + times) return false
                    raf.seek(p + header + 4)
                    raf.write(ZERO_16, 0, times)
                }
                in ISO_CONTAINERS if !walk(p + header, p + size) -> return false
            }
            p += size
        }
        return true
    }
    walk(0, raf.length())
}

internal val mediaPatches = listOf(postMedia, cleanUploads)
