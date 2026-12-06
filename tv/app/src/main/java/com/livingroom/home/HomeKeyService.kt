package com.livingroom.home

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.view.accessibility.AccessibilityEvent

/**
 * Keeps the Living Room home screen as the home screen.
 * Google TV will not let its own home screen be switched off, so this helper:
 *  - catches the remote's HOME button and opens ours,
 *  - swaps ours in whenever Google's home screen comes up (for example when the TV wakes up),
 *  - opens ours when the screen switches back on.
 * Google's home stays installed and on.
 */
class HomeKeyService : AccessibilityService() {

    private val main = Handler(Looper.getMainLooper())
    private var lastOpen = 0L
    private var link: RemoteLink? = null
    private var updater: Updater? = null
    @Volatile private var waitingUpdate: java.io.File? = null
    private var front = ""

    /** Checks GitHub for a newer build: 1 minute after starting, every 10 minutes, when the TV wakes, and whenever the phone asks. */
    private val updateTick = object : Runnable {
        override fun run() { checkUpdate(); main.postDelayed(this, 10 * 60_000L) }
    }

    /** A new build installs as soon as it's found, whatever is on screen (the helper presses Install). */
    fun checkUpdate() {
        updater?.check { f -> main.post { waitingUpdate = null; updater?.install(f) } }
    }

    /** Update pressed on the phone: download and install right now, whatever is on screen. */
    fun updateNow() {
        waitingUpdate?.let { f -> waitingUpdate = null; updater?.install(f); return }
        updater?.check { f -> main.post { waitingUpdate = null; updater?.install(f) } }
    }

    /** Updates only while our home screen is showing, so nothing you're watching gets interrupted. */
    private fun installWhenIdle() {
        val f = waitingUpdate ?: return
        if (!HomeActivity.showing) return
        waitingUpdate = null
        updater?.install(f)
    }

    private val screenOn = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context, intent: Intent) {
            // Google's home comes up as the TV wakes; open ours just after it.
            main.postDelayed({ openHome() }, 900)
            main.postDelayed({ openHome() }, 2500)
            // A good moment to look for a new build.
            if (intent.action == Intent.ACTION_SCREEN_ON) main.postDelayed({ checkUpdate() }, 20_000)
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        try {
            val filter = IntentFilter(Intent.ACTION_SCREEN_ON).apply { addAction(Intent.ACTION_USER_PRESENT) }
            if (android.os.Build.VERSION.SDK_INT >= 33) registerReceiver(screenOn, filter, Context.RECEIVER_EXPORTED)
            else registerReceiver(screenOn, filter)
        } catch (e: Exception) { Log.w(TAG, "screen-on not watched", e) }
        // The phone remote's link runs here, because this helper is always on.
        link = try { RemoteLink(this).also { it.start() } } catch (e: Exception) { Log.w(TAG, "remote link not started", e); null }
        updater = Updater(this, "tv").also { it.start() }
        main.postDelayed(updateTick, 60_000)
    }

    override fun onDestroy() {
        try { unregisterReceiver(screenOn) } catch (e: Exception) { }
        link?.stop()
        updater?.stop()
        if (instance === this) instance = null
        main.removeCallbacks(updateTick)
        super.onDestroy()
    }

    /** "Wake" from the phone by Google push (works while the TV is off in Optimized mode). */
    fun wakeFromPhone() { link?.wakeNow() ?: RemoteLink.wakeScreen(this) }
    fun pushToken(token: String) { link?.pushToken(token) }

    /** Our home screen came up: nothing is open on the TV any more. */
    fun homeShowing() { link?.onWindow(packageName) }
    /** The app at the front of the home screen's carousel. */
    fun homeSelected(id: String) { link?.onSelected(id) }

    fun openHome(force: Boolean = false): Boolean {
        val now = SystemClock.elapsedRealtime()
        if (!force && now - lastOpen < 1200) return true
        lastOpen = now
        return try {
            startActivity(Intent(this, HomeActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
            true
        } catch (e: Exception) {
            Log.w(TAG, "Could not open the home screen", e); false
        }
    }

    override fun onKeyEvent(event: KeyEvent): Boolean {
        if (event.action == KeyEvent.ACTION_DOWN) {
            lastInput = SystemClock.elapsedRealtime()
            if (event.keyCode == KeyEvent.KEYCODE_POWER || event.keyCode == KeyEvent.KEYCODE_SLEEP || event.keyCode == KeyEvent.KEYCODE_SOFT_SLEEP) lastPower = lastInput
            link?.onInput()
        }
        if (event.keyCode != KeyEvent.KEYCODE_HOME) return false
        if (event.action == KeyEvent.ACTION_UP && !event.isCanceled) return openHome(force = true)
        return true // the press itself: handled on release
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        event ?: return
        val pk = event.packageName?.toString() ?: ""
        if (pk == PlayStore.VENDING) link?.onStoreScreen()
        // A text box on the TV got focus (or lost it): the phone's keyboard follows.
        link?.checkKeyboard()
        if (pk in INSTALLERS && Updater.pending && System.currentTimeMillis() - Updater.pendingAt < 3 * 60_000) pressInstall()
        if (pk != packageName && System.currentTimeMillis() - TvSettings.pairingAt < 30_000) {
            rootInActiveWindow?.let { r -> MenuDriver.press(MenuDriver.find(r, "Pair") ?: MenuDriver.find(r, "OK")) }
        }
        if (pk != packageName && TvSettings.askingBt && System.currentTimeMillis() - TvSettings.askedAt < 20_000) {
            rootInActiveWindow?.let { r -> if (MenuDriver.press(MenuDriver.find(r, "Allow"))) TvSettings.askingBt = false }
        }
        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED && pk.isNotEmpty()) {
            front = pk
            if (pk == packageName && waitingUpdate != null) main.postDelayed({ installWhenIdle() }, 3000)
        }
        if (event.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        event.packageName?.toString()?.let { link?.onWindow(it) }
        if (event.packageName?.toString() != GOOGLE_HOME) return
        // Only Google's main home page, not other screens it may show.
        val cls = event.className?.toString() ?: ""
        if (cls.isEmpty() || cls.contains("HomeActivity") || cls.contains("MainActivity")) openHome()
    }

    /**
     * The phone's arrows and OK. On our home screen they go straight to it; elsewhere the helper moves the TV's
     * focus to the next item in that direction (Android 12 has no way for an app to press the remote's arrows).
     */
    fun dpad(k: String) {
        val code = when (k) { "up" -> KeyEvent.KEYCODE_DPAD_UP; "down" -> KeyEvent.KEYCODE_DPAD_DOWN; "left" -> KeyEvent.KEYCODE_DPAD_LEFT
            "right" -> KeyEvent.KEYCODE_DPAD_RIGHT; else -> KeyEvent.KEYCODE_DPAD_CENTER }
        if (HomeActivity.showing) { lastDpad = "home $k"; sendBroadcast(Intent(RemoteLink.DPAD).setPackage(packageName).putExtra("code", code)); return }
        if (android.os.Build.VERSION.SDK_INT >= 33) {
            val a = when (k) { "up" -> 16; "down" -> 17; "left" -> 18; "right" -> 19; else -> 20 }   // GLOBAL_ACTION_DPAD_*
            if (performGlobalAction(a)) return
        }
        val root = rootInActiveWindow ?: run { lastDpad = "no window $k"; return }
        val cur = root.findFocus(android.view.accessibility.AccessibilityNodeInfo.FOCUS_INPUT)
        lastDpad = "focus ${root.packageName} ${cur != null} $k"
        if (k == "ok") {
            var n = cur
            while (n != null && !n.isClickable) n = n.parent
            n?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK)
            return
        }
        val dir = when (k) { "up" -> android.view.View.FOCUS_UP; "down" -> android.view.View.FOCUS_DOWN; "left" -> android.view.View.FOCUS_LEFT; else -> android.view.View.FOCUS_RIGHT }
        val next = cur?.focusSearch(dir) ?: firstFocusable(root)
        next?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS)
    }

    private fun firstFocusable(n: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
        if (n.isFocusable && n.isVisibleToUser) return n
        for (i in 0 until n.childCount) n.getChild(i)?.let { c -> firstFocusable(c)?.let { return it } }
        return null
    }

    /** Our own update is on Android's install screen: press its Install / Update button. */
    private fun pressInstall() {
        val root = rootInActiveWindow ?: return
        fun find(n: android.view.accessibility.AccessibilityNodeInfo): android.view.accessibility.AccessibilityNodeInfo? {
            val t = (n.text ?: "").toString().trim().lowercase()
            if ((t == "update" || t == "install") && n.isEnabled) return n
            for (i in 0 until n.childCount) n.getChild(i)?.let { c -> find(c)?.let { return it } }
            return null
        }
        var b = find(root)
        while (b != null && !b.isClickable) b = b.parent
        if (b?.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK) == true) Updater.pending = false
    }

    override fun onInterrupt() {}

    companion object {
        private const val TAG = "LivingRoomHome"
        private const val GOOGLE_HOME = "com.google.android.apps.tv.launcherx"
        @Volatile var instance: HomeKeyService? = null
        /** Last press on the TV's own remote, and last power press (when the TV passes it on). */
        @Volatile var lastInput = SystemClock.elapsedRealtime()
        @Volatile var lastPower = 0L
        @Volatile var lastDpad = ""
        private val INSTALLERS = setOf("com.google.android.packageinstaller", "com.android.packageinstaller")
        private val PERMISSION_UI = setOf("com.google.android.permissioncontroller", "com.android.permissioncontroller", "com.android.packageinstaller", "com.google.android.packageinstaller")
    }
}
