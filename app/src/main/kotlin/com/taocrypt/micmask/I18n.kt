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
