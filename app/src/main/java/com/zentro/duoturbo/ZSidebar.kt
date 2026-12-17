package com.zentro.duoturbo

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.BatteryManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.FrameLayout
import android.widget.LinearLayout
import android.widget.TextView

/**
 * Game sidebar: a very thin glowing handle on the screen edge. Swipe it inward and a slim panel
 * slides out (FPS or screen Hz, battery, temperature, performance mode, live chat). Touch anywhere
 * else on the screen and the panel disappears again. Nothing is shown over the game until you swipe.
 *
 * Needs the SYSTEM_ALERT_WINDOW permission, which your manifest already has.
 */

/** Chat lines for the panel. Call SidebarBus.pushChat(name, text) when a message arrives (e.g. from DuoMessagingService). */
object SidebarBus {
    data class Line(val name: String, val text: String)

    private val lines = ArrayList<Line>()
    var onChange: (() -> Unit)? = null

    fun pushChat(name: String, text: String) {
        Handler(Looper.getMainLooper()).post {
            lines.add(Line(name.take(14), text.take(60)))
            while (lines.size > 20) lines.removeAt(0)
            onChange?.invoke()
        }
    }

    fun recent(n: Int): List<Line> = lines.takeLast(n)
}

/** Plug your real engine in here. Anything left null falls back to a safe default. */
object SidebarHooks {
    /** Real in-game FPS if you can measure it. Return null when unknown (the panel then shows screen Hz). */
    var fps: (() -> Int?)? = null

    /** Current performance mode name: "Balanced", "Ultra" or "Saver". */
    var mode: (() -> String)? = null

    /** Called when the user taps a mode in the panel. Connect it to the same engine Turbo Boost uses. */
    var setMode: ((String) -> Unit)? = null
}

object SidebarPrefs {
    private fun sp(c: Context) = c.getSharedPreferences("zsidebar", Context.MODE_PRIVATE)

    fun enabled(c: Context) = sp(c).getBoolean("on", false)
    fun setEnabled(c: Context, v: Boolean) = sp(c).edit().putBoolean("on", v).apply()

    /** "L" or "R" */
    fun side(c: Context): String = sp(c).getString("side", "R") ?: "R"
    fun setSide(c: Context, v: String) = sp(c).edit().putString("side", v).apply()

    /** Handle opacity, 30..100 */
    fun alpha(c: Context) = sp(c).getInt("alpha", 80)
    fun setAlpha(c: Context, v: Int) = sp(c).edit().putInt("alpha", v.coerceIn(30, 100)).apply()

    fun showFps(c: Context) = sp(c).getBoolean("fps", true)
    fun setShowFps(c: Context, v: Boolean) = sp(c).edit().putBoolean("fps", v).apply()
    fun showBat(c: Context) = sp(c).getBoolean("bat", true)
    fun setShowBat(c: Context, v: Boolean) = sp(c).edit().putBoolean("bat", v).apply()
    fun showChat(c: Context) = sp(c).getBoolean("chat", true)
    fun setShowChat(c: Context, v: Boolean) = sp(c).edit().putBoolean("chat", v).apply()

    fun mode(c: Context): String = sp(c).getString("mode", "Balanced") ?: "Balanced"
    fun setMode(c: Context, v: String) = sp(c).edit().putString("mode", v).apply()
}

object ZSidebar {
    private val main = Handler(Looper.getMainLooper())
    private var wm: WindowManager? = null
    private var handle: View? = null
    private var panel: View? = null
    private var ticker: Runnable? = null
    private var autoClose: Runnable? = null

    private const val CYAN = 0xFF2DE2FF.toInt()
    private const val VIOLET = 0xFF7A4BFF.toInt()
    private const val PINK = 0xFFFF3FA4.toInt()
    private const val AMBER = 0xFFFFB02E.toInt()
    private const val GREEN = 0xFF35E08A.toInt()

    private fun dp(c: Context, v: Int) = (v * c.resources.displayMetrics.density).toInt()

    fun canDraw(c: Context) = Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(c)

    @Suppress("DEPRECATION")
    private fun overlayType() =
        if (Build.VERSION.SDK_INT >= 26) WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY
        else WindowManager.LayoutParams.TYPE_PHONE

    /** Re-reads the saved settings: shows, moves or removes the handle. Safe to call any time. */
    fun apply(ctx: Context) {
        hide()
        if (SidebarPrefs.enabled(ctx) && canDraw(ctx)) show(ctx)
    }

    fun show(ctx: Context) {
        val c = ctx.applicationContext
        if (handle != null) return
        val w = c.getSystemService(Context.WINDOW_SERVICE) as WindowManager
        wm = w
        val left = SidebarPrefs.side(c) == "L"

        val root = FrameLayout(c)
        val bar = View(c)
        bar.background = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, intArrayOf(CYAN, VIOLET, PINK)).apply {
            cornerRadius = dp(c, 2).toFloat()
        }
        root.addView(
            bar,
            FrameLayout.LayoutParams(dp(c, 3), ViewGroup.LayoutParams.MATCH_PARENT, if (left) Gravity.START else Gravity.END)
        )
        root.alpha = SidebarPrefs.alpha(c) / 100f

        // Only a swipe inward opens the panel, so a stray tap while gaming does nothing.
        root.setOnTouchListener(object : View.OnTouchListener {
            var x0 = 0f
            var done = false
            override fun onTouch(v: View, e: MotionEvent): Boolean {
                when (e.actionMasked) {
                    MotionEvent.ACTION_DOWN -> { x0 = e.rawX; done = false }
                    MotionEvent.ACTION_MOVE -> {
                        val dx = e.rawX - x0
                        val inward = if (left) dx else -dx
                        if (!done && inward > dp(c, 16)) { done = true; openPanel(c) }
                    }
                }
                return true
            }
        })

        val lp = WindowManager.LayoutParams(
            dp(c, 26), dp(c, 90), overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = (if (left) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL }

        runCatching { w.addView(root, lp); handle = root }
    }

    fun hide() {
        stopTicker()
        autoClose?.let { main.removeCallbacks(it) }
        SidebarBus.onChange = null
        val w = wm
        panel?.let { v -> runCatching { w?.removeViewImmediate(v) } }
        handle?.let { v -> runCatching { w?.removeViewImmediate(v) } }
        panel = null
        handle = null
    }

    private fun stopTicker() {
        ticker?.let { main.removeCallbacks(it) }
        ticker = null
    }

    private fun tv(c: Context, t: String, sp: Float, color: Int, bold: Boolean = false) = TextView(c).apply {
        text = t
        textSize = sp
        setTextColor(color)
        if (bold) typeface = Typeface.DEFAULT_BOLD
    }

    private fun box(c: Context, fill: Int, stroke: Int, radiusDp: Int) = GradientDrawable().apply {
        setColor(fill)
        setStroke(dp(c, 1), stroke)
        cornerRadius = dp(c, radiusDp).toFloat()
    }

    private fun openPanel(c: Context) {
        if (panel != null) return
        val w = wm ?: return
        val left = SidebarPrefs.side(c) == "L"

        val card = LinearLayout(c).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(c, 10), dp(c, 8), dp(c, 10), dp(c, 8))
            background = GradientDrawable(
                GradientDrawable.Orientation.TL_BR, intArrayOf(0xF01E183C.toInt(), 0xF00A0818.toInt())
            ).apply { setStroke(dp(c, 1), 0x33FFFFFF); cornerRadius = dp(c, 16).toFloat() }
        }

        // title row
        val title = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        title.addView(tv(c, "ZENTRO", 11f, CYAN, true), LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f))
        title.addView(tv(c, "\u2715", 13f, 0xB3FFFFFF.toInt()).apply { setOnClickListener { closePanel(c) }; setPadding(dp(c, 8), 0, 0, 0) })
        card.addView(title)

        // FPS or Hz
        val fpsRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.BOTTOM }
        val fpsTv = tv(c, "--", 22f, GREEN, true)
        val fpsLab = tv(c, "FPS", 11f, 0x99FFFFFF.toInt()).apply { setPadding(dp(c, 6), 0, 0, dp(c, 3)) }
        fpsRow.addView(fpsTv); fpsRow.addView(fpsLab)
        if (SidebarPrefs.showFps(c)) card.addView(fpsRow)

        // battery + temperature
        val batRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        val batTv = tv(c, "--%", 13f, AMBER, true)
        val tempTv = tv(c, "--\u00B0C", 13f, 0xFFFF7AB8.toInt(), true).apply { setPadding(dp(c, 12), 0, 0, 0) }
        batRow.addView(batTv); batRow.addView(tempTv)
        if (SidebarPrefs.showBat(c)) card.addView(batRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 4) })

        // performance mode chips
        val modes = listOf("Balanced", "Ultra", "Saver")
        val modeCols = listOf(CYAN to VIOLET, PINK to AMBER, GREEN to CYAN)
        val chipRow = LinearLayout(c).apply { orientation = LinearLayout.HORIZONTAL }
        val chips = ArrayList<TextView>()
        fun paintChips() {
            val cur = SidebarHooks.mode?.invoke() ?: SidebarPrefs.mode(c)
            chips.forEachIndexed { i, t ->
                val on = modes[i] == cur
                t.background = if (on) GradientDrawable(GradientDrawable.Orientation.LEFT_RIGHT, intArrayOf(modeCols[i].first, modeCols[i].second)).apply { cornerRadius = dp(c, 10).toFloat() }
                else box(c, 0x0DFFFFFF, 0x2EFFFFFF, 10)
                t.setTextColor(if (on) 0xFFFFFFFF.toInt() else 0xCCFFFFFF.toInt())
            }
        }
        modes.forEachIndexed { i, m ->
            val t = tv(c, m, 10f, 0xFFFFFFFF.toInt(), true).apply {
                gravity = Gravity.CENTER
                setPadding(0, dp(c, 6), 0, dp(c, 6))
                setOnClickListener {
                    SidebarPrefs.setMode(c, m)
                    SidebarHooks.setMode?.invoke(m)
                    paintChips()
                }
            }
            chips.add(t)
            chipRow.addView(t, LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply { if (i > 0) leftMargin = dp(c, 4) })
        }
        paintChips()
        card.addView(chipRow, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 8) })

        // live chat
        val chatBox = LinearLayout(c).apply { orientation = LinearLayout.VERTICAL }
        fun paintChat() {
            chatBox.removeAllViews()
            val rec = SidebarBus.recent(3)
            if (rec.isEmpty()) {
                chatBox.addView(tv(c, "No new chat", 11f, 0x99FFFFFF.toInt()))
            } else rec.forEach { l ->
                chatBox.addView(tv(c, "${l.name}: ${l.text}", 11f, 0xFFFFFFFF.toInt()).apply {
                    maxLines = 2
                    background = box(c, 0x14FFFFFF, 0x00000000, 8)
                    setPadding(dp(c, 6), dp(c, 3), dp(c, 6), dp(c, 3))
                }, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 3) })
            }
        }
        if (SidebarPrefs.showChat(c)) {
            card.addView(chatBox, LinearLayout.LayoutParams(-1, -2).apply { topMargin = dp(c, 6) })
            paintChat()
            SidebarBus.onChange = { paintChat() }
        }

        val wrap = FrameLayout(c).apply {
            setPadding(dp(c, 6), dp(c, 6), dp(c, 6), dp(c, 6))
            addView(card, FrameLayout.LayoutParams(-1, -2, Gravity.CENTER_VERTICAL))
        }
        // A touch anywhere outside the panel closes it.
        wrap.setOnTouchListener { _, e ->
            if (e.actionMasked == MotionEvent.ACTION_OUTSIDE) closePanel(c)
            false
        }

        val lp = WindowManager.LayoutParams(
            dp(c, 166), ViewGroup.LayoutParams.WRAP_CONTENT, overlayType(),
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or
                WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH or
                WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS,
            PixelFormat.TRANSLUCENT
        ).apply { gravity = (if (left) Gravity.START else Gravity.END) or Gravity.CENTER_VERTICAL }

        val ok = runCatching { w.addView(wrap, lp) }.isSuccess
        if (!ok) return
        panel = wrap
        handle?.visibility = View.INVISIBLE
        wrap.translationX = (if (left) -dp(c, 180) else dp(c, 180)).toFloat()
        wrap.animate().translationX(0f).setDuration(220).start()

        // live numbers once a second
        val r = object : Runnable {
            override fun run() {
                @Suppress("DEPRECATION")
                val hz = w.defaultDisplay.refreshRate.toInt()
                val real = runCatching { SidebarHooks.fps?.invoke() }.getOrNull()
                if (real != null) {
                    fpsTv.text = "$real"
                    fpsLab.text = "FPS"
                    fpsTv.setTextColor(if (real >= 55) GREEN else if (real >= 40) AMBER else 0xFFFF5A3C.toInt())
                } else {
                    fpsTv.text = "$hz"
                    fpsLab.text = "Hz screen"
                    fpsTv.setTextColor(CYAN)
                }
                val i = c.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
                val lvl = i?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
                val sc = i?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
                val t = (i?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0) / 10
                batTv.text = if (lvl >= 0 && sc > 0) "${lvl * 100 / sc}%" else "--%"
                tempTv.text = "$t\u00B0C"
                paintChips()
                main.postDelayed(this, 1000L)
            }
        }
        ticker = r
        main.post(r)

        val ac = Runnable { closePanel(c) }
        autoClose = ac
        main.postDelayed(ac, 12_000L)
    }

    private fun closePanel(c: Context) {
        val v = panel ?: return
        panel = null
        stopTicker()
        autoClose?.let { main.removeCallbacks(it) }
        SidebarBus.onChange = null
        val left = SidebarPrefs.side(c) == "L"
        val w = wm
        v.animate().translationX((if (left) -dp(c, 180) else dp(c, 180)).toFloat()).setDuration(180)
            .withEndAction { runCatching { w?.removeViewImmediate(v) } }
            .start()
        handle?.visibility = View.VISIBLE
    }
}
