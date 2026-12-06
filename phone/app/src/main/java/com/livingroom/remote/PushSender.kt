package com.livingroom.remote

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.net.URLEncoder
import java.security.KeyFactory
import java.security.Signature
import java.security.spec.PKCS8EncodedKeySpec
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec
import kotlin.concurrent.thread

/**
 * Switches the TV on through Google's push messages: the one line that stays open while the TV is off.
 * Uses the Living Room Firebase project's key (built into the app by GitHub, never stored in the code).
 */
object PushSender {
    private const val PROJECT = "living-room-bae99"
    @Volatile private var access: String? = null
    @Volatile private var accessUntil = 0L

    fun wake(ctx: Context) {
        val tv = Hub.pushToken ?: return
        val app = ctx.applicationContext
        thread {
            try {
                val bearer = bearer(app) ?: return@thread
                val t = System.currentTimeMillis().toString()
                val secret = app.getString(R.string.link_key).trim()
                val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec("lrh-push:$secret".toByteArray(), "HmacSHA256")) }
                val sig = mac.doFinal("wake:$t".toByteArray()).joinToString("") { "%02x".format(it) }
                val msg = JSONObject().put("message", JSONObject()
                    .put("token", tv)
                    .put("data", JSONObject().put("c", "wake").put("t", t).put("s", sig))
                    .put("android", JSONObject().put("priority", "HIGH").put("ttl", "60s")))
                post("https://fcm.googleapis.com/v1/projects/$PROJECT/messages:send", msg.toString(), "application/json", bearer)
            } catch (e: Exception) { android.util.Log.w("PushSender", "wake not sent", e) }
        }
    }

    /** A Google access token for sending, made from the project key; kept for most of an hour. */
    private fun bearer(ctx: Context): String? {
        if (access != null && System.currentTimeMillis() < accessUntil) return access
        val id = ctx.resources.getIdentifier("push_key", "raw", ctx.packageName)
        if (id == 0) return null
        val k = JSONObject(ctx.resources.openRawResource(id).use { String(it.readBytes()) })
        val now = System.currentTimeMillis() / 1000
        fun b64(b: ByteArray) = Base64.encodeToString(b, Base64.URL_SAFE or Base64.NO_PADDING or Base64.NO_WRAP)
        val head = b64("""{"alg":"RS256","typ":"JWT"}""".toByteArray())
        val claims = b64(JSONObject().put("iss", k.getString("client_email")).put("scope", "https://www.googleapis.com/auth/firebase.messaging")
            .put("aud", k.getString("token_uri")).put("iat", now).put("exp", now + 3600).toString().toByteArray())
        val pem = k.getString("private_key").replace("-----BEGIN PRIVATE KEY-----", "").replace("-----END PRIVATE KEY-----", "").replace("\\s".toRegex(), "")
        val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(Base64.decode(pem, Base64.DEFAULT)))
        val sig = Signature.getInstance("SHA256withRSA").apply { initSign(key); update("$head.$claims".toByteArray()) }.sign()
        val jwt = "$head.$claims.${b64(sig)}"
        val form = "grant_type=" + URLEncoder.encode("urn:ietf:params:oauth:grant-type:jwt-bearer", "UTF-8") + "&assertion=" + jwt
        val r = JSONObject(post(k.getString("token_uri"), form, "application/x-www-form-urlencoded", null))
        access = r.getString("access_token"); accessUntil = System.currentTimeMillis() + 50 * 60_000
        return access
    }

    private fun post(url: String, body: String, type: String, bearer: String?): String {
        val c = URL(url).openConnection() as HttpURLConnection
        c.requestMethod = "POST"; c.doOutput = true; c.connectTimeout = 10_000; c.readTimeout = 15_000
        c.setRequestProperty("Content-Type", type)
        if (bearer != null) c.setRequestProperty("Authorization", "Bearer $bearer")
        try {
            c.outputStream.use { it.write(body.toByteArray()) }
            val code = c.responseCode
            val text = (if (code in 200..299) c.inputStream else c.errorStream)?.use { String(it.readBytes()) } ?: ""
            if (code !in 200..299) throw java.io.IOException("HTTP $code $text")
            return text
        } finally { c.disconnect() }
    }
}
