package com.taocrypt.micmask.yt

import com.taocrypt.micmask.L
import com.taocrypt.micmask.Prefs
import com.taocrypt.micmask.tr
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder

/**
 * แหล่งเสียงสำรอง: Piped / Invidious (เซิร์ฟเวอร์สาธารณะที่จัดการ poToken ให้ฝั่งเขา)
 *
 * ทำไมต้องมี — ตั้งแต่ NewPipeExtractor 0.27 (ส.ค. 2026) YouTube ต้องใช้ poToken กับทุก client
 * ที่ดึงสตรีม ตัวแอปเองไม่มี poToken (ต้องสร้างผ่าน WebView/BotGuard) → ลิงก์เสียงที่ได้มักตอบ 403
 * จึงลองดึงจาก Piped/Invidious ก่อน-หลังตามลำดับ และถ้าทั้งคู่ไม่ไหวก็คืน error ให้เห็นในหน้าต่างลอย
 *
 * ตั้ง instance ได้ในหน้าตั้งค่าของช่องเพลง (ค่าเริ่มต้นใช้ Piped สาธารณะ)
 */
object AltSource {

    private const val PREF_PIPED = "alt_piped"
    private const val PREF_INV = "alt_invidious"
    const val DEFAULT_PIPED = "https://pipedapi.kavin.rocks"
    const val DEFAULT_INVIDIOUS = "https://inv.nadeko.net"

    fun piped(ctx: android.content.Context): String =
        Prefs.main(ctx).getString(PREF_PIPED, DEFAULT_PIPED).orEmpty().ifBlank { DEFAULT_PIPED }.trimEnd('/')

    fun invidious(ctx: android.content.Context): String =
        Prefs.main(ctx).getString(PREF_INV, DEFAULT_INVIDIOUS).orEmpty().ifBlank { DEFAULT_INVIDIOUS }.trimEnd('/')

    fun save(ctx: android.content.Context, pipedUrl: String?, invUrl: String?) {
        val e = Prefs.main(ctx).edit()
        pipedUrl?.let { e.putString(PREF_PIPED, it.trim().trimEnd('/')) }
        invUrl?.let { e.putString(PREF_INV, it.trim().trimEnd('/')) }
        e.apply()
    }

    data class Alt(val title: String, val seconds: Int, val url: String)

    /** ค้นหาผ่าน Piped ก่อน แล้วค่อย Invidious; คืน null เมื่อใช้ไม่ได้ทั้งหมด */
    fun search(ctx: android.content.Context, q: String, limit: Int = 15): List<YtMusic.Item> {
        val out = ArrayList<YtMusic.Item>()
        // Piped
        runCatching {
            val j = getJson("${piped(ctx)}/search?q=${enc(q)}&filter=videos")
            val items = j.optJSONArray("items") ?: JSONArray()
            for (i in 0 until items.length()) {
                val o = items.optJSONObject(i) ?: continue
                val u = o.optString("url")
                if (u.isBlank()) continue
                val id = u.substringAfter("v=", "").substringBefore("&")
                if (id.isBlank()) continue
                out.add(YtMusic.Item(o.optString("title"), o.optInt("duration"), "https://www.youtube.com/watch?v=$id", o.optString("uploaderName")))
                if (out.size >= limit) break
            }
        }.onFailure { L.w("Piped ค้นหาไม่สำเร็จ: ${it.message}") }
        if (out.isNotEmpty()) { L.i("AltSource ค้นหา(Piped) ${out.size} รายการ"); return out }
        // Invidious
        runCatching {
            val j = getJsonArray("${invidious(ctx)}/api/v1/search?q=${enc(q)}&type=video")
            for (i in 0 until j.length()) {
                val o = j.optJSONObject(i) ?: continue
                val id = o.optString("videoId")
                if (id.isBlank()) continue
                out.add(YtMusic.Item(o.optString("title"), o.optInt("lengthSeconds"), "https://www.youtube.com/watch?v=$id", o.optString("author")))
                if (out.size >= limit) break
            }
        }.onFailure { L.w("Invidious ค้นหาไม่สำเร็จ: ${it.message}") }
        L.i("AltSource ค้นหา(Invidious) ${out.size} รายการ")
        return out
    }

    /** ลิงก์เสียงตรง (m4a/mp4 ก่อน) จาก videoId — คืนลิสต์ว่างถ้าใช้ไม่ได้ */
    fun audioUrls(ctx: android.content.Context, videoId: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        runCatching {
            val j = getJson("${piped(ctx)}/streams/$videoId")
            val arr = j.optJSONArray("audioStreams") ?: JSONArray()
            val list = ArrayList<Triple<String, String, Int>>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("url")
                if (u.isBlank()) continue
                list.add(Triple(u, o.optString("mimeType"), o.optInt("bitrate")))
            }
            list.sortedByDescending { it.third }
                .filter { it.second.contains("mp4", true) }
                .forEach { out.add(it.first to it.second) }
            list.sortedByDescending { it.third }
                .filterNot { it.second.contains("mp4", true) }
                .forEach { out.add(it.first to it.second) }
        }.onFailure { L.w("Piped ดึงสตรีมไม่สำเร็จ: ${it.message}") }
        if (out.isNotEmpty()) { L.i("AltSource(Piped) ได้ ${out.size} ลิงก์เสียง"); return out }
        runCatching {
            val j = getJson("${invidious(ctx)}/api/v1/videos/$videoId")
            val keys = listOf("adaptiveFormats", "formatStreams")
            for (k in keys) {
                val arr = j.optJSONArray(k) ?: continue
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val type = o.optString("type")
                    if (!type.startsWith("audio/")) continue
                    val u = o.optString("url").ifBlank { o.optString("localUrl") }
                    if (u.isBlank()) continue
                    val host = if (u.startsWith("/")) invidious(ctx) + u else u
                    out.add(host to type)
                }
            }
        }.onFailure { L.w("Invidious ดึงสตรีมไม่สำเร็จ: ${it.message}") }
        L.i("AltSource(Invidious) ได้ ${out.size} ลิงก์เสียง")
        return out
    }

    private fun enc(s: String) = URLEncoder.encode(s, "UTF-8")

    private fun getJsonArray(url: String): JSONArray = JSONArray(httpText(url))

    private fun httpText(url: String): String {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 20000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) MicMask")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code !in 200..299) throw IllegalStateException("HTTP $code ${body.take(80)}")
            return body
        } finally { conn.disconnect() }
    }

    private fun getJson(url: String): JSONObject {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            connectTimeout = 15000; readTimeout = 20000
            setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) MicMask")
            setRequestProperty("Accept", "application/json")
        }
        try {
            val code = conn.responseCode
            val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
            if (code !in 200..299) throw IllegalStateException("HTTP $code ${body.take(80)}")
            return JSONObject(body)
        } finally { conn.disconnect() }
    }

    /** ลิงก์เสียงจาก videoId (ใช้ JSONArray ที่บาง instance คืนมาเป็น array ตรง ๆ) */
    fun audioUrlsRaw(ctx: android.content.Context, videoId: String): List<Pair<String, String>> {
        val out = ArrayList<Pair<String, String>>()
        runCatching {
            val url = "${invidious(ctx)}/api/v1/videos/$videoId"
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                connectTimeout = 15000; readTimeout = 20000
                setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 14) MicMask")
            }
            try {
                val code = conn.responseCode
                val body = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                if (code !in 200..299) throw IllegalStateException(tr("Invidious ตอบ HTTP {0}", code))
                val arr = JSONArray(body)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val type = o.optString("type")
                    if (!type.startsWith("audio/")) continue
                    val u = o.optString("url")
                    if (u.isNotBlank()) out.add(u to type)
                }
            } finally { conn.disconnect() }
        }.onFailure { L.w("Invidious(array) ไม่สำเร็จ: ${it.message}") }
        return out
    }
}
