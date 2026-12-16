package com.zentro.duoturbo

import android.app.*
import android.content.Intent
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

    private val tick = object : Runnable {
        override fun run() {
            if (root == null) return
            val hz = PerfEngine.currentHz(this@OverlayService)
            hzTv?.text = "$hz Hz"
            // amber when the display runs below the Hz this mode asked for (the system is holding it back)
            hzTv?.setTextColor(if (cur != PerfMode.BALANCE && targetHz > 0 && hz < targetHz - 5) Color.parseColor("#FFA726") else Color.parseColor("#00F0FF"))
            val t = Booster.batteryTemp(this@OverlayService)
            tempTv?.text = "%.1f°C %s".format(t, Booster.thermal(this@OverlayService))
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
        text = t; setTextColor(color); textSize = 12f; typeface = Typeface.DEFAULT_BOLD; gravity = Gravity.CENTER
        setPadding(dp(10), dp(8), dp(10), dp(8)); setOnClickListener { click(this) }
    }

    private fun styleMode(tv: TextView, m: PerfMode, on: Boolean) {
        tv.background = GradientDrawable().apply {
            cornerRadius = dp(8).toFloat(); setColor(if (on) m.argb else Color.TRANSPARENT); setStroke(dp(1), m.argb)
        }
        tv.setTextColor(if (on) Color.parseColor("#0B0D17") else m.argb)
    }

    private fun showMode(m: PerfMode) {
        cur = m
        modeChips.forEach { (k, v) -> styleMode(v, k, k == m) }
        frame?.setStroke(dp(1), m.argb)
        targetHz = PerfEngine.targetMode(this, m)?.refreshRate?.toInt() ?: 0
    }

    /** Overlay windows are visible over the game, so a refresh-rate hint on ours is the one Android lets us apply in-game. */
    private fun hintOverlay(m: PerfMode) {
        val p = params ?: return; val r = root ?: return
        val dm = PerfEngine.targetMode(this, m) ?: return
        p.preferredDisplayModeId = dm.modeId; p.preferredRefreshRate = dm.refreshRate
        runCatching { getSystemService(WindowManager::class.java).updateViewLayout(r, p) }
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
        val cyan = Color.parseColor("#00F0FF"); val red = Color.parseColor("#FF0055")
        val body = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_HORIZONTAL }
        hzTv = chip("-- Hz", cyan) {}; tempTv = chip("--°C", red) {}
        body.addView(hzTv); body.addView(tempTv)
        val modes = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; layoutParams = LinearLayout.LayoutParams(dp(138), -2) }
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
            layoutParams = LinearLayout.LayoutParams(dp(138), -2) }
        body.addView(statusTv)
        guardTv = TextView(this).apply {
            setTextColor(Color.WHITE); textSize = 10f; typeface = Typeface.DEFAULT_BOLD; visibility = View.GONE
            setPadding(dp(6), dp(6), dp(6), dp(6)); layoutParams = LinearLayout.LayoutParams(dp(138), -2).apply { setMargins(0, dp(4), 0, dp(4)) }
            background = GradientDrawable().apply { setColor(Color.parseColor("#CCB3001E")); cornerRadius = dp(8).toFloat() }
            setOnClickListener { if (cur != PerfMode.BALANCE) boost(PerfMode.BALANCE) }
        }
        body.addView(guardTv)
        body.addView(chip("RAM BOOST", Color.WHITE) { v -> Booster.ramBoost(this, Prefs.launchPkg(this)); v.text = "RAM ✓" })
        body.addView(chip("DND OFF", Color.WHITE) { v -> dndOn = !dndOn; if (Booster.dnd(this, dndOn)) v.text = if (dndOn) "DND ON" else "DND OFF" })
        body.addView(SeekBar(this).apply {
            max = 100; progress = 70; layoutParams = LinearLayout.LayoutParams(dp(110), LinearLayout.LayoutParams.WRAP_CONTENT)
            setOnSeekBarChangeListener(object : SeekBar.OnSeekBarChangeListener {
                override fun onProgressChanged(s: SeekBar?, p: Int, u: Boolean) { if (u) Booster.brightness(this@OverlayService, p / 100f, false) }
                override fun onStartTrackingTouch(s: SeekBar?) {}
                override fun onStopTrackingTouch(s: SeekBar?) {}
            })
        })
        val r = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            background = GradientDrawable().apply { setColor(Color.parseColor("#CC0B0D17")); cornerRadius = dp(16).toFloat(); setStroke(dp(1), cyan); frame = this }
            addView(chip("⚡", cyan) { body.visibility = if (body.visibility == View.VISIBLE) View.GONE else View.VISIBLE })
            addView(body)
        }
        val chat = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL; visibility = View.GONE
            setBackgroundColor(Color.parseColor("#E60B0D17")); layoutParams = LinearLayout.LayoutParams(dp(200), -2)
        }
        val log = TextView(this).apply { setTextColor(Color.WHITE); textSize = 12f; maxLines = 9; setPadding(dp(8), dp(8), dp(8), dp(8)) }
        chat.addView(log)
        listOf("Come Online!", "5 Mins", "Lobby Ready", "Last Match").forEach { t -> chat.addView(chip(t, cyan) { duoSend("msgs", t) }) }
        chat.addView(chip("🔔 RING DUO", red) { duoSend("rings", null) })
        body.addView(chip("DUO CHAT", cyan) {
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
        val wrap = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; addView(r); addView(chat) }
        val lp = WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
            WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
            WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_LAYOUT_NO_LIMITS, PixelFormat.TRANSLUCENT)
            .apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        getSystemService(WindowManager::class.java).addView(wrap, lp)
        root = wrap; params = lp
        showMode(PerfEngine.mode(this)); hintOverlay(cur)   // keep the Hz lock of the saved mode while the game runs
        h.post(tick)
    }

    override fun onDestroy() {
        h.removeCallbacksAndMessages(null); scope.cancel()
        handle?.close(); handle = null
        root?.let { runCatching { getSystemService(WindowManager::class.java).removeView(it) } }
        root = null
        super.onDestroy()
    }
}
