package com.livingroom.remote

import android.app.Activity
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.drawable.GradientDrawable
import android.os.Bundle
import android.text.InputType
import android.util.TypedValue
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import org.json.JSONObject

/**
 * Settings: Apps, Picture, Wi-Fi, Bluetooth. Picture, Wi-Fi and Bluetooth are changed right here on the phone;
 * the TV sends what it has ("tvset") and the phone sends back what you pick.
 * One screen for all four: no "page" = the menu, otherwise page = picture / wifi / bluetooth.
 */
class SettingsActivity : Activity() {
    private lateinit var s: Scale
    private lateinit var list: LinearLayout
    private var page: String? = null
    private var joining: String? = null       // Wi-Fi network you tapped, waiting for its password
    private var dragging = false

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        s = Scale(this)
        page = intent.getStringExtra("page")
        val root = FrameLayout(this).apply { setBackgroundColor(Color.BLACK) }
        setContentView(root)
        if (page == null) menu(root) else detail(root)
    }

    // ------------------------------------------------------------------------------- the menu

    private fun menu(root: FrameLayout) {
        val back = ImageView(this).apply { setImageResource(R.drawable.ic_back); setPadding(s.px(8), s.px(8), s.px(8), s.px(8))
            setOnClickListener { tap(it); finish() } }
        root.place(s, back, 36f, 66f, 40f, 40f)
        val title = text(s, 28f, bold = true).apply { text = "Settings"; gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        root.place(s, title, 62f + 130f, 66f, 260f, 40f)
        val items = listOf(
            Triple("Apps", R.drawable.ic_apps, null),
            Triple("Wi-Fi", R.drawable.ic_wifi, "wifi"),
            Triple("Bluetooth", R.drawable.ic_bluetooth, "bluetooth"))
        items.forEachIndexed { k, (name, icon, p) ->
            val row = FrameLayout(this)
            row.addView(ImageView(this).apply { setImageResource(icon) },
                FrameLayout.LayoutParams(s.px(26), s.px(26), Gravity.START or Gravity.CENTER_VERTICAL))
            row.addView(text(s, 20f).apply { text = name; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = s.px(46) })
            row.addView(ImageView(this).apply { setImageResource(R.drawable.ic_chevron) },
                FrameLayout.LayoutParams(s.px(20), s.px(20), Gravity.END or Gravity.CENTER_VERTICAL))
            row.addView(View(this).apply { setBackgroundColor(Color.argb(20, 255, 255, 255)) },
                FrameLayout.LayoutParams(-1, maxOf(1, s.px(1)), Gravity.BOTTOM))
            row.setOnClickListener { tap(it)
                if (p == null) startActivity(Intent(this, AppsActivity::class.java))
                else startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", p)) }
            root.place(s, row, 195f, 178f + k * 76f, 342f, 76f)
        }
        // Check for updates: the phone and the TV look for new builds right now.
        val up = FrameLayout(this)
        up.addView(ImageView(this).apply { setImageResource(R.drawable.ic_update) },
            FrameLayout.LayoutParams(s.px(26), s.px(26), Gravity.START or Gravity.CENTER_VERTICAL))
        up.addView(text(s, 20f).apply { text = "Check for updates"; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = s.px(46) })
        val slot = FrameLayout(this)
        up.addView(slot, FrameLayout.LayoutParams(s.px(44), s.px(24), Gravity.END or Gravity.CENTER_VERTICAL))
        up.addView(View(this).apply { setBackgroundColor(Color.argb(20, 255, 255, 255)) }, FrameLayout.LayoutParams(-1, maxOf(1, s.px(1)), Gravity.BOTTOM))
        up.setOnClickListener { tap(it)
            if (checking) return@setOnClickListener
            checking = true
            slot.removeAllViews(); slot.addView(Loader(this), FrameLayout.LayoutParams(-1, -1))
            Hub.send("update_now")
            updater.check { f -> runOnUiThread { updater.install(f) } }
            slot.postDelayed({
                checking = false; slot.removeAllViews()
                val phoneOk = Updater.last.startsWith("up to date")
                val tvOk = Hub.state?.tvUpd?.startsWith("up to date") == true
                if (phoneOk && tvOk) slot.addView(tick(), FrameLayout.LayoutParams(s.px(20), s.px(20), Gravity.END or Gravity.CENTER_VERTICAL))
            }, 9000)
        }
        root.place(s, up, 195f, 178f + items.size * 76f, 342f, 76f)
    }

    private var checking = false
    private val updater by lazy { Updater(applicationContext, "phone").also { it.start() } }

    // ------------------------------------------------------------------------------- Picture / Wi-Fi / Bluetooth

    private fun detail(root: FrameLayout) {
        val back = ImageView(this).apply { setImageResource(R.drawable.ic_back); setPadding(s.px(8), s.px(8), s.px(8), s.px(8))
            setOnClickListener { tap(it); finish() } }
        root.place(s, back, 36f, 66f, 40f, 40f)
        val name = when (page) { "picture" -> "Picture"; "wifi" -> "Wi-Fi"; else -> "Bluetooth" }
        val title = text(s, 28f, bold = true).apply { text = name; gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        root.place(s, title, 62f + 130f, 66f, 260f, 40f)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((s.offX + s.px(24f)).toInt(), 0, (s.offX + s.px(24f)).toInt(), s.px(40)) }
        scroll.addView(list)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { topMargin = s.px(96) })
        fill()
    }

    private val onHub = { if (page != null && !dragging) fill() }

    private fun fill() {
        list.removeAllViews()
        val t = Hub.tvSet
        val part = when (page) { "picture" -> t?.optJSONObject("picture"); "wifi" -> t?.optJSONObject("wifi"); else -> t?.optJSONObject("bt") }
        if (part == null) { list.addView(Loader(this), LinearLayout.LayoutParams(-1, s.px(28)).apply { topMargin = s.px(40) }); return }
        when (page) { "picture" -> picture(part); "wifi" -> wifi(part); else -> bluetooth(part) }
    }

    /** The TV's own picture panel: its modes (if it lists them) and every slider on it, Backlight, Contrast and so on. */
    private fun picture(p: JSONObject) {
        val modes = p.optJSONArray("modes")
        if (modes != null && modes.length() > 0) {
            label("PICTURE MODE")
            val cur = p.optString("mode")
            for (i in 0 until modes.length()) {
                val m = modes.optString(i)
                row(m, right = if (m == cur) tick() else null) { Hub.send("picture_mode", "mode" to m); setLocal("picture", "mode", m) }
            }
        }
        val sliders = p.optJSONArray("sliders") ?: return
        for (k in 0 until sliders.length()) {
            val sl = sliders.optJSONObject(k) ?: continue
            val name = sl.optString("name")
            label(name.uppercase())
            val bar = Slider(this).apply { frac = sl.optInt("v") / 100f
                onMove = { dragging = true }
                onDone = { f -> dragging = false; val v = (f * 100).toInt(); sl.put("v", v); Hub.send("picture_set", "name" to name, "v" to v) } }
            list.addView(bar, LinearLayout.LayoutParams(-1, s.px(34)).apply { topMargin = s.px(12) })
        }
    }

    /** What you just tapped (network or device), with dots until the TV says it's done. */
    private var pending = ""
    private var pendingAt = 0L
    private fun busy(key: String) = pending == key && System.currentTimeMillis() - pendingAt < 20_000
    private fun startPending(key: String) { pending = key; pendingAt = System.currentTimeMillis(); fill(); list.postDelayed({ if (pending == key) { pending = ""; fill() } }, 20_000) }
    private fun dots() = Loader(this).apply { layoutParams = FrameLayout.LayoutParams(s.px(44), s.px(20)) }.also { it.minimumWidth = s.px(44); it.minimumHeight = s.px(20) }

    /** Like your phone's own Wi-Fi page: the switch, the network you're on, then the ones around you. */
    private fun wifi(w: JSONObject) {
        val on = w.optBoolean("on", true)
        row("Wi-Fi", right = Toggle(this).apply { this.on = on }) { Hub.send("wifi_power", "on" to !on); setLocal("wifi", "on", !on) }
        if (!on) return
        val ssid = w.optString("ssid")
        if (pending.startsWith("w:") && (pending == "w:$ssid" || pending == "w:-" && ssid.isEmpty())) pending = ""
        if (ssid.isNotEmpty()) {
            label("CURRENT NETWORK")
            // Tap the network you're on to disconnect.
            row(ssid, sub = "Connected", left = WifiGlyph(this, w.optInt("level", 3)), right = if (busy("w:-")) dots() else tick()) {
                startPending("w:-"); Hub.send("wifi_leave")
            }
        }
        val nets = w.optJSONArray("nets")
        if (nets != null && nets.length() > 0) {
            label("AVAILABLE NETWORKS")
            for (i in 0 until nets.length()) {
                val n = nets.optJSONObject(i) ?: continue
                val name = n.optString("ssid"); if (name.isEmpty() || name == ssid) continue
                val saved = n.optBoolean("saved")
                val right: View? = if (busy("w:$name")) dots() else if (n.optBoolean("lock") && !saved) lock() else null
                row(name, sub = if (saved) "Saved" else null, left = WifiGlyph(this, n.optInt("level", 2)), right = right) {
                    joining = null; startPending("w:$name"); Hub.send("wifi_join", "ssid" to name)
                }
                if (w.optString("needPass") == name) { if (pending == "w:$name") pending = ""; password(name) }
            }
        }
    }

    private fun password(name: String) {
        val box = EditText(this).apply {
            setHint("Password for $name"); isSingleLine = true
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            setTextColor(Color.WHITE); setHintTextColor(Color.argb(120, 255, 255, 255)); setTextSize(TypedValue.COMPLEX_UNIT_PX, s.px(16f))
            background = roundBg(Color.argb(20, 255, 255, 255), s.px(20f)); setPadding(s.px(18), 0, s.px(18), 0)
        }
        // The password box, with a round arrow in it to join.
        val line = FrameLayout(this)
        box.setPadding(s.px(18), 0, s.px(60), 0)
        line.addView(box, FrameLayout.LayoutParams(-1, -1))
        line.addView(roundButton(s, R.drawable.ic_send, 44f, iconSize = 20f) {
            val pw = box.text.toString(); if (pw.isEmpty()) return@roundButton
            Hub.send("wifi_join", "ssid" to name, "pass" to pw); joining = null; startPending("w:$name")
        }, FrameLayout.LayoutParams(s.px(44), s.px(44), Gravity.END or Gravity.CENTER_VERTICAL).apply { rightMargin = s.px(6) })
        list.addView(line, LinearLayout.LayoutParams(-1, s.px(56)).apply { topMargin = s.px(10) })
        box.requestFocus()
    }

    /** Like your phone's own Bluetooth page: the switch, paired devices (tap to connect or disconnect), devices nearby (tap to pair). */
    private fun bluetooth(b: JSONObject) {
        val on = b.optBoolean("on")
        row("Bluetooth", right = Toggle(this).apply { this.on = on }) { Hub.send("bt_power", "on" to !on); setLocal("bt", "on", !on) }
        if (!on) return
        val devs = (0 until (b.optJSONArray("devices")?.length() ?: 0)).mapNotNull { b.optJSONArray("devices")?.optJSONObject(it) }
        if (devs.isNotEmpty()) {
            label("PAIRED DEVICES")
            for (d in devs) {
                val addr = d.optString("addr"); val conn = d.optBoolean("conn")
                val key = "b:$addr:$conn"
                if (pending.startsWith("b:$addr:") && pending != key) pending = ""   // its state changed: done
                row(d.optString("name"), sub = if (conn) "Connected" else d.optString("kind").takeIf { it.isNotEmpty() },
                    right = if (busy(key)) dots() else if (conn) tick() else null) { startPending(key); Hub.send("bt_tap", "addr" to addr) }
            }
        }
        val near = b.optJSONArray("nearby")
        if (near != null && near.length() > 0) {
            label("AVAILABLE DEVICES")
            for (k in 0 until near.length()) {
                val d = near.optJSONObject(k) ?: continue
                val addr = d.optString("addr")
                row(d.optString("name"), right = if (busy("p:$addr")) dots() else null) { startPending("p:$addr"); Hub.send("bt_pair", "addr" to addr) }
            }
        }
    }

    /** Shows your change straight away; the TV confirms when it sends its settings again. */
    private fun setLocal(part: String, key: String, v: Any) {
        val o = Hub.tvSet?.optJSONObject(part) ?: return
        o.put(key, v); fill()
    }

    // ------------------------------------------------------------------------------- pieces

    private fun label(t: String) {
        list.addView(text(s, 13f, alpha = 0.5f, spacing = 0.08f).apply { text = t; gravity = Gravity.START or Gravity.BOTTOM },
            LinearLayout.LayoutParams(-1, s.px(44)))
    }

    private fun note(t: String) {
        list.addView(text(s, 15f, alpha = 0.5f).apply { text = t; gravity = Gravity.START or Gravity.CENTER_VERTICAL },
            LinearLayout.LayoutParams(-1, s.px(60)))
    }

    private fun row(title: String, sub: String? = null, right: View? = null, left: View? = null, onTap: (() -> Unit)? = null) {
        val r = FrameLayout(this)
        r.addView(View(this).apply { setBackgroundColor(Color.argb(20, 255, 255, 255)) }, FrameLayout.LayoutParams(-1, maxOf(1, s.px(1)), Gravity.BOTTOM))
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        col.addView(text(s, 18f).apply { text = title; gravity = Gravity.START; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL) }, LinearLayout.LayoutParams(-1, -2))
        if (sub != null) col.addView(text(s, 12f, alpha = 0.55f).apply { text = sub; gravity = Gravity.START }, LinearLayout.LayoutParams(-1, -2))
        if (left != null) r.addView(left, FrameLayout.LayoutParams(s.px(24), s.px(24), Gravity.START or Gravity.CENTER_VERTICAL))
        r.addView(col, FrameLayout.LayoutParams(-1, -1).apply { rightMargin = s.px(90); if (left != null) leftMargin = s.px(40) })
        if (right != null) r.addView(right, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        if (onTap != null) r.setOnClickListener { tap(it); onTap() }
        list.addView(r, LinearLayout.LayoutParams(-1, s.px(68)))
    }

    private fun tick() = ImageView(this).apply { setImageResource(R.drawable.ic_check); setColorFilter(Color.WHITE) }

    private fun lock() = LockGlyph(this).apply { minimumWidth = s.px(16); minimumHeight = s.px(16) }

    override fun onStart() { super.onStart(); Hub.start(this); Hub.listen(onHub); if (page != null) { Hub.send("tvset_get", "page" to (page ?: "")); fill() } }
    override fun onStop() { Hub.unlisten(onHub); Hub.stop(); super.onStop() }

    companion object { val GREEN = Color.rgb(30, 215, 96) }

    // ------------------------------------------------------------------------------- small views

    /** Backlight bar: drag along it. */
    class Slider(ctx: android.content.Context) : View(ctx) {
        var frac = 0f; set(v) { field = v.coerceIn(0f, 1f); invalidate() }
        var onMove: () -> Unit = {}
        var onDone: (Float) -> Unit = {}
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val r = h / 2
            p.color = Color.argb(26, 255, 255, 255); c.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, p)
            p.color = Color.WHITE; c.drawRoundRect(0f, 0f, maxOf(h, width * frac), h, r, r, p)
        }
        override fun onTouchEvent(e: MotionEvent): Boolean {
            frac = e.x / width
            when (e.actionMasked) {
                MotionEvent.ACTION_DOWN -> { parent?.requestDisallowInterceptTouchEvent(true); onMove() }
                MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> onDone(frac)
            }
            return true
        }
    }

    /** On/off switch. */
    class Toggle(ctx: android.content.Context) : View(ctx) {
        var on = false; set(v) { field = v; invalidate() }
        private val p = Paint(Paint.ANTI_ALIAS_FLAG)
        override fun onMeasure(w: Int, h: Int) { val d = resources.displayMetrics.density; setMeasuredDimension((52 * d).toInt(), (30 * d).toInt()) }
        override fun onDraw(c: Canvas) {
            val h = height.toFloat(); val r = h / 2
            p.color = if (on) Color.WHITE else Color.argb(46, 255, 255, 255); c.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, p)
            p.color = if (on) Color.BLACK else Color.WHITE; val k = h * 0.4f
            c.drawCircle(if (on) width - r else r, r, k, p)
        }
    }

    /** Wi-Fi signal: three arcs and a dot, the strong ones lit. */
    class WifiGlyph(ctx: android.content.Context, private val level: Int) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        override fun onDraw(c: Canvas) {
            val u = width / 24f; p.strokeWidth = 2.2f * u
            val cx = 12f * u; val cy = 19f * u
            for (k in 0..3) {
                p.color = if (k <= level) Color.WHITE else Color.argb(70, 255, 255, 255)
                if (k == 0) { p.style = Paint.Style.FILL; c.drawCircle(cx, cy, 1.4f * u, p); p.style = Paint.Style.STROKE; continue }
                val r = (4f + (k - 1) * 4.5f) * u
                c.drawArc(cx - r, cy - r, cx + r, cy + r, 225f, 90f, false, p)
            }
        }
    }

    /** Small padlock for networks with a password. */
    class LockGlyph(ctx: android.content.Context) : View(ctx) {
        private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE; style = Paint.Style.STROKE; strokeCap = Paint.Cap.ROUND }
        override fun onMeasure(w: Int, h: Int) { val d = resources.displayMetrics.density; setMeasuredDimension((16 * d).toInt(), (16 * d).toInt()) }
        override fun onDraw(c: Canvas) {
            val u = width / 24f; p.strokeWidth = 2f * u
            c.drawRoundRect(5f * u, 11f * u, 19f * u, 20f * u, 2f * u, 2f * u, p)
            c.drawArc(8f * u, 4f * u, 16f * u, 12f * u, 180f, 180f, false, p)
            c.drawLine(8f * u, 8f * u, 8f * u, 11f * u, p); c.drawLine(16f * u, 8f * u, 16f * u, 11f * u, p)
        }
    }
}
