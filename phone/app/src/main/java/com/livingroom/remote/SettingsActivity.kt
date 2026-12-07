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
        // Updates: both versions, and Update for each.
        val up = FrameLayout(this)
        up.addView(ImageView(this).apply { setImageResource(R.drawable.ic_update) },
            FrameLayout.LayoutParams(s.px(26), s.px(26), Gravity.START or Gravity.CENTER_VERTICAL))
        up.addView(text(s, 20f).apply { text = "Updates"; typeface = android.graphics.Typeface.create("sans-serif-medium", android.graphics.Typeface.NORMAL)
            gravity = Gravity.START or Gravity.CENTER_VERTICAL }, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = s.px(46) })
        up.addView(ImageView(this).apply { setImageResource(R.drawable.ic_chevron) },
            FrameLayout.LayoutParams(s.px(20), s.px(20), Gravity.END or Gravity.CENTER_VERTICAL))
        up.addView(View(this).apply { setBackgroundColor(Color.argb(20, 255, 255, 255)) }, FrameLayout.LayoutParams(-1, maxOf(1, s.px(1)), Gravity.BOTTOM))
        up.setOnClickListener { tap(it); startActivity(Intent(this, SettingsActivity::class.java).putExtra("page", "updates")) }
        root.place(s, up, 195f, 178f + items.size * 76f, 342f, 76f)
    }

    private val updater by lazy { Updater(applicationContext, "phone").also { it.start() } }

    // ------------------------------------------------------------------------------- Picture / Wi-Fi / Bluetooth

    private fun detail(root: FrameLayout) {
        val back = ImageView(this).apply { setImageResource(R.drawable.ic_back); setPadding(s.px(8), s.px(8), s.px(8), s.px(8))
            setOnClickListener { tap(it); finish() } }
        root.place(s, back, 36f, 66f, 40f, 40f)
        val name = when (page) { "picture" -> "Picture"; "wifi" -> "Wi-Fi"; "updates" -> "Updates"; else -> "Bluetooth" }
        val title = text(s, 28f, bold = true).apply { text = name; gravity = Gravity.START or Gravity.CENTER_VERTICAL }
        root.place(s, title, 62f + 130f, 66f, 260f, 40f)
        // Scan: the TV looks again for networks or devices around it.
        val scan = text(s, 17f, bold = true).apply { text = "Scan"; gravity = Gravity.END or Gravity.CENTER_VERTICAL
            setOnClickListener { tap(it); Hub.send("tvset_get", "page" to (page ?: "")) } }
        if (page != "updates") root.place(s, scan, 366f - 40f, 66f, 80f, 40f)
        val scroll = ScrollView(this).apply { isVerticalScrollBarEnabled = false }
        list = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; setPadding((s.offX + s.px(12f)).toInt(), s.px(16), (s.offX + s.px(12f)).toInt(), s.px(40)) }
        scroll.addView(list)
        root.addView(scroll, FrameLayout.LayoutParams(-1, -1).apply { topMargin = s.px(96) })
        fill()
    }

    private val onHub = { if (page != null && !dragging) fill() }

    private fun fill() {
        list.removeAllViews()
        if (page == "updates") { updates(); return }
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


    // ------------------------------------------------------------------------------- Updates

    /** The newest builds on GitHub (null until looked up), and which device you pressed Update for. */
    private var newest: JSONObject? = null
    private var updating = HashSet<String>()
    private var checking = false

    /** Asks GitHub for the newest builds right now (no saved answer). */
    private fun lookUp() { Thread { val n = updater.newest(); runOnUiThread { if (n != null) newest = n; if (page == "updates") fill() } }.start() }

    private val again = Runnable { if (updating.isNotEmpty() && page == "updates") { Hub.send("state_get"); fill() } }

    private fun updates() {
        val g = group()
        val phoneV = updater.installed()
        val tvV = Hub.state?.tvV ?: 0L
        if ("phone" in updating && newest != null && phoneV >= newest!!.optLong("phone")) updating -= "phone"
        if ("tv" in updating && newest != null && tvV >= newest!!.optLong("tv")) updating -= "tv"
        row(g, R.drawable.ic_dev_phone, "Phone", "phone", phoneV) {
            updater.check { f -> runOnUiThread { updater.install(f) } }
        }
        row(g, R.drawable.ic_dev_tv, "TV", "tv", tvV) { Hub.send("update_now") }
        // Check for updates: asks GitHub again right now, and the TV for its version.
        val chk = android.widget.FrameLayout(this)
        if (checking) chk.addView(dots(), android.widget.FrameLayout.LayoutParams(s.px(44), s.px(20), Gravity.CENTER))
        else chk.addView(text(s, 17f).apply { text = "Check for updates"; setTextColor(BLUE); gravity = Gravity.CENTER }, android.widget.FrameLayout.LayoutParams(-1, -1))
        chk.setOnClickListener { tap(it); if (checking) return@setOnClickListener
            checking = true; Hub.send("state_get"); Hub.send("update_check"); lookUp(); fill()
            list.postDelayed({ checking = false; if (page == "updates") fill() }, 2500) }
        g.addView(chk, LinearLayout.LayoutParams(-1, s.px(60)))
        // While updating: look again every few seconds until the new version is in.
        list.removeCallbacks(again)
        if (updating.isNotEmpty()) list.postDelayed(again, 3000)
    }

    private fun row(g: LinearLayout, res: Int, name: String, which: String, have: Long, go: () -> Unit) {
        val latest = newest?.optLong(which) ?: 0L
        val newer = latest > have && have > 0
        val sub: CharSequence = when {
            have <= 0 -> "Version unknown"
            latest <= 0 -> "Version $have"
            newer -> android.text.SpannableString("Version $have → $latest").apply {
                setSpan(android.text.style.ForegroundColorSpan(BLUE), length - latest.toString().length, length, 0) }
            else -> "Version $have · Latest"
        }
        // "Update" only when there's a newer one.
        val right: View? = if (which in updating) dots() else if (newer) text(s, 16f).apply { text = "Update"; setTextColor(BLUE) } else null
        item(g, icon(res), name, sub, right = right) {
            if (!newer || which in updating) return@item
            updating += which; go(); fill()
        }
    }

    // ------------------------------------------------------------------------------- the phone-settings look

    private val BLUE = Color.rgb(0x3e, 0x91, 0xff)

    /** The big rounded On/Off bar at the top. */
    private fun onBar(on: Boolean, flip: () -> Unit) {
        val bar = FrameLayout(this).apply { background = roundBg(Color.rgb(0x2b, 0x2b, 0x2e), s.px(31f)); setPadding(s.px(22), 0, s.px(18), 0) }
        bar.addView(text(s, 19f, bold = true).apply { text = if (on) "On" else "Off"; setTextColor(if (on) BLUE else Color.WHITE); gravity = Gravity.START or Gravity.CENTER_VERTICAL },
            FrameLayout.LayoutParams(-1, -1))
        bar.addView(Toggle(this).apply { this.on = on }, FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL))
        bar.setOnClickListener { tap(it); flip() }
        list.addView(bar, LinearLayout.LayoutParams(-1, s.px(62)))
    }

    /** A small grey heading above a group. */
    private fun head(t: String) {
        list.addView(text(s, 14f).apply { text = t; setTextColor(Color.rgb(0x9a, 0x9a, 0x9f)); gravity = Gravity.START or Gravity.BOTTOM; setPadding(s.px(18), 0, 0, s.px(10)) },
            LinearLayout.LayoutParams(-1, s.px(52)))
    }

    /** A rounded group of rows. */
    private fun group(): LinearLayout = LinearLayout(this).apply {
        orientation = LinearLayout.VERTICAL; background = roundBg(Color.rgb(0x1c, 0x1c, 0x1e), s.px(26f)); setPadding(0, s.px(4), 0, s.px(4))
        list.addView(this, LinearLayout.LayoutParams(-1, -2))
    }

    /** One row in a group: icon, name, a line under it, something on the right. */
    private fun item(g: LinearLayout, icon: View, title: String, sub: CharSequence? = null, subBlue: Boolean = false, right: View? = null, onTap: () -> Unit) {
        val r = FrameLayout(this)
        r.addView(icon, FrameLayout.LayoutParams(s.px(26), s.px(26), Gravity.START or Gravity.CENTER_VERTICAL).apply { leftMargin = s.px(22) })
        val col = LinearLayout(this).apply { orientation = LinearLayout.VERTICAL; gravity = Gravity.CENTER_VERTICAL }
        col.addView(text(s, 18f).apply { text = title; gravity = Gravity.START }, LinearLayout.LayoutParams(-1, -2))
        if (sub != null) col.addView(text(s, 13f).apply { text = sub; gravity = Gravity.START; setTextColor(if (subBlue) BLUE else Color.rgb(0x9a, 0x9a, 0x9f)) }, LinearLayout.LayoutParams(-1, -2))
        r.addView(col, FrameLayout.LayoutParams(-1, -1).apply { leftMargin = s.px(66); rightMargin = s.px(70) })
        if (right != null) r.addView(right, (if (right is Loader) FrameLayout.LayoutParams(s.px(44), s.px(20), Gravity.END or Gravity.CENTER_VERTICAL)
            else FrameLayout.LayoutParams(-2, -2, Gravity.END or Gravity.CENTER_VERTICAL)).apply { rightMargin = s.px(22) })
        r.setOnClickListener { tap(it); onTap() }
        g.addView(r, LinearLayout.LayoutParams(-1, s.px(if (sub != null) 70 else 62)))
    }

    private fun blueTick() = ImageView(this).apply { setImageResource(R.drawable.ic_check); setColorFilter(BLUE) }
    private fun icon(res: Int) = ImageView(this).apply { setImageResource(res) }

    /** What you just tapped (network or device), with dots until the TV says it's done. */
    private var pending = ""
    private var pendingAt = 0L
    private fun busy(key: String) = pending == key && System.currentTimeMillis() - pendingAt < 20_000
    private fun startPending(key: String) { pending = key; pendingAt = System.currentTimeMillis(); fill(); list.postDelayed({ if (pending == key) { pending = ""; fill() } }, 20_000) }
    private fun dots() = Loader(this).also { it.minimumWidth = s.px(44); it.minimumHeight = s.px(20) }

    /** Like your phone's own Wi-Fi page. */
    private fun wifi(w: JSONObject) {
        val on = w.optBoolean("on", true)
        onBar(on) { Hub.send("wifi_power", "on" to !on); setLocal("wifi", "on", !on) }
        if (!on) return
        val ssid = w.optString("ssid")
        if (pending.startsWith("w:") && (pending == "w:$ssid" || pending == "w:-" && ssid.isEmpty())) pending = ""
        if (ssid.isNotEmpty()) {
            head("Current network")
            // Tap the network you're on to disconnect.
            item(group(), WifiGlyph(this, w.optInt("level", 3)), ssid, "Connected", subBlue = true, right = if (busy("w:-")) dots() else blueTick()) {
                startPending("w:-"); Hub.send("wifi_leave")
            }
        }
        val nets = (0 until (w.optJSONArray("nets")?.length() ?: 0)).mapNotNull { w.optJSONArray("nets")?.optJSONObject(it) }
            .filter { it.optString("ssid").isNotEmpty() && it.optString("ssid") != ssid }
        if (nets.isNotEmpty()) {
            head("Available networks")
            val g = group()
            var askFor: String? = null
            for (n in nets) {
                val name = n.optString("ssid"); val saved = n.optBoolean("saved")
                val right: View? = if (busy("w:$name")) dots() else if (n.optBoolean("lock") && !saved) lock() else null
                item(g, WifiGlyph(this, n.optInt("level", 2)), name, if (saved) "Saved" else null, right = right) {
                    joining = null; startPending("w:$name"); Hub.send("wifi_join", "ssid" to name)
                }
                if (w.optString("needPass") == name) { if (pending == "w:$name") pending = ""; askFor = name }
            }
            askFor?.let { password(it) }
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
        list.addView(line, LinearLayout.LayoutParams(-1, s.px(56)).apply { topMargin = s.px(12) })
        box.requestFocus()
    }

    /** Like your phone's own Bluetooth page. */
    private fun bluetooth(b: JSONObject) {
        val on = b.optBoolean("on")
        onBar(on) { Hub.send("bt_power", "on" to !on); setLocal("bt", "on", !on) }
        if (!on) return
        val devs = (0 until (b.optJSONArray("devices")?.length() ?: 0)).mapNotNull { b.optJSONArray("devices")?.optJSONObject(it) }
            .sortedByDescending { it.optBoolean("conn") }
        if (devs.isNotEmpty()) {
            head("Paired devices")
            val g = group()
            for (d in devs) {
                val addr = d.optString("addr"); val conn = d.optBoolean("conn")
                val key = "b:$addr:$conn"
                if (pending.startsWith("b:$addr:") && pending != key) pending = ""   // its state changed: done
                item(g, icon(devIcon(d.optString("kind"))), d.optString("name"), if (conn) "Connected" else null, subBlue = true,
                    right = if (busy(key)) dots() else if (conn) blueTick() else null) { startPending(key); Hub.send("bt_tap", "addr" to addr) }
            }
        }
        val near = (0 until (b.optJSONArray("nearby")?.length() ?: 0)).mapNotNull { b.optJSONArray("nearby")?.optJSONObject(it) }
        if (near.isNotEmpty()) {
            head("Available devices")
            val g = group()
            for (d in near) {
                val addr = d.optString("addr")
                item(g, icon(devIcon(d.optString("kind"))), d.optString("name"), right = if (busy("p:$addr")) dots() else null) {
                    startPending("p:$addr"); Hub.send("bt_pair", "addr" to addr)
                }
            }
        }
    }

    private fun devIcon(kind: String) = when (kind) {
        "Speaker" -> R.drawable.ic_dev_speaker; "Headphones" -> R.drawable.ic_dev_headphones; "Keyboard" -> R.drawable.ic_dev_keyboard
        "Remote" -> R.drawable.ic_dev_remote; "TV" -> R.drawable.ic_dev_tv; "Phone" -> R.drawable.ic_dev_phone; else -> R.drawable.ic_bluetooth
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

    override fun onStart() { super.onStart(); Hub.start(this); Hub.listen(onHub)
        if (page == "updates") { Hub.send("state_get"); lookUp(); fill() } else if (page != null) { Hub.send("tvset_get", "page" to (page ?: "")); fill() } }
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
            p.color = if (on) Color.rgb(0x3e, 0x7b, 0xff) else Color.argb(70, 255, 255, 255); c.drawRoundRect(0f, 0f, width.toFloat(), h, r, r, p)
            p.color = Color.WHITE; val k = h * 0.4f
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
