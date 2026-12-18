package com.taocrypt.micmask

import android.app.ActivityManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.SystemClock
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.TextView
import com.taocrypt.micmask.ai.AiTalk
import com.taocrypt.micmask.ai.GeminiAi
import com.taocrypt.micmask.inject.MicInjector
import com.taocrypt.micmask.ui2.cardPresets
import com.taocrypt.micmask.ui2.pitchPresets
import com.taocrypt.micmask.yt.YtMusic
import kotlin.math.abs

/**
 * 实时变声悬浮窗：收起是小球（颜色=运行状态，字=当前模式），展开是面板：
 * 性能（CPU/温度/内存/进程/断流）· 三模式切换 · 当前模式预设 · 启动/停止 · 耳返；单击悬浮球展开/收起，双击打开 App，长按关闭悬浮窗。
 * 操作经 MainViewModel.current（App 进程在就能用；Activity 被回收时提示打开 App）。
 */
class LiveFloatService : Service() {
    companion object {
        private const val CH = "micmask_live_float"; private const val NID = 0xA772
        @Volatile var running = false; private set
        /** เริ่ม/คงอยู่บริการ front（mediaProjection ชนิด） — Android 14 要求抓取之前先有这个前台服务 */
        fun startForCapture(ctx: Context) {
            val i = Intent(ctx, LiveFloatService::class.java).putExtra("capture", true)
            runCatching {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i) else ctx.startService(i)
            }
        }

        fun toggle(ctx: Context, on: Boolean) {
            val i = Intent(ctx, LiveFloatService::class.java).setAction(if (on) "show" else "hide")
            runCatching { ctx.startService(i) }.onFailure { L.w("LiveFloatService：${it.message}") }
        }
        private val MODES get() = listOf("AI", tr("普通"), tr("声卡"))
        private const val ACCENT = 0xFF3482FF.toInt()
        private const val RING_OFF = 0x66FFFFFF
        val LOOK_KEYS = setOf("lf_ball_dp", "lf_ball_alpha", "lf_panel_scale", "lf_panel_alpha", "lf_autohide", "lf_panel_w", "lf_panel_h")
        private const val RING_BUSY = 0xFFFF9F0A.toInt()
        /** round5：麦克风临时静音中（色环 + 角标 + 按钮同色） */
        private const val MUTE_RED = 0xFFE5484D.toInt()
    }

    private val h = Handler(Looper.getMainLooper())
    private lateinit var wm: WindowManager
    private var root: LinearLayout? = null
    private lateinit var lp: WindowManager.LayoutParams
    private var expanded = false
    private lateinit var ball: android.widget.FrameLayout
    private lateinit var ring: GradientDrawable
    private var muteBadge: TextView? = null
    private var dockRight = false
    private var homeY = 0
    /** 外观（设置页可调）：悬浮球直径 dp、悬浮球透明度、控制窗缩放、控制窗透明度 */
    private var ballDp = 45; private var ballAlpha = 0.9f; private var ps = 0.85f; private var panelAlpha = 1f
    private fun sdp(v: Int) = (v * ps * resources.displayMetrics.density).toInt()
    private val prefL = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, k ->
        if (k != null && k in LOOK_KEYS) h.post { if (root != null) { val ex = expanded; remove(); add(); running = true; if (ex) setExpanded(true) } }
    }
    private lateinit var panel: LinearLayout
    private lateinit var stat: TextView
    private lateinit var modeRow: LinearLayout
    private lateinit var presetRow: LinearLayout
    /** after-211：AI 模式开了「后期」时，在音色下面列出对应普通变声 / 声卡的预设 */
    private lateinit var postRow: LinearLayout
    private lateinit var postWrap: LinearLayout
    private var lastPostKey = ""
    private lateinit var profileRow: LinearLayout
    /** 普通模式（无 Shizuku）录播按钮：按住录音，松手转换并外放，上滑取消 */
    private lateinit var recBtn: TextView
    private lateinit var playBtn: TextView
    private lateinit var recRow: LinearLayout
    private lateinit var sfxRow: LinearLayout
    /** 「音效包」小标题和上下间隔：音效包全部关闭（且没在放音效）时连同 sfxRow 一起隐藏，不留空白（2.1.1-alpha.27） */
    private val sfxHead = ArrayList<View>()
    private lateinit var musicRow: LinearLayout
    private var musicProg: TextView? = null
    private lateinit var aiRow: LinearLayout
    private var lastSfxKey = ""
    /** 上次显示的 NPU 徽章：变化时才弹一次提示 */
    private var lastBadge = ""
    private var lastMusicKey = ""
    private var lastAiKey = ""
    private var lastPresetKey = ""
    private var lastProfileKey = ""
    private var lastStatT = 0L

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // round5：intent == null = 进程被杀后系统按 sticky 重建服务。用户没打开 App，不自己弹悬浮球；lf_on 不动，打开 App 时 restoreLiveFloat 照常恢复
        if (intent == null) {
            L.note(applicationContext, "悬浮窗服务被系统重建，已忽略（flags=$flags startId=$startId）")
            stopSelf(); return START_NOT_STICKY
        }
        I18n.init(applicationContext)
        runCatching { YtMusic.loadGain(applicationContext) }
        if (intent.getBooleanExtra("capture", false)) runCatching { foreground() }
        if (intent.action == "hide") { Prefs.main(applicationContext).edit().putBoolean("lf_on", false).apply(); remove(); stopSelf(); return START_NOT_STICKY }
        // 不单独发通知：悬浮窗可见时进程本身算前台可感知；变声时由 LiveService 的常驻通知提供「开启悬浮窗」
        runCatching { getSystemService(NotificationManager::class.java).deleteNotificationChannel(CH) }
        if (root == null) {
            if (!FloatingPlayService.canDraw(this)) { stopSelf(); return START_NOT_STICKY }
            add()
        }
        running = true
        LiveService.refresh(applicationContext)
        return START_NOT_STICKY
    }

    override fun onDestroy() { Prefs.main(applicationContext).unregisterOnSharedPreferenceChangeListener(prefL); remove(); running = false; super.onDestroy() }

    private fun foreground() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CH, tr("变声悬浮窗"), NotificationManager.IMPORTANCE_LOW).apply { setShowBadge(false) })
        val hide = PendingIntent.getService(this, 2, Intent(this, LiveFloatService::class.java).setAction("hide"), PendingIntent.FLAG_IMMUTABLE)
        val n = Notification.Builder(this, CH).setSmallIcon(R.drawable.ic_notify)
            .setContentTitle(tr("变声悬浮窗")).setContentText(tr("点小球展开：切换模式、预设、看性能"))
            .addAction(Notification.Action.Builder(null, tr("关闭悬浮窗"), hide).build()).setOngoing(true).build()
        if (Build.VERSION.SDK_INT >= 29) {
            var types = ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            if (com.taocrypt.micmask.capture.DeviceAudio.running) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION
            startForeground(NID, n, types)
        } else startForeground(NID, n)
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private val R1 = 6
    private val R2 = 16
    private fun round(color: Int, r: Int) = GradientDrawable().apply { setColor(color); cornerRadius = dp(r).toFloat() }

    private fun add() {
        wm = getSystemService(WindowManager::class.java)
        val p = Prefs.main(applicationContext)
        lp = WindowManager.LayoutParams(
            ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            // SPLIT_TOUCH：别的 App 里正按住按钮（如长按微信录音）时，第二根手指也能点到悬浮窗
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_SPLIT_TOUCH,
            PixelFormat.TRANSLUCENT).apply { gravity = Gravity.TOP or Gravity.START; x = p.getInt("lf_x", dp(8)); y = p.getInt("lf_y", dp(200)) }

        dockRight = p.getBoolean("lf_right", false); homeY = lp.y
        ballDp = p.getInt("lf_ball_dp", 45).coerceIn(32, 80); ballAlpha = p.getFloat("lf_ball_alpha", 0.9f).coerceIn(0.2f, 1f)
        ps = p.getFloat("lf_panel_scale", 0.85f).coerceIn(0.7f, 1.5f); panelAlpha = p.getFloat("lf_panel_alpha", 1f).coerceIn(0.3f, 1f)
        lastSfxKey = ""; lastPresetKey = ""; 
        p.unregisterOnSharedPreferenceChangeListener(prefL); p.registerOnSharedPreferenceChangeListener(prefL)
        // 悬浮球 = App 图标 + 状态色环（灰=未开启，蓝=变声中，橙=AI 还在输出）
        ring = GradientDrawable().apply { shape = GradientDrawable.OVAL; setColor(0x00000000); setStroke(dp(3), RING_OFF) }
        ball = android.widget.FrameLayout(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(ballDp), dp(ballDp)); alpha = ballAlpha
            background = ring; setPadding(dp(3), dp(3), dp(3), dp(3)); elevation = dp(6).toFloat()
            addView(android.widget.ImageView(this@LiveFloatService).apply {
                setImageResource(R.drawable.float_logo); scaleType = android.widget.ImageView.ScaleType.FIT_CENTER
            }, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            // round5：麦克风临时静音角标（收起成小球时也看得出在静音）
            val badge = TextView(this@LiveFloatService).apply {
                text = tr("静音"); setTextColor(Color.WHITE); textSize = 8f; typeface = Typeface.DEFAULT_BOLD; includeFontPadding = false
                gravity = Gravity.CENTER; background = round(MUTE_RED, 6); setPadding(dp(3), dp(1), dp(3), dp(1)); visibility = View.GONE
            }
            muteBadge = badge
            addView(badge, android.widget.FrameLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT, Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL))
        }
        stat = TextView(this).apply { setTextColor(0xFFAAAAAA.toInt()); textSize = 10f * ps; typeface = Typeface.MONOSPACE; text = tr("读取中…") }
        modeRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        presetRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        postRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lastPostKey = ""
        postWrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            addView(space(6))
            addView(HorizontalScrollView(this@LiveFloatService).apply { isHorizontalScrollBarEnabled = false; addView(postRow) })
        }
        profileRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        recBtn = recButton()
        playBtn = playButton()
        recRow = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; visibility = View.GONE
            addView(recBtn, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { topMargin = sdp(8) })
            addView(playBtn, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { topMargin = sdp(8); marginStart = sdp(6) })
        }
        sfxRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        musicRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        aiRow = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        // 底栏：左下性能信息（可换行，占满剩余宽度），右下缩放工具 A− / A+ / ⤡
        // 启动/停止按钮已去掉：点正在运行的模式按钮即停止；「打开 App」「关闭」改为双击 / 长按悬浮球
        val tools = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false; gravity = Gravity.END or Gravity.BOTTOM
            addView(scaleBtn("A−", -0.05f)); addView(scaleBtn("A+", 0.05f)); addView(resizeHandle())
        }
        val bottomWrap = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL; isBaselineAligned = false; gravity = Gravity.CENTER_VERTICAL
            addView(stat, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
            addView(tools, LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        }
        relayBottom = null
        val pw = panelW(); val ph = panelH()
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            // after-211：模式行可横向滑动（窗口被拖窄时不再挤扁按钮）；默认宽 / 双击恢复仍按整行按钮宽度（fitDefaultWidth）
            addView(label(tr("模式")))
            addView(HorizontalScrollView(this@LiveFloatService).apply { isHorizontalScrollBarEnabled = false; isFillViewport = true
                (modeRow.parent as? ViewGroup)?.removeView(modeRow); addView(modeRow) })
            addView(recRow)
            addView(space(8)); addView(label(tr("音色/预设")))
            addView(HorizontalScrollView(this@LiveFloatService).apply { isHorizontalScrollBarEnabled = false; addView(presetRow) })
            addView(space(8)); addView(profileRow)
            addView(postWrap)
            sfxHead.clear()
            listOf(space(8), TextView(this@LiveFloatService).apply { text = tr("音效包"); setTextColor(0xFF999999.toInt()); textSize = 11f * ps }, space(2))
                .forEach { v -> sfxHead += v; addView(v) }
            addView(sfxRow)
            addView(space(8)); addView(label(tr("音乐（YouTube）")))
            addView(space(2)); addView(musicRow)
            addView(space(8)); addView(label(tr("AI 对话")))
            addView(space(2)); addView(aiRow)
        }
        bodyScroll = android.widget.ScrollView(this).apply { isVerticalScrollBarEnabled = false; isFillViewport = false; addView(body) }
        panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = round(0xE61C1C1E.toInt(), 10); setPadding(sdp(12), sdp(10), sdp(12), sdp(10)); alpha = panelAlpha
            layoutParams = LinearLayout.LayoutParams(pw, ph).apply { topMargin = dp(6) }
            addView(bodyScroll, scrollLp(ph))
            addView(space(8)); addView(bottomWrap)
            addView(space(4)); addView(label(tr("单击展开 · 双击打开 · 长按关闭")))
        }
        root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; gravity = if (dockRight) Gravity.END else Gravity.START; addView(ball); addView(panel)
        }
        attachDrag(ball)
        wm.addView(root, lp)
        peeked = false
        root?.post { place(false) }
        tick(); scheduleHide()
    }

    /** after-211：默认宽度（没手动拖过 / 双击恢复默认后）至少放得下整行模式按钮（加了「后期」后 268dp 放不下，最后一个被挤扁） */
    private fun fitDefaultWidth() {
        if (resizing || Prefs.main(applicationContext).getInt("lf_panel_w", 0) > 0) return
        val p = panel.layoutParams as? LinearLayout.LayoutParams ?: return
        modeRow.measure(View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED))
        val want = minOf(maxOf(dp(268), modeRow.measuredWidth + panel.paddingLeft + panel.paddingRight), screen().first - dp(8))
        val base = minOf(dp(268), screen().first - dp(8))
        val target = maxOf(base, want)
        if (p.width != target) { p.width = target; panel.layoutParams = p; root?.post { place(true) } }
    }

    private fun space(h: Int) = View(this).apply { layoutParams = LinearLayout.LayoutParams(1, sdp(h)) }
    private fun label(t: String) = TextView(this).apply {
        text = t; setTextColor(0xFF999999.toInt()); textSize = 11f * ps
        setPadding(0, sdp(3), 0, sdp(2))
    }

    /** 正在拖「⤡」缩放：期间不重排底栏；松手后 relayBottom 重排一次 */
    private var resizing = false
    private var relayBottom: (() -> Unit)? = null
    /** 右下角缩放柄：长按后拖动缩放控制窗，松手保存 */
    private var bodyScroll: android.widget.ScrollView? = null
    /** 控制窗宽高（px）：宽默认 268dp，高 0 = 随内容 */
    private fun panelW() = Prefs.main(applicationContext).getInt("lf_panel_w", 318).let { minOf(dp(it), screen().first - dp(8)) }
    private fun panelH() = Prefs.main(applicationContext).getInt("lf_panel_h", 0).let { if (it <= 0) ViewGroup.LayoutParams.WRAP_CONTENT else minOf(dp(it), screen().second - dp(80)) }
    private fun scrollLp(ph: Int) = if (ph == ViewGroup.LayoutParams.WRAP_CONTENT) LinearLayout.LayoutParams(-1, -2) else LinearLayout.LayoutParams(-1, 0, 1f)

    private var scaleToast: android.widget.Toast? = null
    /** 内容缩放：文字/按钮整体变大变小（0.7–1.5），写配置后自动重建并保持展开 */
    private fun scaleBtn(t: String, step: Float) = TextView(this).apply {
        // 纯文字图标，无按钮底：省位置，和底栏「启动/停止」同一行贴右下角
        text = t; setTextColor(0xCCFFFFFF.toInt()); textSize = 13f * ps; gravity = Gravity.CENTER; includeFontPadding = false
        minWidth = 0; minimumWidth = 0; minHeight = 0; minimumHeight = 0
        setPadding(sdp(5), sdp(6), sdp(5), sdp(6))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        setOnClickListener {
            // 每次 5%，点击时短暂提示当前比例
            val n = (Math.round((ps + step) * 20) / 20f).coerceIn(0.7f, 1.5f)
            if (n != ps) Prefs.main(applicationContext).edit().putFloat("lf_panel_scale", n).apply()
            scaleToast?.cancel()
            scaleToast = android.widget.Toast.makeText(applicationContext,
                tr("内容缩放 {0}%", Math.round(n * 100)) + (if (n == ps) (if (step > 0) tr("（已最大）") else tr("（已最小）")) else ""), android.widget.Toast.LENGTH_SHORT).also { it.show() }
        }
    }

    /** 「⤡」长按后拖动：横向改宽、纵向改高，宽高比例自由；双击恢复默认 */
    private fun resizeHandle() = object : View(this) {
        // 自绘双向斜箭头：字体里的「⤡」基线/大小和 A−/A+ 不一致，永远对不齐；这里按 A 的字高居中画
        val tp = android.graphics.Paint().apply { textSize = android.util.TypedValue.applyDimension(android.util.TypedValue.COMPLEX_UNIT_SP, 13f * ps, resources.displayMetrics) }
        val fm = tp.fontMetrics
        val capH = android.graphics.Rect().also { tp.getTextBounds("A", 0, 1, it) }.height().toFloat()
        val padV = sdp(6); val padH = sdp(5)
        val pen = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            color = 0xCCFFFFFF.toInt(); style = android.graphics.Paint.Style.STROKE
            strokeWidth = capH * 0.13f; strokeCap = android.graphics.Paint.Cap.ROUND; strokeJoin = android.graphics.Paint.Join.ROUND
        }
        override fun onMeasure(wms: Int, hms: Int) {
            setMeasuredDimension((capH + padH * 2).toInt(), (fm.descent - fm.ascent + padV * 2).toInt())
        }
        override fun onDraw(c: android.graphics.Canvas) {
            val cy = padV - fm.ascent - capH / 2; val cx = width / 2f; val r = capH / 2
            val a = r * 0.55f
            c.drawLine(cx - r, cy - r, cx + r, cy + r, pen)
            c.drawLine(cx - r, cy - r, cx - r + a, cy - r, pen); c.drawLine(cx - r, cy - r, cx - r, cy - r + a, pen)
            c.drawLine(cx + r, cy + r, cx + r - a, cy + r, pen); c.drawLine(cx + r, cy + r, cx + r, cy + r - a, pen)
        }
    }.apply {
        contentDescription = tr("调整窗口大小")
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginStart = sdp(2) }
        var armed = false; var sx = 0f; var sy = 0f; var w0 = 0; var h0 = 0; var lastTap = 0L
        setOnClickListener {
            val now = SystemClock.uptimeMillis()
            if (now - lastTap < 350) {
                Prefs.main(applicationContext).edit().remove("lf_panel_w").remove("lf_panel_h").apply()
                // after-211：恢复默认时宽度按整行模式按钮重算（含「后期」）
                h.post { fitDefaultWidth() }
            }
            lastTap = now
        }
        setOnLongClickListener { armed = true; resizing = true; w0 = panel.width; h0 = panel.height
            parent?.requestDisallowInterceptTouchEvent(true)
            performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); true }
        setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { sx = e.rawX; sy = e.rawY; false }
                MotionEvent.ACTION_MOVE -> if (armed) {
                    val (sw, sh) = screen()
                    val dx = (e.rawX - sx).toInt() * (if (dockRight) -1 else 1)
                    val nw = (w0 + dx).coerceIn(dp(180), sw - dp(8))
                    val nh = (h0 + (e.rawY - sy).toInt()).coerceIn(dp(120), sh - dp(80))
                    val l = panel.layoutParams as LinearLayout.LayoutParams
                    if (l.width != nw || l.height != nh) {
                        l.width = nw; l.height = nh; panel.layoutParams = l
                        bodyScroll?.layoutParams = scrollLp(nh)
                    }
                    true } else false
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> if (armed) {
                    armed = false; resizing = false; relayBottom?.invoke()
                    val d = resources.displayMetrics.density
                    Prefs.main(applicationContext).edit().putInt("lf_panel_w", (panel.layoutParams.width / d).toInt())
                        .putInt("lf_panel_h", (panel.layoutParams.height / d).toInt()).apply()
                    root?.post { place(true) }
                    true } else false
                else -> false
            }
        }
    }

    /** 一级按钮（模式/启动停止/耳返）小圆角 R1，二级按钮（预设/音效等）胶囊 R2 */
    private fun chip(text: String, bg: Int, r: Int = R2, onLong: (() -> Unit)? = null, onClick: () -> Unit) = TextView(this).apply {
        if (onLong != null) setOnLongClickListener { onLong(); h.postDelayed({ refresh(true) }, 150); true }
        this.text = text; setTextColor(Color.WHITE); textSize = 13.5f * ps; gravity = Gravity.CENTER
        background = round(bg, r); setPadding(sdp(14), sdp(8), sdp(14), sdp(8)); minimumHeight = sdp(34)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { marginEnd = sdp(6) }
        setOnClickListener { onClick(); h.postDelayed({ refresh(true) }, 150) }
    }

    private fun attachDrag(v: View) {
        var sx = 0f; var sy = 0f; var ox = 0; var oy = 0; var moved = false
        // 单击展开/收起（等双击超时才执行）；双击打开 App；长按关闭悬浮窗
        var longFired = false; var lastUp = 0L
        val dbl = android.view.ViewConfiguration.getDoubleTapTimeout().toLong()
        val singleRun = Runnable { setExpanded(!expanded) }
        val longRun = Runnable {
            longFired = true
            runCatching { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS) }
            h.post { vm()?.setLiveFloat(false) ?: toggle(applicationContext, false) }
        }
        v.setOnTouchListener { _, e ->
            when (e.action) {
                MotionEvent.ACTION_DOWN -> { cancelHide(); if (peeked) unpeek(); dockAnim?.cancel(); sx = e.rawX; sy = e.rawY; ox = lp.x; oy = lp.y; moved = false
                    longFired = false; h.postDelayed(longRun, android.view.ViewConfiguration.getLongPressTimeout().toLong()); true }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - sx; val dy = e.rawY - sy
                    if (!moved && abs(dx) + abs(dy) > dp(6)) { moved = true; h.removeCallbacks(longRun) }
                    if (moved) {
                        // 展开时整个窗口一起移动，不收起；按整个窗口尺寸夹在屏内
                        val (w, hh) = screen(); val r = root
                        val rw = r?.width?.takeIf { it > 0 } ?: ball.width; val rh = r?.height?.takeIf { it > 0 } ?: ball.height
                        // 只要求悬浮球留在屏内，面板可暂时伸出屏幕；松手贴边后再整体收回屏内
                        val bw = ball.width
                        val minX = if (dockRight) -(rw - bw) else 0; val maxX = if (dockRight) w - rw else w - bw
                        val nx = (ox + dx.toInt()).coerceIn(minX, maxOf(minX, maxX)); val ny = (oy + dy.toInt()).coerceIn(0, maxOf(0, hh - rh))
                        if (nx != lp.x || ny != lp.y) { lp.x = nx; lp.y = ny; r?.let { runCatching { wm.updateViewLayout(it, lp) } } }
                    }
                    true
                }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    h.removeCallbacks(longRun)
                    if (longFired) { /* 长按已关闭悬浮窗 */ }
                    else if (!moved) {
                        if (e.action == MotionEvent.ACTION_UP) {
                            val t = e.eventTime
                            if (t - lastUp <= dbl) { h.removeCallbacks(singleRun); lastUp = 0L; openApp() }
                            else { lastUp = t; h.postDelayed(singleRun, dbl) }
                        }
                    }
                    else {
                        // 贴边：按悬浮球中心吸到最近的左/右边
                        val (w, _) = screen()
                        val rw = root?.width?.takeIf { it > 0 } ?: ball.width
                        val cx = lp.x + if (dockRight) rw - ball.width / 2 else ball.width / 2
                        dockRight = cx > w / 2
                        homeY = lp.y
                        root?.gravity = if (dockRight) Gravity.END else Gravity.START
                        Prefs.main(applicationContext).edit().putBoolean("lf_right", dockRight).putInt("lf_y", homeY).apply()
                        root?.post { place(true) }
                    }
                    scheduleHide()
                    true
                }
                else -> false
            }
        }
    }

    // 收起几秒后半隐藏到屏幕边缘，碰一下恢复
    private var peeked = false
    private val hideRun = Runnable { peek() }
    private fun autoHide() = Prefs.main(applicationContext).getBoolean("lf_autohide", true)
    private fun cancelHide() = h.removeCallbacks(hideRun)
    private fun scheduleHide() { cancelHide(); if (!expanded && autoHide()) h.postDelayed(hideRun, 3000) }
    private fun peek() {
        val r = root ?: return
        if (expanded || peeked) return
        peeked = true
        val (w, _) = screen()
        val bw = ball.width
        val tx = if (dockRight) w - bw / 2 else -bw / 2
        dockAnim?.cancel()
        val x0 = lp.x
        dockAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 240; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { a -> lp.x = (x0 + (tx - x0) * (a.animatedValue as Float)).toInt(); if (root != null) runCatching { wm.updateViewLayout(r, lp) } }
            start()
        }
        ball.animate().alpha(ballAlpha * 0.55f).setDuration(240).start()
    }
    private fun unpeek() {
        peeked = false
        ball.animate().alpha(ballAlpha).setDuration(150).start()
        place(true)
    }

    private fun setExpanded(on: Boolean) {
        expanded = on
        cancelHide(); if (peeked) { peeked = false; ball.alpha = ballAlpha }
        panel.visibility = if (on) View.VISIBLE else View.GONE
        panel.alpha = 0f; if (on) panel.animate().alpha(1f).setDuration(160).start()
        refresh(true)
        root?.post { place(false) }
        scheduleHide()
    }

    /** 屏幕可用尺寸（像素） */
    private fun screen(): Pair<Int, Int> =
        if (Build.VERSION.SDK_INT >= 30) wm.currentWindowMetrics.bounds.let { it.width() to it.height() }
        else resources.displayMetrics.let { it.widthPixels to it.heightPixels }

    private var dockAnim: android.animation.ValueAnimator? = null
    /** 贴边 + 夹在屏幕内：靠右时整个窗口右对齐（面板往左展开），展开放不下就往上挪，收起回原位 */
    private fun place(animate: Boolean) {
        val r = root ?: return
        val (w, hh) = screen()
        val rw = if (r.width > 0) r.width else ball.width
        val rh = if (r.height > 0) r.height else ball.height
        val tx = if (dockRight) maxOf(0, w - rw) else 0
        val ty = (if (expanded) homeY else homeY).coerceIn(0, maxOf(0, hh - rh))
        dockAnim?.cancel()
        if (!animate) { lp.x = tx; lp.y = ty; runCatching { wm.updateViewLayout(r, lp) }; return }
        val x0 = lp.x; val y0 = lp.y
        dockAnim = android.animation.ValueAnimator.ofFloat(0f, 1f).apply {
            duration = 220; interpolator = android.view.animation.DecelerateInterpolator()
            addUpdateListener { a -> val f = a.animatedValue as Float
                lp.x = (x0 + (tx - x0) * f).toInt(); lp.y = (y0 + (ty - y0) * f).toInt()
                if (root != null) runCatching { wm.updateViewLayout(r, lp) } }
            start()
        }
    }

    override fun onConfigurationChanged(newConfig: android.content.res.Configuration) {
        super.onConfigurationChanged(newConfig); root?.post { place(false) }
    }

    // AI 变声时快速轮询输出状态，给色环上色
    private var outVoiced = false
    private var lastClip = false
    private val fast = object : Runnable { override fun run() {
        val st = vm()?.state?.value
        val ai = (st?.liveOn == true) && st.liveMode == 0
        outVoiced = ai && (MicInjector.outState()?.let { it.first in 0..250 } ?: false)
        paintRing(st?.liveOn == true)
        val clip = expanded && (st?.recording == true || st?.clipBusy == true || st?.qqPlaying == true)
        if (clip || clip != lastClip) paintRec(st)
        lastClip = clip
        h.postDelayed(this, if (ai) 120 else if (clip) 200 else 600)
    } }
    private fun paintRing(on: Boolean) {
        val muted = on && MicInjector.liveOn && MicInjector.micMuted
        ring.setStroke(dp(3), when { muted -> MUTE_RED; outVoiced -> RING_BUSY; on -> ACCENT; else -> RING_OFF })
        muteBadge?.visibility = if (muted) View.VISIBLE else View.GONE
    }

    private fun vm(): MainViewModel? = MainViewModel.current

    private fun openApp() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT))
    }

    private val loop = object : Runnable { override fun run() { refresh(false); h.postDelayed(this, 1000) } }
    private fun tick() { h.post(loop); h.post(fast) }

    private fun refresh(force: Boolean) {
        if (root == null) return
        val vm = vm()
        val st = vm?.state?.value
        val on = st?.liveOn == true
        // 普通模式（无 Shizuku、未在变声）：悬浮窗换成录播 UI —— 模式只有 AI/普通，按住录音松手转换外放
        val speaker = st?.speakerMode == true && !on
        val mode = (st?.liveMode ?: 0).let { if (speaker) minOf(it, 1) else it }
        paintRing(on)
        if (!expanded) return
        // 性能：每秒一次
        val now = System.currentTimeMillis()
        if (force || now - lastStatT >= 900) { lastStatT = now; stat.text = statText() }
        // 模式按钮
        modeRow.removeAllViews()
        recRow.visibility = if (speaker) View.VISIBLE else View.GONE
        if (speaker) {
            MODES.take(2).forEachIndexed { i, n ->
                modeRow.addView(chip(n, if (mode == i) ACCENT else 0x33FFFFFF, R1) { if (vm == null) openApp() else vm.pickMode(i) })
            }
            paintRec(st)
        } else MODES.forEachIndexed { i, n ->
            // 声卡依赖 Shizuku 注入：未授权（外放模式）时不显示
            if (i == 2 && !runCatching { com.taocrypt.micmask.inject.MicInjector.shizukuGranted() }.getOrDefault(false)) return@forEachIndexed
            val sel = st != null && mode == i
            modeRow.addView(chip(if (on && sel) "■ $n" else n, if (on && sel) ACCENT else if (sel) 0x553482FF else 0x33FFFFFF, R1) {
                if (vm == null) openApp() else vm.startMode(i)
            })
        }
        if (!speaker) {
            // 耳返（放在声卡后面）：只写「耳返」，颜色标识开关；戴耳机用，外放会啸叫
            val mon = st?.liveMonitor == true
            modeRow.addView(chip(tr("耳返"), if (mon) ACCENT else 0x33FFFFFF, R1) { if (vm == null) openApp() else vm.requestLiveMonitor(!mon, fromFloat = true) })
            // 降噪（通话录音源，带回声消除/降噪）：变声中切换会自动重启一次
            val aec = st?.liveAec == true
            modeRow.addView(chip(tr("降噪"), if (aec) ACCENT else 0x33FFFFFF, R1) { if (vm == null) openApp() else vm.toggleLiveAecAnywhere() })
            // round5：麦克风临时静音（只在注入变声中显示）：人声置零，音效包 / 本地音频照常送出；停止变声自动复位
            if (on && MicInjector.liveOn) {
                val muted = MicInjector.micMuted
                modeRow.addView(chip(if (muted) tr("已静音") else tr("静音"), if (muted) MUTE_RED else 0x33FFFFFF, R1) { toggleMute() })
            }
            // after-211：AI 模式下「后期」按钮，点一下在 后期（无）→ 普通 → 声卡 之间循环，变声中即时生效
            if (mode == 0) {
                val pf = st?.aiPostFx ?: 0
                val name = if (pf == com.taocrypt.micmask.AiPostFx.CARD) tr("声卡") else if (pf == com.taocrypt.micmask.AiPostFx.NORMAL) tr("普通") else tr("后期")
                modeRow.addView(chip(name, if (pf != 0) ACCENT else 0x33FFFFFF, R1) { if (vm == null) openApp() else vm.toggleAiPostFx() })
            }
            // NPU 徽章（验收点）：一眼看出 NPU 有没有在用，点一下看详情
            val badge = runCatching { vm?.npuBadge() }.getOrNull() ?: "NPU —"
            val badgeBg = when {
                badge.contains("✓") -> 0xFF1B7F3B.toInt()
                badge.contains("✗") -> 0xFFB3261E.toInt()
                badge.contains("〜") -> 0x553482FF
                else -> 0x33FFFFFF
            }
            // 徽章变化时弹一次：不用盯着也知道 NPU 到底接没接管
            if (badge != lastBadge) {
                if (badge.contains("✓")) toast("✓ NPU 已接管变声（点徽章看详情）")
                else if (badge.contains("✗")) toast("✗ NPU 未生效，已退回 CPU（点徽章看原因）")
                lastBadge = badge
            }
            modeRow.addView(chip(badge, badgeBg, R1) {
                val d = runCatching { vm?.npuDetail() }.getOrNull()
                toast(if (d.isNullOrBlank()) "当前没有开 NPU" else d)
            })
        }
        fitDefaultWidth()
        // 语音包。round5：播放 / 停止只改按钮文字和颜色，不再整栏重建——以前每次开始 / 结束播放都 removeAllViews 重建，
        // 各分组的横向滚动和面板的纵向滚动都被重置回开头（用户看到的「播放后悬浮窗位置重置」）。素材 / 分组变化需要重建时也先记下滚动位置再恢复。
        val sk = "${st?.sounds?.joinToString(",") { it.id }}|${st?.packsOff}|${vm != null}"
        if (force || sk != lastSfxKey) {
            if (sk != lastSfxKey || sfxChips.isEmpty()) {
                lastSfxKey = sk
                rebuildSfx(vm, st)
            }
        }
        paintSfx(st)
        // after-211：AI 模式 + 后期（普通 / 声卡）：音色下面再列一行对应模式的预设，点了即时套到 AI 输出
        val pf = if (mode == 0 && st?.speakerMode != true) st?.aiPostFx ?: 0 else 0
        val pm = when (pf) { com.taocrypt.micmask.AiPostFx.NORMAL -> 1; com.taocrypt.micmask.AiPostFx.CARD -> 2; else -> 0 }
        val psel = when (pm) { 2 -> st?.fxCardPreset; 1 -> st?.fxPreset; else -> null }.orEmpty()
        val pkey = "$pm|$psel|${st?.userPresets?.get(pm)?.size}"
        if (force || pkey != lastPostKey) {
            lastPostKey = pkey
            postRow.removeAllViews()
            postWrap.visibility = if (pm == 0 || vm == null || st == null) View.GONE else View.VISIBLE
            if (pm != 0 && vm != null && st != null) {
                postRow.addView(TextView(this).apply { text = if (pm == 2) tr("声卡") else tr("普通"); setTextColor(0xFFBBBBBB.toInt()); textSize = 10.5f * ps
                    setPadding(0, 0, sdp(6), 0); layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { gravity = Gravity.CENTER_VERTICAL } })
                if (pm == 1) {
                    pitchPresets.forEach { p -> postRow.addView(chip(tr(p.name), if (p.name == psel) ACCENT else 0x33FFFFFF) { vm.setPitchSemis(p.semis); vm.applyFxPreset(1, p.name, p.fx) }) }
                    st.userPresets[1].orEmpty().forEach { p -> postRow.addView(chip("★" + p.name, if (p.name == psel) ACCENT else 0x33FFFFFF) { vm.applyUserPreset(p) }) }
                } else {
                    cardPresets.forEach { (n, fx) -> postRow.addView(chip(tr(n), if (n == psel) ACCENT else 0x33FFFFFF) { vm.applyFxPreset(2, n, fx) }) }
                    st.userPresets[2].orEmpty().forEach { p -> postRow.addView(chip("★" + p.name, if (p.name == psel) ACCENT else 0x33FFFFFF) { vm.applyUserPreset(p) }) }
                }
            }
        }
        // 预设：仅在模式/选中变化时重建
        val sel = when (mode) { 2 -> st?.fxCardPreset; 1 -> st?.fxPreset; else -> st?.liveVoice }.orEmpty()
        val key = "$mode|$sel|${st?.userPresets?.get(mode)?.size}|${st?.liveVoices?.size}"
        if (force || key != lastPresetKey) {
            // 普通模式：切换音色/预设后，用保留的原声按新参数重新转换，不用重录
            if (lastPresetKey.isNotEmpty() && key != lastPresetKey && st?.speakerMode == true && mode <= 1) vm?.clipReconvertIfStale(mode)
            lastPresetKey = key
            presetRow.removeAllViews()
            if (vm == null || st == null) { presetRow.addView(chip(tr("先打开 App"), 0x33FFFFFF) { openApp() }); return }
            when (mode) {
                0 -> st.liveVoices.forEach { v -> presetRow.addView(chip(vm.voiceLabel(v) + if (vm.isCompatVoice(v)) tr("·兼容") else "", if (v == sel) ACCENT else 0x33FFFFFF) { vm.setLiveVoice(v) }) }
                1 -> {
                    pitchPresets.forEach { p -> presetRow.addView(chip(tr(p.name), if (p.name == sel) ACCENT else 0x33FFFFFF) { vm.setPitchSemis(p.semis); vm.applyFxPreset(1, p.name, p.fx) }) }
                    st.userPresets[1].orEmpty().forEach { p -> presetRow.addView(chip("★" + p.name, if (p.name == sel) ACCENT else 0x33FFFFFF) { vm.applyUserPreset(p) }) }
                }
                else -> {
                    cardPresets.forEach { (n, fx) -> presetRow.addView(chip(tr(n), if (n == sel) ACCENT else 0x33FFFFFF) { vm.applyFxPreset(2, n, fx) }) }
                    st.userPresets[2].orEmpty().forEach { p -> presetRow.addView(chip("★" + p.name, if (p.name == sel) ACCENT else 0x33FFFFFF) { vm.applyUserPreset(p) }) }
                }
            }
        }
        val pk = "${st?.liveVoice}|${st?.liveVoice?.let { vm?.voiceProfileSaved(it) }}"
        if (force || pk != lastProfileKey) {
            lastProfileKey = pk
            profileRow.removeAllViews()
            if (vm != null && st != null && st.liveVoice.isNotBlank()) {
                val v = st.liveVoice
                profileRow.addView(chip(tr("音色设置") + ": " + vm.voiceLabel(v), 0x33FFFFFF) { openApp() })
                // 参数按音色自动保存，这里只显示状态（存过 / 默认值）
                profileRow.addView(chip(if (vm.voiceProfileSaved(v)) tr("已自动保存") else tr("默认值"), if (vm.voiceProfileSaved(v)) 0x554682FF else 0x22FFFFFF) { openApp() })
                profileRow.addView(chip(tr("设置"), 0x33FFFFFF) { openApp() })
            }
        }
        // เพลง YouTube + AI คุย
        val mk = "${YtMusic.playing}|${YtMusic.busy}|${YtMusic.loop}|${com.taocrypt.micmask.capture.DeviceAudio.running}|${com.taocrypt.micmask.capture.DeviceAudio.status}"
        if (force || mk != lastMusicKey) {
            lastMusicKey = mk
            musicRow.removeAllViews()
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            line.addView(chip("🔎 " + tr("搜索并播放"), 0x554682FF) { showMusicDialog() })
            // แคปเสียงที่เครื่องกำลังเล่น (YouTube ในแอปจริง) → เข้าไมค์ (MediaProjection)
            line.addView(chip((if (com.taocrypt.micmask.capture.DeviceAudio.running) "⏹ " else "🎧 ") + tr("抓取本机声音"),
                if (com.taocrypt.micmask.capture.DeviceAudio.running) ACCENT else 0x33FFFFFF) {
                com.taocrypt.micmask.capture.DeviceAudio.toggle(applicationContext); h.postDelayed({ refresh(true) }, 400)
            })
            if (YtMusic.playing.isNotEmpty()) line.addView(chip("■ " + tr("停止音乐"), 0xFFE5484D.toInt()) { YtMusic.stop() })
            line.addView(chip(if (YtMusic.loop) "🔁" else "➡", if (YtMusic.loop) ACCENT else 0x33FFFFFF) { YtMusic.loop = !YtMusic.loop; refresh(true) })
            musicRow.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(line) })
            // r9: แถบความดังเพลงอยู่ในเมนูลอยเลย (เดิมต้องเปิดไดอะล็อกถึงจะปรับได้)
            // ค่า gain ถูกส่งไปกับทุกก้อน PCM จึงมีผลทันทีกับคิวที่กำลังเล่นอยู่
            val volLine = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            val volPct = TextView(this).apply {
                text = "🔊 %d%%".format((YtMusic.gain * 100).toInt())
                setTextColor(0xFF9FD0FF.toInt()); textSize = 11f * ps
                setPadding(sdp(2), 0, sdp(4), 0)
            }
            val volBar = android.widget.SeekBar(this).apply {
                max = 130
                progress = ((YtMusic.gain * 100).toInt() - 20).coerceIn(0, 130)
                setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                    override fun onProgressChanged(sb: android.widget.SeekBar?, pr: Int, fromUser: Boolean) {
                        val g = (pr + 20) / 100f
                        YtMusic.setGain(applicationContext, g)
                        volPct.text = "🔊 %d%%".format((g * 100).toInt())
                    }
                    override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                    override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
                })
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            volLine.addView(volPct); volLine.addView(volBar)
            musicRow.addView(volLine)
            val now = if (YtMusic.playing.isNotEmpty()) "▶ ${YtMusic.playing.take(30)}" else YtMusic.busy
            if (now.isNotEmpty()) musicRow.addView(TextView(this).apply {
                text = now; setTextColor(if (YtMusic.playing.isNotEmpty()) 0xFF7AB8FF.toInt() else 0xFFAAAAAA.toInt())
                textSize = 11f * ps; setPadding(sdp(2), sdp(4), 0, 0); isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            musicProg = TextView(this).apply {
                setTextColor(0xFF7AB8FF.toInt()); textSize = 11f * ps; typeface = Typeface.MONOSPACE
                setPadding(sdp(2), sdp(2), 0, 0)
            }
            musicRow.addView(musicProg)
            // ข้อผิดพลาดค้างไว้ให้อ่าน (กดค้าง = คัดลอก) เพราะเดิมมันหายไปเ�ย ๆ จนดูไม่ออกว่าพังตรงไหน
            if (YtMusic.lastError.isNotEmpty() && YtMusic.playing.isEmpty() && YtMusic.busy.isEmpty()) {
                musicRow.addView(TextView(this).apply {
                    text = "⚠ " + YtMusic.lastError
                    setTextColor(0xFFFF7A7A.toInt()); textSize = 11f * ps
                    setPadding(sdp(2), sdp(3), 0, 0)
                    setOnLongClickListener {
                        runCatching {
                            val cm = getSystemService(android.content.Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
                            cm.setPrimaryClip(android.content.ClipData.newPlainText("MicMask", YtMusic.lastError))
                        }
                        toast(tr("已复制错误信息"))
                        true
                    }
                })
            }
        }
        musicProg?.let { pv ->
            val txt = YtMusic.progressText()
            pv.visibility = if (txt.isEmpty()) View.GONE else View.VISIBLE
            if (pv.text.toString() != txt) pv.text = txt
        }
        val ak = "${AiTalk.running}|${AiTalk.phase}|${AiTalk.status}|${AiTalk.lastReply.take(24)}|${MicInjector.liveOn}|${com.taocrypt.micmask.capture.DeviceAudio.running}"
        if (force || ak != lastAiKey) {
            lastAiKey = ak
            aiRow.removeAllViews()
            val line = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            line.addView(chip((if (AiTalk.running) "■ " else "🤖 ") + tr("AI 对话"), if (AiTalk.running) ACCENT else 0x33FFFFFF,
                onLong = { showAiDialog() }) { toggleAiTalk() })
            line.addView(chip("⚙", 0x33FFFFFF) { showAiDialog() })
            aiRow.addView(HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(line) })
            val line2 = when {
                AiTalk.status.isNotEmpty() -> AiTalk.status
                AiTalk.running -> tr("正在听…")
                GeminiAi.apiKey(applicationContext).isEmpty() -> tr("请先在 ⚙ 里填 Gemini API Key")
                else -> tr("AI 未开启，点 🤖 开始")
            }
            // r14: จุดสถานะให้เห็นชัดว่ากำลังทำอะไร + บอกว่าคำตอบไหลเข้าไมค์หรือแค่ออกลำโพง
            val dot = when (AiTalk.phase) {
                "listen" -> "🟢"; "think" -> "🧠"; "speak" -> "🔊"; "needcap" -> "🔴"; "err" -> "⚠"; else -> "⚪"
            }
            val route = when {
                !AiTalk.running -> ""
                MicInjector.liveOn -> " · " + tr("เข้าไมค์เกม")
                else -> " · " + tr("ออกลำโพง (ยังไม่ได้เปิดช่องไมค์)")
            }
            aiRow.addView(TextView(this).apply {
                text = "$dot $line2$route"; setTextColor(
                    when (AiTalk.phase) { "err", "needcap" -> 0xFFFF8A65.toInt(); else -> 0xFFAAAAAA.toInt() })
                textSize = 11f * ps; setPadding(sdp(2), sdp(4), 0, 0)
                isSingleLine = true; ellipsize = android.text.TextUtils.TruncateAt.END
            })
            if (AiTalk.running && AiTalk.needsCapture(applicationContext)) {
                aiRow.addView(chip(tr("🎧 อนุญาตแคปเสียงเครื่อง"), 0x55FF8A65) {
                    runCatching { com.taocrypt.micmask.capture.DeviceAudio.requestFrom(applicationContext) }
                })
            }
            // AI จะพูดแทนเราได้ต้องมี «ช่องไมค์» (ระบบเดียวกับแปลงเสียง) — เปิดให้ได้ในคลิกเดียว
            if (AiTalk.running && !MicInjector.liveOn) {
                aiRow.addView(chip(tr("🎙 เปิดช่องไมค์ (แปลงเสียง)"), 0x55FFC107) {
                    val v = vm()
                    if (v == null) openApp() else v.toggleLive()
                })
            }
        }
    }

    // ---------------------------------------------------------------- หน้าต่างเพลง YouTube
    private fun overlayDialog(): android.app.Dialog {
        val d = android.app.Dialog(this)
        d.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        d.window?.setType(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY)
        d.window?.setBackgroundDrawable(round(0xF21C1C1E.toInt(), 12))
        d.setOnShowListener {
            val dm = resources.displayMetrics
            val w = (dm.widthPixels * 0.94f).toInt().coerceAtMost(dp(390))
            d.window?.setLayout(w, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        return d
    }

    private fun toggleMute() {
        val want = !MicInjector.micMuted
        Thread {
            val err = MicInjector.setMicMute(want)
            h.post {
                if (err != null) android.widget.Toast.makeText(applicationContext, tr("静音失败：{0}", err), android.widget.Toast.LENGTH_SHORT).show()
                else android.widget.Toast.makeText(applicationContext, if (want) tr("麦克风已静音：对方听不到你说话，音效和本地音频照常播放") else tr("已取消静音"), android.widget.Toast.LENGTH_SHORT).show()
                paintRing(vm()?.state?.value?.liveOn == true); refresh(true)
            }
        }.start()
    }

    /** 音效包按钮：id → 按钮（播放状态变化时就地改字改色） */
    private val sfxChips = LinkedHashMap<String, Pair<TextView, String>>()
    private var sfxStop: View? = null
    /** 各分组横向滚动位置（按分组名记，重建 / 重新挂窗后恢复） */
    private val sfxScrollX = HashMap<String, Int>()
    private val sfxScrolls = HashMap<String, HorizontalScrollView>()

    private fun rebuildSfx(vm: MainViewModel?, st: UiState?) {
        sfxScrolls.forEach { (k, v) -> sfxScrollX[k] = v.scrollX }
        val y = bodyScroll?.scrollY ?: 0
        sfxRow.removeAllViews(); sfxChips.clear(); sfxScrolls.clear(); sfxStop = null
        sfxHead.forEach { it.visibility = View.VISIBLE }; sfxRow.visibility = View.VISIBLE
        if (vm == null || st == null) return
        if (st.sounds.isEmpty()) sfxRow.addView(chip(tr("去 App 导入素材"), 0x33FFFFFF) { openApp() })
        val stopWrap = LinearLayout(this).apply { setPadding(0, sdp(2), 0, sdp(2)); visibility = View.GONE
            addView(chip(tr("■ 停止音效"), 0xFFE5484D.toInt()) { vm()?.stopSound() }) }
        sfxStop = stopWrap; sfxRow.addView(stopWrap)
        // 按分组展示：每组一个小标题 + 一行横向滚动
        st.sounds.filter { it.pack !in st.packsOff }.groupBy { it.pack }.forEach { (pack, list) ->
            val title = when (pack) { SoundBoard.PACK_FX -> tr("预设音效"); SoundBoard.PACK_LOCAL -> tr("本地音频"); else -> tr(pack) }
            sfxRow.addView(TextView(this).apply { text = "▍$title"; setTextColor(0xFFBBBBBB.toInt()); textSize = 10.5f * ps; setPadding(0, sdp(4), 0, sdp(3)) })
            val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
            list.forEach { so ->
                val c = chip(tr(so.name), 0x33FFFFFF, onLong = { vm()?.playSoundSpeaker(so.id) }) { vm()?.playSound(so.id) }
                sfxChips[so.id] = c to tr(so.name); row.addView(c)
            }
            val hs = HorizontalScrollView(this).apply { isHorizontalScrollBarEnabled = false; addView(row) }
            sfxScrolls[pack] = hs
            sfxRow.addView(hs)
            sfxScrollX[pack]?.let { x -> hs.post { hs.scrollTo(x, 0) } }
        }
        bodyScroll?.let { b -> b.post { b.scrollTo(0, y) } }
    }

    private fun paintSfx(st: UiState?) {
        val playing = st?.sfxPlaying
        sfxChips.forEach { (id, p) ->
            val (c, name) = p; val on = id == playing
            val t = (if (on) "▶ " else "") + name
            if (c.text.toString() != t) { c.text = t; c.background = round(if (on) ACCENT else 0x33FFFFFF, R2) }
        }
        sfxStop?.visibility = if (playing != null) View.VISIBLE else View.GONE
        if (st != null) {
            // 音效包全部关闭：整栏（小标题 + 间隔 + 内容）隐藏；开任一包或正在放音效时恢复显示
            val hide = st.sounds.isNotEmpty() && st.sounds.none { it.pack !in st.packsOff } && playing == null
            sfxHead.forEach { it.visibility = if (hide) View.GONE else View.VISIBLE }
            sfxRow.visibility = if (hide) View.GONE else View.VISIBLE
        }
    }


    /** ช่องกรอกมาตรฐาน: กว้างเต็ม dialog สูงพอแตะ (เดิมช่องคีย์เล็กจนพิมพ์ไม่ได้) */
    private fun field(hintText: String, value: String = "", multiline: Boolean = false) = android.widget.EditText(this).apply {
        hint = hintText
        setText(value)
        setTextColor(Color.WHITE); setHintTextColor(0xFF8A8A8A.toInt())
        textSize = 14f
        background = round(0x33FFFFFF, 8)
        setPadding(dp(10), sdp(9), dp(10), sdp(9))
        minHeight = dp(46)
        if (multiline) { isSingleLine = false; minLines = 2; maxLines = 5 } else setSingleLine(true)
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun spinner(items: List<String>, selected: Int) = android.widget.Spinner(this).apply {
        adapter = android.widget.ArrayAdapter(this@LiveFloatService, android.R.layout.simple_spinner_dropdown_item, items)
        setSelection(selected.coerceIn(0, (items.size - 1).coerceAtLeast(0)))
        layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
    }

    private fun showMusicDialog() {
        val ctx = applicationContext
        val d = overlayDialog()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(sdp(14), sdp(12), sdp(14), sdp(12)) }
        val input = field(tr("搜索 YouTube 上的歌或视频"))
        val msg = TextView(this).apply { setTextColor(0xFFAAAAAA.toInt()); textSize = 11f; text = tr("输入关键词后点搜索") }
        val listBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        val scroll = android.widget.ScrollView(this).apply { addView(listBox) }

        // เสียงเพลง (มีผลทันทีกับที่กำลังเล่น เพราะส่ง gain ไปกับทุกก้อน PCM)
        val volRow = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val volLabel = TextView(this).apply { text = tr("音乐音量") + " %d%%".format((YtMusic.gain * 100).toInt()); setTextColor(0xFFBBBBBB.toInt()); textSize = 11.5f * ps }
        val vol = android.widget.SeekBar(this).apply {
            max = 130; progress = ((YtMusic.gain * 100).toInt() - 20).coerceIn(0, 130)
            setOnSeekBarChangeListener(object : android.widget.SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(sb: android.widget.SeekBar?, p: Int, fromUser: Boolean) {
                    val g = (p + 20) / 100f
                    YtMusic.setGain(ctx, g)
                    volLabel.text = tr("音乐音量") + " %d%%".format((g * 100).toInt())
                }
                override fun onStartTrackingTouch(sb: android.widget.SeekBar?) {}
                override fun onStopTrackingTouch(sb: android.widget.SeekBar?) {}
            })
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        volRow.addView(volLabel); volRow.addView(vol)

        // ประวัติที่เคยเล่น (แตะ = เล่นอีกครั้ง, กดค้าง = ลบ)
        val histBox = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL }
        fun fillHistory() {
            histBox.removeAllViews()
            val hist = YtMusic.recent(ctx)
            val head = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
            head.addView(TextView(this).apply { text = tr("最近播放"); setTextColor(0xFFBBBBBB.toInt()); textSize = 11.5f * ps })
            if (hist.isNotEmpty()) head.addView(chip(tr("清空历史"), 0x22FFFFFF) { YtMusic.clearRecent(ctx); fillHistory() })
            histBox.addView(head)
            if (hist.isEmpty()) {
                histBox.addView(TextView(this).apply { text = tr("还没有记录 · 播过的歌会出现在这里"); setTextColor(0xFF777777.toInt()); textSize = 11f * ps })
            } else {
                hist.forEach { it2 ->
                    val row = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
                    row.addView(chip("${it2.title.take(32)}  ${YtMusic.fmt(it2.seconds)}", 0x33FFFFFF,
                        onLong = { YtMusic.removeRecent(ctx, it2.url); fillHistory(); toast(tr("已从记录中删除")) }) {
                        YtMusic.play(ctx, it2); refresh(true); d.dismiss()
                    })
                    histBox.addView(row)
                }
            }
        }

        val lohi = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        lohi.addView(input, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { marginEnd = sdp(6) })
        lohi.addView(chip(tr("搜索"), ACCENT) { searchAndFill(input.text.toString(), listBox, msg) })
        box.addView(lohi)
        box.addView(space(8)); box.addView(volRow)
        box.addView(space(6)); box.addView(msg)
        box.addView(scroll, LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, sdp(190)))
        box.addView(space(8)); box.addView(histBox)
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(chip(tr("关闭"), 0x33FFFFFF) { d.dismiss() })
        btns.addView(chip("■ " + tr("停止音乐"), 0xFFE5484D.toInt()) { YtMusic.stop(); refresh(true) })
        box.addView(space(8)); box.addView(btns)
        fillHistory()
        d.setContentView(android.widget.ScrollView(this).apply { addView(box) })
        d.show()
    }

    private fun searchAndFill(q: String, listBox: LinearLayout, msg: TextView) {
        if (q.isBlank()) { msg.text = tr("请先输入关键词"); return }
        msg.text = tr("正在搜索…")
        listBox.removeAllViews()
        Thread({
            val r = runCatching { YtMusic.search(applicationContext, q) }
            h.post {
                r.onSuccess { items ->
                    if (items.isEmpty()) { msg.text = tr("没有找到结果"); return@onSuccess }
                    msg.text = tr("找到 {0} 个结果 · 点一下播放", items.size)
                    // ดึงไฟล์เพลงแรกค้างไว้ล่วงหน้า → กดเล่นแล้วเล่นเลย
                    runCatching { YtMusic.prefetch(applicationContext, items.first()) }
                    items.forEach { it2 ->
                        listBox.addView(chip("${it2.title.take(38)}  ${YtMusic.fmt(it2.seconds)}", 0x33FFFFFF) {
                            YtMusic.play(applicationContext, it2); refresh(true)
                        })
                    }
                }.onFailure { msg.text = tr("搜索失败：{0}", it.message ?: "") }
            }
        }, "YtSearch").start()
    }

    // ---------------------------------------------------------------- หน้าต่างตั้งค่า / ทดสอบ AI
    private fun toggleAiTalk() {
        if (AiTalk.running) { AiTalk.stop() } else {
            if (GeminiAi.apiKey(applicationContext).isEmpty()) {
                toast(tr("先填 Gemini API Key")); showAiDialog(); return
            }
            // AI ต้องพูดผ่าน «ช่องไมค์» เดียวกับแปลงเสียง — ถ้ายังไม่เปิด ให้เปิดให้เองก่อน
            if (!MicInjector.liveOn) {
                val v = vm()
                if (v != null) {
                    toast(tr("กำลังเปิดช่องไมค์ (แปลงเสียง)…"))
                    runCatching { v.toggleLive() }
                    h.postDelayed({ AiTalk.start(applicationContext); h.postDelayed({ refresh(true) }, 300) }, 2500)
                    return
                }
            }
            AiTalk.start(applicationContext)
        }
        h.postDelayed({ refresh(true) }, 200)
    }

    private fun showAiDialog() {
        val ctx = applicationContext
        val d = overlayDialog()
        val box = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding(sdp(14), sdp(12), sdp(14), sdp(12)) }
        val key = field(tr("Gemini API Key"), GeminiAi.apiKey(ctx))
        val persona = field(tr("说话风格 / 人设"), GeminiAi.persona(ctx), multiline = true)
        val chatSpin = spinner(GeminiAi.CHAT_MODELS.map { it.first },
            GeminiAi.CHAT_MODELS.indexOfFirst { it.first == GeminiAi.chatModel(ctx) })
        val ttsSpin = spinner(GeminiAi.TTS_MODELS.map { it.first },
            GeminiAi.TTS_MODELS.indexOfFirst { it.first == GeminiAi.ttsModel(ctx) })
        val voiceSpin = spinner(GeminiAi.VOICES.map { "${it.first} · ${it.second}" },
            GeminiAi.VOICES.indexOfFirst { it.first == GeminiAi.voice(ctx) })
        val curPersona = GeminiAi.persona(ctx)
        val styleIdx = GeminiAi.PERSONAS.indexOfFirst { it.prompt == curPersona }.let { if (it < 0) 1 else it }
        val styleSpin = spinner(GeminiAi.PERSONAS.map { it.label }, styleIdx)
        var styleReady = false
        styleSpin.post { styleReady = true }
        val modelInfo = TextView(this).apply {
            setTextColor(0xFF8A8A8A.toInt()); textSize = 10.5f * ps; setPadding(sdp(2), sdp(2), 0, 0)
            text = tr("说明: 3.5-flash-lite ถูกสุด · flash-tts แพงกว่า lite 1.5 เท่าแต่ไทยชัดกว่า")
        }
        val usage = TextView(this).apply {
            setTextColor(0xFF8A8A8A.toInt()); textSize = 10.5f * ps; setPadding(sdp(2), sdp(2), 0, 0)
            text = tr("今天调用 {0} 次 · 1 次回答 = 2 次请求（听+想、说）", GeminiAi.requestsToday(ctx))
        }
        // เลือกสไตล์แล้วเติมลงช่อง persona ให้เลย (แก้ต่อได้)
        styleSpin.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (!styleReady) return
                val pz = GeminiAi.PERSONAS.getOrNull(pos) ?: return
                persona.setText(pz.prompt)
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        val msg = TextView(this).apply {
            setTextColor(0xFFAAAAAA.toInt()); textSize = 11f
            text = tr("一个密钥搞定：听（声音→文字）+ 想 + 说（TTS）· 一句话约 0.03 元")
        }
        fun chosen() = Triple(GeminiAi.CHAT_MODELS[chatSpin.selectedItemPosition].first,
            GeminiAi.TTS_MODELS[ttsSpin.selectedItemPosition].first,
            GeminiAi.VOICES[voiceSpin.selectedItemPosition].first)
        box.addView(label(tr("Gemini API Key"))); box.addView(key)
        box.addView(space(8)); box.addView(label(tr("对话模型"))); box.addView(chatSpin)
        box.addView(space(8)); box.addView(label(tr("TTS 模型"))); box.addView(ttsSpin)
        box.addView(space(8)); box.addView(label(tr("音色"))); box.addView(voiceSpin)
        box.addView(modelInfo)
        // ทดสอบเสียงพูดแบบไม่ต้องมีไมค์/คำตอบ AI — ใช้หาสาเหตุ «AI ไม่พูด» ได้ทันที
        box.addView(chip(tr("🔈 ทดสอบเสียงพูด"), 0x553482FF) {
            toast(tr("กำลังสร้างเสียง…"))
            Thread {
                val r = AiTalk.testVoice(ctx)
                Handler(Looper.getMainLooper()).post { toast(r) }
            }.start()
        })
        val muteChk = android.widget.CheckBox(this).apply {
            text = tr("ไม่ส่งเสียงเรา (ส่งเฉพาะเสียง AI)")
            isChecked = GeminiAi.muteMe(ctx)
            setTextColor(Color.WHITE); textSize = 13f * ps
            buttonTintList = android.content.res.ColorStateList.valueOf(ACCENT)
            setOnCheckedChangeListener { _, on ->
                GeminiAi.setMuteMe(ctx, on)
                // มีผลทันทีถ้า AI กำลังทำงานอยู่
                if (AiTalk.running) runCatching { com.taocrypt.micmask.inject.MicInjector.setMuteVoice(on) }
            }
        }
        box.addView(muteChk)
        // AI ฟังจากไหน: ไมค์ / เสียงเครื่อง (เกม-อีกฝ่าย) / ทั้งสอง — เปลี่ยนแล้วมีผลทันที
        val inLabels = listOf(tr("ไมค์เท่านั้น"), tr("เสียงเครื่องเท่านั้น"), tr("ทั้งสอง"))
        val inVals = listOf(GeminiAi.IN_MIC, GeminiAi.IN_DEVICE, GeminiAi.IN_BOTH)
        val inSpin = spinner(inLabels, inVals.indexOf(GeminiAi.inMode(ctx)).coerceAtLeast(0))
        var inReady = false
        inSpin.post { inReady = true }
        inSpin.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (!inReady) return
                GeminiAi.setInMode(ctx, inVals[pos])
                if (inVals[pos] != GeminiAi.IN_MIC && !com.taocrypt.micmask.capture.DeviceAudio.running) {
                    toast(tr("ขอสิทธิ์แคปเสียงเครื่อง…"))
                    runCatching { com.taocrypt.micmask.capture.DeviceAudio.requestFrom(ctx) }
                }
                if (AiTalk.running) { AiTalk.stop(); Handler(Looper.getMainLooper()).postDelayed({ AiTalk.start(ctx) }, 400) }
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        box.addView(space(8)); box.addView(label(tr("AI ฟังจาก"))); box.addView(inSpin)
        // โหมดเกม: บทพูดแคบ ๆ เฉพาะในเกม (สั้น ไม่เกิน 8 คำ) — สำหรับ RoV
        val gameLabels = listOf(tr("ปิด (คุยทั่วไป)"), tr("เกม RoV"))
        val gameVals = listOf("off", "rov")
        val gameSpin = spinner(gameLabels, gameVals.indexOf(GeminiAi.gameMode(ctx)).coerceAtLeast(0))
        var gameReady = false
        gameSpin.post { gameReady = true }
        gameSpin.onItemSelectedListener = object : android.widget.AdapterView.OnItemSelectedListener {
            override fun onItemSelected(p: android.widget.AdapterView<*>?, v: View?, pos: Int, id: Long) {
                if (!gameReady) return
                GeminiAi.setGameMode(ctx, gameVals[pos])
                toast(if (gameVals[pos] == "off") tr("ปิดโหมดเกม") else tr("โหมดเกม RoV: ตอบสั้น ไม่เกิน 8 คำ"))
            }
            override fun onNothingSelected(p: android.widget.AdapterView<*>?) {}
        }
        box.addView(space(8)); box.addView(label(tr("โหมดเกม"))); box.addView(gameSpin)
        box.addView(TextView(this).apply {
            setTextColor(0xFF8A8A8A.toInt()); textSize = 10.5f * ps; setPadding(sdp(2), sdp(4), 0, 0)
            text = tr("หมายเหตุ: เสียงแชทในเกมบางเกมเป็นชนิด «สาย» ที่ Android ห้ามแคป — ถ้าไม่ได้ยินเสียงเพื่อน ให้เลือก «ไมค์เท่านั้น» และไม่ใส่หูฟัง (ให้ไมค์ได้ยินลำโพง) หรือลงมอดูล进程内供音")
        })
        box.addView(space(8)); box.addView(label(tr("回答风格"))); box.addView(styleSpin)
        box.addView(space(8)); box.addView(label(tr("说话风格 / 人设"))); box.addView(persona)
        box.addView(space(8)); box.addView(msg)
        box.addView(usage)
        val btns = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        btns.addView(chip(tr("测试"), 0x554682FF) {
            val (c, t, v) = chosen()
            GeminiAi.save(ctx, key.text.toString(), c, t, v, persona.text.toString())
            msg.text = tr("正在测试…")
            Thread({ val r = runCatching { GeminiAi.test(ctx) }; h.post { msg.text = r.getOrElse { tr("测试未通过：{0}", it.message ?: "") } } }, "AiTest").start()
        })
        btns.addView(chip(tr("保存"), ACCENT) {
            val (c, t, v) = chosen()
            GeminiAi.save(ctx, key.text.toString(), c, t, v, persona.text.toString())
            toast(tr("已保存")); h.postDelayed({ refresh(true) }, 150); d.dismiss()
        })
        btns.addView(chip(tr("关闭"), 0x33FFFFFF) { d.dismiss() })
        box.addView(space(8)); box.addView(btns)
        d.setContentView(android.widget.ScrollView(this).apply { addView(box) })
        d.show()
    }

    private fun toast(t: String) {
        android.widget.Toast.makeText(this, t, android.widget.Toast.LENGTH_SHORT).show()
    }

    private fun paintRec(st: UiState?) {
        if (!::recBtn.isInitialized) return
        val rec = st?.recording == true; val busy = st?.clipBusy == true; val playing = st?.qqPlaying == true
        recBtn.text = when {
            st == null -> tr("先打开 App")
            busy -> "${st.clipStage} ${Math.round(st.clipProgress * 100)}%"
            recCancel -> tr("松开取消")
            rec -> tr("录音中 %d:%02d · 松手转换，上滑取消").format(st.recElapsedMs / 60000, st.recElapsedMs / 1000 % 60)
            else -> tr("按住 录一句")
        }
        recBtn.background = round(when { recCancel -> 0xFFE5484D.toInt(); rec -> ACCENT; busy -> 0x22FFFFFF; else -> 0x33FFFFFF }, R2)
        if (::playBtn.isInitialized) {
            val has = st?.qqPendingName != null && !busy && !rec
            playBtn.text = if (playing) "■" else "▶"
            playBtn.alpha = if (has || playing) 1f else 0.35f
            playBtn.background = round(if (playing) ACCENT else 0x33FFFFFF, R2)
        }
    }

    private var recCancel = false
    /** 普通模式悬浮窗：手动播放/停止最近一次转换结果 */
    private fun playButton() = TextView(this).apply {
        setTextColor(Color.WHITE); textSize = 14f * ps; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        setPadding(sdp(16), sdp(12), sdp(16), sdp(12)); text = "▶"
        setOnClickListener {
            cancelHide()
            val vm = vm(); val st = vm?.state?.value
            when {
                vm == null || st == null -> openApp()
                st.qqPlaying -> vm.stopQqLoop()
                st.clipBusy || st.recording -> {}
                st.qqPendingName == null -> android.widget.Toast.makeText(applicationContext, tr("还没有录音，先按住录一句"), android.widget.Toast.LENGTH_SHORT).show()
                else -> vm.clipPlay(st.liveMode.coerceAtMost(1))
            }
            h.postDelayed({ paintRec(vm()?.state?.value) }, 80); scheduleHide()
        }
    }
    private fun recButton() = TextView(this).apply {
        setTextColor(Color.WHITE); textSize = 14f * ps; gravity = Gravity.CENTER; typeface = Typeface.DEFAULT_BOLD
        setPadding(sdp(12), sdp(12), sdp(12), sdp(12))
        var y0 = 0f; var active = false
        setOnTouchListener { v, e ->
            val vm = vm(); val st = vm?.state?.value
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    cancelHide(); active = false; recCancel = false
                    when {
                        vm == null || st == null -> openApp()
                        st.clipBusy -> {}
                        !vm.hasMicPermission() -> { android.widget.Toast.makeText(applicationContext, tr("需要麦克风权限才能录音"), android.widget.Toast.LENGTH_SHORT).show(); openApp() }
                        else -> { y0 = e.rawY; active = true; v.parent?.requestDisallowInterceptTouchEvent(true)
                            runCatching { v.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY) }; vm.clipStart() }
                    }
                    h.postDelayed({ paintRec(vm()?.state?.value) }, 80)
                }
                MotionEvent.ACTION_MOVE -> if (active) { val c = y0 - e.rawY > dp(72); if (c != recCancel) { recCancel = c; paintRec(st) } }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                    if (active && vm != null) {
                        val cur = st?.liveMode?.coerceAtMost(1) ?: 0
                        if (recCancel || e.actionMasked == MotionEvent.ACTION_CANCEL) vm.clipCancel() else vm.clipStop(cur, autoPlay = false)
                    }
                    active = false; recCancel = false
                    h.postDelayed({ paintRec(vm()?.state?.value) }, 80); scheduleHide()
                }
            }
            true
        }
    }

    private fun statText(): String {
        val am = getSystemService(ActivityManager::class.java)
        val mi = ActivityManager.MemoryInfo().also { am.getMemoryInfo(it) }
        val avail = mi.availMem / (1 shl 20); val total = mi.totalMem / (1 shl 20)
        val bat = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, -1) ?: -1
        val ss = if (MicInjector.liveOn) MicInjector.sysStat() else null
        val cpu = ss?.cpu?.takeIf { it >= 0 }?.let { "%.0f%%".format(it) } ?: "—"
        val temp = ss?.temp?.takeIf { it > 0 }?.let { "%.0f℃".format(it) } ?: if (bat > 0) tr("电池%.0f℃").format(bat / 10f) else "—"
        val rss = ss?.rssMb?.takeIf { it > 0 }?.let { "${it}M" } ?: "—"
        // 一行显示：段内不断行（不换行空格），宽度不够时才在段与段之间换行
        val segs = mutableListOf("CPU $cpu", temp, tr("内存 %.1f/%.1fG").format(avail / 1024f, total / 1024f) + if (mi.lowMemory) " ⚠" else "")
        if (ss != null) { segs += tr("进程 {0}", rss); segs += tr("断流 {0}", ss.underruns) } else segs += tr("未开始变声")
        // 每段内部用不换行空格 + 词连接符（U+2060）粘住，只在段与段之间换行，避免「进/程624M」这种拆字
        return segs.joinToString("  ") { seg -> seg.replace(' ', '\u00A0').toList().joinToString("\u2060") }
    }

    private fun remove() {
        h.removeCallbacksAndMessages(null)
        root?.let { runCatching { wm.removeViewImmediate(it) } }
        root = null; running = false
        LiveService.refresh(applicationContext)
    }
}
