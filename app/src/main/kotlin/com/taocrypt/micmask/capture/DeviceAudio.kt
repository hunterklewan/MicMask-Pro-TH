package com.taocrypt.micmask.capture

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioPlaybackCaptureConfiguration
import android.media.AudioRecord
import android.media.projection.MediaProjection
import com.taocrypt.micmask.L
import com.taocrypt.micmask.inject.MicInjector
import com.taocrypt.micmask.tr

/**
 * แคป "เสียงที่เครื่องกำลังเล่น" (อื่น ๆ) เข้าไมค์ — MediaProjection + AudioPlaybackCapture
 *
 * ทำไมต้องมี: ทางดึงสตรีม YouTube ตรง ๆ เจอ poToken/403; วิธีที่แอปแปลหน้าจอ (และตัวอัดเสียงในเครื่อง)
 * ใช้กันคือขอ consent MediaProjection แล้วอัด playback ด้วย AudioPlaybackCaptureConfiguration
 * แล้วเอามาปล่อยเข้า injector — เพลงที่เล่นจากแอป YouTube จริง ๆ จึงไปถึงอีกฝั่งได้
 *
 * ข้อจำกัดที่ระบบบังคับ (android.media.AudioPlaybackCaptureConfiguration):
 *  - จับได้เฉพาะ usage MEDIA / GAME / UNKNOWN
 *  - **เสียงสาย/voice communication จับไม่ได้เด็ดขาด**, เ���ียง DRM (Spotify/Netflix) จับได้แต่จะได้ความเงียบ
 *  - แอปต้นทางที่ตั้ง allowAudioPlaybackCapture="false" จะจับไม่ได้ (ได้เสียงเงียบ)
 *  - ต้องมี foreground service ชนิด mediaProjection ตอนอัด (ทำใน LiveFloatService)
 */
object DeviceAudio {
    @Volatile var running = false; private set
    @Volatile var status: String = ""; private set
    @Volatile var gain: Float = 1f

    private const val SR = 48000
    private var rec: AudioRecord? = null
    private var thread: Thread? = null
    private var projection: MediaProjection? = null
    @Volatile private var stopReq = false
    /** r14: ปลายทางที่ต้องการฟังเสียงเครื่องด้วย (AI คุย) — ได้ chunk 48k mono ทุก 100 ms */
    @Volatile var tap: ((ShortArray) -> Unit)? = null
    /** r14: false = แคปไว้ให้ AI ฟังเฉย ๆ ไม่ดันเข้าไมค์ (กันเสียงเกมย้อนออกไปให้อีกฝ่าย) */
    @Volatile var echoToMic = true

    fun start(ctx: Context, proj: MediaProjection, gain: Float = 1f): Boolean {
        stop()
        this.gain = gain.coerceIn(0.1f, 2f)
        projection = proj
        val cfg = runCatching {
            AudioPlaybackCaptureConfiguration.Builder(proj)
                .addMatchingUsage(AudioAttributes.USAGE_MEDIA)
                .addMatchingUsage(AudioAttributes.USAGE_GAME)
                .addMatchingUsage(AudioAttributes.USAGE_UNKNOWN)
                .build()
        }.getOrElse { status = tr("创建抓音失败：{0}", it.message ?: ""); L.w("DeviceAudio config 失败: ${it.message}"); return false }

        val minBuf = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val r = runCatching {
            AudioRecord.Builder()
                .setAudioFormat(AudioFormat.Builder()
                    .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                    .setSampleRate(SR)
                    .setChannelMask(AudioFormat.CHANNEL_IN_MONO)
                    .build())
                .setBufferSizeInBytes(maxOf(minBuf, SR / 5 * 2 * 2))
                .setAudioPlaybackCaptureConfig(cfg)
                .build()
        }.getOrElse { status = tr("打开抓音失败：{0}", it.message ?: ""); L.w("DeviceAudio record 失败: ${it.message}"); return false }

        if (r.state != AudioRecord.STATE_INITIALIZED) {
            runCatching { r.release() }
            status = tr("抓音启动失败（可能被其他应用占用）")
            return false
        }
        rec = r
        stopReq = false; running = true; status = tr("正在抓取本机声音…")
        proj.registerCallback(object : MediaProjection.Callback() {
            override fun onStop() { L.i("DeviceAudio: ผู้ใช้/ระบบยกเลิกการแคป"); stop() }
        }, android.os.Handler(android.os.Looper.getMainLooper()))
        r.startRecording()
        thread = Thread({ pump(r) }, "DeviceAudio").also { it.start() }
        L.i("DeviceAudio เริ่มแคปเสียงเครื่อง (48k mono)")
        return true
    }

    private fun pump(r: AudioRecord) {
        val buf = ShortArray(SR / 10)                    // 100 ms
        try {
            while (!stopReq) {
                val n = r.read(buf, 0, buf.size)
                if (n <= 0) { Thread.sleep(10); continue }
                var p = 0
                while (p < n && !stopReq) {
                    val take = minOf(4800, n - p)
                    val part = ShortArray(take) { buf[p + it] }
                    runCatching { tap?.invoke(part) }
                    p += take
                    if (!echoToMic) continue
                    val q = MicInjector.pushExtra(part, gain)
                    if (q < 0) { status = tr("麦克风通道没开（先开变声或普通模式）"); stop(); return }
                    var guard = 0
                    while (!stopReq && MicInjector.extraBuf() > 500 && guard++ < 100) Thread.sleep(20)
                }
            }
        } catch (t: Throwable) {
            L.w("DeviceAudio หยุดกลางทาง: ${t.message}")
        } finally {
            status = ""
        }
    }

    fun stop() {
        stopReq = true
        thread?.join(600); thread = null
        rec?.let { r -> runCatching { r.stop() }; runCatching { r.release() } }
        rec = null
        projection?.let { p -> runCatching { p.stop() } }
        projection = null
        running = false; status = ""
        runCatching { MicInjector.stopExtra() }
        L.i("DeviceAudio หยุดแคป")
    }

    fun toggle(ctx: Context) { if (running) stop() else requestFrom(ctx) }

    /** ต้องเปิด Activity เพื่อขอ consent ของระบบ (MediaProjection) */
    fun requestFrom(ctx: Context) {
        runCatching {
            ctx.startActivity(android.content.Intent(ctx, com.taocrypt.micmask.MainActivity::class.java)
                .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                .putExtra("req_capture", true))
        }.onFailure { status = tr("无法打开抓音授权页"); L.w("DeviceAudio startActivity 失败: ${it.message}") }
    }
}
