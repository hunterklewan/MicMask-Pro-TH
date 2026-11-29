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

    fun start(ctx: Context) {
        if (running) return
        val app = ctx.applicationContext
        if (GeminiAi.apiKey(app).isEmpty()) { status = tr("还没填 Gemini API Key"); return }
        stop = false; running = true; status = tr("正在听…")
        th = Thread({
            runCatching { loop(app) }.onFailure { e ->
                L.e("AI 对话 停止: ${e.message}")
                status = tr("已停止：{0}", e.message ?: "")
            }
        }, "AiTalk").also { it.start() }
        L.i("AI 对话 เริ่ม: ${GeminiAi.chatModel(app)} + ${GeminiAi.ttsModel(app)} / ${GeminiAi.voice(app)}")
    }

    fun stop() {
        stop = true; running = false; status = ""
        th?.join(1200); th = null
        runCatching { MicInjector.stopExtra() }
        L.i("AI 对话 หยุด")
    }

    @SuppressLint("MissingPermission")
    private fun loop(ctx: Context) {
        val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val bufBytes = max(minBuf, FRAME * 2 * 8)
        val src = MediaRecorder.AudioSource.VOICE_RECOGNITION
        var rec = runCatching { AudioRecord(src, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes) }.getOrNull()
        if (rec == null || rec.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { rec?.release() }
            rec = AudioRecord(MediaRecorder.AudioSource.MIC, SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, bufBytes)
        }
        val r = rec ?: run { status = tr("麦克风打不开"); return }
        if (r.state != AudioRecord.STATE_INITIALIZED) { runCatching { r.release() }; status = tr("麦克风打不开"); return }
        r.startRecording()

        val frame = ShortArray(FRAME)
        val pre = ArrayDeque<ShortArray>()
        var seg = ArrayList<ShortArray>()
        var segMs = 0
        var voiced = 0
        var silMs = 0
        var hot = 0
        var lastReplyAt = 0L
        try {
            while (!stop) {
                var got = 0
                while (got < FRAME && !stop) {
                    val n = r.read(frame, got, FRAME - got)
                    if (n <= 0) break
                    got += n
                }
                if (got < FRAME / 2) { Thread.sleep(10); continue }
                var e = 0.0
                for (i in 0 until got) { val x = frame[i] / 32768f; e += x * x }
                val db = (10 * log10(max(e / got, 1e-9))).toFloat()

                if (segMs == 0) {
                    // ยังไม่เริ่มประโยค：เก็บ pre-roll
                    pre.addLast(frame.copyOf(got)); if (pre.size > PRE_MS / 20) pre.removeFirst()
                    if (db > GATE_DB) hot++ else hot = 0
                    if (hot >= 3) {
                        // เริ่มเก็บ：pre-roll + frames ที่ตามมา
                        seg = ArrayList(pre); segMs = seg.size * 20; pre.clear()
                        voiced = 60; silMs = 0; hot = 0
                    }
                    continue
                }
                seg.add(frame.copyOf(got)); segMs += 20
                if (db > SIL_DB) { silMs = 0; voiced += 20 } else silMs += 20
                val done = silMs >= SIL_MS || segMs >= MAX_MS
                if (!done) continue
                val keep = seg; val voicedMs = voiced; val totalMs = segMs
                seg = ArrayList(); segMs = 0; voiced = 0; silMs = 0
                if (voicedMs < MIN_MS) continue
                if (System.currentTimeMillis() - lastReplyAt < 1500) continue
                lastReplyAt = System.currentTimeMillis()
                status = tr("听到 {0} 秒 · 正在想…", "%.1f".format(totalMs / 1000f))
                speakBack(ctx, keep)
                status = if (stop) "" else tr("正在听…")
            }
        } finally {
            runCatching { r.stop() }; runCatching { r.release() }
        }
    }

    /** 一段人声 → Gemini ตอบ → TTS → ดันเข้ากล่องเสียงของ injector (หรือออกลำโพงถ้ายังไม่เปิดช่องไมค์) */
    private fun speakBack(ctx: Context, frames: List<ShortArray>) {
        val pcm = concat(frames)
        val reply = runCatching { GeminiAi.reply(ctx, pcm) }
            .onFailure { status = tr("AI 出错：{0}", it.message ?: ""); L.w("AI 对话 失败: ${it.message}") }
            .getOrNull() ?: return
        lastReply = reply
        status = tr("正在说：{0}", reply.take(28))
        val speech = runCatching { GeminiAi.tts48k(ctx, reply) }
            .onFailure { status = tr("TTS 出错：{0}", it.message ?: ""); L.w("AI TTS 失败: ${it.message}") }
            .getOrNull() ?: return
        if (speech.isEmpty()) return
        if (MicInjector.liveOn) playInjected(speech) else playSpeaker(speech)
    }

    private fun playInjected(pcm: ShortArray) {
        val chunk = 4800                               // 100 ms @48k
        var p = 0
        while (p < pcm.size && !stop) {
            val n = minOf(chunk, pcm.size - p)
            val part = ShortArray(n) { pcm[p + it] }
            val q = MicInjector.pushExtra(part)
            if (q < 0) { L.w("AI 对话 注入服务未连接，改外放"); playSpeaker(pcm); return }
            p += n
            // 前方积压超过 500 ms 就先等一等，避免把延迟越堆越长
            var guard = 0
            while (!stop && MicInjector.extraBuf() > 500 && guard++ < 200) Thread.sleep(20)
        }
        // 等队列播完再回去听，避免听到自己的声音
        var w = 0
        while (!stop && MicInjector.extraBuf() > 20 && w++ < 400) Thread.sleep(25)
        Thread.sleep(120)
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
