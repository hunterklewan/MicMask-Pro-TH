package com.taocrypt.micmask.repo

import android.content.Context
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLDecoder
import java.net.URLEncoder
import com.taocrypt.micmask.L

/**
 * voice-models.com (RVC 音色站) 的搜索 / 直接下载。
 *
 * 站点是 PHP 服务端渲染，列表由 `POST /fetch_data.php`（参数 `search`、`page`）以 JSON 片段返回：
 * `{"table":"<tr><td><a href='/model/afQ' class='fs-5'>名字</a>…<span class='badge…'>54.92 MB</span>
 *    <a href='https://easyaivoice.com/run?url=<percent-encoded 真地址>'>…", "pagination":"…"}`
 *
 * 真地址有两类，都能直下：
 *  · Google Drive `drive.google.com/uc?id=ID` / `/file/d/ID` → 改成 `uc?id=ID&export=download&confirm=t`
 *  · HuggingFace `huggingface.co/<u>/<r>/blob/main/<file>.zip|pth` → 改成 `/resolve/main/...`
 *
 * 名字保持站点显示的原样（`[RVC v2] [xxx Epochs]` 尾巴也留着），用户要求跟网站一模一样。
 * 有些条目没有直链（只有站点页面），此时 `url` 为空，UI 改为打开网页。
 */
object VmSite {

    data class Vm(
        val id: String,
        val name: String,
        val sizeText: String,
        val url: String,
        val pageUrl: String = "https://voice-models.com/model/$id"
    ) {
        val direct: Boolean get() = url.isNotBlank()
    }

    private const val BASE = "https://voice-models.com"
    private const val UA = "Mozilla/5.0 (Linux; Android 14) MicMask"

    fun search(query: String, page: Int = 1): List<Vm> {
        val form = "search=" + URLEncoder.encode(query, "UTF-8") + "&page=$page"
        val conn = (URL("$BASE/fetch_data.php").openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 15000
            readTimeout = 25000
            setRequestProperty("User-Agent", UA)
            setRequestProperty("Content-Type", "application/x-www-form-urlencoded; charset=UTF-8")
            setRequestProperty("X-Requested-With", "XMLHttpRequest")
        }
        val html = try {
            conn.outputStream.use { it.write(form.toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.use { it.readBytes().toString(Charsets.UTF_8) }.orEmpty()
            if (code !in 200..299) throw IllegalStateException("HTTP $code")
            val start = txt.indexOf("\"table\":\"")
            if (start < 0) txt else {
                var end = txt.indexOf("\",\"pagination\"", start)
                if (end < 0) end = txt.length
                decodeJsonString(txt.substring(start + 9, end))
            }
        } finally { conn.disconnect() }

        val rows = Regex("<tr[^>]*>(.*?)</tr>", RegexOption.DOT_MATCHES_ALL).findAll(html).map { it.groupValues[1] }
        val out = ArrayList<Vm>()
        for (r in rows) {
            val id = Regex("/model/([A-Za-z0-9_-]+)").find(r)?.groupValues?.get(1) ?: continue
            val name = Regex("class='fs-5'>([^<]+)</a>").find(r)?.groupValues?.get(1)?.trim()
                ?: Regex("<a href='/model/[^']+'[^>]*>([^<]+)</a>").find(r)?.groupValues?.get(1)?.trim()
                ?: continue
            val size = Regex(">([0-9.]+ ?(?:MB|GB|KB))<").find(r)?.groupValues?.get(1).orEmpty()
            out.add(Vm(id, htmlUnescape(name), size, directUrl(r)))
        }
        L.i("voice-models.com ค้นหา \"$query\" → ${out.size} รายการ (มีลิงก์ตรง ${out.count { it.direct }})")
        return out
    }

    /** ดึงปลายทางที่ดาวน์โหลดได้จริงจากแถวของตาราง */
    private fun directUrl(row: String): String {
        // อันดับแรก: ปลายทางจริงซ่อนอยู่ใน easyaivoice.com/run?url=<percent-encoded>
        val wrapped = Regex("easyaivoice\\.com/run\\?url=([^'\"&]+)").find(row)?.groupValues?.get(1)
        val real = if (wrapped != null) runCatching { URLDecoder.decode(wrapped, "UTF-8") }.getOrDefault("") else ""
        val cands = listOf(real, row)
        for (c in cands) {
            Regex("drive\\.google\\.com/uc\\?id=([A-Za-z0-9_-]+)").find(c)?.let {
                return "https://drive.google.com/uc?id=${it.groupValues[1]}&export=download&confirm=t"
            }
            Regex("drive\\.google\\.com/file/d/([A-Za-z0-9_-]+)").find(c)?.let {
                return "https://drive.google.com/uc?id=${it.groupValues[1]}&export=download&confirm=t"
            }
            // /blob/main/ ต้อง换成 /resolve/main/ ถึงจะได้ไฟล์จริง
            Regex("(https?://huggingface\\.co/[^\\s'\"?]+?)/blob/").find(c)?.let {
                return it.groupValues[1].replace("huggingface.co", "hf-mirror.com").let { m ->
                    // ลอง mirror ก่อน (ในประเทศเร็ว/ไม่บล็อก) — ตัวดาวน์โหลดจะ fallback เองถ้าไม่ผ่าน
                    m
                } + "/resolve/" + c.substringAfter("/blob/").substringBefore("'").substringBefore("\"")
            }
            Regex("(https?://[^\\s'\"]+\\.(?:pth|zip|index))").find(c)?.let { return it.groupValues[1] }
        }
        return ""
    }

    /** ดาวน์โหลดลง cacheDir แล้วคืนไฟล์ (.pth หรือ .zip) ให้ importModelFiles นำเข้าต่อ */
    fun download(ctx: Context, vm: Vm, onProgress: (Float) -> Unit = {}): File {
        if (!vm.direct) throw IllegalStateException("รุ่นนี้ไม่มีลิงก์ดาวน์โหลดตรง — เปิดหน้าเว็บเพื่อดาวน์โหลด")
        val dir = File(ctx.cacheDir, "voice-models").also { it.mkdirs() }
        val safe = vm.name.replace(Regex("[^\\p{L}\\p{N}._-]+"), "_").take(60).ifBlank { vm.id }
        val ext = if (vm.url.contains(".zip", true)) "zip" else "pth"
        val dst = File(dir, "$safe.$ext")
        val urls = buildList {
            add(vm.url)
            if (vm.url.contains("hf-mirror.com")) add(vm.url.replace("hf-mirror.com", "huggingface.co"))
            if (vm.url.contains("huggingface.co")) add(vm.url.replace("huggingface.co", "hf-mirror.com"))
        }.distinct()
        var lastErr: Throwable? = null
        for (u in urls) {
            try {
                fetch(u, dst) { onProgress(it) }
                L.i("voice-models ดาวน์โหลด ${vm.name} → ${dst.length() / 1024} KB ($u)")
                return dst
            } catch (e: Throwable) {
                lastErr = e
                L.w("voice-models ดาวน์โหลดไม่สำเร็จ ($u): ${e.message}")
            }
        }
        throw IllegalStateException(lastErr?.message ?: "ดาวน์โหลดไม่สำเร็จ")
    }

    private fun fetch(url: String, dst: File, onProgress: (Float) -> Unit) {
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            instanceFollowRedirects = true
            connectTimeout = 20000
            readTimeout = 60000
            setRequestProperty("User-Agent", UA)
        }
        try {
            if (conn.responseCode !in 200..299) throw IllegalStateException("HTTP ${conn.responseCode}")
            val total = conn.contentLengthLong
            conn.inputStream.use { i -> dst.outputStream().use { o ->
                val b = ByteArray(1 shl 16); var done = 0L
                while (true) {
                    val n = i.read(b); if (n < 0) break
                    o.write(b, 0, n); done += n
                    if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                }
                if (done < 1024) throw IllegalStateException("ไฟล์ที่ได้ว่างเปล่า")
            } }
        } finally { conn.disconnect() }
    }

    /** แปลงสตริงที่อยู่ภายใน JSON (จัด \\/ \\uXXXX ฯลฯ) ให้เป็นข้อความจริง */
    private fun decodeJsonString(s: String): String {
        val sb = StringBuilder(s.length)
        var i = 0
        while (i < s.length) {
            val c = s[i]
            if (c == '\\' && i + 1 < s.length) {
                when (val n = s[i + 1]) {
                    'n' -> { sb.append('\n'); i += 2 }
                    't' -> { sb.append('\t'); i += 2 }
                    'r' -> { sb.append('\r'); i += 2 }
                    '"' -> { sb.append('"'); i += 2 }
                    '\\' -> { sb.append('\\'); i += 2 }
                    '/' -> { sb.append('/'); i += 2 }
                    'u' -> {
                        val hex = s.substring(i + 2, minOf(i + 6, s.length))
                        runCatching { sb.append(hex.toInt(16).toChar()) }
                        i += 6
                    }
                    else -> { sb.append(n); i += 2 }
                }
            } else { sb.append(c); i++ }
        }
        return sb.toString()
    }

    private fun htmlUnescape(s: String): String = s
        .replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
        .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
}
