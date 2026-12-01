package com.taocrypt.micmask.ai

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import com.taocrypt.micmask.L
import com.taocrypt.micmask.inject.MicInjector
import com.taocrypt.micmask.tr
import kotlin.math.log10
import kotlin.math.max
import kotlin.math.sqrt

/**
 * 「AI คุย」— โหมด AI ตอบคุยกับคนอื่น (fork r2)
 *
 * 1. เปิดไมค์ 16 kHz แล้วเฝ้าด้วย VAD (RMS) — มีคนพูดในห้อง/ในสาย → เก็บช่วงเสียง (สูงสุด 15 วิ)
 * 2. ส่งช่วงเสียงให้ Gemini (对话模型 ตัวเดียวทำ STT + คิดคำตอบ)
 * 3. ข้อความตอบ → Gemini TTS (24 kHz) → แปลงเป็น 48 kHz → ดันเข้า injector (TX_MUSIC_PUSH)
 *    = คนอีกฝั่งได้ยินเสียง AI เหมือนเป็นเสียงไมค์เรา
 * 4. ระหว่าง AI พูดจะหยุดฟัง (half duplex) กันไม่ให้ตอบวนกับเสียงตัวเอง
 *
 * ไม่ใช้ injection ได้: ตอนยังไม่เปิดช่องไมค์จะเล่นออกลำโพงให้ฟังทดสอบ
 */
object AiTalk {
    @Volatile var running = false; private set
    @Volatile var status: String = ""; private set
    @Volatile var lastReply: String = ""; private set
    /** r14: ขั้นตอนปัจจุบัน ให้ UI โชว์สถานะที่อ่านออก (listen/think/speak/err/"") */
    @Volatile var phase: String = ""; private set
    /** r14: AI ต้องขอสิทธิ์แคปเสียงเครื่องหรือไม่ (inMode เกี่ยวเสียงเครื่องแต่ยังไม่ได้แคป) */
    fun needsCapture(ctx: Context): Boolean =
        GeminiAi.inMode(ctx) != GeminiAi.IN_MIC && !com.taocrypt.micmask.capture.DeviceAudio.running

    private const val SR = 16000
    private const val FRAME = SR / 50                 // 20 ms
    private const val GATE_DB = -38f                  // เริ่มนับว่ามีคนพูด
    private const val SIL_DB = -45f                   // ต่ำกว่านี้ถือว่าเงียบ
    private const val SIL_MS = 700                    // เงียบต่อเนื่องเท่านี้ = จบประโยค
    private const val MIN_MS = 350                    // สั้นกว่านี้ไม่ส่ง
    private const val MAX_MS = 15000
    private const val PRE_MS = 200                    // ตัดหน้าเก็บไว้ก่อนเริ่มพูด

    private var th: Thread? = null
    @Volatile private var stop = false

    /** r14: AI กำลังพูดอยู่ → ทิ้งเฟรมที่เข้ามา (half duplex ครอบทั้งไมค์และเสียงเครื่อง) */
    @Volatile private var speaking = false

    // state ของ VAD ที่ยกออกมาเป็นฟิลด์ เพื่อให้ทั้งไมค์และเสียงเครื่อง (MediaProjection) ป้อนเข้า feeder เดียวกัน
    private val pre = ArrayDeque<ShortArray>()
    private var seg = ArrayList<ShortArray>()
    private var segMs = 0
    private var voiced = 0
    private var silMs = 0
    private var hot = 0
    private var lastReplyAt = 0L
    /** ตัวคูณ 48k→16k: เอา 1 ใน 3 ของแซมเปิล (เฉลี่ย 3 ตัวก่อน) */
    private val rsSrc = FloatArray(3)
    private var rsPhase = 0

    /** r9: เก็บสถานะล่าสุดไว้ไม่ให้ถูกทับด้วย 「กำลังฟัง…」— ก่อนหน้านี้ error ของ reply/TTS
     *  ถูกเขียนทับทันทีในบรรทัดถัดไป ผู้ใช้จึงเห็นแค่ "ฟังอย่างเดียว" โดยไม่รู้ว่าพังอะไร */
    @Volatile private var lastOk = true
    /** r9: ตัวนับ read ไม่ได้ข้อมูลติดกัน — ไมค์ถูกแอปอื่นยึด ต้องเปิด AudioRecord ใหม่ */
    private var deadReads = 0

    /** ปุ่ม «ทดสอบเสียงพูด»: ไม่ต้องพึ่งไมค์/คำตอบ AI — ยิง TTS ตรง ๆ ว่าฟังได้หรือไม่  */
    fun testVoice(ctx: Context): String {
        return try {
            val pcm = GeminiAi.tts48k(ctx, "สวัสดีค่ะ นี่คือเสียงทดสอบของ MicMask ฟังชัดไหม")
            if (pcm.isEmpty()) return "TTS ไม่มีข้อมูลเสียง"
            Thread {
                if (MicInjector.liveOn) playInjected(pcm) else playSpeaker(pcm)
            }.start()
            val where = if (MicInjector.liveOn) "เข้าวงจรไมค์" else "ออกลำโพง"
            "พูดออกแล้ว ${pcm.size * 1000L / 48000}ms · $where"
        } catch (e: Throwable) {
            L.w("ทดสอบเสียงพูดไม่สำเริ่ง: ${e.message}")
            "ผิดพลาด: ${e.message}"
        }
    }

    /** อ่านข้อความออกเสียง (ใช้กับ "AI ตอบแชท" → ปุ่ม 🔊, หรือป้อนเข้าถึงวงจรไมค์ถ้าเปิดอยู่) */
    fun speakText(ctx: Context, text: String) {
        runCatching {
            val pcm = GeminiAi.tts48k(ctx, text)
            if (pcm.isEmpty()) return@runCatching
            if (MicInjector.liveOn) playInjected(pcm) else playSpeaker(pcm)
        }.onFailure { L.w("speakText ไม่สำเร็จ: ${it.message}") }
    }

    fun start(ctx: Context) {
        if (running) return
        val app = ctx.applicationContext
        if (GeminiAi.apiKey(app).isEmpty()) { status = tr("还没填 Gemini API Key"); return }
        stop = false; running = true; status = tr("正在听…"); phase = "listen"
        // ค่าเริ่มต้นให้โทน «กวนตีน» (ผู้ใช้อยากให้ตอบสวนเพื่อนในเกม) — เปลี่ยนได้ใน ⚙
        if (!GeminiAi.hasPersona(ctx)) {
            runCatching { GeminiAi.setPersona(ctx, GeminiAi.personaById("sassy")!!.prompt) }
        }
        // 「ไม่เอาสียงเรา」: ตัดเสียงไมค์ออก เหลือแต่เสียง AI
        runCatching { MicInjector.setMuteVoice(GeminiAi.muteMe(app)) }
        // ต้องใช้เสียงเครื่องแต่ยังไม่ได้แคป → ขอสิทธิ์ MediaProjection ทันที (บอกสถานะให้เห็นชัด)
        if (needsCapture(app)) {
            status = tr("ขอสิทธิ์แคปเสียงเครื่อง…")
            phase = "needcap"
            runCatching { com.taocrypt.micmask.capture.DeviceAudio.requestFrom(app) }
        }
        if (!MicInjector.liveOn) L.w("AI 对话: ยังไม่ได้เปิดช่องไมค์ → คำตอบจะออกลำโพง")
        th = Thread({
            runCatching { loop(app) }.onFailure { e ->
                L.e("AI 对话 停止: ${e.message}")
                status = tr("已停止：{0}", e.message ?: "")
            }
        }, "AiTalk").also { it.start() }
        L.i("AI 对话 เริ่ม: ${GeminiAi.chatModel(app)} + ${GeminiAi.ttsModel(app)} / ${GeminiAi.voice(app)}")
    }

    fun stop() {
        stop = true; running = false; status = ""; phase = ""
        th?.join(1200); th = null
        runCatching { MicInjector.stopExtra() }
        runCatching { MicInjector.setMuteVoice(false) }
        L.i("AI 对话 หยุด")
    }

    @SuppressLint("MissingPermission")
    private fun openRecord(source: Int, bufBytes: Int): AudioRecord? {
        val r = runCatching {
            AudioRecord(source, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes)
        }.getOrNull() ?: return null
        if (r.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { r.release() }
            return null
        }
        return r
    }

    @SuppressLint("MissingPermission")
    private fun loop(ctx: Context) {
        // เฝ้าไว้: ถ้าผู้ใช้เพิ่งอนุญาตแคปเสียงเครื่องระหว่างที่ AI ทำงานอยู่ → ต่อ tap ให้เอง
        val watcher = Thread({
            while (!stop) {
                if (GeminiAi.inMode(ctx) != GeminiAi.IN_MIC && com.taocrypt.micmask.capture.DeviceAudio.running &&
                    com.taocrypt.micmask.capture.DeviceAudio.tap == null) {
                    attachDeviceTap(ctx)
                    status = if (phase == "needcap") tr("正在听…") else status
                    if (phase == "needcap") phase = "listen"
                }
                Thread.sleep(700)
            }
        }, "AiTapWatch").also { it.isDaemon = true; it.start() }
        val mic = GeminiAi.inMode(ctx) != GeminiAi.IN_DEVICE
        val dev = GeminiAi.inMode(ctx) != GeminiAi.IN_MIC
        if (dev) attachDeviceTap(ctx)
        if (!mic) {
            status = if (com.taocrypt.micmask.capture.DeviceAudio.running) tr("กำลังฟังเสียงเครื่อง…") else status
            try { while (!stop) Thread.sleep(120) } finally { com.taocrypt.micmask.capture.DeviceAudio.tap = null }
            return
        }
        val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufBytes = max(minBuf, FRAME * 2 * 8)
        val src = MediaRecorder.AudioSource.VOICE_RECOGNITION
        var rec = openRecord(src, bufBytes)
        if (rec == null) rec = openRecord(MediaRecorder.AudioSource.MIC, bufBytes)
        if (rec == null) { status = tr("麦克风打不开"); return }
        val r = rec
        r.startRecording()

        resetVad()
        val frame = ShortArray(FRAME)
        try {
            while (!stop) {
                var got = 0
                while (got < FRAME && !stop) {
                    val n = r.read(frame, got, FRAME - got)
                    if (n <= 0) break
                    got += n
                }
                if (got < FRAME / 2) {
                    deadReads++
                    Thread.sleep(10)
                    if (deadReads > 300) {
                        status = tr("麦克风被占用 · 已停止")
                        L.w("AI 对话: ไมค์ไม่ส่งข้อมูล 3 วิ (ถูกยึด/มีสายเข้า) — หยุด")
                        break
                    }
                    continue
                }
                deadReads = 0
                feed(ctx, frame, got)
            }
        } finally {
            runCatching { r.stop() }; runCatching { r.release() }
            com.taocrypt.micmask.capture.DeviceAudio.tap = null
        }
    }

    /** รับเสียงจาก DeviceAudio (เสียงเครื่อง/เกม) มาป้อน VAD ตัวเดียวกัน — ต้องแคปอยู่ก่อนแล้ว */
    private fun attachDeviceTap(ctx: Context) {
        if (!com.taocrypt.micmask.capture.DeviceAudio.running) {
            L.w("AI 对话: ยังไม่ได้แคปเสียงเครื่อง → ฟังแค่ไมค์")
            status = tr("ยังไม่ได้แคปเสียงเครื่อง · ฟังแค่ไมค์ (แตะ 🎧 ในเมนูลอย)")
            phase = "needcap"
            return
        }
        com.taocrypt.micmask.capture.DeviceAudio.tap = { chunk ->
            if (!stop) {
                val f = ShortArray(FRAME)
                var n = 0
                for (s in chunk) {
                    rsSrc[rsPhase] = s.toFloat(); rsPhase++
                    if (rsPhase == 3) {
                        rsPhase = 0
                        if (n < FRAME) f[n++] = ((rsSrc[0] + rsSrc[1] + rsSrc[2]) / 3f).toInt().toShort()
                    }
                }
                if (n > 0) {
                    if (n < FRAME) { val g = ShortArray(FRAME); System.arraycopy(f, 0, g, 0, n); feed(ctx, g, FRAME) }
                    else feed(ctx, f, n)
                }
            }
        }
        L.i("AI 对话: ต่อ tap เสียงเครื่อง (MediaProjection) แล้ว")
    }

    private fun resetVad() {
        pre.clear(); seg = ArrayList(); segMs = 0; voiced = 0; silMs = 0; hot = 0; lastReplyAt = 0L; deadReads = 0
    }

    /** โหมดเกม: ประโยคสั้นลง (6 วิ) และเว้นช่วง 3 วิ กันแย่งไมค์ทีม */
    private fun maxSegMs(ctx: Context) = if (GeminiAi.inGame(ctx)) 6000 else MAX_MS
    private fun minGapMs(ctx: Context) = if (GeminiAi.inGame(ctx)) 3000L else 1500L

    /** VAD + เก็บประโยค + เรียก AI — ใช้ร่วมกันทั้งไมค์และเสียงเครื่อง (เรียกจาก 2 เธรด) */
    @Synchronized
    private fun feed(ctx: Context, frame: ShortArray, got: Int) {
        if (speaking) return
        var e = 0.0
        for (i in 0 until got) { val x = frame[i] / 32768f; e += x * x }
        val db = (10 * log10(max(e / got, 1e-9))).toFloat()

        if (segMs == 0) {
            pre.addLast(frame.copyOf(got)); if (pre.size > PRE_MS / 20) pre.removeFirst()
            if (db > GATE_DB) hot++ else hot = 0
            if (hot >= 3) {
                seg = ArrayList(pre); segMs = seg.size * 20; pre.clear()
                voiced = 60; silMs = 0; hot = 0
            }
            return
        }
        seg.add(frame.copyOf(got)); segMs += 20
        if (db > SIL_DB) { silMs = 0; voiced += 20 } else silMs += 20
        val done = silMs >= SIL_MS || segMs >= maxSegMs(ctx)
        if (!done) return
        val keep = seg; val voicedMs = voiced; val totalMs = segMs
        seg = ArrayList(); segMs = 0; voiced = 0; silMs = 0
        if (voicedMs < MIN_MS) return
        // โหมดเกม: เว้นช่วงนานขึ้น กัน AI แย่งช่องเสียงทีม
        if (System.currentTimeMillis() - lastReplyAt < minGapMs(ctx)) return
        lastReplyAt = System.currentTimeMillis()
        status = tr("听到 {0} 秒 · 正在想…", "%.1f".format(totalMs / 1000f))
        phase = "think"
        speaking = true
        try { lastOk = speakBack(ctx, keep) } finally { speaking = false }
        if (!stop) {
            if (lastOk) { phase = "listen"; status = tr("正在听…") } else phase = "err"
        }
    }

    /** 一段人声 → Gemini ตอบ → TTS → ดันเข้ากล่องเสียงของ injector (หรือออกลำโพงถ้ายังไม่เปิดช่องไมค์).
     *  @return false เมื่อมี error (สถานะจะค้างไว้ให้ผู้ใช้เห็น ไม่ถูกล้างด้วย "กำลังฟัง…") */
    private fun speakBack(ctx: Context, frames: List<ShortArray>): Boolean {
        val pcm = concat(frames)
        val reply = runCatching { GeminiAi.reply(ctx, pcm) }
            .onFailure { status = tr("AI 出错：{0}", it.message ?: ""); L.w("AI 对话 失败: ${it.message}") }
            .getOrNull() ?: return false
        lastReply = reply
        status = tr("正在说：{0}", reply.take(28))
        phase = "speak"
        val speech = runCatching { GeminiAi.tts48k(ctx, reply) }
            .onFailure { status = tr("TTS 出错：{0}", it.message ?: ""); L.w("AI TTS 失败: ${it.message}") }
            .getOrNull() ?: return false
        if (speech.isEmpty()) {
            status = tr("TTS 出错：{0}", tr("没有音频"))
            return false
        }
        if (MicInjector.liveOn) playInjected(speech) else playSpeaker(speech)
        return true
    }

    /** r9: ตัวเลขคุมคิวเสียง AI ที่ดันเข้าไมค์
     *  ก่อนหน้านี้ push ทีละ 100 ms แล้วรอเฉพาะเมื่อคิวเกิน 500 ms ทำให้ช่วงต้นกระตุก
     *  (underrun) และพอคิวว่างก็เงียบไปเฉย ๆ — ตอนนี้ประคองคิวไว้ที่ ~400 ms ตลอด */
    private const val PUSH_MS = 40                       // ต่อการ push 1 ครั้ง
    private const val QUEUE_TARGET_MS = 400              // คิวเสียงเป้าหมาย (กันกระตุก)

    private fun playInjected(pcm: ShortArray) {
        val chunk = 48000 / 1000 * PUSH_MS             // 40 ms @48k
        var p = 0
        var noService = false
        while (!stop) {
            val q = MicInjector.extraBuf()
            if (q < 0) { noService = true; break }
            // ประคองคิวให้อยู่ใกล้ TARGET ตลอด (เติม 40 ms ต่อครั้ง ไม่หน่วง)
            if (p < pcm.size && q < QUEUE_TARGET_MS) {
                val n = minOf(chunk, pcm.size - p)
                val part = ShortArray(n) { pcm[p + it] }
                p += n
                if (MicInjector.pushExtra(part) < 0) { noService = true; break }
                continue
            }
            if (p >= pcm.size && q <= 20) break // ส่งครบและคิวใกล้หมด
            Thread.sleep(10)
        }
        if (noService) {
            L.w("AI 对话 注入服务未连接，改外放")
            playSpeaker(pcm)
            return
        }
        // รอคิวที่เหลือเล่นจบก่อนกลับไปฟัง (กัน AI ได้ยินเสียงตัวเอง)
        var w = 0
        while (!stop && MicInjector.extraBuf() > 20 && w++ < 400) Thread.sleep(25)
        Thread.sleep(80)
    }

    private fun playSpeaker(pcm: ShortArray) {
        val track = runCatching {
            AudioTrack.Builder()
                .setAudioAttributes(AudioAttributes.Builder()
                    .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
                .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(48000).setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(max(AudioTrack.getMinBufferSize(48000, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), 4800 * 2))
                .build()
        }.getOrNull() ?: return
        runCatching {
            track.play()
            var p = 0
            while (p < pcm.size && !stop) {
                val n = minOf(2400, pcm.size - p)
                track.write(pcm, p, n); p += n
            }
            track.stop()
        }
        runCatching { track.release() }
    }

    private fun concat(frames: List<ShortArray>): ShortArray {
        var n = 0; for (f in frames) n += f.size
        val out = ShortArray(n); var o = 0
        for (f in frames) { System.arraycopy(f, 0, out, o, f.size); o += f.size }
        return out
    }
}
