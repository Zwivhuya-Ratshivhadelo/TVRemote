package com.livingroom.home

import android.accessibilityservice.AccessibilityService
import android.app.SearchManager
import android.content.BroadcastReceiver
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.media.AudioManager
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.net.wifi.WifiManager
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.Executors

/**
 * The TV end of the phone remote. Runs inside the HOME helper (always on), keeps a link to the
 * relay, carries out what the phone asks, and tells the phone what is on the TV.
 */
class RemoteLink(private val svc: HomeKeyService) {

    private val main = Handler(Looper.getMainLooper())
    private val worker = Executors.newSingleThreadExecutor()
    private val seal: Seal? = svc.getString(R.string.link_key).trim().takeIf { it.length >= 16 }?.let { Seal(it) }
    private var mqtt: Mqtt? = null
    private val audio = svc.getSystemService(Context.AUDIO_SERVICE) as AudioManager

    private var app: String? = null          // package of the app open on the TV right now (null = home screen)
    private var controller: MediaController? = null
    private var artHash = ""
    private val seen = LinkedHashSet<String>()
    private val store = PlayStore(svc,
        send = { topic, json -> seal?.let { s -> mqtt?.publish(t(topic), s.seal(json.toByteArray())) } },
        onInstalled = { main.post { changed() } })

    fun onStoreScreen() = store.onStoreScreen()

    private val tvset = TvSettings(svc) { json -> seal?.let { s -> worker.execute { mqtt?.publish(t("tvset"), s.seal(json.toByteArray()), retain = true) } } }

    private fun t(s: String) = "${seal!!.base}/$s"

    // ------------------------------------------------------------------------------- sleep and wake

    private val power = svc.getSystemService(Context.POWER_SERVICE) as PowerManager
    /** While the TV sleeps: keeps the link to the phone up, so the phone can see it's asleep and wake it. */
    private val awake = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "lrh:link").apply { setReferenceCounted(false) }
    @Suppress("DEPRECATION")
    private val wifiKeep = try { (svc.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager)
        .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "lrh:link").apply { setReferenceCounted(false) } } catch (e: Exception) { null }

    private val screen = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            diag(i.action?.substringAfterLast('.') ?: "?")
            if (i.action == Intent.ACTION_SCREEN_OFF) {
                main.removeCallbacks(tick); main.postDelayed(tick, 10_000)
                // A dark screen is off, however it got there.
                dreaming = false
                try { awake.acquire() } catch (e: Exception) { }
                try { wifiKeep?.acquire() } catch (e: Exception) { }
            } else {
                try { if (awake.isHeld) awake.release() } catch (e: Exception) { }
                try { if (wifiKeep?.isHeld == true) wifiKeep.release() } catch (e: Exception) { }
                HomeKeyService.lastInput = SystemClock.elapsedRealtime()
                onInput()
            }
            publishState()
        }
    }

    /** The screensaver is showing: the TV is asleep. */
    @Volatile private var dreaming = false
    private val dream = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            dreaming = i.action == Intent.ACTION_DREAMING_STARTED
            diag(if (dreaming) "asleep (screensaver)" else "screensaver ended")
            publishState()
        }
    }

    // ------------------------------------------------------------------------------- what happens while off

    /** A diary of what the TV does after it's switched off (kept across restarts), read from GitHub to see why it goes offline. */
    private val diary = svc.getSharedPreferences("diag", Context.MODE_PRIVATE)
    private val diaryLines = ArrayDeque<String>().apply { diary.getString("log", "")!!.split("\n").filter { it.isNotEmpty() }.forEach { add(it) } }
    fun diag(what: String) {
        val line = "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.UK).format(java.util.Date())} up=${SystemClock.uptimeMillis() / 1000} el=${SystemClock.elapsedRealtime() / 1000} $what"
        synchronized(diaryLines) {
            diaryLines.addLast(line); while (diaryLines.size > 300) diaryLines.removeFirst()
            diary.edit().putString("log", diaryLines.joinToString("\n")).apply()
        }
    }
    /** While off: a tick every 10 s. Gaps between ticks (and "up" falling behind "el") mean the TV froze. */
    private val tick = object : Runnable {
        override fun run() {
            if (power.isInteractive) return
            val cm = svc.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager
            @Suppress("DEPRECATION") val wifiOn = try { (svc.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager).isWifiEnabled } catch (e: Exception) { null }
            diag("tick net=${cm.activeNetwork != null} wifi=$wifiOn link=${mqtt?.connected} wl=${awake.isHeld} wifiLock=${wifiKeep?.isHeld}")
            main.postDelayed(this, 10_000)
        }
    }
    private val netWatch = object : android.net.ConnectivityManager.NetworkCallback() {
        override fun onAvailable(n: android.net.Network) { diag("net available") }
        override fun onLost(n: android.net.Network) { diag("net lost") }
    }
    private val wifiWatch = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) { diag("wifi state ${i.getIntExtra(WifiManager.EXTRA_WIFI_STATE, -1)}") }
    }

    /** What the TV maker built in: MediaTek / Skyworth libraries, their power and network controls, and their settings screens. */
    private fun vendorScan(): JSONObject {
        val v = JSONObject()
        val pm = svc.packageManager
        v.put("libs", JSONArray((pm.systemSharedLibraryNames ?: emptyArray()).toList()))
        val jars = JSONArray()
        for (d in listOf("/system/framework", "/system_ext/framework", "/vendor/framework", "/product/framework", "/odm/framework"))
            java.io.File(d).listFiles()?.filter { Regex("(?i)mtk|mediatek|twoworlds|sky|tv|mstar").containsMatchIn(it.name) && it.name.endsWith(".jar") }?.forEach { jars.put(it.path) }
        v.put("jars", jars)
        val key = Regex("(?i)picture|backlight|power|standby|str\\b|wol|wowl|wake|network|sleep|suspend|quick|instant|blank|screen_?off|panel")
        // Settings screens of the TV maker's apps that sound like power / picture-off controls.
        val acts = JSONArray()
        try {
            @Suppress("DEPRECATION")
            for (pi in pm.getInstalledPackages(android.content.pm.PackageManager.GET_ACTIVITIES or android.content.pm.PackageManager.GET_SERVICES or android.content.pm.PackageManager.GET_RECEIVERS)) {
                if (!Regex("(?i)sky|mediatek|mtk|tv\\.settings|tvsettings|android\\.tv").containsMatchIn(pi.packageName)) continue
                (listOf<android.content.pm.ComponentInfo>() + (pi.activities ?: emptyArray()) + (pi.services ?: emptyArray()) + (pi.receivers ?: emptyArray())).forEach { c -> if (key.containsMatchIn(c.name)) acts.put(c.name + (if (c.exported) " +" else "")) }
            }
        } catch (e: Throwable) { acts.put(e.toString()) }
        v.put("components", acts)
        // MediaTek's TV interface: its config names about power, picture, network, and what they're set to now.
        val mtk = JSONObject()
        for (j in (0 until jars.length()).map { jars.getString(it) } + listOf("")) {
            try {
                val cl = if (j.isEmpty()) javaClass.classLoader!! else dalvik.system.PathClassLoader(j, javaClass.classLoader)
                val type = Class.forName("com.mediatek.twoworlds.tv.model.MtkTvConfigTypeBase", true, cl)
                val cfg = Class.forName("com.mediatek.twoworlds.tv.MtkTvConfig", true, cl)
                val inst = cfg.getMethod("getInstance").invoke(null)
                val get = cfg.methods.firstOrNull { it.name == "getConfigValue" && it.parameterTypes.size == 1 && it.parameterTypes[0] == String::class.java }
                for (sub in listOf("com.mediatek.twoworlds.tv.model.MtkTvConfigType", "com.mediatek.twoworlds.tv.model.MtkTvConfigTypeBase")) {
                    val c = try { Class.forName(sub, true, cl) } catch (e: Throwable) { continue }
                    for (f in c.fields) {
                        if (f.type != String::class.java || !key.containsMatchIn(f.name)) continue
                        val name = f.get(null) as String
                        val value = try { get?.invoke(inst, name)?.toString() } catch (e: Throwable) { "err" }
                        mtk.put(f.name, "$name=$value")
                    }
                }
                mtk.put("_from", j.ifEmpty { "app" }); type.name
                break
            } catch (e: Throwable) { mtk.put("_err_" + j.substringAfterLast('/'), e.toString().take(120)) }
        }
        v.put("mtk", mtk)
        return v
    }

    /** The diary, plus every setting and system property that could keep the TV on the internet while off. */
    private fun publishDiag() {
        val s = seal ?: return
        val o = JSONObject()
        synchronized(diaryLines) { o.put("log", JSONArray(diaryLines.toList())) }
        val pat = Regex("(?i)wake|wol|wow|standby|stand_by|suspend|str|quick|instant|fast_?boot|network|cec|power|sleep|idle|doze|keep|always")
        val set = JSONObject()
        for ((name, uri) in listOf("global" to Settings.Global.CONTENT_URI, "secure" to Settings.Secure.CONTENT_URI, "system" to Settings.System.CONTENT_URI)) {
            try {
                svc.contentResolver.query(uri, arrayOf("name", "value"), null, null, null)?.use { c ->
                    while (c.moveToNext()) { val k = c.getString(0) ?: continue; if (pat.containsMatchIn(k)) set.put("$name.$k", c.getString(1) ?: "") }
                }
            } catch (e: Exception) { set.put("$name.error", e.toString()) }
        }
        o.put("settings", set)
        try {
            val props = JSONObject()
            Runtime.getRuntime().exec("getprop").inputStream.bufferedReader().readLines().forEach { l ->
                val m = Regex("""^\[(.*?)]: \[(.*)]$""").find(l) ?: return@forEach
                if (pat.containsMatchIn(m.groupValues[1])) props.put(m.groupValues[1], m.groupValues[2])
            }
            o.put("props", props)
        } catch (e: Exception) { o.put("props", e.toString()) }
        try { o.put("vendor", vendorScan()) } catch (e: Throwable) { o.put("vendor", e.toString()) }
        try {
            val dim = svc.getSystemService(Context.POWER_SERVICE) as PowerManager
            o.put("ignoringBattery", dim.isIgnoringBatteryOptimizations(svc.packageName))
            o.put("deviceIdle", dim.isDeviceIdleMode)
        } catch (e: Exception) { }
        mqtt?.publish(t("diag"), s.seal(o.toString().toByteArray()), retain = true)
    }

    /** Power on the phone: switches the TV off, or on again. */
    private fun powerKey() {
        if (!power.isInteractive) { wake(); return }
        HomeKeyService.lastPower = SystemClock.elapsedRealtime()
        svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
    }

    /** How long the TV stays on untouched before it sleeps by itself (0 = never). */
    private fun sleepAfter(includeScreen: Boolean): Long {
        val cr = svc.contentResolver
        val a = try { Settings.Secure.getLong(cr, "attentive_timeout", -1L) } catch (e: Exception) { -1L }
        val b = if (includeScreen) try { Settings.System.getLong(cr, Settings.System.SCREEN_OFF_TIMEOUT, -1L) } catch (e: Exception) { -1L } else -1L
        return listOf(a, b).filter { it in 60_000L..(24 * 3_600_000L) }.minOrNull() ?: 0L
    }

    /** A few seconds before the TV sleeps by itself, the eyes start dozing on it. */
    private val doze = Runnable {
        val to = sleepAfter(includeScreen = false)
        if (to > 0 && power.isInteractive && SystemClock.elapsedRealtime() - HomeKeyService.lastInput >= to - 15_000)
            try { svc.startActivity(Intent(svc, SleepActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { }
    }

    fun onInput() {
        main.removeCallbacks(doze)
        return   // Sleep is the screensaver now; nothing to predict.
        val to = sleepAfter(includeScreen = false)
        if (to <= 0 || !power.isInteractive) return
        main.postDelayed(doze, maxOf(1000L, HomeKeyService.lastInput + to - 10_000 - SystemClock.elapsedRealtime()))
    }

    @Suppress("DEPRECATION")
    fun wakeNow() { diag("wake by push"); wake() }

    /** Tells the phone where to send Google push messages for this TV. */
    fun pushToken(token: String) {
        val s = seal ?: return
        worker.execute { mqtt?.publish(t("push"), s.seal(org.json.JSONObject().put("token", token).toString().toByteArray()), retain = true) }
    }

    private fun wake() {
        if (power.isInteractive) {
            // Asleep: end the screensaver (ours ends itself; any other one ends on a key press).
            if (dreaming) { diag("wake from screensaver"); ClockDream.current?.wakeUp() ?: svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK) }
            publishState(); return
        }
        diag("wake asked")
        try {
            power.newWakeLock(PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "lrh:wake")
                .acquire(5000)
        } catch (e: Exception) { diag("wake failed $e") }
        main.postDelayed({ diag("after wake: on=${power.isInteractive}") }, 2000)
    }

    /** New code from GitHub, run without installing (see PlugRunner). */
    private var plugs: PlugRunner? = null
    private val plugTick = object : Runnable {
        override fun run() { if (power.isInteractive) plugs?.check(); main.postDelayed(this, 2 * 60_000L) }
    }

    fun start() {
        val s = seal ?: return
        Push.start(svc) { token -> pushToken(token) }
        plugs = PlugRunner(svc, s) { topic, bytes -> worker.execute { mqtt?.publish(t(topic), s.seal(bytes), retain = true) } }
        main.postDelayed(plugTick, 2 * 60_000L)
        mqtt = Mqtt("lrh-tv-" + java.util.UUID.randomUUID().toString().take(8),
            t("on") to "0".toByteArray(),
            onConnected = { m ->
                m.subscribe(t("cmd"))
                m.publish(t("on"), "1".toByteArray(), retain = true)
                worker.execute { publishDiag() }
                plugs?.check()
                main.post { publishState(); publishApps() }
            },
            onMessage = { topic, data -> if (topic == t("cmd")) s.open(data)?.let { main.post { handle(String(it)) } } },
            onLink = { up -> diag(if (up) "link up" else "link down") })
        mqtt?.start()
        store.start()
        tvset.start()
        watchMedia()
        try {
            svc.registerReceiver(screen, IntentFilter(Intent.ACTION_SCREEN_OFF).apply { addAction(Intent.ACTION_SCREEN_ON) })
            svc.registerReceiver(wifiWatch, IntentFilter(WifiManager.WIFI_STATE_CHANGED_ACTION))
            svc.registerReceiver(dream, IntentFilter(Intent.ACTION_DREAMING_STARTED).apply { addAction(Intent.ACTION_DREAMING_STOPPED) })
            dreaming = ClockDream.current != null
            (svc.getSystemService(Context.CONNECTIVITY_SERVICE) as android.net.ConnectivityManager).registerDefaultNetworkCallback(netWatch)
            diag("started")
            if (!power.isInteractive) { awake.acquire(); wifiKeep?.acquire() }
            onInput()
        } catch (e: Exception) { }
        try {
            svc.registerReceiver(volume, IntentFilter("android.media.VOLUME_CHANGED_ACTION").apply { addAction(HOME_LIST_CHANGED) })
        } catch (e: Exception) { }
    }

    fun stop() {
        store.stop()
        tvset.stop()
        try { svc.unregisterReceiver(volume) } catch (e: Exception) { }
        try { svc.unregisterReceiver(screen) } catch (e: Exception) { }
        try { svc.unregisterReceiver(dream) } catch (e: Exception) { }
        main.removeCallbacks(doze); main.removeCallbacks(plugTick)
        try { if (awake.isHeld) awake.release(); if (wifiKeep?.isHeld == true) wifiKeep.release() } catch (e: Exception) { }
        mqtt?.publish(t("on"), "0".toByteArray(), retain = true)
        mqtt?.stop()
    }

    private val volume = object : BroadcastReceiver() {
        override fun onReceive(c: Context, i: Intent) {
            if (i.action == HOME_LIST_CHANGED) publishApps() else schedule()
        }
    }

    // ------------------------------------------------------------------------------- what is on the TV

    /** Whether a text box on the TV has focus (its keyboard is up), and what is in it. */
    private var kbd = false
    private var kbdText = ""
    private var kbdQueued = false
    private val kbdCheck = Runnable {
        kbdQueued = false
        // A focused text box, or (YouTube, Netflix: they draw their own keyboard) a text box on screen.
        val root = try { svc.rootInActiveWindow } catch (e: Exception) { null }
        val box = try { root?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable && it.isVisibleToUser }
            ?: root?.let { visibleEditable(it) } } catch (e: Exception) { null }
        // YouTube, Netflix, Prime: no text box, just their own on-screen keyboard of letter keys.
        val osk = if (box == null && root != null && root.packageName != svc.packageName) keys(root).takeIf { it.size >= 20 } else null
        if (osk == null) oskText = ""
        val seen = "${root?.packageName}:${box != null}:${osk != null}"
        if (seen != kbdSeen) scr = if (box == null && osk == null && root != null && root.packageName != svc.packageName)
            org.json.JSONArray(allNodes(root).filter { it.isVisibleToUser }.map { (it.text ?: it.contentDescription ?: "").toString().trim() }.filter { it.isNotEmpty() }.distinct().take(50)) else null
        if (seen != kbdSeen) { kbdSeen = seen; schedule() }
        val on = box != null || osk != null
        val text = if (box != null && !(android.os.Build.VERSION.SDK_INT >= 26 && box.isShowingHintText)) box.text?.toString() ?: "" else oskText
        if (on != kbd || (on && text != kbdText && !typing)) { kbd = on; kbdText = text; schedule() }
    }
    /** True for a moment after the phone typed, so the TV's echo doesn't overwrite what you're typing. */
    @Volatile private var typing = false
    private val doneTyping = Runnable { typing = false }

    /** Looked at soon after the screen changes (at most every 400 ms, however busy the screen is). */
    /** The app at the front of the TV's home screen. */
    private var sel = ""
    fun onSelected(id: String) { if (id != sel) { sel = id; schedule() } }

    fun checkKeyboard() { if (!kbdQueued) { kbdQueued = true; main.postDelayed(kbdCheck, 400) } }
    @Volatile private var kbdSeen = ""

    /** What has been typed on an app's own on-screen keyboard from the phone (it can't be read back). */
    private var oskText = ""
    /** What was on screen when no keyboard was found (sent along for checking). */
    @Volatile private var scr: org.json.JSONArray? = null

    private fun allNodes(n: AccessibilityNodeInfo, out: MutableList<AccessibilityNodeInfo> = ArrayList()): MutableList<AccessibilityNodeInfo> {
        out += n; for (i in 0 until n.childCount) n.getChild(i)?.let { allNodes(it, out) }; return out
    }
    private fun nameOf(n: AccessibilityNodeInfo) = (n.text ?: n.contentDescription ?: "").toString().trim()

    /** The letter and number keys of an on-screen keyboard: "a" → its key. */
    private fun keys(root: AccessibilityNodeInfo): Map<String, AccessibilityNodeInfo> {
        val m = HashMap<String, AccessibilityNodeInfo>()
        for (n in allNodes(root)) if (n.isVisibleToUser) { val t = nameOf(n); if (t.length == 1 && t[0].isLetterOrDigit()) m.putIfAbsent(t.lowercase(), n) }
        return m
    }

    private fun pressKey(n: AccessibilityNodeInfo?): Boolean {
        var c = n; while (c != null && !c.isClickable) c = c.parent
        return c?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true
    }

    private fun findKey(root: AccessibilityNodeInfo, vararg names: String): AccessibilityNodeInfo? =
        allNodes(root).firstOrNull { n -> n.isVisibleToUser && names.any { nameOf(n).equals(it, true) } }

    /** Types on an app's own keyboard by pressing its keys: deletes back to where the text differs, then the rest. */
    private fun typeOnKeys(root: AccessibilityNodeInfo, text: String): Boolean {
        val k = keys(root); if (k.size < 20) return false
        var same = 0
        while (same < oskText.length && same < text.length && oskText[same].equals(text[same], true)) same++
        val del = findKey(root, "delete", "backspace", "del", "⌫", "backspace key", "delete key")
        repeat(oskText.length - same) { pressKey(del) }
        for (ch in text.substring(same)) {
            when {
                ch == ' ' -> pressKey(findKey(root, "space", "space key", "␣"))
                else -> pressKey(k[ch.lowercaseChar().toString()])
            }
        }
        oskText = text
        return true
    }

    private fun visibleEditable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isEditable && n.isVisibleToUser) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { visibleEditable(it)?.let { f -> return f } }
        return null
    }

    /** Called by the HOME helper whenever a different screen comes to the front. */
    fun onWindow(pkg: String) {
        val now = when {
            pkg == svc.packageName || pkg == GOOGLE_HOME -> null
            pkg in IGNORE -> return
            Apps.launchIntent(svc, pkg) != null -> pkg
            else -> return
        }
        if (now == app) return
        app = now
        pickController()
        schedule()
    }

    private fun watchMedia() {
        try {
            val msm = svc.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager
            val cn = ComponentName(svc, MediaWatch::class.java)
            msm.addOnActiveSessionsChangedListener({ pickController() }, cn, main)
        } catch (e: Exception) { Log.w(TAG, "media info unavailable (allow notification access)", e) }
    }

    private val mediaCb = object : MediaController.Callback() {
        override fun onMetadataChanged(metadata: MediaMetadata?) { schedule() }
        override fun onPlaybackStateChanged(state: PlaybackState?) { schedule() }
        override fun onSessionDestroyed() { pickController() }
    }

    private fun pickController() {
        val list = try {
            (svc.getSystemService(Context.MEDIA_SESSION_SERVICE) as MediaSessionManager)
                .getActiveSessions(ComponentName(svc, MediaWatch::class.java))
        } catch (e: Exception) { emptyList<MediaController>() }
        val pick = app?.let { a -> list.firstOrNull { it.packageName == a } }
        if (pick?.sessionToken != controller?.sessionToken) {
            try { controller?.unregisterCallback(mediaCb) } catch (e: Exception) { }
            controller = pick
            try { pick?.registerCallback(mediaCb, main) } catch (e: Exception) { }
        }
        schedule()
    }

    private val publishNow = Runnable { publishState() }
    private fun schedule() { main.removeCallbacks(publishNow); main.postDelayed(publishNow, 120) }

    private fun publishState() {
        val s = seal ?: return
        val o = JSONObject()
        o.put("t", System.currentTimeMillis())
        // Which build the TV runs, and how its last update went (read from GitHub when checking problems).
        o.put("v", Updater.versionOf(svc)).put("upd", Updater.last).put("dpad", HomeKeyService.lastDpad)
        if (kbd) o.put("kbd", JSONObject().put("on", true).put("text", kbdText))
        o.put("kbdSeen", kbdSeen)
        // Three states: off (dark screen), asleep (the screensaver is showing), on.
        if (!power.isInteractive) o.put("off", true) else if (dreaming) o.put("asleep", true)
        scr?.let { o.put("scr", it) }
        if (sel.isNotEmpty()) o.put("sel", sel)
        app?.let { a ->
            o.put("app", JSONObject().put("pkg", a).put("label", label(a)))
            val c = controller
            val md = c?.metadata
            val ps = c?.playbackState
            if (c != null && md != null) {
                val m = JSONObject()
                m.put("title", md.getString(MediaMetadata.METADATA_KEY_DISPLAY_TITLE) ?: md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
                m.put("artist", md.getString(MediaMetadata.METADATA_KEY_DISPLAY_SUBTITLE) ?: md.getString(MediaMetadata.METADATA_KEY_ARTIST)
                    ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ARTIST) ?: "")
                m.put("dur", md.getLong(MediaMetadata.METADATA_KEY_DURATION))
                if (ps != null) {
                    val playing = ps.state == PlaybackState.STATE_PLAYING
                    var pos = ps.position
                    if (playing && ps.lastPositionUpdateTime > 0) pos += ((SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime) * ps.playbackSpeed).toLong()
                    m.put("pos", pos.coerceAtLeast(0)); m.put("playing", playing)
                }
                m.put("art", artFor(md))
                o.put("media", m)
            }
        }
        val max = audio.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        o.put("vol", JSONObject().put("l", audio.getStreamVolume(AudioManager.STREAM_MUSIC)).put("m", max)
            .put("mu", audio.isStreamMute(AudioManager.STREAM_MUSIC)))
        Weather.cached(svc)?.let { w -> o.put("wx", JSONObject().put("t", w.temp).put("label", Weather.label(w))) }
        val bytes = s.seal(o.toString().toByteArray())
        worker.execute { mqtt?.publish(t("state"), bytes, retain = true) }
    }

    /** Sends the song/video picture once per change; returns its id so the phone can match it. */
    private fun artFor(md: MediaMetadata): String {
        val bmp = md.getBitmap(MediaMetadata.METADATA_KEY_ART) ?: md.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART)
            ?: md.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON)
        val uri = md.getString(MediaMetadata.METADATA_KEY_ART_URI) ?: md.getString(MediaMetadata.METADATA_KEY_ALBUM_ART_URI)
            ?: md.getString(MediaMetadata.METADATA_KEY_DISPLAY_ICON_URI)
        val id = (if (bmp != null) "b${bmp.width}x${bmp.height}:${bmp.generationId}:" else "u:") + (uri ?: "") +
            (md.getString(MediaMetadata.METADATA_KEY_TITLE) ?: "")
        val hash = md5(id)
        if (hash == artHash) return hash
        artHash = hash
        worker.execute {
            val pic = bmp ?: uri?.let { loadArt(it) }
            if (pic != null && hash == artHash) {
                val out = ByteArrayOutputStream()
                scale(pic, 360).compress(Bitmap.CompressFormat.JPEG, 82, out)
                val payload = hash.toByteArray() + byteArrayOf(0) + out.toByteArray()
                seal?.let { mqtt?.publish(t("art"), it.seal(payload), retain = true) }
            }
        }
        return hash
    }

    private fun loadArt(uri: String): Bitmap? = try {
        if (uri.startsWith("http")) {
            val c = URL(uri).openConnection() as HttpURLConnection
            c.connectTimeout = 5000; c.readTimeout = 5000
            c.inputStream.use { BitmapFactory.decodeStream(it) }
        } else svc.contentResolver.openInputStream(Uri.parse(uri))?.use { BitmapFactory.decodeStream(it) }
    } catch (e: Exception) { null }

    // ------------------------------------------------------------------------------- apps

    private fun publishApps() {
        val s = seal ?: return
        worker.execute {
            try {
                val pm = svc.packageManager
                val home = Apps.resolve(svc)
                val homeIds = home.map { HomeList.idOf(it) }
                val arr = JSONArray()
                val done = HashSet<String>()
                fun add(id: String, label: String, pkg: String?, onHome: Boolean, color: Int?, sys: Boolean = false) {
                    if (!done.add(id)) return
                    val o = JSONObject().put("id", id).put("label", label).put("on", onHome).put("sys", sys)
                    val v = BubbleView(svc)
                    if (pkg != null) BubbleView.bigIcon(svc, pkg)?.let { d -> v.art = d; v.fullBleed = BubbleView.fillsCircle(d) }
                    else Slots.all.firstOrNull { it.key == id }?.let { sl -> HomeList.letterArt(v, sl.key, sl.label) }
                    val bmp = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888)
                    val ms = android.view.View.MeasureSpec.makeMeasureSpec(96, android.view.View.MeasureSpec.EXACTLY); v.measure(ms, ms); v.layout(0, 0, 96, 96); v.draw(Canvas(bmp))
                    val out = ByteArrayOutputStream()
                    @Suppress("DEPRECATION")
                    bmp.compress(Bitmap.CompressFormat.WEBP, 82, out)
                    o.put("icon", Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP))
                    o.put("color", color ?: averageColor(bmp))
                    arr.put(o)
                }
                // Only apps the TV really has (and websites): nothing that still has to be installed.
                fun has(e: Entry) = e.pkg != null || e.slot.kind != SlotKind.APP
                for (e in home) if (has(e)) add(HomeList.idOf(e), e.slot.label, e.pkg, true, HaloView.knownColor(e.slot.key))
                // Each app once: an app already on the home screen is not listed again under its package name.
                val homePkgs = home.mapNotNull { it.pkg }.toSet()
                val standard = Apps.standard(svc)
                val slotOfPkg = HashMap<String, Entry>()
                for (e in standard) e.pkg?.let { slotOfPkg[it] = e }
                for (e in standard) if (has(e) && HomeList.idOf(e) !in homeIds) add(HomeList.idOf(e), e.slot.label, e.pkg, false, HaloView.knownColor(e.slot.key))
                val all = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LEANBACK_LAUNCHER), 0)
                    .map { it.activityInfo.packageName to it.loadLabel(pm).toString() }
                    .filter { (p, _) -> p != svc.packageName && p !in IGNORE && p != "com.android.tv.settings" }
                    .distinctBy { it.first }.sortedBy { it.second.lowercase() }
                for ((p, l) in all) {
                    if (p in homePkgs || p in homeIds || slotOfPkg.containsKey(p)) continue
                    // The TV maker's own built-in apps are only shown when you search for them.
                    val sys = try { val ai = pm.getApplicationInfo(p, 0)
                        (ai.flags and android.content.pm.ApplicationInfo.FLAG_SYSTEM) != 0 && (ai.flags and android.content.pm.ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) == 0 } catch (e: Exception) { false }
                    add(p, l, p, false, null, sys)
                }
                mqtt?.publish(t("apps"), s.seal(arr.toString().toByteArray()), retain = true)
            } catch (e: Exception) { Log.w(TAG, "app list failed", e) }
        }
    }

    // ------------------------------------------------------------------------------- commands

    private fun handle(text: String) {
        val o = try { JSONObject(text) } catch (e: Exception) { return }
        // Only fresh, never-seen messages (stops anyone replaying an old one).
        val age = kotlin.math.abs(System.currentTimeMillis() - o.optLong("t"))
        val n = o.optString("n")
        if (age > 5 * 60_000 || n.isEmpty() || !seen.add(n)) return
        if (seen.size > 300) seen.remove(seen.first())
        // Using the phone remote counts as using the TV: no dozing off while you do.
        if (o.optString("c") !in setOf("state_get", "apps_get", "tvset_get", "update_check", "wake") && power.isInteractive) {
            HomeKeyService.lastInput = SystemClock.elapsedRealtime(); onInput()
        }
        when (o.optString("c")) {
            "key" -> key(o.optString("k"))
            "open" -> open(o.optString("id"))
            "search" -> search(o.optString("q"))
            "app_search" -> appSearch(o.optString("q"))
            "type" -> type(o.optString("text"))
            "type_live" -> typeLive(o.optString("text"))
            "type_enter" -> typeEnter()
            "type_open" -> snapSearchScreen()
            "select" -> if (HomeActivity.showing) svc.sendBroadcast(Intent(SELECT).setPackage(svc.packageName).putExtra("id", o.optString("id")))
            "home_add" -> { HomeList.add(svc, o.optString("id")); changed() }
            "home_remove" -> { HomeList.remove(svc, o.optString("id")); changed() }
            "settings" -> settings(o.optString("which"))
            "apps_get" -> publishApps()
            "update_check" -> svc.checkUpdate()
            "update_now" -> { svc.updateNow(); main.postDelayed({ schedule() }, 5000) }
            "tvset_get" -> tvset.get(o.optString("page"))
            "wifi_join" -> tvset.joinWifi(o.optString("ssid"), o.optString("pass"))
            "bt_power" -> tvset.btPower(o.optBoolean("on"))
            "bt_connect", "bt_tap" -> tvset.btTap(o.optString("addr"))
            "wifi_power" -> tvset.wifiPower(o.optBoolean("on"))
            "wifi_leave" -> tvset.leaveWifi()
            "bt_pair" -> tvset.btPair(o.optString("addr"))
            "picture_mode" -> tvset.pictureMode(o.optString("mode"))
            "picture_set" -> tvset.pictureSet(o.optString("name"), o.optInt("v"))
            "store_search" -> store.search(o.optString("q"))
            "install" -> store.install(o.optString("id"))
            "state_get" -> publishState()
            "wake" -> wake()
            "diag" -> worker.execute { publishDiag() }
            "plug" -> plugs?.check(force = true)
        }
    }

    private fun changed() {
        svc.sendBroadcast(Intent(HOME_LIST_CHANGED).setPackage(svc.packageName))
    }

    private fun key(k: String) {
        val c = controller?.transportControls
        when (k) {
            "home" -> svc.openHome(force = true)
            "up", "down", "left", "right", "ok" -> svc.dpad(k)
            "back" -> svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)
            "power" -> powerKey()
            "mute" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_TOGGLE_MUTE, AudioManager.FLAG_SHOW_UI)
            "vol_up" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            "vol_down" -> audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            "playpause" -> if (c != null) { if (controller?.playbackState?.state == PlaybackState.STATE_PLAYING) c.pause() else c.play() } else media(KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE)
            "next" -> c?.skipToNext() ?: media(KeyEvent.KEYCODE_MEDIA_NEXT)
            "prev" -> c?.skipToPrevious() ?: media(KeyEvent.KEYCODE_MEDIA_PREVIOUS)
            "fwd" -> seekBy(10_000, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD)
            "rew" -> seekBy(-10_000, KeyEvent.KEYCODE_MEDIA_REWIND)
        }
        schedule()
    }

    private fun seekBy(ms: Long, fallback: Int) {
        val c = controller; val ps = c?.playbackState
        if (c != null && ps != null && ps.actions and PlaybackState.ACTION_SEEK_TO != 0L) {
            var pos = ps.position
            if (ps.state == PlaybackState.STATE_PLAYING && ps.lastPositionUpdateTime > 0) pos += SystemClock.elapsedRealtime() - ps.lastPositionUpdateTime
            c.transportControls.seekTo((pos + ms).coerceAtLeast(0))
        } else media(fallback)
    }

    private fun media(code: Int) {
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        audio.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun open(id: String) {
        val e = Apps.resolve(svc).firstOrNull { HomeList.idOf(it) == id }
        val pkg = e?.pkg ?: id.takeIf { Apps.launchIntent(svc, it) != null }
        val launch = pkg?.let { Apps.launchIntent(svc, it) }
        try {
            when {
                launch != null -> svc.startActivity(launch)
                e?.slot?.url != null -> Apps.openUrl(svc, e.slot.url)
                e?.slot?.store != null -> svc.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=${e.slot.store}")).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            }
        } catch (x: Exception) { Log.w(TAG, "open failed", x) }
    }

    /** Google search on the TV for what was said on the phone. */
    private fun search(q: String) {
        if (q.isBlank()) return
        for (i in listOf(
            Intent("android.search.action.GLOBAL_SEARCH").putExtra(SearchManager.QUERY, q),
            Intent(Intent.ACTION_WEB_SEARCH).putExtra(SearchManager.QUERY, q),
            Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, q)
        )) {
            try { svc.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (e: Exception) { }
        }
    }

    /**
     * One screenshot of an app's search screen (YouTube...), taken the first time you open the phone keyboard there,
     * so the TV's own search bar can be made to match it exactly. Sent locked with the TV key; once per app.
     */
    private fun snapSearchScreen() {
        val pkg = app ?: return
        if (android.os.Build.VERSION.SDK_INT < 30) return
        val prefs = svc.getSharedPreferences("snaps", Context.MODE_PRIVATE)
        if (prefs.getBoolean(pkg, false)) return
        main.postDelayed({
            try {
                svc.takeScreenshot(android.view.Display.DEFAULT_DISPLAY, svc.mainExecutor, object : android.accessibilityservice.AccessibilityService.TakeScreenshotCallback {
                    override fun onSuccess(shot: android.accessibilityservice.AccessibilityService.ScreenshotResult) {
                        worker.execute {
                            try {
                                val hw = android.graphics.Bitmap.wrapHardwareBuffer(shot.hardwareBuffer, shot.colorSpace) ?: return@execute
                                val bmp = hw.copy(android.graphics.Bitmap.Config.ARGB_8888, false); shot.hardwareBuffer.close()
                                val out = java.io.ByteArrayOutputStream(); bmp.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, out)
                                val s = seal ?: return@execute
                                mqtt?.publish(t("snap"), s.seal((pkg + "\u0000").toByteArray() + out.toByteArray()), retain = true)
                                prefs.edit().putBoolean(pkg, true).apply()
                            } catch (e: Exception) { Log.w(TAG, "snap", e) }
                        }
                    }
                    override fun onFailure(code: Int) { Log.w(TAG, "snap failed $code") }
                })
            } catch (e: Exception) { Log.w(TAG, "snap", e) }
        }, 1200)
    }

    /** Searches inside the app that's open (YouTube, Netflix, ...); the TV's own search when nothing is open. */
    private fun appSearch(q: String) {
        if (q.isBlank()) return
        val pkg = app ?: run { search(q); return }
        val e = java.net.URLEncoder.encode(q, "UTF-8")
        val tries = ArrayList<Intent>()
        when (pkg) {
            "com.google.android.youtube.tv" -> tries += Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/results?search_query=$e"))
            "com.netflix.ninja" -> tries += Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.netflix.com/search?q=$e"))
        }
        tries += Intent(Intent.ACTION_SEARCH).putExtra(SearchManager.QUERY, q)
        tries += Intent("android.search.action.GLOBAL_SEARCH").putExtra(SearchManager.QUERY, q)
        for (i in tries) {
            try { svc.startActivity(i.setPackage(pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)); return } catch (ex: Exception) { }
        }
        search(q)
    }

    /** Puts typed text into the box that has focus on the TV and submits it. */
    private fun type(text: String) {
        val root = svc.rootInActiveWindow ?: return
        val box = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: findEditable(root) ?: return
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        box.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)
        if (android.os.Build.VERSION.SDK_INT >= 30) box.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
    }

    /** What you type on the phone's keyboard, into the focused box on the TV as you type (no Enter). */
    private fun typeLive(text: String) {
        val root = svc.rootInActiveWindow ?: return
        val box = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: findEditable(root)
            ?: run { typeOnKeys(root, text); return }
        typing = true; main.removeCallbacks(doneTyping); main.postDelayed(doneTyping, 1500)
        kbdText = text
        box.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) })
    }

    /** Enter on the phone's keyboard: Enter in the TV's box (search, go, next). */
    private fun typeEnter() {
        val root = svc.rootInActiveWindow ?: return
        val box = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.takeIf { it.isEditable } ?: findEditable(root)
            ?: run { pressKey(findKey(root, "search", "done", "enter", "go")); return }
        if (android.os.Build.VERSION.SDK_INT >= 30) box.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        checkKeyboard()
    }

    private fun findEditable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        if (n.isEditable) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { findEditable(it)?.let { f -> return f } }
        return null
    }

    private fun settings(which: String) {
        val tries = when (which) {
            "wifi" -> listOf(Intent(Settings.ACTION_WIFI_SETTINGS))
            "bluetooth" -> listOf(Intent(Settings.ACTION_BLUETOOTH_SETTINGS))
            "picture" -> listOf(Intent("com.android.tv.settings.PICTURE_SETTINGS"), Intent("android.settings.PICTURE_SETTINGS"),
                Intent(Settings.ACTION_DISPLAY_SETTINGS), Intent(Settings.ACTION_SETTINGS))
            else -> emptyList()
        }
        for (i in tries) { try { svc.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); return } catch (e: Exception) { } }
    }

    // ------------------------------------------------------------------------------- helpers

    private fun label(pkg: String): String = try {
        svc.packageManager.getApplicationLabel(svc.packageManager.getApplicationInfo(pkg, 0)).toString()
    } catch (e: Exception) { pkg }

    companion object {
        private const val TAG = "LivingRoomRemote"
        const val GOOGLE_HOME = "com.google.android.apps.tv.launcherx"
        const val HOME_LIST_CHANGED = "com.livingroom.home.HOME_LIST_CHANGED"
        const val DPAD = "com.livingroom.home.DPAD"
        const val SELECT = "com.livingroom.home.SELECT"
        private val IGNORE = setOf("com.android.systemui", "com.google.android.tvrecommendations", "com.google.android.katniss",
            "com.android.inputmethod.latin", "com.google.android.inputmethod.latin", "com.google.android.leanback.ime",
            "org.liskovsoft.androidtv.rukeyboard", "com.google.android.tungsten.setupwraith")

        /** Switches the screen on (used when the link isn't running yet). */
        @Suppress("DEPRECATION")
        fun wakeScreen(ctx: Context) {
            try {
                (ctx.getSystemService(Context.POWER_SERVICE) as PowerManager)
                    .newWakeLock(PowerManager.FULL_WAKE_LOCK or PowerManager.ACQUIRE_CAUSES_WAKEUP or PowerManager.ON_AFTER_RELEASE, "lrh:pushwake").acquire(5000)
            } catch (e: Exception) { }
        }

        fun md5(s: String): String = MessageDigest.getInstance("MD5").digest(s.toByteArray()).joinToString("") { "%02x".format(it) }

        fun scale(b: Bitmap, max: Int): Bitmap {
            val k = max.toFloat() / maxOf(b.width, b.height)
            return if (k >= 1f) b else Bitmap.createScaledBitmap(b, (b.width * k).toInt().coerceAtLeast(1), (b.height * k).toInt().coerceAtLeast(1), true)
        }

        fun averageColor(b: Bitmap): Int {
            var r = 0L; var g = 0L; var bl = 0L; var n = 0L
            val step = maxOf(1, b.width / 24)
            for (y in 0 until b.height step step) for (x in 0 until b.width step step) {
                val p = b.getPixel(x, y)
                if (Color.alpha(p) < 200) continue
                val mx = maxOf(Color.red(p), Color.green(p), Color.blue(p)); val mn = minOf(Color.red(p), Color.green(p), Color.blue(p))
                val w = 1 + (mx - mn) / 16   // colourful pixels count more than grey ones
                r += Color.red(p) * w; g += Color.green(p) * w; bl += Color.blue(p) * w; n += w
            }
            return if (n == 0L) Color.rgb(200, 210, 255) else Color.rgb((r / n).toInt(), (g / n).toInt(), (bl / n).toInt())
        }
    }
}
