package com.green1052.dcinside

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.ExifInterface
import android.os.Build
import android.text.style.ForegroundColorSpan
import android.util.Base64
import androidx.core.graphics.createBitmap
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test
import org.junit.runner.RunWith
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.util.zip.CRC32

@RunWith(AndroidJUnit4::class)
class DcinsideMediaTest {
    private val dir = InstrumentationRegistry.getInstrumentation().targetContext.cacheDir
    private val out = File(dir, "upload_test_out")
    private fun bitmap() = createBitmap(64, 32).apply {
        val r = java.util.Random(1)
        for (x in 0 until width) for (y in 0 until height) setPixel(x, y, 0xFF000000.toInt() or r.nextInt(0xFFFFFF))
    }
    private fun encode(format: Bitmap.CompressFormat) = ByteArrayOutputStream().also { bitmap().compress(format, 90, it) }.toByteArray()
    private fun ByteArray.has(s: String) = String(this, Charsets.ISO_8859_1).contains(s)

    @Test
    fun jpegDropsExifButKeepsOrientation() {
        val src = File(dir, "exif_test.jpg").apply { writeBytes(encode(Bitmap.CompressFormat.JPEG)) }
        ExifInterface(src.path).run {
            setAttribute(ExifInterface.TAG_GPS_LATITUDE, "37/1,33/1,0/1")
            setAttribute(ExifInterface.TAG_MAKE, "TestCam")
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            saveAttributes()
        }
        val clean = cleanUpload(src, out)!!
        val exif = ExifInterface(clean.path)
        assertNull(exif.getAttribute(ExifInterface.TAG_GPS_LATITUDE))
        assertNull(exif.getAttribute(ExifInterface.TAG_MAKE))
        assertEquals(ExifInterface.ORIENTATION_ROTATE_90, exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, 0))
        assertEquals(64, BitmapFactory.decodeFile(clean.path).width)
    }

    @Test
    fun jpegDropsMpfAndTrailingData() {
        val jpeg = encode(Bitmap.CompressFormat.JPEG)
        fun segment(marker: Int, tag: String) =
            byteArrayOf(0xFF.toByte(), marker.toByte(), 0, 10) + tag.toByteArray(Charsets.ISO_8859_1) + byteArrayOf(0, 0, 0, 0)
        val tagged = jpeg.copyOfRange(0, 2) + segment(0xE2, "MPF\u0000") + segment(0xEB, "C2PA") + jpeg.copyOfRange(2, jpeg.size) +
            "ÿØGPS-secret-video".toByteArray(Charsets.ISO_8859_1)
        val clean = stripMetadata(tagged)!!
        assertFalse(clean.has("MPF") || clean.has("C2PA") || clean.has("secret"))
        assertEquals(jpeg.size, clean.size)
        assertEquals(64, BitmapFactory.decodeByteArray(clean, 0, clean.size).width)
    }

    @Test
    fun stillImagesBecomeUprightWebp() {
        val jpeg = File(dir, "webp_test.jpg").apply { writeBytes(encode(Bitmap.CompressFormat.JPEG)) }
        ExifInterface(jpeg.path).run {
            setAttribute(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_ROTATE_90.toString())
            setAttribute(ExifInterface.TAG_MAKE, "TestCam")
            saveAttributes()
        }
        val webp = cleanUpload(jpeg, out, 80)!!
        assertEquals("webp", webp.extension)
        assertTrue(webp.length() < jpeg.length())
        assertFalse(webp.readBytes().has("TestCam"))
        BitmapFactory.decodeFile(webp.path).run { assertEquals(32, width); assertEquals(64, height) }

        val png = File(dir, "webp_test.png").apply { writeBytes(encode(Bitmap.CompressFormat.PNG)) }
        assertEquals("webp", cleanUpload(png, out, 80)!!.extension)
        assertEquals("jpg", cleanUpload(jpeg, out)!!.extension)
    }

    @Test
    fun pngDropsTextChunks() {
        val png = encode(Bitmap.CompressFormat.PNG)
        val data = "Location\u0000Seoul".toByteArray(Charsets.ISO_8859_1)
        val chunk = ByteArrayOutputStream().apply {
            write(byteArrayOf(0, 0, 0, data.size.toByte()))
            val body = "tEXt".toByteArray() + data
            write(body)
            val crc = CRC32().apply { update(body) }.value.toInt()
            write(byteArrayOf((crc ushr 24).toByte(), (crc ushr 16).toByte(), (crc ushr 8).toByte(), crc.toByte()))
        }.toByteArray()
        val tagged = png.copyOfRange(0, 33) + chunk + png.copyOfRange(33, png.size)
        assertTrue(tagged.has("Seoul"))
        val clean = stripMetadata(tagged)!!
        assertFalse(clean.has("Seoul"))
        assertEquals(png.size, clean.size)
        assertNotNull(BitmapFactory.decodeByteArray(clean, 0, clean.size))
    }

    @Test
    fun webpDropsExif() {
        assumeTrue(Build.VERSION.SDK_INT >= 30)
        val src = File(dir, "exif_test.webp").apply { writeBytes(encode(Bitmap.CompressFormat.WEBP_LOSSLESS)) }
        ExifInterface(src.path).run {
            setAttribute(ExifInterface.TAG_MAKE, "TestCam")
            saveAttributes()
        }
        assertTrue(src.readBytes().has("TestCam"))
        val clean = cleanUpload(src, out)!!.readBytes()
        assertFalse(clean.has("TestCam"))
        assertNotNull(BitmapFactory.decodeByteArray(clean, 0, clean.size))
    }

    @Test
    fun gifDropsComments() {
        val gif = "GIF89a".toByteArray() + byteArrayOf(1, 0, 1, 0, 0x80.toByte(), 0, 0, 0, 0, 0, -1, -1, -1) +
            byteArrayOf(0x21, 0xFE.toByte(), 6) + "secret".toByteArray() + byteArrayOf(0) +
            byteArrayOf(0x21, 0xFF.toByte(), 11) + "NETSCAPE2.0".toByteArray() + byteArrayOf(3, 1, 0, 0, 0) +
            byteArrayOf(0x2C, 0, 0, 0, 0, 1, 0, 1, 0, 0, 2, 2, 0x44, 1, 0) + byteArrayOf(0x3B)
        val clean = stripMetadata(gif)!!
        assertFalse(clean.has("secret"))
        assertTrue(clean.has("NETSCAPE2.0"))
        assertNotNull(BitmapFactory.decodeByteArray(clean, 0, clean.size))
    }

    @Test
    fun mp4HidesMetadataBoxes() {
        fun box(type: String, vararg body: ByteArray): ByteArray {
            val content = body.fold(ByteArray(0)) { a, b -> a + b }
            val size = 8 + content.size
            return byteArrayOf((size ushr 24).toByte(), (size ushr 16).toByte(), (size ushr 8).toByte(), size.toByte()) + type.toByteArray() + content
        }
        val time = "TIME".toByteArray()
        val v0 = byteArrayOf(0, 0, 0, 0) + time + time + ByteArray(4)
        val v1 = byteArrayOf(1, 0, 0, 0) + time + time + time + time + ByteArray(4)
        val mp4 = box("ftyp", "isom".toByteArray(), ByteArray(4)) +
            box(
                "moov", box("mvhd", v0), box("udta", "©xyzSeoul".toByteArray()),
                box("trak", box("tkhd", v0), box("meta", "Phone".toByteArray()), box("mdia", box("mdhd", v1))),
            ) + box("mdat", ByteArray(16))
        val clean = cleanUpload(File(dir, "meta_test.mp4").apply { writeBytes(mp4) }, out)!!.readBytes()
        assertEquals(mp4.size, clean.size)
        assertFalse(clean.has("udta") || clean.has("meta") || clean.has("TIME"))
        assertTrue(clean.has("moov") && clean.has("trak") && clean.has("mvhd") && clean.has("mdhd") && clean.has("mdat"))
        val heic = box("ftyp", "heic".toByteArray(), ByteArray(4)) + box("meta", ByteArray(8))
        assertNull(cleanUpload(File(dir, "meta_test.heic").apply { writeBytes(heic) }, out))
    }

    @Test
    fun postMediaHtmlRewritesGifsAndDownloadBlocks() {
        val html = """<p><img class="gif" src="https://dcimg/p.gif" data-mp4="https://dcimg/v.mp4?a=1&amp;b=2"><img class="pic" src="x.jpg" data-mp4="y.mp4">""" +
            """<video controlslist="nofullscreen nodownload" src="m.mp4"></video>""" +
            """<iframe src="https://app.dcinside.com/movie/player?no=1&is_copy=0"></iframe></p>"""
        assertEquals(
            """<p><video controls playsinline autoplay muted loop poster="https://dcimg/p.gif" src="https://dcimg/v.mp4?a=1&amp;b=2"></video><img class="pic" src="x.jpg" data-mp4="y.mp4">""" +
                """<video controlslist="nofullscreen" src="m.mp4"></video>""" +
                """<iframe src="https://app.dcinside.com/movie/player?no=1&is_copy=1"></iframe></p>""",
            postMediaHtml(html, gif = true, download = true),
        )
        assertEquals(html, postMediaHtml(html, gif = false, download = false))
    }

    @Test
    fun badgeSpansPreserveColorsWithoutState() {
        val text = "ㅇㅇ\u2068x\u2069" + badge(" (id)", BadgeColor.ID) + badge(" KT", BadgeColor.IP_KR) + badge(" VPN", BadgeColor.IP_VPN)
        assertNull(applyBadgeSpans("plain text"))
        assertNull(applyBadgeSpans("ㅇㅇ\u2068x\u2069"))
        val styled = applyBadgeSpans(text)!!
        val spans = styled.getSpans(0, styled.length, ForegroundColorSpan::class.java)
        assertEquals(listOf(BadgeColor.ID.color, BadgeColor.IP_KR.color, BadgeColor.IP_VPN.color), spans.map { it.foregroundColor })
        assertEquals(" (id)", styled.subSequence(styled.getSpanStart(spans[0]), styled.getSpanEnd(spans[0])).toString())
        assertEquals(" KT", styled.subSequence(styled.getSpanStart(spans[1]), styled.getSpanEnd(spans[1])).toString())
        assertEquals(" VPN", styled.subSequence(styled.getSpanStart(spans[2]), styled.getSpanEnd(spans[2])).toString())
    }

    @Test
    fun badgeColorFollowsOption() {
        val bans = BadgeColor.BAN.color
        try {
            BadgeColor.BAN.color = 0xFF123456.toInt()
            val styled = applyBadgeSpans(badge(" [x]", BadgeColor.BAN))!!
            assertEquals(0xFF123456.toInt(), styled.getSpans(0, styled.length, ForegroundColorSpan::class.java).single().foregroundColor)
        } finally {
            BadgeColor.BAN.color = bans
        }
    }

    @Test
    fun parseIpPrefixValidatesAndExtracts() {
        assertEquals((185 shl 8) or 104, parseIpPrefix("185.104"))
        assertEquals((1 shl 8) or 2, parseIpPrefix("1.2.3.4"))
        assertEquals((255 shl 8) or 0, parseIpPrefix("255.0.1"))
        assertEquals(-1, parseIpPrefix(""))
        assertEquals(-1, parseIpPrefix("123"))
        assertEquals(-1, parseIpPrefix("256.1"))
        assertEquals(-1, parseIpPrefix("1.2.3.4.5"))
        assertEquals(-1, parseIpPrefix("1..2"))
        assertEquals(-1, parseIpPrefix("1.2.a"))
    }

    @Test
    fun cleanUrlStripsTrackingAndUnwraps() {
        assertEquals("https://example.com/a?id=1#top", cleanUrl("https://example.com/a?utm_source=x&id=1#top"))
        assertEquals("https://example.com/", cleanUrl("https://example.com/?utm_source=x"))
        assertEquals("https://example.com/?q=utm_a", cleanUrl("https://example.com/?q=utm_a"))
        assertEquals("https://example.com/v?v=1", cleanUrl("https://www.youtube.com/redirect?q=https%3A%2F%2Fexample.com%2Fv%3Fv%3D1&redir_token=abc"))
        assertEquals("https://example.com/x", cleanUrl("https://l.facebook.com/l.php?u=https%3A%2F%2Fexample.com%2Fx&h=abc"))
        assertEquals("https://l.facebook.com/l.php?u=%2Flocal", cleanUrl("https://l.facebook.com/l.php?u=%2Flocal"))
        assertEquals("market://details?id=x", cleanUrl("market://details?id=x"))
    }

    @Test
    fun imageSearchUrlRewritesViewImageLinks() {
        val engine = "https://saucenao.com/search.php?url="
        assertEquals(
            "${engine}https%3A%2F%2Fimage.dcinside.com%2Fdccon.php%3Fno%3Dabc%26capture%3D.jpg",
            imageSearchUrl(engine, "https://dcimg5.dcinside.co.kr/viewimage.php?no=abc&capture=.jpg"),
        )
        assertNull(imageSearchUrl(engine, "https://example.com/a.jpg"))
        assertNull(imageSearchUrl(" ", "https://dcimg5.dcinside.co.kr/viewimage.php?no=abc"))
    }

    @Test
    fun rulesMatchByIdIpDcconOrKeyword() {
        val rules = parseRules("id:AbC\nip:1.2 유동\ndccon:77\n광고\n([")
        assertEquals(4, rules.size)
        fun m(rule: Int, name: String = "유동", id: String = "", ip: String = "", text: String = "", dccon: List<String> = emptyList()) =
            rules[rule].matches(name, id, ip, text, dccon)
        assertTrue(m(0, id = "xabcx"))
        assertFalse(m(0, id = "xy"))
        assertTrue(m(1, ip = "1.2.3.4"))
        assertFalse(m(1, ip = "1.2.3.4", name = "고정닉"))
        assertFalse(m(1))
        assertTrue(m(2, dccon = listOf("https://dcimg5.dcinside.com/dccon/7/77777.png")))
        assertFalse(m(2, dccon = listOf("7")))
        assertTrue(m(3, text = "이건 광고"))
        assertFalse(m(3))
        assertFalse(Rule("ip:").matches("유동", "", "1.2.3.4", "", emptyList()))
    }

    @Test
    fun ipLookupFlagsVpnAndForeign() {
        val runs = ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN).putShort(0).putShort(32768.toShort()).putShort(1).putShort(2).array()
        val json = """{"orgs":["KT"],"countries":["","일본"],"meta":[0,0,1,0,1,0],"lists":[],"runs":"${Base64.encodeToString(runs, Base64.NO_WRAP)}"}"""
        val (_, flags, _) = ipLookup(json)
        assertEquals(FLAG_VPN, flags("1.2.3.4"))
        assertEquals(FLAG_FOREIGN, flags("200.1.1.1"))
        assertEquals(0, flags("bad"))
    }

    @Test
    fun hiddenHomeTypesCoverSectionsAndFeedGaps() {
        assertEquals(emptySet<Int>(), hiddenHomeTypes(best = false, galleries = false, crowd = false, recent = false))
        assertEquals(setOf(3, 43, 46), hiddenHomeTypes(best = false, galleries = false, crowd = true, recent = false))
        assertEquals(setOf(2, 46), hiddenHomeTypes(best = false, galleries = false, crowd = false, recent = true))
        val galleries = hiddenHomeTypes(best = false, galleries = true, crowd = false, recent = false)
        assertEquals(setOf(45, 41, 4, 9, 6), galleries)
        val best = hiddenHomeTypes(best = true, galleries = false, crowd = false, recent = false)
        assertTrue(best.containsAll(galleries))
        assertTrue(best.containsAll(listOf(50, 35, 36, 38, 37, 39, 7, 43)))
        assertFalse(2 in best)
    }

    @Test
    fun cleanUrlCapsUnwrapDepth() {
        var url = "https://example.com/?utm_a=1"
        repeat(5) { url = "https://l.facebook.com/l.php?u=" + java.net.URLEncoder.encode(url, "UTF-8") }
        // 감싸는 횟수가 아무리 많아도 3번까지만 푼다.
        assertTrue(cleanUrl(url).startsWith("https://l.facebook.com/"))
        assertEquals("https://example.com/", cleanUrl("https://example.com/?utm_a=1"))
    }

    @Test
    fun hideIsoMetadataZeroesPayload() {
        fun box(type: String, payload: ByteArray) =
            ByteBuffer.allocate(8 + payload.size).putInt(8 + payload.size).put(type.toByteArray()).put(payload).array()
        val secret = "GPS+37.5665".toByteArray()
        val file = File.createTempFile("meta", ".mp4", InstrumentationRegistry.getInstrumentation().targetContext.cacheDir)
        try {
            file.writeBytes(box("ftyp", "isom".toByteArray()) + box("moov", box("udta", secret)))
            assertTrue(hideIsoMetadata(file))
            val bytes = file.readBytes()
            assertEquals("free", String(bytes, 24, 4, Charsets.ISO_8859_1))
            assertTrue(bytes.copyOfRange(28, 28 + secret.size).all { it == 0.toByte() })
        } finally {
            file.delete()
        }
    }
}
