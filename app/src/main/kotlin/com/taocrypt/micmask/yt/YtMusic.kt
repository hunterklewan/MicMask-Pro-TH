package com.taocrypt.micmask.yt

import android.content.Context
import android.media.MediaCodec
import android.media.MediaExtractor
import android.media.MediaFormat
import com.taocrypt.micmask.L
import com.taocrypt.micmask.inject.MicInjector
import com.taocrypt.micmask.tr
import micmask.core.Resampler
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Request
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.max

/**
 * YouTube → เสียงเข้าไมค์ (fork r2)
 *
 * - ค้นหา/ดึงลิงก์เสียงด้วย NewPipeExtractor v0.27.1 (GPL-3.0, ไลเซนส์เดียวกับ MicMask)
 * - ดาวน์โหลดเฉพาะแทร็กเสียง (m4a/webm) ลง cache แล้วถอดด้วย MediaCodec
 * - แปลงเป็น 48 kHz mono PCM ทีละก้อน (~1 วิ) แล้วดันเข้า injector ผ่าน TX_MUSIC_PUSH
 *   → อีกฝั่งได้ยินเพลงเหมือนเป็นเสียงไมค์ (เพลงไม่โดนแปลงเสียง เพราะ mix อยู่หลัง FX chain)
 *
 * ข้อควรรู้: เป็นการเล่นจากYouTube ผ่านตัวดึงสตรีม ความเสถียรขึ้นกับฝั่ง YouTube
 * (ถ้าเจอ error ให้อัปเดตเวอร์ชัน NewPipeExtractor) และเนื้อหาต้องเป็นสิ่งที่คุณมีสิทธิ์ใช้
 */
object YtMusic {

    data class Item(val title: String, val seconds: Int, val url: String, val uploader: String)

    /** เวลาที่เล่นไปแล้ว / ความยาวคลิป (วินาที) — ใช้แสดงในหน้าต่างลอย */
    @Volatile var durSec: Int = 0
        private set
    @Volatile var playedMs: Long = 0
        private set
    private var pushedSamples: Long = 0

    fun playedSec(): Int = (playedMs / 1000).toInt()

    /** "1:23 / 3:45" (ว่างถ้าไม่ได้เล่น) */
    fun progressText(): String =
        if (playing.isEmpty()) "" else "${fmt(playedSec())} / ${fmt(durSec)}"

    private fun resetProgress(totalSec: Int) {
        durSec = totalSec.coerceAtLeast(0); playedMs = 0; pushedSamples = 0
    }

    @Volatile var playing: String = ""          // ชื่อเพลงที่กำลังเล่น ("" = หยุด)
        private set
    /** ข้อผิดพลาดล่าสุดที่ควรเห็น (ไม่หายเองจนกว่าจะเล่นใหม่) */
    @Volatile var lastError: String = ""
        private set
    @Volatile var busy: String = ""             // สถานะ interim (กำลังค้นหา/ดาวน์โหลด)
        private set
    @Volatile private var stopReq = false
    @Volatile var loop = false
    private var worker: Thread? = null

    /** ระดับเสียงเพลง (0.2–1.5) — จำใน prefs "yt_gain" */
    @Volatile var gain: Float = 1f
        private set
    private const val PREF_GAIN = "yt_gain"
    private const val PREF_HIST = "yt_hist"

    fun loadGain(ctx: Context) { gain = com.taocrypt.micmask.Prefs.main(ctx).getFloat(PREF_GAIN, 1f).coerceIn(0.2f, 1.5f) }

    fun setGain(ctx: Context, g: Float) {
        gain = g.coerceIn(0.2f, 1.5f)
        com.taocrypt.micmask.Prefs.main(ctx).edit().putFloat(PREF_GAIN, gain).apply()
    }

    // ---------------------------------------------------------------- ประวัติที่เคยเล่น
    fun recent(ctx: Context): List<Item> = runCatching {
        val raw = com.taocrypt.micmask.Prefs.main(ctx).getString(PREF_HIST, "") ?: ""
        if (raw.isBlank()) emptyList() else {
            val arr = org.json.JSONArray(raw)
            val out = ArrayList<Item>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val u = o.optString("u")
                if (u.isNotBlank()) out.add(Item(o.optString("t"), o.optInt("s"), u, ""))
            }
            out
        }
    }.getOrDefault(emptyList())

    private fun saveRecent(ctx: Context, list: List<Item>) {
        val arr = org.json.JSONArray()
        for (it in list.take(20)) arr.put(org.json.JSONObject().put("t", it.title).put("s", it.seconds).put("u", it.url))
        com.taocrypt.micmask.Prefs.main(ctx).edit().putString(PREF_HIST, arr.toString()).apply()
    }

    fun remember(ctx: Context, item: Item) {
        val rest = recent(ctx).filter { it.url != item.url }
        saveRecent(ctx, listOf(item) + rest)
    }

    fun removeRecent(ctx: Context, url: String) { saveRecent(ctx, recent(ctx).filter { it.url != url }) }

    fun clearRecent(ctx: Context) { saveRecent(ctx, emptyList()) }

    private const val SR_OUT = 48000

    // ------------------------------------------------------------------ extractor init
    @Volatile private var inited = false
    private fun ensureInit() {
        if (inited) return
        synchronized(this) {
            if (inited) return
            NewPipe.init(NpDownloader())
            inited = true
        }
    }

    private class NpDownloader : Downloader() {
        override fun execute(request: Request): Response {
            val url = request.url()
            val conn = (URL(url).openConnection() as HttpURLConnection).apply {
                requestMethod = request.httpMethod()
                connectTimeout = 20000
                readTimeout = 30000
                instanceFollowRedirects = true
                for ((k, v) in request.headers()) if (v.isNotEmpty()) setRequestProperty(k, v.joinToString(", "))
            }
            return try {
                val body = request.dataToSend()
                if (body != null && body.isNotEmpty()) {
                    conn.doOutput = true
                    conn.outputStream.use { it.write(body) }
                }
                val code = conn.responseCode
                val txt = (if (code in 200..299) conn.inputStream else conn.errorStream)?.use { it.readBytes().toString(Charsets.UTF_8) } ?: ""
                val hdrs = HashMap<String, List<String>>()
                for ((k, v) in conn.headerFields) if (k != null) hdrs[k] = v
                Response(code, conn.responseMessage ?: "", hdrs, txt, conn.url.toString())
            } catch (e: IOException) {
                throw e
            } finally { conn.disconnect() }
        }
    }

    // ------------------------------------------------------------------ search
    /** ค้นหาเพลง/คลิป คืนสูงสุด [limit] รายการ */
    fun search(ctx: Context, query: String, limit: Int = 15): List<Item> {
        ensureInit()
        busy = tr("正在搜索…")
        try {
            val svc = ServiceList.YouTube
            val ex = svc.getSearchExtractor(query)
            ex.fetchPage()
            val out = ArrayList<Item>()
            val items: List<org.schabi.newpipe.extractor.InfoItem> = ex.initialPage.items.toList()
            var i = 0
            while (i < items.size && out.size < limit) {
                val info = items[i]; i++
                if (info is StreamInfoItem) {
                    val dur = info.duration
                    out.add(Item(info.name ?: "", if (dur > 0) dur.toInt() else 0, info.url ?: "", info.uploaderName ?: ""))
                }
            }
            L.i("YouTube ค้นหา '$query' → ${out.size} รายการ")
            if (out.isNotEmpty()) return out
        } catch (e: Throwable) {
            L.w("YouTube ค้นหาไม่สำเร็จ: ${e.message}")
        }
        busy = tr("正在搜索…")
        return try { AltSource.search(ctx, query, limit) } finally { busy = "" }
    }

    /** หาลิงก์เสียงที่ดีที่สุด (เอา m4a/aac ก่อน เพื่อถอดเสียงเสถียร) → url, title, lengthSec */
    /** ตัวเลือกสตรีมเสียง เรียงจากน่าจะเล่นได้สุด → รองลงมา (m4a ก่อน แล้วค่อย webm/อื่น) */
    private data class Cand(val url: String, val mime: String, val kbps: Int)

    private fun resolveAudioCandidates(ctx: Context, item: Item): Pair<List<Cand>, Pair<String, Int>> {
        val out = ArrayList<Cand>()
        var title = item.title
        var duration = item.seconds
        // 1) NewPipeExtractor (ผลลัพธ์ตรงที่สุด แต่ poToken ทำให้บางคลิปได้ลิงก์ที่เล่นไม่ได้)
        runCatching {
            ensureInit()
            val svc = ServiceList.YouTube
            val info = StreamInfo.getInfo(svc, item.url)
            title = info.name ?: title
            if (info.duration > 0) duration = info.duration.toInt()
            val streams = info.audioStreams.filter { !it.content.isNullOrBlank() }
            val progressive = streams.filter { it.deliveryMethod == DeliveryMethod.PROGRESSIVE_HTTP }
            fun cand(x: org.schabi.newpipe.extractor.stream.AudioStream) =
                Cand(x.content, x.format?.mimeType ?: "", x.averageBitrate)
            out += progressive.filter { it.format?.mimeType?.contains("mp4", true) == true }
                .sortedByDescending { it.averageBitrate }.map(::cand)
            out += progressive.filter { it.format?.mimeType?.contains("webm", true) == true }
                .sortedByDescending { it.averageBitrate }.map(::cand)
            out += streams.sortedByDescending { it.averageBitrate }.map(::cand)
        }.onFailure { L.w("YouTube resolve ไม่สำเร็จ: ${it.message}") }
        // 2) แหล่งสำรอง Piped / Invidious (จัดการ poToken ฝั่งเซิร์ฟเวอร์)
        val id = item.url.substringAfter("v=", "").substringBefore("&")
        runCatching {
            if (id.isNotBlank()) AltSource.audioUrls(ctx, id).forEach { out += Cand(it.first, it.second, 0) }
        }.onFailure { L.w("AltSource ไม่สำเร็จ: ${it.message}") }
        val all = out.distinctBy { it.url }
        if (all.isEmpty()) throw IllegalStateException(tr("没有找到这个视频的音轨"))
        L.i("YouTube '${title.take(36)}' → ${all.size} ทางเลือก (${all.count { it.kbps == 0 }} จากสำรอง)")
        return Pair(all, Pair<String, Int>(title ?: "", duration))
    }

    // ------------------------------------------------------------------ playback
    fun stop() {
        stopReq = true
        playing = ""
        busy = ""
        worker?.join(800); worker = null
        runCatching { MicInjector.stopExtra() }
        L.i("YouTube หยุดเล่น")
    }

    /** เล่นคลิปเข้าไมค์ (ต้องมีช่องไมค์/injection เปิดอยู่ ไม่งั้นเล่นไม่ได้) */
    fun play(ctx: Context, item: Item) {
        stop()
        stopReq = false
        playing = item.title
        val app = ctx.applicationContext
        resetProgress(item.seconds)
        loadGain(app)
        runCatching { remember(app, item) }
        worker = Thread({
            runCatching { playBlocking(app, item) }
                .onFailure { L.e("YouTube เล่นไม่สำเร็จ", it); busy = tr("出错：{0}", it.message ?: ""); playing = "" }
        }, "YtMusic").also { it.start() }
    }

    private fun playBlocking(ctx: Context, item: Item) {
        lastError = ""
        // r9: มีไฟล์ที่เคยเล่น/เคยโหลดไว้แล้ว → ใช้ไฟล์ในเครื่องก่อนเสมอ
        // (ปัญหา "เดี๋ยวเล่น เดี๋ยวไม่เล่น" มาจาก Piped/Invidious ล่ม และลิงก์ตรงถูก poToken บล็อก
        //  เพลงที่เคยเล่นได้จึงควรเปิดได้ทันทีโดยไม่ต้องพึ่งเน็ตอีก)
        val cached = cachedFileFor(ctx, item)
        if (cached != null) {
            busy = ""
            L.i("YouTube เล่นจากแคช: ${item.title.take(50)} (${cached.length() / 1024} KB)")
            do {
                decodeAndPush(cached)
                if (loop && !stopReq) resetProgress(durSec)
            } while (loop && !stopReq)
            lastError = ""
            if (!stopReq) playing = ""
            return
        }
        busy = tr("正在取音频流…")
        val (cands, meta) = resolveAudioCandidates(ctx, item)
        val title = meta.first
        if (meta.second > 0) durSec = meta.second
        var lastWhy = ""
        for ((idx, c) in cands.withIndex()) {
            if (stopReq) return
            try {
                // 边下边播：不等整个文件下完，数据够一小段就开声
                val dl = startDownload(ctx, c.url, item, idx)
                var waited = 0
                while (!dl.done && dl.bytes < 260_000L && !stopReq && waited < 200) { Thread.sleep(50); waited++ }
                if (stopReq) return
                if (dl.done && dl.bytes < 64_000L) throw IllegalStateException(dl.error.ifBlank { tr("下载失败") })
                busy = ""
                val src = if (dl.done) dl.file else dl.part
                L.i("YouTube เล่น: ${title.take(50)} [${c.mime} ${c.kbps}k] ${if (dl.done) "แคชแล้ว" else "สตรีม"} (${dl.bytes / 1024} KB)")
                do {
                    var startUs = 0L
                    while (!stopReq) {
                        startUs = decodePass(if (dl.done && dl.file.exists()) dl.file else src, startUs)
                        if (dl.done) break
                        Thread.sleep(200)
                    }
                    if (dl.done && dl.file.exists() && src != dl.file) runCatching { src.delete() }
                    if (dl.error.isNotEmpty() && startUs == 0L) throw IllegalStateException(dl.error)
                    if (loop && !stopReq) resetProgress(durSec)
                } while (loop && !stopReq)
                lastError = ""
                if (!stopReq) playing = ""
                return
            } catch (e: Throwable) {
                lastWhy = e.message ?: e.toString()
                L.w("YouTube แหล่งที่ ${idx + 1} (${c.mime}) ใช้ไม่ได้: $lastWhy")
                if (stopReq) return
                busy = tr("换下一个音源（{0}/{1}）…", idx + 2, cands.size)
            }
        }
        lastError = tr("无法播放：{0}", lastWhy.take(120)) + "\n" +
            tr("（ลิงก์ YouTube จำกัดชั่วคราว · แตะเพลงใน “最近播放” เพื่อลองอีกครั้ง）")
        busy = ""
        playing = ""
    }

    /** ไฟล์เสียงที่เคยโหลดสำเร็จของคลิปนี้ (ใช้เปิดซ้ำได้โดยไม่ต้องต่อเน็ต) */
    private fun cachedFileFor(ctx: Context, item: Item): File? {
        val dir = File(ctx.cacheDir, "music")
        if (!dir.isDirectory) return null
        val id = item.url.substringAfter("v=").substringBefore("&")
            .ifBlank { item.title.hashCode().toString() }
        val hits = dir.listFiles { f ->
            f.isFile && f.name.startsWith("yt_${id}_") && f.name.endsWith(".bin") && f.length() > 64 * 1024
        } ?: return null
        return hits.maxByOrNull { it.lastModified() }
    }

    /**
     * ดาวน์โหลดลงไฟล์ .part ไปเรื่อย ๆ (ไม่รอให้จบ) — ตัวเล่นจะเริ่มถอดเสียงทันทีที่ข้อมูลพอ
     * คืน File ที่กำลังโต; [done] ไว้ให้ตัวเล่นรู้ว่าดาวน์โหลดจบแล้วหรือยัง
     */
    private class Download(val file: File, val part: File) {
        @Volatile var done = false
        @Volatile var error: String = ""
        @Volatile var bytes = 0L
        @Volatile var total = -1L
    }

    private fun startDownload(ctx: Context, url: String, item: Item, idx: Int): Download {
        val dir = File(ctx.cacheDir, "music").also { it.mkdirs() }
        val id = item.url.substringAfter("v=").substringBefore("&").ifBlank { item.title.hashCode().toString() }
        val f = File(dir, "yt_${id}_$idx.bin")
        val dl = Download(f, File(dir, "yt_${id}_$idx.part"))
        if (f.exists() && f.length() > 64 * 1024) { dl.done = true; dl.bytes = f.length(); dl.total = f.length(); return dl }
        dl.part.delete()
        Thread({
            val conn = runCatching {
                (URL(url).openConnection() as HttpURLConnection).apply {
                    connectTimeout = 20000; readTimeout = 30000
                    setRequestProperty("User-Agent", "Mozilla/5.0")
                }
            }.getOrElse { dl.error = it.message ?: ""; dl.done = true; return@Thread }
            try {
                dl.total = conn.contentLengthLong
                conn.inputStream.use { i -> dl.part.outputStream().use { o ->
                    val b = ByteArray(1 shl 16)
                    while (!stopReq) {
                        val n = i.read(b); if (n < 0) break
                        o.write(b, 0, n); o.flush()
                        dl.bytes += n
                    }
                } }
                if (!stopReq) { dl.part.renameTo(f); dl.bytes = f.length() }
            } catch (e: Throwable) {
                dl.error = e.message ?: e.toString()
            } finally {
                conn.disconnect(); dl.done = true
            }
        }, "YtDownload").start()
        return dl
    }

    private fun cachedFile(ctx: Context, url: String, item: Item, idx: Int = 0): File {
        val dir = File(ctx.cacheDir, "music").also { it.mkdirs() }
        val id = item.url.substringAfter("v=").substringBefore("&").ifBlank { item.title.hashCode().toString() }
        return File(dir, "yt_${id}_$idx.bin")
    }

    /** ดาวน์โหลดค้างไว้ล่วงหน้า (เงียบ ๆ) เพื่อให้กดเล่นแล้วเล่นเลย */
    fun prefetch(ctx: Context, item: Item) {
        if (playing.isNotEmpty()) return
        Thread({
            runCatching {
                val (cands, _) = resolveAudioCandidates(ctx, item)
                val c = cands.firstOrNull() ?: return@runCatching
                val dl = startDownload(ctx, c.url, item, 0)
                while (!dl.done) Thread.sleep(200)
            }.onFailure { L.w("YouTube prefetch ไม่สำเร็จ: ${it.message}") }
        }, "YtPrefetch").start()
    }

    /** ถอดเสียงเป็น PCM แล้วดันเข้า injector ทีละ ~1 วิ (คุมด้วยคิวของ injector) */
    private fun decodeAndPush(file: File) { decodePass(file, 0L, retryGrowing = false) }

    /** เปิดไฟล์ (อาจยังโหลดไม่หมด) จาก sample [startUs] ไปจนสุด; คืน sampleTime ล่าสุดที่อ่าน  */
    private fun decodePass(file: File, startUs: Long, retryGrowing: Boolean = true): Long {
        val ex = MediaExtractor()
        ex.setDataSource(file.absolutePath)
        try {
            val ti = (0 until ex.trackCount).firstOrNull {
                ex.getTrackFormat(it).getString(MediaFormat.KEY_MIME)?.startsWith("audio/") == true
            } ?: throw IllegalStateException(tr("这个文件没有音轨"))
            ex.selectTrack(ti)
            if (startUs > 0) runCatching { ex.seekTo(startUs, MediaExtractor.SEEK_TO_CLOSEST_SYNC) }
            val fmt = ex.getTrackFormat(ti)
            val mime = fmt.getString(MediaFormat.KEY_MIME)!!
            val srcRate = fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE)
            val ch = fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT).coerceAtLeast(1)
            val codec = MediaCodec.createDecoderByType(mime)
            codec.configure(fmt, null, null, 0)
            codec.start()
            val rs = if (srcRate != SR_OUT) Resampler(srcRate, SR_OUT) else null
            val info = MediaCodec.BufferInfo()
            var inEos = false; var outEos = false
            var lastUs = startUs
            val pending = ShortArray(ch * srcRate) { 0 }   // ~1 วิ
            var pend = 0
            while (!outEos && !stopReq) {
                if (!inEos) {
                    val ii = codec.dequeueInputBuffer(10_000)
                    if (ii >= 0) {
                        val buf = codec.getInputBuffer(ii)!!
                        val n = ex.readSampleData(buf, 0)
                        if (n < 0) { codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM); inEos = true }
                        else { codec.queueInputBuffer(ii, 0, n, ex.sampleTime, 0); lastUs = ex.sampleTime; ex.advance() }
                    }
                }
                val oi = codec.dequeueOutputBuffer(info, 10_000)
                if (oi >= 0) {
                    val ob = codec.getOutputBuffer(oi)!!
                    ob.order(ByteOrder.LITTLE_ENDIAN)
                    val shorts = info.size / 2
                    val buf = ShortArray(shorts); ob.asShortBuffer().get(buf, 0, shorts)
                    codec.releaseOutputBuffer(oi, false)
                    // เก็บลง pending แล้วพอครบ 1 วิก็ดันออก
                    var i = 0
                    while (i < shorts) {
                        val can = (pending.size - pend) / ch
                        val take = minOf(can, (shorts - i) / ch)
                        for (k in 0 until take) {
                            var acc = 0
                            for (c in 0 until ch) acc += buf[i + k * ch + c].toInt()
                            pending[pend + k] = (acc / ch).toShort()
                        }
                        pend += take; i += take * ch
                        if (pend >= pending.size - ch) { pushPending(pending, pend, rs, srcRate); pend = 0 }
                    }
                    if (info.flags and MediaCodec.BUFFER_FLAG_END_OF_STREAM != 0) outEos = true
                } else if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    L.i("YouTube ตัวถอดเสียง: ${codec.outputFormat}")
                }
            }
            if (pend > 0 && !stopReq) pushPending(pending, pend, rs, srcRate)
            runCatching { codec.stop() }; codec.release()
            return lastUs
        } finally { runCatching { ex.release() } }
    }

    private fun pushPending(pcm: ShortArray, n: Int, rs: Resampler?, srcRate: Int) {
        val f = FloatArray(n) { pcm[it] / 32768f }
        val out = if (rs != null) rs.resample(f) else f
        val s = ShortArray(out.size) { (out[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
        var p = 0
        while (p < s.size && !stopReq) {
            val take = minOf(4800, s.size - p)          // 100 ms
            val part = ShortArray(take) { s[p + it] }
            val q = MicInjector.pushExtra(part, gain)
            if (q < 0) throw IllegalStateException(tr("麦克风通道没开（先开变声或普通模式）"))
            p += take
            pushedSamples += take
            // ตำแหน่งที่ผู้ฟังได้ยินจริง = ที่ดันเข้าไปแล้ว − ที่ยังค้างในคิวของ injector
            val queued = MicInjector.extraBuf().coerceAtLeast(0)
            playedMs = (pushedSamples * 1000L / SR_OUT - queued).coerceAtLeast(0L)
            if (durSec <= 0) durSec = (pushedSamples / SR_OUT).toInt()
            var guard = 0
            while (!stopReq && MicInjector.extraBuf() > 600 && guard++ < 300) Thread.sleep(20)
        }
    }

    /** ความยาวคลิปแบบ mm:ss */
    fun fmt(sec: Int): String = if (sec <= 0) "--:--" else "%d:%02d".format(sec / 60, sec % 60)
}
