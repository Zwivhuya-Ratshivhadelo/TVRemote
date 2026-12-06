package com.livingroom.home

import android.content.Context
import android.util.Log
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.Executors

/**
 * Runs new code on the TV without installing anything. GitHub compiles the code in plug/ and puts it, locked
 * with the TV key, on the "plug-dist" branch. This picks it up, unlocks it and runs it inside the app, so
 * nothing on screen is interrupted. The code's answer goes back to the relay ("plugout"); while it keeps
 * running it can report more with PlugRunner.say(key, text) ("plugsay").
 */
class PlugRunner(private val ctx: Context, private val seal: Seal, private val publish: (String, ByteArray) -> Unit) {

    private val worker = Executors.newSingleThreadExecutor()
    private val prefs = ctx.getSharedPreferences("plug", Context.MODE_PRIVATE)
    @Volatile private var ranThisStart = ""

    init { me = this }

    /** Looks for new code and runs it (code marked "always" also runs again after every restart of the app). */
    fun check(force: Boolean = false) = worker.execute {
        try {
            val meta = JSONObject(String(get("plug.json")))
            val id = meta.optString("id")
            val again = meta.optBoolean("always") && ranThisStart != id
            if (!force && !again && id == prefs.getString("ran", "")) return@execute
            val dex = seal.open(get("plug.bin")) ?: run { out(id, "error: didn't unlock"); return@execute }
            prefs.edit().putString("ran", id).apply()
            ranThisStart = id
            val cl = dalvik.system.InMemoryDexClassLoader(java.nio.ByteBuffer.wrap(dex), ctx.javaClass.classLoader)
            val m = cl.loadClass("Plug").getMethod("run", Context::class.java, String::class.java)
            val r = try { m.invoke(null, ctx, meta.optString("arg")) as? String ?: "" }
                catch (e: java.lang.reflect.InvocationTargetException) { "error: " + Log.getStackTraceString(e.targetException) }
            out(id, r)
        } catch (e: Throwable) { out("", "error: $e") }
    }

    private fun out(id: String, text: String) =
        publish("plugout", JSONObject().put("id", id).put("at", System.currentTimeMillis()).put("out", text).toString().toByteArray())

    private val said = JSONObject()

    /** The newest plug-dist commit (GitHub's API is fresh within a minute; plain file links can be 5 minutes old). */
    private fun head(): String = try {
        JSONObject(String(fetch("https://api.github.com/repos/Zwivhuya-Ratshivhadelo/TVRemote/commits/plug-dist"))).optString("sha").ifEmpty { "plug-dist" }
    } catch (e: Exception) { "plug-dist" }

    private var at = "plug-dist"
    private fun get(name: String): ByteArray {
        if (name == "plug.json") at = head()
        return fetch("https://raw.githubusercontent.com/Zwivhuya-Ratshivhadelo/TVRemote/$at/$name?t=${System.currentTimeMillis()}")
    }

    private fun fetch(url: String): ByteArray {
        val c = URL(url).openConnection() as HttpURLConnection
        c.connectTimeout = 10_000; c.readTimeout = 30_000
        try {
            if (c.responseCode != 200) throw java.io.IOException("HTTP " + c.responseCode)
            return c.inputStream.use { it.readBytes() }
        } finally { c.disconnect() }
    }

    companion object {
        @Volatile private var me: PlugRunner? = null
        /** For running code: report something (kept by key, sent to the relay). */
        @JvmStatic fun say(key: String, text: String) {
            val p = me ?: return
            synchronized(p.said) { p.said.put(key, "${java.text.SimpleDateFormat("HH:mm:ss", java.util.Locale.UK).format(java.util.Date())} $text") }
            p.publish("plugsay", synchronized(p.said) { p.said.toString() }.toByteArray())
        }
    }
}
