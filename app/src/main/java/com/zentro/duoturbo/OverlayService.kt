package com.zentro.duoturbo

import android.app.*
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import android.content.res.ColorStateList
import android.content.pm.ServiceInfo
import android.graphics.Color
import android.graphics.PixelFormat
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowManager
import android.widget.LinearLayout
import android.widget.SeekBar
import android.widget.TextView
import android.widget.Toast
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Floating edge sidebar. Refreshes once every 2s (not every frame) so it never costs FPS or adds heat. */
class OverlayService : Service() {
    private var root: LinearLayout? = null
    private var hzTv: TextView? = null
    private var batTv: TextView? = null
    private var tempTv: TextView? = null
    private var dndOn = false
    private val h = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var statusTv: TextView? = null
    private var guardTv: TextView? = null
    private val modeChips = mutableMapOf<PerfMode, TextView>()
    private var frame: GradientDrawable? = null
    private var params: WindowManager.LayoutParams? = null
    private var cur = PerfMode.BALANCE
    private var targetHz = 0
    private var busy = false
    private var lastWarn = 0L
    // thin edge handle + slide-out panel
    private var handleView: View? = null
    private var hParams: WindowManager.LayoutParams? = null
    private var panelView: LinearLayout? = null
    private var chatView: LinearLayout? = null
    private var sideRight = false
    private var handleColor = Color.parseColor("#39DFFF")
    private val autoClose = Runnable { closePanel() }

    private val tick = object : Runnable {
        override fun run() {
            if (root == null) return
            val hz = PerfEngine.currentHz(this@OverlayService)
            hzTv?.text = "$hz Hz"
            // amber when the display runs below the Hz this mode asked for (the system is holding it back)
            hzTv?.setTextColor(if (cur != PerfMode.BALANCE && targetHz > 0 && hz < targetHz - 5) Color.parseColor("#FFA52F") else Color.parseColor("#39DFFF"))
            val t = Booster.batteryTemp(this@OverlayService)
            tempTv?.text = "%.1f°C %s".format(t, Booster.thermal(this@OverlayService))
            val bi = registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            val bl = bi?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val bs = bi?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            batTv?.text = if (bl >= 0 && bs > 0) "BAT ${bl * 100 / bs}%" else "BAT --%"
            guard(t)
            h.postDelayed(this, 2000)
        }
    }

    override fun onBind(i: Intent?): IBinder? = null

    override fun onStartCommand(i: Intent?, f: Int, id: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("ovl", "Game Sidebar", NotificationManager.IMPORTANCE_LOW))
        val n = Notification.Builder(this, "ovl").setSmallIcon(android.R.drawable.ic_menu_manage).setContentTitle("Zentro Game Sidebar active").build()
        if (Build.VERSION.SDK_INT >= 34) startForeground(8, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE) else startForeground(8, n)
        if (root == null) build()
        return START_STICKY
    }

    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()

    private fun chip(t: String, color: Int, click: (TextView) -> Unit) = TextView(this).apply {
        text = t; setTextColor(color); textSize = 11f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        letterSpacing = 0.035f
        setPadding(dp(11), dp(9), dp(11), dp(9)); setOnClickListener { click(this) }
        background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            intArrayOf(Color.parseColor("#CC202A50"), Color.parseColor("#CC0C1027"))).apply {
            cornerRadius = dp(15).toFloat()
            setStroke(dp(1), (color and 0x00FFFFFF) or 0x66000000)
        }
        elevation = dp(5).toFloat()
        layoutParams = LinearLayout.LayoutParams(-2, -2).apply { setMargins(dp(3), dp(3), dp(3), dp(3)) }
    }

    private fun styleMode(tv: TextView, m: PerfMode, on: Boolean) {
        tv.background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
            if (on) intArrayOf(Color.parseColor("#FFFFA52F"), Color.parseColor("#FFFF35B8"), Color.parseColor("#FF743BFF"))
            else intArrayOf(Color.parseColor("#AA101329"), Color.parseColor("#CC070A18"))).apply {
            cornerRadius = dp(13).toFloat()
            setStroke(dp(1), if (on) Color.WHITE else (m.argb and 0x00FFFFFF) or 0x88000000.toInt())
        }
        tv.setTextColor(if (on) Color.WHITE else m.argb)
        tv.elevation = if (on) dp(9).toFloat() else dp(2).toFloat()
    }

    private fun showMode(m: PerfMode) {
        cur = m
        modeChips.forEach { (k, v) -> styleMode(v, k, k == m) }
        frame?.setStroke(dp(1), m.argb)
        handleColor = (0x99 shl 24) or (m.argb and 0x00FFFFFF)
        handleView?.background = handleDrawable()
        targetHz = PerfEngine.targetMode(this, m)?.refreshRate?.toInt() ?: 0
    }

    /** Overlay windows are visible over the game, so a refresh-rate hint on ours is the one Android lets us apply in-game. */
    private fun hintOverlay(m: PerfMode) {
        val dm = PerfEngine.targetMode(this, m) ?: return
        val wm = getSystemService(WindowManager::class.java)
        listOf(root to params, handleView to hParams).forEach { (v, p) ->
            if (v != null && p != null) {
                p.preferredDisplayModeId = dm.modeId; p.preferredRefreshRate = dm.refreshRate
                runCatching { wm.updateViewLayout(v, p) }
            }
        }
    }

    private fun edgeGravity() = (if (sideRight) Gravity.END else Gravity.START) or Gravity.CENTER_VERTICAL

    /** Thin, translucent pill hugging the screen edge; the touch area is a bit wider than what is drawn. */
    private fun handleDrawable(): android.graphics.drawable.Drawable {
        val pill = GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
            intArrayOf(Color.parseColor("#FF39DFFF"), Color.parseColor("#FF743BFF"), Color.parseColor("#FFFF35B8"), Color.parseColor("#FFFFA52F"))).apply {
            cornerRadius = dp(2).toFloat()
        }
        val gap = dp(13)
        return android.graphics.drawable.InsetDrawable(pill, if (sideRight) gap else 0, 0, if (sideRight) 0 else gap, 0)
    }

    private fun openPanel() {
        val w = root ?: return
        w.visibility = View.VISIBLE; handleView?.visibility = View.GONE
        w.translationX = if (sideRight) dp(160).toFloat() else -dp(160).toFloat()
        w.animate().translationX(0f).setDuration(220).start()
        h.removeCallbacks(autoClose); h.postDelayed(autoClose, 12_000)
    }

    private fun closePanel() {
        root?.visibility = View.GONE; handleView?.visibility = View.VISIBLE
        h.removeCallbacks(autoClose)
    }

    private fun switchSide() {
        sideRight = !sideRight
        Prefs.put(this, "ovl_side", if (sideRight) "right" else "left")
        val wm = getSystemService(WindowManager::class.java)
        params?.let { p -> p.gravity = edgeGravity(); root?.let { v -> runCatching { wm.updateViewLayout(v, p) } } }
        hParams?.let { p -> p.gravity = edgeGravity(); handleView?.let { v -> v.background = handleDrawable(); runCatching { wm.updateViewLayout(v, p) } } }
        val w = root; val a = panelView; val c = chatView
        if (w != null && a != null && c != null) {
            w.removeAllViews()
            if (sideRight) { w.addView(c); w.addView(a) } else { w.addView(a); w.addView(c) }
        }
        h.removeCallbacks(autoClose); h.postDelayed(autoClose, 12_000)
    }

    private fun buildHandle() {
        val wm = getSystemService(WindowManager::class.java)
        val hp = WindowManager.LayoutParams(dp(16), dp(72), WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL,
            PixelFormat.TRANSLUCENT).apply { gravity = edgeGravity(); y = Prefs.int(this@OverlayService, "ovl_y", 0) }
        val v = View(this)
        v.background = handleDrawable()
        var downX = 0f; var downY = 0f; var startY = 0; var dragged = false; var opened = false
        val maxY = resources.displayMetrics.heightPixels / 2 - dp(60)
        v.setOnTouchListener { _, e ->
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { downX = e.rawX; downY = e.rawY; startY = hp.y; dragged = false; opened = false }
                MotionEvent.ACTION_MOVE -> {
                    val dx = e.rawX - downX; val dy = e.rawY - downY
                    val inward = if (sideRight) -dx else dx
                    if (!opened && !dragged && inward > dp(14) && inward > Math.abs(dy)) { opened = true; openPanel() }
                    else if (!opened && Math.abs(dy) > dp(10)) {
                        dragged = true
                        hp.y = (startY + dy.toInt()).coerceIn(-maxY, maxY)
                        runCatching { wm.updateViewLayout(v, hp) }
                    }
                }
                MotionEvent.ACTION_UP -> {
                    if (dragged) Prefs.put(this, "ovl_y", hp.y)
                    else if (!opened && Math.abs(e.rawX - downX) < dp(8) && Math.abs(e.rawY - downY) < dp(8)) openPanel()
                }
            }
            true
        }
        wm.addView(v, hp)
        handleView = v; hParams = hp
    }

    /** Live Thermal & FPS Guard: warns above 42°C (or Android THROTTLE) and offers a one-tap switch to Balance. */
    private fun guard(temp: Float) {
        val g = PerfEngine.guard(this, temp)
        val tv = guardTv ?: return
        if (g == null) { tv.visibility = View.GONE; return }
        tv.text = g + if (cur != PerfMode.BALANCE) "\nTap here → BALANCE" else "\nClose heavy apps / lower brightness."
        tv.visibility = View.VISIBLE
        val now = System.currentTimeMillis()
        if (now - lastWarn > 120_000) { lastWarn = now; Toast.makeText(this, "⚠ %.1f°C — risk of thermal lag".format(temp), Toast.LENGTH_LONG).show() }
    }

    private fun boost(m: PerfMode) {
        if (busy) return
        busy = true
        val pkg = Prefs.launchPkg(this)
        PerfEngine.setMode(this, m, pkg); showMode(m); hintOverlay(m)
        val job = scope.async { PerfEngine.run(this@OverlayService, m, pkg) }
        scope.launch {
            // 1.5 s optimisation animation for High/Ultra; Balance just applies
            if (m != PerfMode.BALANCE) {
                for (i in 1..10) { statusTv?.text = "⚡ OPTIMIZING ${i * 10}%"; delay(150) }
            } else {
                statusTv?.text = "⚡ APPLYING…"
            }
            val r = runCatching { job.await() }.getOrNull()
            statusTv?.text = if (r == null) "✗ failed" else "✓ +${r.freedMb}MB · %.1f°C · ${r.hz}Hz".format(r.batteryC)
            statusTv?.setTextColor(m.argb)
            busy = false
        }
    }

    private var handle: Handle? = null
    private var lastRing = 0L
    private fun duoSend(node: String, text: String?) {
        val code = Prefs.str(this, "room")
        if (code.isBlank()) return
        val be = Backend.get(this)
        if (be.configured(this) != null || be.uid() == null) return
        if (text != null) {
            be.send(code, mapOf("from" to (be.uid() ?: ""), "zid" to Ids.myZid(this), "nick" to Prefs.str(this, "nick"), "type" to "text", "text" to text, "vanish" to false)) {
                Toast.makeText(this, it, Toast.LENGTH_SHORT).show()
            }
            Toast.makeText(this, "Sent", Toast.LENGTH_SHORT).show()
        } else {
            if (Ids.modeOf(code) == 2) { Toast.makeText(this, "Ringing is off in the Open Lobby", Toast.LENGTH_SHORT).show(); return }
            if (System.currentTimeMillis() - lastRing < 30_000) return
            lastRing = System.currentTimeMillis()
            be.ring(code, Ids.myZid(this), null) { err -> if (err == null) Toast.makeText(this, "Sent", Toast.LENGTH_SHORT).show() }
        }
    }

    private fun build() {
        val cyan = Color.parseColor("#39DFFF"); val red = Color.parseColor("#FF426E")
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        hzTv = chip("-- Hz", cyan) {}; tempTv = chip("--°C", red) {}
        batTv = chip("BAT --%", Color.parseColor("#49F5B8")) {}
        body.addView(hzTv); body.addView(tempTv); body.addView(batTv)
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(dp(124), -2) }
        PerfMode.entries.forEach { m ->
            val tv = TextView(this).apply {
                text = m.short; textSize = 10f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
                setPadding(dp(2), dp(7), dp(2), dp(7)); setOnClickListener { boost(m) }
                layoutParams = LinearLayout.LayoutParams(0, -2, 1f).apply { setMargins(dp(2), dp(2), dp(2), dp(2)) }
            }
            modeChips[m] = tv; modes.addView(tv)
        }
        body.addView(modes)
        statusTv = TextView(this).apply { text = "MODE: ${PerfEngine.mode(this@OverlayService).label.uppercase()}"; setTextColor(Color.WHITE); textSize = 10f; gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(dp(124), -2) }
        body.addView(statusTv)
        guardTv = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 10f; typeface = Typeface.DEFAULT_BOLD; visibility = View.GONE
            setPadding(dp(8), dp(8), dp(8), dp(8)); layoutParams = LinearLayout.LayoutParams(dp(124), -2).apply { setMargins(0, dp(5), 0, dp(5)) }
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#DDFF426E"), Color.parseColor("#CC743BFF"))).apply {
                cornerRadius = dp(13).toFloat(); setStroke(dp(1), Color.parseColor("#FFFFA52F"))
            }
            setOnClickListener { if (cur != PerfMode.BALANCE) boost(PerfMode.BALANCE) }
        }
        body.addView(guardTv)
        body.addView(chip("RAM BOOST", Color.parseColor("#49F5B8")) { v -> Booster.ramBoost(this, Prefs.launchPkg(this)); v.text = "RAM ✓" })
        body.addView(chip("DND OFF", Color.parseColor("#FFA52F")) { v -> dndOn = !dndOn; if (Booster.dnd(this, dndOn)) v.text = if (dndOn) "DND ON" else "DND OFF" })
        body.addView(chip("⇄ SIDE", Color.parseColor("#C4A8FF")) { switchSide() })
        body.addView(SeekBar(this).apply {
            max = 100; progress = 70
            thumbTintList = ColorStateList.valueOf(Color.parseColor("#FF35B8")); progressTintList = ColorStateList.valueOf(Color.parseColor("#FF35B8"))
            layoutParams = LinearLayout.LayoutParams(dp(96), LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) Booster.brightness(this@OverlayService, p / 100f, false) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply {   // neon-glass panel; the stroke colour follows the active mode (see showMode)
                orientation = GradientDrawable.Orientation.TL_BR
                colors = intArrayOf(Color.parseColor("#F026366D"), Color.parseColor("#F0141A3C"), Color.parseColor("#F0070A18"))
                cornerRadius = dp(22).toFloat(); setStroke(dp(2), Color.parseColor("#CCFF35B8")); frame = this
            }
            addView(chip("⚡ ✕", cyan) { closePanel() })
            addView(body)
        }
        val chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            background = GradientDrawable(GradientDrawable.Orientation.TL_BR,
                intArrayOf(Color.parseColor("#F026366D"), Color.parseColor("#F00C1027"))).apply {
                cornerRadius = dp(20).toFloat(); setStroke(dp(1), Color.parseColor("#AA39DFFF"))
            }
            elevation = dp(12).toFloat(); layoutParams = LinearLayout.LayoutParams(dp(170), -2)
        }
        val log = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f; maxLines = 9; setPadding(dp(10), dp(10), dp(10), dp(10)); setLineSpacing(dp(3).toFloat(), 1.05f) }
        chat.addView(log)
        listOf("Come Online!", "5 Mins", "Lobby Ready", "Last Match").forEach { t -> chat.addView(chip(t, cyan) { duoSend("msgs", t) }) }
        chat.addView(chip("🔔 RING DUO", red) { duoSend("rings", null) })
        body.addView(chip("DUO CHAT", Color.parseColor("#FF35B8")) {
            chat.visibility = if (chat.visibility == View.VISIBLE) View.GONE else View.VISIBLE
            val code = Prefs.str(this, "room")
            val be = Backend.get(this)
            if (handle == null && code.isNotBlank() && be.configured(this) == null) {
                handle = be.observeMessages(code, { list ->
                    log.text = if (Prefs.str(this@OverlayService, "pin").isNotBlank()) "Messages hidden (Duo Hub is locked)"
                    else list.filter { !Blocks.has(this@OverlayService, it.zid) }.takeLast(5)
                        .joinToString("\n") { "${it.nick}: " + (if (it.secret || it.type == "game") "[${it.type}]" else it.text.ifBlank { "[${it.type}]" }) }
                }, { log.text = it })
            } else if (handle == null) log.text = "Join a Duo room first"
        })
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL }
        sideRight = Prefs.str(this, "ovl_side", "left") == "right"
        if (sideRight) { wrap.addView(chat); wrap.addView(r) } else { wrap.addView(r); wrap.addView(chat) }
        panelView = r; chatView = chat
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS or
                WindowManager.LayoutParams.FLAG_NOT_TOUCH_MODAL or WindowManager.LayoutParams.FLAG_WATCH_OUTSIDE_TOUCH, PixelFormat.TRANSLUCENT)
            .apply { gravity = edgeGravity() }
        // taps on the game close the panel again, so it never gets in the way while playing
        wrap.setOnTouchListener { _, ev -> if (ev.action == MotionEvent.ACTION_OUTSIDE) closePanel(); false }
        wrap.visibility = View.GONE
        getSystemService(WindowManager::class.java).addView(wrap, lp)
        root = wrap; params = lp
        buildHandle()
        showMode(PerfEngine.mode(this)); hintOverlay(cur)   // keep the Hz lock of the saved mode while the game runs
        h.post(tick)
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null); scope.cancel()
        handle?.close(); handle = null
        root?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        handleView?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        root = null; handleView = null
        super.onDestroy()
    }
}
