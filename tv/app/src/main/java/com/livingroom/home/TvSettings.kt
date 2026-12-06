package com.livingroom.home

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.wifi.WifiManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.util.Log
import android.view.accessibility.AccessibilityNodeInfo
import org.json.JSONArray
import org.json.JSONObject
import com.livingroom.home.MenuDriver.Companion.find
import com.livingroom.home.MenuDriver.Companion.pressNamed
import com.livingroom.home.MenuDriver.Companion.all
import com.livingroom.home.MenuDriver.Companion.label
import com.livingroom.home.MenuDriver.Companion.type
import com.livingroom.home.MenuDriver.Step

/**
 * The phone's Picture, Wi-Fi and Bluetooth pages. Sends the phone what the TV has ("tvset") and carries out
 * what you pick. Wi-Fi and Bluetooth are read straight from Android; joining a network, connecting a device and
 * the picture settings are done in the TV's own menus by [MenuDriver].
 */
class TvSettings(private val svc: HomeKeyService, private val send: (String) -> Unit) {

    private val main = Handler(Looper.getMainLooper())
    private val driver = MenuDriver(svc)
    private val prefs = svc.getSharedPreferences("tvset", Context.MODE_PRIVATE)
    private val wifi = svc.applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
    private val bt: BluetoothAdapter? = (svc.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager)?.adapter
    private val proxies = HashMap<Int, BluetoothProfile>()

    fun start() { watchProfiles() }

    /** The phone opened one of the pages: fresh news, and a Wi-Fi scan. */
    fun get(page: String) {
        try { @Suppress("DEPRECATION") wifi.startScan() } catch (e: Exception) { }
        if (page == "bluetooth") { if (!btAllowed() || !scanAllowed()) askBt() else discover() }
        publish()
        main.postDelayed({ publish() }, 4000)
        // The picture menu is only read when you open Picture on the phone, and only until it has been read once.
        if (page == "picture" && !prefs.contains("picture")) main.postDelayed({ readPicture() }, 800)
    }

    fun publish() {
        val o = JSONObject()
        try { o.put("wifi", wifiJson()) } catch (e: Exception) { Log.w(TAG, "wifi", e) }
        try { o.put("bt", btJson()) } catch (e: Exception) { Log.w(TAG, "bt", e) }
        pictureJson()?.let { o.put("picture", it) }
        MenuDriver.lastDump?.let { o.put("debug", it) }
        permDump?.let { o.put("debugPerm", it) }
        send(o.toString())
    }

    // ------------------------------------------------------------------------------- Wi-Fi

    @Suppress("DEPRECATION", "MissingPermission")
    private fun saved(): Map<String, Int> = try {
        (wifi.configuredNetworks ?: emptyList()).mapNotNull { c -> c.SSID?.trim('"')?.takeIf { it.isNotEmpty() }?.let { it to c.networkId } }.toMap()
    } catch (e: Exception) { emptyMap() }

    @Suppress("DEPRECATION")
    private fun wifiJson(): JSONObject {
        val o = JSONObject()
        o.put("on", wifi.isWifiEnabled)
        val info = wifi.connectionInfo
        val ssid = info?.ssid?.trim('"')?.takeIf { it.isNotBlank() && it != "<unknown ssid>" } ?: ""
        o.put("ssid", ssid)
        if (ssid.isNotEmpty()) o.put("level", WifiManager.calculateSignalLevel(info.rssi, 4))
        val known = saved()
        val nets = JSONArray()
        val results = try { wifi.scanResults } catch (e: Exception) { emptyList() }
        results.filter { !it.SSID.isNullOrBlank() && it.SSID != ssid }.sortedByDescending { it.level }.distinctBy { it.SSID }.take(15).forEach { r ->
            val caps = r.capabilities ?: ""
            nets.put(JSONObject().put("ssid", r.SSID).put("level", WifiManager.calculateSignalLevel(r.level, 4))
                .put("lock", listOf("WPA", "WEP", "SAE", "PSK", "EAP").any { caps.contains(it) }).put("saved", known.containsKey(r.SSID)))
        }
        o.put("nets", nets)
        if (needPass.isNotEmpty() && needPass != ssid) o.put("needPass", needPass)
        return o
    }

    /** The network that needs a password before it can join (the phone then shows the password box for it). */
    private var needPass = ""

    @Suppress("DEPRECATION")
    fun wifiPower(on: Boolean) {
        try { wifi.isWifiEnabled = on } catch (e: Exception) { Log.w(TAG, "wifi power", e) }
        main.postDelayed({ publish() }, 3000)
    }

    /** Leaves the network the TV is on. */
    @Suppress("DEPRECATION")
    fun leaveWifi() {
        try { wifi.disconnect() } catch (e: Exception) { Log.w(TAG, "wifi disconnect", e) }
        main.postDelayed({ publish() }, 1500)
    }

    /** Joins [ssid]: a saved network straight away; a new one with [pass] (or asks the phone for it). */
    @Suppress("DEPRECATION", "MissingPermission")
    fun joinWifi(ssid: String, pass: String) {
        if (ssid.isBlank()) return
        needPass = ""
        val known = saved()[ssid]
        val id = when {
            known != null && pass.isEmpty() -> known
            else -> {
                val r = (try { wifi.scanResults } catch (e: Exception) { emptyList() }).firstOrNull { it.SSID == ssid }
                val caps = r?.capabilities ?: "WPA"
                val open = listOf("WPA", "WEP", "SAE", "PSK", "EAP").none { caps.contains(it) }
                if (!open && pass.isEmpty()) { needPass = ssid; publish(); return }
                known?.let { wifi.removeNetwork(it) }
                val c = android.net.wifi.WifiConfiguration().apply {
                    SSID = "\"" + ssid + "\""
                    when {
                        open -> allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE)
                        caps.contains("WEP") -> { allowedKeyManagement.set(android.net.wifi.WifiConfiguration.KeyMgmt.NONE); wepKeys[0] = "\"" + pass + "\""; wepTxKeyIndex = 0 }
                        else -> preSharedKey = "\"" + pass + "\""
                    }
                }
                wifi.addNetwork(c)
            }
        }
        if (id < 0) { Log.w(TAG, "wifi: couldn't add $ssid"); publish(); return }
        try { wifi.disconnect(); wifi.enableNetwork(id, true); wifi.reconnect() } catch (e: Exception) { Log.w(TAG, "wifi join", e) }
        main.postDelayed({ publish() }, 4000)
        main.postDelayed({ publish() }, 10_000)
    }

    // ------------------------------------------------------------------------------- Bluetooth

    /** Built for Android 9's rules, Bluetooth needs no extra permission (see build.gradle). */
    private val legacy = svc.applicationInfo.targetSdkVersion < 31
    private fun btAllowed() = legacy || android.os.Build.VERSION.SDK_INT < 31 ||
        svc.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED
    private fun scanAllowed() = legacy || android.os.Build.VERSION.SDK_INT < 31 ||
        svc.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED

    /** Devices nearby that aren't paired yet (address → name), found while the phone's Bluetooth page is open. */
    private val nearby = LinkedHashMap<String, String>()
    private val nearbyKind = HashMap<String, String>()
    private var watchingFound = false
    private val found = object : android.content.BroadcastReceiver() {
        @Suppress("MissingPermission", "DEPRECATION")
        override fun onReceive(c: Context, i: Intent) {
            when (i.action) {
                BluetoothDevice.ACTION_FOUND -> {
                    val d = i.getParcelableExtra<BluetoothDevice>(BluetoothDevice.EXTRA_DEVICE) ?: return
                    val name = try { d.name } catch (e: Exception) { null } ?: return
                    if (d.bondState != BluetoothDevice.BOND_BONDED && nearby.put(d.address, name) == null) {
                        nearbyKind[d.address] = kind(d); main.removeCallbacks(soon); main.postDelayed(soon, 600) }
                }
                BluetoothDevice.ACTION_BOND_STATE_CHANGED -> { watchProfiles(); main.postDelayed({ publish() }, 1500) }
            }
        }
    }
    private val soon = Runnable { publish() }

    /** Looks for Bluetooth devices nearby for about 15 seconds. */
    @Suppress("MissingPermission")
    private fun discover() {
        val a = bt ?: return
        if (!btAllowed() || !scanAllowed() || !a.isEnabled) return
        if (!watchingFound) try {
            svc.registerReceiver(found, android.content.IntentFilter(BluetoothDevice.ACTION_FOUND).apply { addAction(BluetoothDevice.ACTION_BOND_STATE_CHANGED) })
            watchingFound = true
        } catch (e: Exception) { }
        try { if (!a.isDiscovering) a.startDiscovery() } catch (e: Exception) { Log.w(TAG, "scan", e) }
        main.postDelayed({ try { a.cancelDiscovery() } catch (e: Exception) { } }, 15_000)
    }

    /** Pairs with a nearby device; if the TV asks to confirm, the helper presses Pair. */
    @Suppress("MissingPermission")
    fun btPair(addr: String) {
        val a = bt ?: return
        if (!btAllowed()) return
        try { a.cancelDiscovery() } catch (e: Exception) { }
        pairingAt = System.currentTimeMillis()
        try { a.getRemoteDevice(addr).createBond() } catch (e: Exception) { Log.w(TAG, "pair", e) }
        main.postDelayed({ publish() }, 4000)
    }

    /** Asks Android once for Bluetooth access; the helper presses Allow. */
    private fun askBt() {
        if (android.os.Build.VERSION.SDK_INT < 31 || askingBt) return
        // Only on the home screen, never over something you're watching.
        if (!HomeActivity.showing) return
        askingBt = true; askedAt = System.currentTimeMillis()
        try { svc.startActivity(Intent(svc, PermissionActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) } catch (e: Exception) { askingBt = false }
        // What Android's question looked like (sent along for checking), then carry on.
        main.postDelayed({ permDump = svc.rootInActiveWindow?.let { r -> JSONObject().put("pkg", r.packageName?.toString() ?: "")
            .put("texts", JSONArray(MenuDriver.texts(r).distinct().take(40))) } }, 2500)
        // Press Allow from here too, in case the question showed without the helper being told.
        for (d in listOf(1200L, 2500L, 4000L)) main.postDelayed({ if (askingBt) svc.rootInActiveWindow?.let { r -> if (MenuDriver.press(MenuDriver.find(r, "Allow"))) askingBt = false } }, d)
        main.postDelayed({ askingBt = false; watchProfiles(); publish() }, 8000)
    }

    private fun watchProfiles() {
        val a = bt ?: return
        if (!btAllowed()) return
        for (p in listOf(BluetoothProfile.A2DP, BluetoothProfile.HEADSET, 4 /* input devices: remotes, keyboards */)) {
            if (proxies.containsKey(p)) continue
            try {
                a.getProfileProxy(svc, object : BluetoothProfile.ServiceListener {
                    override fun onServiceConnected(profile: Int, proxy: BluetoothProfile) { proxies[profile] = proxy }
                    override fun onServiceDisconnected(profile: Int) { proxies.remove(profile) }
                }, p)
            } catch (e: Exception) { }
        }
    }

    @Suppress("MissingPermission")
    private fun btJson(): JSONObject {
        val a = bt ?: return JSONObject().put("on", false)
        val o = JSONObject().put("on", try { a.isEnabled } catch (e: Exception) { false })
        if (!btAllowed()) return o
        val connected = HashSet<String>()
        for (p in proxies.values) try { p.connectedDevices.forEach { connected += it.address } } catch (e: Exception) { }
        val devs = JSONArray()
        for (d in a.bondedDevices ?: emptySet<BluetoothDevice>()) {
            devs.put(JSONObject().put("name", d.name ?: d.address).put("addr", d.address).put("conn", d.address in connected).put("kind", kind(d)))
        }
        o.put("devices", devs)
        val bonded = (a.bondedDevices ?: emptySet()).map { it.address }.toSet()
        val near = JSONArray()
        for ((addr, name) in nearby) if (addr !in bonded) near.put(JSONObject().put("name", name).put("addr", addr).put("kind", nearbyKind[addr] ?: ""))
        o.put("nearby", near)
        return o
    }

    @Suppress("MissingPermission")
    private fun kind(d: BluetoothDevice): String {
        val c = try { d.bluetoothClass } catch (e: Exception) { null } ?: return ""
        return when (c.majorDeviceClass) {
            BluetoothClass.Device.Major.AUDIO_VIDEO -> when (c.deviceClass) {
                BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET, BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES -> "Headphones"
                BluetoothClass.Device.AUDIO_VIDEO_VIDEO_DISPLAY_AND_LOUDSPEAKER, BluetoothClass.Device.AUDIO_VIDEO_VIDEO_MONITOR -> "TV"
                else -> "Speaker"
            }
            BluetoothClass.Device.Major.PERIPHERAL -> if (c.deviceClass and 0x40 != 0) "Keyboard" else "Remote"
            BluetoothClass.Device.Major.PHONE -> "Phone"
            else -> ""
        }
    }

    @Suppress("MissingPermission", "DEPRECATION")
    fun btPower(on: Boolean) {
        val a = bt ?: return
        if (!btAllowed()) { askBt(); return }
        try { if (on) a.enable() else a.disable() } catch (e: Exception) { Log.w(TAG, "bt power", e) }
        main.postDelayed({ watchProfiles(); publish() }, 2500)
    }

    /** Tap on a paired device: connects it, or disconnects it when it's connected. */
    @Suppress("MissingPermission")
    fun btTap(addr: String) {
        val a = bt ?: return
        val d = try { a.getRemoteDevice(addr) } catch (e: Exception) { return }
        val connected = proxies.values.any { p -> try { p.connectedDevices.any { it.address == addr } } catch (e: Exception) { false } }
        // Straight through Android first; if it refuses, through the TV's Bluetooth menu.
        val done = proxies.values.any { p ->
            try { p.javaClass.getMethod(if (connected) "disconnect" else "connect", BluetoothDevice::class.java).invoke(p, d) as? Boolean == true }
            catch (e: Exception) { false }
        }
        if (done) { main.postDelayed({ publish() }, 2500); main.postDelayed({ publish() }, 7000); return }
        val name = try { d.name } catch (e: Exception) { null } ?: return
        val steps = listOf(
            Step("find $name", 12_000) { pressNamed(it, name, scroll = true) },
            Step(if (connected) "disconnect" else "connect", 8000) { r ->
                if (connected) pressNamed(r, "Disconnect", loose = true) else pressNamed(r, "Connect", loose = true)
            },
            Step("confirm", 3000, optional = true) { r -> pressNamed(r, "OK") || pressNamed(r, "Disconnect") },
            MenuDriver.pause(2000))
        driver.run(Intent(Settings.ACTION_BLUETOOTH_SETTINGS), steps) { main.postDelayed({ publish() }, 3000) }
    }

    // ------------------------------------------------------------------------------- Picture

    private fun pictureJson(): JSONObject? {
        val raw = prefs.getString("picture", null) ?: return null
        return try { JSONObject(raw) } catch (e: Exception) { null }
    }

    /** The way into the picture panel: Settings > Display & Sound > Picture. */
    private fun toPicture() = listOf(
        // On this TV the settings open straight on the Picture panel (its sliders are already there).
        Step("picture", 9000) { r -> all(r).any { it.isVisibleToUser && it.rangeInfo != null } || pressNamed(r, "Picture") || pressNamed(r, "Picture settings", loose = true) },
        MenuDriver.pause(700))

    /** Every slider on the picture panel (Backlight, Contrast, ...), with its name and value. */
    private fun sliders(r: AccessibilityNodeInfo): List<Pair<String, AccessibilityNodeInfo>> {
        val out = ArrayList<Pair<String, AccessibilityNodeInfo>>()
        for (bar in all(r).filter { it.isVisibleToUser && it.rangeInfo != null }) {
            // Its name is the first word-like text in the row around it.
            var row: AccessibilityNodeInfo? = bar.parent; var name = ""
            repeat(3) {
                if (name.isEmpty() && row != null) {
                    name = all(row!!).map { label(it) }.firstOrNull { it.isNotEmpty() && it.any { c -> c.isLetter() } } ?: ""
                    if (name.isEmpty()) row = row!!.parent
                }
            }
            if (name.isNotEmpty() && out.none { it.first == name }) out += name to bar
        }
        return out
    }

    private fun pct(n: AccessibilityNodeInfo): Int {
        val ri = n.rangeInfo ?: return 0
        return if (ri.max > ri.min) Math.round((ri.current - ri.min) * 100f / (ri.max - ri.min)) else 0
    }

    /** Reads the picture panel: the sliders, and the picture modes if the TV lists them. */
    fun readPicture() {
        if (driver.busy) return
        val pic = JSONObject()
        val steps = ArrayList<Step>(toPicture())
        steps += Step("read sliders", 7000) { r ->
            val list = sliders(r)
            if (list.isEmpty()) return@Step false
            pic.put("sliders", JSONArray().apply { for ((n, b) in list) put(JSONObject().put("name", n).put("v", pct(b))) })
            true
        }
        steps += Step("picture mode", 4000, optional = true) { r -> pressNamed(r, "Picture mode", loose = true) || pressNamed(r, "Picture Mode", loose = true) }
        steps += Step("read modes", 4000, optional = true) { r ->
            val items = all(r).filter { it.isVisibleToUser && it.isCheckable }
            val names = items.map { itemName(it) }.filter { it.isNotEmpty() }.distinct()
            if (names.size < 2) return@Step false
            pic.put("modes", JSONArray(names)).put("mode", items.firstOrNull { it.isChecked }?.let { itemName(it) } ?: "")
            true
        }
        driver.run(Intent(Settings.ACTION_DISPLAY_SETTINGS), steps) {
            if (pic.has("sliders")) prefs.edit().putString("picture", pic.toString()).apply()
            publish()
        }
    }

    fun pictureMode(mode: String) {
        if (mode.isBlank()) return
        val steps = ArrayList<Step>(toPicture())
        steps += Step("picture mode", 7000) { r -> pressNamed(r, "Picture mode", loose = true) }
        steps += Step("pick $mode", 6000) { r -> pressNamed(r, mode) }
        steps += MenuDriver.pause(800)
        driver.run(Intent(Settings.ACTION_DISPLAY_SETTINGS), steps) { ok -> if (ok) remember { it.put("mode", mode) }; publish() }
    }

    /** Moves one of the picture sliders (by its name, e.g. "Backlight") to [v] percent. */
    fun pictureSet(name: String, v: Int) {
        if (name.isBlank()) return
        val steps = ArrayList<Step>(toPicture())
        steps += Step("set $name", 7000) { r ->
            val bar = sliders(r).firstOrNull { it.first.equals(name, true) }?.second ?: return@Step false
            val ri = bar.rangeInfo
            val value = ri.min + (ri.max - ri.min) * v.coerceIn(0, 100) / 100f
            bar.performAction(android.R.id.accessibilityActionSetProgress, Bundle().apply { putFloat(AccessibilityNodeInfo.ACTION_ARGUMENT_PROGRESS_VALUE, value) })
        }
        steps += MenuDriver.pause(600)
        driver.run(Intent(Settings.ACTION_DISPLAY_SETTINGS), steps) { ok ->
            if (ok) remember { p -> p.optJSONArray("sliders")?.let { a -> for (k in 0 until a.length()) a.optJSONObject(k)?.let { if (it.optString("name").equals(name, true)) it.put("v", v) } } }
            publish()
        }
    }

    private fun remember(change: (JSONObject) -> Unit) {
        val p = pictureJson() ?: return
        change(p); prefs.edit().putString("picture", p.toString()).apply()
    }

    /** The name of a list item: its own text, or the first text inside it. */
    private fun itemName(n: AccessibilityNodeInfo): String {
        label(n).takeIf { it.isNotEmpty() }?.let { return it }
        return all(n).map { label(it) }.firstOrNull { it.isNotEmpty() } ?: ""
    }

    fun stop() { for ((p, proxy) in proxies) try { bt?.closeProfileProxy(p, proxy) } catch (e: Exception) { } }

    companion object {
        private const val TAG = "LivingRoomSettings"
        /** While Android's "Allow Bluetooth?" question is ours, the helper presses Allow. */
        @Volatile var askingBt = false
        @Volatile var permDump: JSONObject? = null
        /** While a pairing we started may ask to confirm, the helper presses Pair. */
        @Volatile var pairingAt = 0L
        @Volatile var askedAt = 0L
    }
}
