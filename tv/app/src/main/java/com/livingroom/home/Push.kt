package com.livingroom.home

import android.content.Context
import com.google.firebase.FirebaseApp
import com.google.firebase.FirebaseOptions
import com.google.firebase.messaging.FirebaseMessaging
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

/**
 * Google's push messages: the one line that stays open while the TV is off in "Optimized" energy mode.
 * The phone sends "wake" this way; Android lets the TV app run for a moment, and it switches the screen on.
 */
object Push {
    fun start(ctx: Context, gotToken: (String) -> Unit) {
        try {
            if (FirebaseApp.getApps(ctx).isEmpty()) FirebaseApp.initializeApp(ctx, FirebaseOptions.Builder()
                .setApplicationId("1:470837583999:android:d004fd332effe5351d5f4a")
                .setApiKey("AIzaSyACZqItnj8fdjyZHDhEZoa8pbp36Um5eXc")
                .setProjectId("living-room-bae99")
                .setGcmSenderId("470837583999")
                .build())
            FirebaseMessaging.getInstance().token.addOnSuccessListener { gotToken(it) }
        } catch (e: Throwable) { android.util.Log.w("Push", "not started", e) }
    }

    /** Only the phone can make a valid "wake": signed with the TV key, and fresh. */
    fun genuine(ctx: Context, t: String, sig: String): Boolean = try {
        val key = ctx.getString(R.string.link_key).trim()
        val mac = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(("lrh-push:$key").toByteArray(), "HmacSHA256")) }
        val want = mac.doFinal("wake:$t".toByteArray()).joinToString("") { "%02x".format(it) }
        want == sig && kotlin.math.abs(System.currentTimeMillis() - t.toLong()) < 5 * 60_000
    } catch (e: Exception) { false }
}

class PushService : FirebaseMessagingService() {
    override fun onMessageReceived(m: RemoteMessage) {
        if (m.data["c"] != "wake" || !Push.genuine(this, m.data["t"] ?: "", m.data["s"] ?: "")) return
        HomeKeyService.instance?.wakeFromPhone() ?: RemoteLink.wakeScreen(this)
    }
    override fun onNewToken(token: String) { HomeKeyService.instance?.pushToken(token) }
}
