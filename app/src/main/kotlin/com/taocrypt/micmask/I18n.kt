package com.taocrypt.micmask

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import java.util.Locale

/**
 * Runtime UI translation. Chinese literals in the source are the lookup keys
 * (placeholders are written as {0}{1}…). Thai and English are loaded from
 * assets/i18n/th.json and assets/i18n/en.json; missing entries fall back to
 * English, then to the original Chinese key.
 *
 * - Language preference: prefs "ui", int "lang":
 *   0 follow system (Thai for th, English for non-Chinese), 1 简体中文, 2 English, 3 ไทย
 * - State lives in Compose mutableState, so screens using [tr] recompose after a switch.
 * - Shell/injection processes don't call [init] and stay Chinese; logs are not translated.
 */
object I18n {
    const val PREFS = "ui"
    const val KEY = "lang"

    /** 0 follow system, 1 Simplified Chinese, 2 English, 3 Thai */
    var lang by mutableIntStateOf(0); private set
    /** Whether English is active (already resolved against the system locale). */
    var english by mutableStateOf(false); private set
    /** Whether Thai is active. */
    var thai by mutableStateOf(false); private set

    @Volatile private var en: Map<String, String> = emptyMap()
    @Volatile private var th: Map<String, String> = emptyMap()
    @Volatile private var loaded = false

    fun init(ctx: Context) {
        val app = ctx.applicationContext ?: ctx
        if (!loaded) synchronized(this) {
            if (!loaded) {
                en = load(app, "i18n/en.json", "English")
                th = load(app, "i18n/th.json", "Thai")
                loaded = true
            }
        }
        apply(app.getSharedPreferences(PREFS, 0).getInt(KEY, 0))
    }

    private fun load(app: Context, path: String, label: String): Map<String, String> = runCatching {
        val o = org.json.JSONObject(app.assets.open(path).bufferedReader().use { it.readText() })
        val m = HashMap<String, String>(o.length() * 2)
        o.keys().forEach { k -> m[k] = o.optString(k) }
        m
    }.getOrElse { L.w("Failed to load $label translations: ${it.message}"); emptyMap() }

    /** Switch language and persist the choice. */
    fun set(ctx: Context, v: Int) {
        ctx.applicationContext.getSharedPreferences(PREFS, 0).edit().putInt(KEY, v).apply()
        apply(v)
    }

    private fun apply(v: Int) {
        lang = v
        when (v) {
            1 -> { english = false; thai = false }
            2 -> { english = true; thai = false }
            3 -> { english = false; thai = true }
            else -> when (Locale.getDefault().language) {
                "zh" -> { english = false; thai = false }
                "th" -> { english = false; thai = true }
                else -> { english = true; thai = false }
            }
        }
    }

    fun tr(zh: String, vararg a: Any?): String {
        var s = when {
            thai -> th[zh]?.takeIf { it.isNotEmpty() } ?: en[zh]?.takeIf { it.isNotEmpty() } ?: zh
            english -> en[zh]?.takeIf { it.isNotEmpty() } ?: zh
            else -> zh
        }
        if (a.isNotEmpty()) for (i in a.indices) s = s.replace("{$i}", a[i].toString())
        return s
    }
}

/** 界面文字：中文模板 → 当前语言。占位符 {0}{1}… 依次替换为参数。 */
fun tr(zh: String, vararg a: Any?): String = I18n.tr(zh, *a)

/**
 * 引擎摘要（shell 进程里拼出来的中文串，走不到 tr()）→ 泰文。
 * 形如「省电档：每步 500ms · 特征 137ms · 合成 139ms · 负载 42%」。
 * 只替换词，不动数字与格式，日志里的原文保持不变。
 */
fun benchText(s: String): String {
    if (s.isEmpty() || !I18n.thai) return s
    var t = s
    // 长的放前面："NPU 声码器" 必须先于 "声码器"，"初筛估算负载" 先于 "负载"
    val map = listOf(
        "兼容模式·" to "โหมดเข้ากันได้·",
        "标准档(高级跟不上自动退回)" to "โหมดมาตรฐาน(ขั้นสูงตามไม่ทัน ลดให้เอง)",
        "标准档(已恢复)" to "โหมดมาตรฐาน(กู้คืนแล้ว)",
        "省电档(自动)" to "โหมดประหยัด(อัตโนมัติ)",
        "省电档" to "โหมดประหยัด",
        "标准档" to "โหมดมาตรฐาน",
        "高级" to "ขั้นสูง",
        "初筛估算负载" to "ภาระโหลดเบื้องต้น",
        "每步" to "ต่อบล็อก",
        "特征" to "สกัดลักษณะ",
        "合成" to "สังเคราะห์",
        "负载" to "โหลด",
        "串行" to "อนุกรม",
        "丢块" to "บล็อกหลุด",
        "声码器准备中" to "กำลังเตรียม vocoder",
        "NPU 声码器" to "vocoder NPU",
        "NEON 声码器" to "vocoder NEON",
        "ORT 整图" to "ORT ทั้งกราฟ",
        "声码器" to "vocoder",
        "音高 FCPE" to "ระดับเสียง FCPE",
        "音高" to "ระดับเสียง",
        "NPU 校验" to "ตรวจ NPU",
        "校验" to "ตรวจ",
        "灰区" to "ช่วงกลาง",
        "未过" to "ไม่ผ่าน",
        "跟不上" to "ตามไม่ทัน",
        "准备中" to "กำลังเตรียม",
        "熱切换" to "สลับร้อน",
        "自动" to "อัตโนมัติ",
        "开机" to "เปิดเครื่อง",
    )
    for ((a, b) in map) t = t.replace(a, b)
    // 剩下的「」标点也换成泰文习惯
    return t.replace("：", ": ").replace("，", ", ")
}
