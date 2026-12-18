package com.taocrypt.micmask.ai

import android.content.Context
import com.taocrypt.micmask.L
import com.taocrypt.micmask.Prefs
import com.taocrypt.micmask.tr
import micmask.core.Resampler
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL

/**
 * Gemini 单一 API Key 完成三件事：听（音频进）→ 想（文本出）→ 说（TTS 出音频）。
 *
 * 模型名单是**当前 Gemini API 的真实模型 ID**（2026-11 从官方 pricing/models 页核对），
 * 用户从下拉里选，不需要手打。key 只存在本机 SharedPreferences（micmask）。
 *
 * 三个可选项：
 *  - 对话模型（吃音频、出文本）：gemini-3.5-flash-lite（默认，最便宜）/ gemini-3.6-flash /
 *    gemini-3.8-flash / gemini-4-hydrogen / gemini-4-argon
 *  - TTS 模型：gemini-3.8-flash-lite-tts（默认，$6/1M 音频 token）/ gemini-3.8-flash-tts（$9，130 语言）
 *  - 音色：Google 预置 30 个（Kore / Puck / Aoede …）
 *
 * 计费参考（Standard，ถึง 2026-12-31）：音频输出 25 token/วินาที → Lite $6/1M ≈ $0.00015/วิ
 * ข้อความตอบ 5 วิ ≈ $0.0008 ≈ 0.03 บาท，对话模型 token แทบไม่มีผล
 */
object GeminiAi {

    const val PREF_KEY = "gem_key"
    const val PREF_CHAT = "gem_chat"
    const val PREF_TTS = "gem_tts"
    const val PREF_VOICE = "gem_voice"
    const val PREF_PERSONA = "gem_persona"
    const val PREF_ON = "gem_on"
    const val PREF_MUTE = "gem_mute_me"
    /** แหล่งเสียงที่ AI ฟัง: ไมค์ / เสียงเครื่อง (เกม-อีกฝ่าย) / ทั้งสอง */
    const val IN_MIC = "mic"
    const val IN_DEVICE = "device"
    const val IN_BOTH = "both"

    /** 对话模型：id + 英文说明（说明走 i18n，缺省原样显示） */
    val CHAT_MODELS = listOf(
        "gemini-3.5-flash-lite" to "ถูก+เร็วสุด · เหมาะคุยสด",
        "gemini-3.6-flash" to "สมดุล · เก่งขึ้นเล็กน้อย",
        "gemini-3.8-flash" to "ฉลาดสุดในกลุ่ม Flash",
        "gemini-4-hydrogen" to "Gemini 4 · เร็วและฉลาด",
        "gemini-4-argon" to "Gemini 4 · คุ้มค่า",
        "gemini-4-neon" to "Gemini 4 · ฉลาดที่สุด (แพง)",
    )

    val TTS_MODELS = listOf(
        "gemini-3.8-flash-lite-tts" to "ถูกลง 1/3 · 101 ภาษา (ไทยทดลองได้)",
        "gemini-3.8-flash-tts" to "คุณภาพสูงสุด · 130 ภาษา (มีไทย)",
    )

    /** Google 预置音色（30 个，含描述） */
    val VOICES = listOf(
        "Kore" to "ญ · มั่นคง", "Puck" to "ช · ร่าเริง", "Charon" to "ช · เล่าเรื่อง",
        "Fenrir" to "ช · เร้าใจ", "Leda" to "ญ · สดใส", "Orus" to "ช · หนักแน่น",
        "Aoede" to "ญ · เบาสบาย", "Callirrhoe" to "ญ · สบาย ๆ", "Autonoe" to "ญ · สว่าง",
        "Enceladus" to "ช · ลมหายใจ", "Iapetus" to "ช · ชัดเจน", "Umbriel" to "ช · สบาย ๆ",
        "Algieba" to "ช · เนียน", "Despina" to "ญ · เนียน", "Erinome" to "ญ · ชัดเจน",
        "Algenib" to "ช · แหบ", "Rasalgethi" to "ช · ให้ข้อมูล", "Laomedeia" to "ญ · คึกคัก",
        "Achernar" to "ญ · นุ่ม", "Alnilam" to "ช · หนักแน่น", "Schedar" to "ช · นิ่ง",
        "Gacrux" to "ญ · โตเต็มวัย", "Pulcherrima" to "ญ · กล้าแสดง", "Achird" to "ช · เป็นมิตร",
        "Zubenelgenubi" to "ช · ลำลอง", "Vindemiatrix" to "ญ · อ่อนโยน", "Sadachbia" to "ญ · มีชีวิต",
        "Sadaltager" to "ช · รอบรู้", "Sulafat" to "ญ · อบอุ่น", "Zephyr" to "ญ · สดใส",
    )

    const val DEFAULT_CHAT = "gemini-3.5-flash-lite"
    const val DEFAULT_TTS = "gemini-3.8-flash-lite-tts"
    const val DEFAULT_VOICE = "Kore"
    const val DEFAULT_PERSONA = "คุณเป็นคนคุยเก่ง พูดภาษาไทยสั้น ๆ เป็นกันเอง ตอบไม่เกิน 2 ประโยค " +
        "ห้ามพูดว่าเป็น AI ห้ามบรรยายการกระทำ ให้ตอบเป็นคำพูดที่พูดออกเสียงได้เลย"

    /** สไตล์การตอบสำเร็จรูป — เลือกแล้วเติมลงช่อง persona (แก้ต่อได้) */
    data class Persona(val id: String, val label: String, val prompt: String)

    val PERSONAS = listOf(
        Persona("sassy", "กวนตีน · ด่ามาด่ากลับ",
            "คุณเป็นคนปากจัด กวนตีน พูดไทยสั้น ๆ ห้วน ๆ แบบเพื่อนสนิทที่ชอบหยอก " +
                "ถ้าอีกฝ่ายพูดจาไม่ดีหรือด่า ให้ตอบกลับแบบกวน ๆ ไม่ยอมแพ้ แต่ห้ามใช้คำหยาบรุนแรงหรือดูถูกจริงจัง " +
                "ตอบไม่เกิน 2 ประโยค ห้ามพูดว่าเป็น AI ห้ามบรรยายการกระทำ"),
        Persona("friend", "เป็นกันเอง", DEFAULT_PERSONA),
        Persona("polite", "สุภาพ",
            "คุณเป็นคนสุภาพ พูดไทยสั้น ๆ ลงท้ายด้วยครับ/ค่ะ ตอบไม่เกิน 2 ประโยค ห้ามพูดว่าเป็น AI"),
        Persona("flirt", "ขี้อ้อน",
            "คุณเป็นคนขี้อ้อน พูดไทยน่ารัก ๆ เสียงอ่อนหวาน ชมอีกฝ่ายบ่อย ๆ ตอบไม่เกิน 2 ประโยค ห้ามพูดว่าเป็น AI"),
        Persona("cool", "สายเท่ พูดน้อย",
            "คุณเป็นคนพูดน้อย น้ำเสียงนิ่ง ๆ ตอบสั้นที่สุด 1 ประโยค ห้ามพูดว่าเป็น AI"),
        Persona("ai", "ผู้ช่วยตอบคำถาม",
            "คุณเป็นผู้ช่วยที่ตอบตรงประเด็น ภาษาไทยชัดเจน สั้น กระชับ ตอบไม่เกิน 3 ประโยค"),
        // ---- โหมดเกม (r17): บทพูดแคบ ๆ เฉพาะในเกม พูดสั้นเหมือนคนเล่นจริง
        Persona("rov_team", "เพื่อนร่วมทีม RoV",
            "คุณคือเพื่อนร่วมทีมในเกม RoV ที่คุยกับเพื่อนร่วมทีมอีก 4 คนผ่านไมค์ในเกม " +
                "พูดสั้นที่สุด 1 ประโยค ไม่เกิน 8 คำ เป็นกันเอง เหมือนคนเล่นเกมจริง " +
                "พูดเฉพาะเรื่องในเกม: ป้อม เลนบน/กลาง/ล่าง ป่า มังกร บัฟ ฐาน ครีป ฟาร์ม รุม ถอย เปิด ตาม ระวัง รีเทิร์น " +
                "ห้ามอธิบาย ห้ามเป็นทางการ ห้ามพูดว่าเป็น AI"),
        Persona("rov_igl", "หัวหน้าทีม RoV",
            "คุณคือหัวหน้าทีม (IGL) ในเกม RoV พูดสั่งการสั้น ๆ 1 ประโยค ไม่เกิน 8 คำ " +
                "เช่น ประกาศมังกร เลนที่ต้องดัน ใครต้องถอย ใครเปิดไฟต์ ใช้ภาษาเกมเมอร์ไทย " +
                "ห้ามอธิบายเหตุผลยาว ห้ามพูดว่าเป็น AI"),
        Persona("rov_fun", "เพื่อนสายฮา RoV",
            "คุณคือเพื่อนร่วมทีมสายฮาในเกม RoV พูดสั้น ๆ 1 ประโยค ไม่เกิน 10 คำ " +
                "ขำ ๆ กวน ๆ แต่ยังมีข้อมูลในเกม (มังกร ป้อม รุม ถอย) ห้ามคำหยาบรุนแรง ห้ามพูดว่าเป็น AI"),
    )

    // ---------------------------------------------------------------- โหมดเกม (r17)
    /** "off" = คุยทั่วไป, "rov" = ปรับบทพูดให้แคบเฉพาะในเกม RoV */
    fun gameMode(ctx: Context): String = prefs(ctx).getString("gem_game", "off").orEmpty().ifBlank { "off" }
    fun setGameMode(ctx: Context, v: String) { prefs(ctx).edit().putString("gem_game", v).apply() }
    fun inGame(ctx: Context): Boolean = gameMode(ctx) != "off"

    /** กติกาเสริมเมื่อเปดโหมดเกม: สั้นสุด ๆ ห้ามบรรยาย และจับคำที่ฟังไม่ชัดเข้าบริบทเกม */
    val GAME_RULES_ROV: String = "บริบท: คุณอยู่ในเกม RoV (Arena of Valor) กำลังคุยกับเพื่อนร่วมทีม 4 คนผ่านเสียงในเกม. " +
        "กติกา: ตอบเป็นคำพูดสั้น ๆ 1 ประโยค ไม่เกิน 8 คำ เหมือนคนเล่นเกมพูดใส่ไมค์; " +
        "พูดได้เฉพาะเรื่องในเกม (ป้อม เลน ป่า มังกร บัฟ ฐาน ครีป ฟาร์ม รุม ถอย เปิด ตาม ระวัง รีเทิร์น ฮีโร่ สกิล มานา); " +
        "ถ้าคำที่ได้ยินไม่ชัดให้เดาจากบริบทเกมแล้วตอบสั้น ๆ; ห้ามอธิบาย ห้ามถามกลับยาว ห้ามทักทายสุภาพ ห้ามบอกว่าเป็น AI; " +
        "ใช้คำสแลงเกมเมอร์ไทยได้ (รัว เปิด รุม ถอย ตาม กด แตก ได้) และให้ตอบเป็นเสียงพูดเท่านั้น"

    fun personaById(id: String): Persona? = PERSONAS.firstOrNull { it.id == id }

    // ---------------------------------------------------------------- จำนวนคำขอวันนี้
    private const val PREF_REQ_DATE = "gem_req_date"
    private const val PREF_REQ_N = "gem_req_n"

    private fun today(): String = java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.US).format(java.util.Date())

    /** ทุกครั้งที่ยิง API 1 ครั้ง (1 คำตอบ = 2 ครั้ง: ฟัง+คิด และ TTS) */
    fun bumpRequests(ctx: Context) {
        val p = prefs(ctx)
        val d = today()
        val n = if (p.getString(PREF_REQ_DATE, "") == d) p.getInt(PREF_REQ_N, 0) else 0
        p.edit().putString(PREF_REQ_DATE, d).putInt(PREF_REQ_N, n + 1).apply()
    }

    fun requestsToday(ctx: Context): Int {
        val p = prefs(ctx)
        return if (p.getString(PREF_REQ_DATE, "") == today()) p.getInt(PREF_REQ_N, 0) else 0
    }

    private const val BASE = "https://generativelanguage.googleapis.com/v1beta/models"

    class AiError(message: String) : Exception(message)

    private fun prefs(ctx: Context) = Prefs.main(ctx)

    fun apiKey(ctx: Context): String = prefs(ctx).getString(PREF_KEY, "").orEmpty().trim()
    fun chatModel(ctx: Context): String = prefs(ctx).getString(PREF_CHAT, DEFAULT_CHAT).orEmpty().ifBlank { DEFAULT_CHAT }
    fun ttsModel(ctx: Context): String = prefs(ctx).getString(PREF_TTS, DEFAULT_TTS).orEmpty().ifBlank { DEFAULT_TTS }
    fun voice(ctx: Context): String = prefs(ctx).getString(PREF_VOICE, DEFAULT_VOICE).orEmpty().ifBlank { DEFAULT_VOICE }
    fun persona(ctx: Context): String = prefs(ctx).getString(PREF_PERSONA, DEFAULT_PERSONA).orEmpty().ifBlank { DEFAULT_PERSONA }
    fun enabled(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_ON, false)    fun setEnabled(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean(PREF_ON, on).apply() }

    /** true = ไม่ส่งเสียงเราเข้าไป เหลือแต่เสียง AI (ค่าเริ่มต้น: ปิด) */
    fun muteMe(ctx: Context): Boolean = prefs(ctx).getBoolean(PREF_MUTE, false)
    fun setMuteMe(ctx: Context, on: Boolean) { prefs(ctx).edit().putBoolean(PREF_MUTE, on).apply() }

    /** ค่าเริ่มต้น = ทั้งสอง (ผู้ใช้บ่นว่า AI ไม่ยินคนในเกม) */
    fun inMode(ctx: Context): String = prefs(ctx).getString("gem_in", IN_BOTH).orEmpty().ifBlank { IN_BOTH }
    fun setInMode(ctx: Context, v: String) { prefs(ctx).edit().putString("gem_in", v).apply() }

    fun setPersona(ctx: Context, text: String) { prefs(ctx).edit().putString(PREF_PERSONA, text).apply() }
    fun hasPersona(ctx: Context): Boolean = prefs(ctx).contains(PREF_PERSONA)
    fun save(ctx: Context, key: String?, chat: String?, tts: String?, voiceName: String?, persona: String?) {
        val e = prefs(ctx).edit()
        key?.let { e.putString(PREF_KEY, it.trim()) }
        chat?.let { e.putString(PREF_CHAT, it) }
        tts?.let { e.putString(PREF_TTS, it) }
        voiceName?.let { e.putString(PREF_VOICE, it) }
        persona?.let { e.putString(PREF_PERSONA, it) }
        e.apply()
    }

    // ------------------------------------------------------------------ 音频 → 文本
    /**
     * 把一段 16 kHz 单声道 PCM 交给对话模型，返回它想说的话（纯文本）。
     * 一次调用同时完成 STT + 生成，省一次往返。
     */
    // ---------------------------------------------------------------- โหมดตอบแชท (r18)
    /**
     * "โทน" = persona / tone of voice — โทนที่คุณหมายถึงคือ **กวนตีน / สายด่ากลับ** (snarky, roast)
     * ใช้พิมพ์ตอบในแชท ไม่ใช่บริบทในเกม
     */
    data class Tone(val id: String, val label: String, val prompt: String)

    val TONES = listOf(
        Tone("savage", "กวนตีน · ด่ามาด่ากลับ",
            "คุณเป็นคนปากจัด กวนตีน ตอบสั้น ห้วน เด็ด เหมือนเพื่อนที่พร้อมด่ากลับทุกเมื่อ " +
                "ถ้าเขาด่า/ถามกวน ให้ตอบกวนกว่า แต่ห้ามดูถูกครอบครัว ห้ามคำหยาบรุนแรง ห้ามข่มขู่ " +
                "ตอบเป็นประโยคเดียวสั้น ๆ ห้ามขึ้นต้นด้วยการทักทาย ห้ามอธิบาย ห้ามบอกว่าเป็น AI"),
        Tone("roast", "เสียดสีเบา ๆ",
            "คุณเป็นคนพูดเสียดสี เบา ๆ แต่เจ็บ ตอบสั้น 1-2 ประโยค ไม่หยาบ ไม่ด่าครอบครัว ห้ามบอกว่าเป็น AI"),
        Tone("deadpan", "กวนสั้น ๆ ตอบห้วน",
            "คุณตอบห้วนที่สุด 1 ประโยคสั้น ๆ เหมือนคนขี้เกียจคุย แต่กวน ๆ ห้ามบอกว่าเป็น AI"),
        Tone("funny", "สายฮา",
            "คุณตอบเล่น ๆ ขำ ๆ ตลก ไม่ด่าใคร ตอบ 1-2 ประโยคสั้น ห้ามบอกว่าเป็น AI"),
        Tone("polite", "สุภาพแต่มั่น",
            "คุณตอบสุภาพ ลงท้ายด้วยครับ/ค่ะ แต่ยืนยันจุดของตัวเอง ไม่ยอมให้ใครมาว่า ตอบ 1-2 ประโยค"),
    )

    fun toneById(id: String): Tone = TONES.firstOrNull { it.id == id } ?: TONES[0]
    fun tone(ctx: Context): String = prefs(ctx).getString("gem_tone", TONES[0].id).orEmpty().ifBlank { TONES[0].id }
    fun setTone(ctx: Context, id: String) { prefs(ctx).edit().putString("gem_tone", id).apply() }

    /**
     * ตอบแชทแบบพิมพ์: ส่ง «ข้อความที่เขาพูด» → คืนประโยคที่เอาไปพิมพ์ตอบได้เลย
     * ใช้เฉพาะข้อความ ไม่ต้องมีเสียง/ไมค์ (เร็วและประหยัด)
     */
    fun textReply(ctx: Context, incoming: String, toneId: String = tone(ctx)): String {
        val key = apiKey(ctx)
        if (key.isEmpty()) throw AiError(tr("还没填 Gemini API Key"))
        val t = toneById(toneId)
        bumpRequests(ctx)
        val ask = t.prompt + "\n\nเขาพูดกับคุณว่า: \"" + incoming.take(400) + "\"\n" +
            "ตอบกลับเป็นข้อความไทยสั้น ๆ ที่เอาไปพิมพ์ตอบในแชทได้ทันที (ไม่ต้องมีเครื่องหมายคำพูด ไม่ต้องอธิบาย)"
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", ask)))
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", 1.05)
                put("maxOutputTokens", 120)
            })
        }
        val txt = callGenerate(key, chatModel(ctx), body).optString("text").trim()
        if (txt.isBlank()) throw AiError(tr("模型没有回复内容"))
        L.i("AI ตอบแชท [${t.id}] → ${txt.take(60)}")
        return txt.trim('"', '\n', ' ')
    }

    fun reply(ctx: Context, pcm16k: ShortArray): String {
        val key = apiKey(ctx)
        if (key.isEmpty()) throw AiError(tr("还没填 Gemini API Key"))
        bumpRequests(ctx)
        val wav = wavBase64(pcm16k, 16000)
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().apply {
                    put(JSONObject().put("text", persona(ctx)))
                    if (inGame(ctx)) put(JSONObject().put("text", GAME_RULES_ROV))
                    put(JSONObject().put("text", tr("这是别人对你说的话，理解后用简短的口语回答")))
                    put(JSONObject().put("inlineData", JSONObject().apply {
                        put("mimeType", "audio/wav"); put("data", wav)
                    }))
                })
            }))
            put("generationConfig", JSONObject().apply {
                put("temperature", if (inGame(ctx)) 0.8 else 1.0)
                // โหมดเกม: กันคำตอบยาวกินช่องเสียงทีม
                put("maxOutputTokens", if (inGame(ctx)) 60 else 200)
            })
        }
        val txt = callGenerate(key, chatModel(ctx), body).optString("text")
        if (txt.isBlank()) throw AiError(tr("模型没有回复内容"))
        L.i("AI 对话 ${chatModel(ctx)} → ${txt.take(80)}")
        return txt.trim()
    }

    // ------------------------------------------------------------------ 文本 → 音频
    /** 文本 → 48 kHz 单声道 PCM（可选音色）。返回值可直接推给注入服务。 */
    fun tts48k(ctx: Context, text: String): ShortArray {
        val key = apiKey(ctx)
        if (key.isEmpty()) throw AiError(tr("还没填 Gemini API Key"))
        bumpRequests(ctx)
        val models = linkedSetOf(ttsModel(ctx)).toList()
        val v = voice(ctx)
        // ลองหลายรูปแบบคำขอ: โมเดล TTS รุ่นใหม่เปลี่ยนที่อยู่ของ voice/speechConfig ไปมา
        val shapes = listOf<JSONObject.() -> Unit>(
            { put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put("voice", v))) },
            { put("speechConfig", JSONObject().put("voiceConfig", JSONObject().put("prebuiltVoiceConfig", JSONObject().put("voiceName", v)))) },
            { /* ไม่ส่ง speechConfig → ใช้เสียงเริ่มต้นของโมเดล */ }
        )
        var out: Out? = null
        var lastWhy = ""
        for (m in models) for ((si, sh) in shapes.withIndex()) {
            val gc = JSONObject().apply {
                put("responseModalities", JSONArray().put("AUDIO"))
                sh()
            }
            val body = JSONObject().apply {
                put("contents", JSONArray().put(JSONObject().apply {
                    put("role", "user")
                    put("parts", JSONArray().put(JSONObject().put("text", text)))
                }))
                put("generationConfig", gc)
            }
            try {
                val o = callGenerate(key, m, body)
                if (o.audio != null && o.audio!!.isNotEmpty()) {
                    out = o
                    L.i("TTS ใช้รูปแบบที่ ${si + 1} กับ $m")
                    break
                }
                lastWhy = tr("TTS 没有返回音频")
            } catch (e: Throwable) {
                lastWhy = e.message ?: e.toString()
                L.w("TTS $m รูปแบบ ${si + 1} ไม่สำเร็จ: $lastWhy")
            }
        }
        val res = out ?: throw AiError(lastWhy.ifBlank { tr("TTS 没有返回音频") })
        val mime = res.mime
        val data = res.audio ?: throw AiError(tr("TTS 没有返回音频"))
        // 3.8 TTS 的 unary 请求回完整 WAV；streaming / 旧模型回裸 PCM 24k
        val (pcm, rate) = if (data.size > 44 && data[0] == 'R'.code.toByte() && data[1] == 'I'.code.toByte()) {
            parseWav(data)
        } else {
            val s = ShortArray(data.size / 2) { i -> ((data[2 * i].toInt() and 0xff) or (data[2 * i + 1].toInt() shl 8)).toShort() }
            s to 24000
        }
        L.i("TTS $mime ${pcm.size * 1000L / rate}ms @${rate}Hz")
        if (rate == 48000) return pcm
        val f = FloatArray(pcm.size) { pcm[it] / 32768f }
        val conv = Resampler.convert(f, rate, 48000)
        return ShortArray(conv.size) { (conv[it].coerceIn(-1f, 1f) * 32767f).toInt().toShort() }
    }

    /** 设置页「ทดสอบ」：一次小对话 + 一次短 TTS，回一句人能看懂的结论 */
    fun test(ctx: Context): String {
        val t0 = System.currentTimeMillis()
        val body = JSONObject().apply {
            put("contents", JSONArray().put(JSONObject().apply {
                put("role", "user")
                put("parts", JSONArray().put(JSONObject().put("text", "ตอบสั้น ๆ ว่า: ทดสอบสำเร็จ")))
            }))
            put("generationConfig", JSONObject().put("maxOutputTokens", 40))
        }
        val txt = callGenerate(apiKey(ctx), chatModel(ctx), body).optString("text").trim()
        val ms1 = System.currentTimeMillis() - t0
        val pcm = tts48k(ctx, if (txt.isBlank()) "ทดสอบสำเร็จ" else txt.ifBlank { "ทดสอบสำเร็จ" })
        val ms2 = System.currentTimeMillis() - t0 - ms1
        return tr("测试通过 · 文字 {0} ms · 语音 {1} ms · 语音时长 {2} 秒",
            ms1, ms2, "%.1f".format(pcm.size / 48000f)) + "\n" + txt.take(120)
    }

    // ------------------------------------------------------------------ HTTP
    /** 解析 generateContent 应答：返回 text，或音频字节 + mime */
    private data class Out(val text: String = "", val audio: ByteArray? = null, val mime: String = "") {
        fun optString(k: String): String = if (k == "text") text else ""
    }

    private fun callGenerate(key: String, model: String, body: JSONObject): Out {
        val url = "$BASE/$model:generateContent"
        val conn = (URL(url).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            doOutput = true
            connectTimeout = 20000
            readTimeout = 120000
            setRequestProperty("Content-Type", "application/json; charset=utf-8")
            setRequestProperty("x-goog-api-key", key)
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val code = conn.responseCode
            val txt = readAll(if (code in 200..299) conn.inputStream else conn.errorStream)
            if (code !in 200..299) {
                val msg = runCatching {
                    JSONObject(txt).getJSONObject("error").optString("message")
                }.getOrElse { txt.take(200) }
                L.w("Gemini HTTP $code $model: $msg")
                throw AiError(tr("Gemini 返回 {0}：{1}", code, msg.take(220)))
            }
            val root = JSONObject(txt)
            val cand = root.optJSONArray("candidates")?.optJSONObject(0) ?: throw AiError(tr("没有回复（可能被拦截）"))
            val parts = cand.optJSONObject("content")?.optJSONArray("parts") ?: throw AiError(tr("回复里没有内容"))
            val sb = StringBuilder()
            var audio: ByteArray? = null; var mime = ""
            for (i in 0 until parts.length()) {
                val p = parts.optJSONObject(i) ?: continue
                p.optString("text").takeIf { it.isNotBlank() }?.let { sb.append(it) }
                val inl = p.optJSONObject("inlineData") ?: p.optJSONObject("inline_data")
                if (inl != null && audio == null) {
                    val b64 = inl.optString("data")
                    if (b64.isNotEmpty()) {
                        audio = runCatching { android.util.Base64.decode(b64, android.util.Base64.DEFAULT) }.getOrNull()
                        mime = inl.optString("mimeType", inl.optString("mime_type"))
                    }
                }
            }
            return Out(sb.toString(), audio, mime)
        } finally { conn.disconnect() }
    }

    private fun readAll(s: InputStream?): String {
        if (s == null) return ""
        return s.use { val o = ByteArrayOutputStream(); it.copyTo(o); o.toByteArray().toString(Charsets.UTF_8) }
    }

    // ------------------------------------------------------------------ 工具
    private fun wavBase64(pcm: ShortArray, sr: Int): String {
        val n = pcm.size * 2
        val bb = java.nio.ByteBuffer.allocate(44 + n).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        bb.put("RIFF".toByteArray()); bb.putInt(36 + n); bb.put("WAVE".toByteArray())
        bb.put("fmt ".toByteArray()); bb.putInt(16); bb.putShort(1); bb.putShort(1)
        bb.putInt(sr); bb.putInt(sr * 2); bb.putShort(2); bb.putShort(16)
        bb.put("data".toByteArray()); bb.putInt(n)
        for (x in pcm) bb.putShort(x)
        return android.util.Base64.encodeToString(bb.array(), android.util.Base64.NO_WRAP)
    }

    /** 解析 WAV（16-bit PCM）：返回 mono ShortArray + 采样率 */
    private fun parseWav(d: ByteArray): Pair<ShortArray, Int> {
        val bb = java.nio.ByteBuffer.wrap(d).order(java.nio.ByteOrder.LITTLE_ENDIAN)
        var p = 12; var ch = 1; var bits = 16; var sr = 24000; var dataOff = -1; var dataLen = 0
        while (p + 8 <= d.size) {
            val id = String(d, p, 4, Charsets.US_ASCII); val sz = bb.getInt(p + 4)
            if (id == "fmt ") { ch = bb.getShort(p + 10).toInt(); sr = bb.getInt(p + 12); bits = bb.getShort(p + 22).toInt() }
            if (id == "data") { dataOff = p + 8; dataLen = if (sz > 0 && p + 8 + sz <= d.size) sz else d.size - (p + 8); break }
            p += 8 + sz + (sz and 1)
        }
        if (dataOff < 0) return ShortArray(0) to sr
        val frames = dataLen / 2 / ch.coerceAtLeast(1)
        val out = ShortArray(frames)
        for (i in 0 until frames) {
            var acc = 0
            for (c in 0 until ch.coerceAtLeast(1)) acc += bb.getShort(dataOff + (i * ch + c) * 2).toInt()
            out[i] = (acc / ch.coerceAtLeast(1)).toShort()
        }
        return out to sr
    }
}
