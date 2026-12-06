package com.livingroom.home

import android.accessibilityservice.AccessibilityService
import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/** Power on the phone: the eyes doze for a few seconds, then the TV goes to sleep. Any key on the TV's remote stops it. */
class SleepActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val sleepNow = Runnable {
        HomeKeyService.instance?.performGlobalAction(AccessibilityService.GLOBAL_ACTION_LOCK_SCREEN)
        finish()
    }

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(SleepEyes(this))
    }

    override fun onResume() {
        super.onResume()
        main.removeCallbacks(sleepNow)
        main.postDelayed(sleepNow, 6000)
    }

    override fun onPause() {
        main.removeCallbacks(sleepNow)
        super.onPause()
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean { finish(); return true }
}
