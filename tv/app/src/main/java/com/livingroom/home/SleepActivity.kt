package com.livingroom.home

import android.app.Activity
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.KeyEvent

/** The TV is about to sleep by itself: the eyes doze until it does. Any key on the TV's remote keeps it awake. */
class SleepActivity : Activity() {

    private val main = Handler(Looper.getMainLooper())
    private val sleepNow = Runnable { finish() }   // in case the TV doesn't sleep after all

    override fun onCreate(b: Bundle?) {
        super.onCreate(b)
        setContentView(SleepEyes(this))
    }

    override fun onResume() {
        super.onResume()
        main.removeCallbacks(sleepNow)
        main.postDelayed(sleepNow, 60_000)
    }

    override fun onPause() {
        main.removeCallbacks(sleepNow)
        super.onPause()
        finish()
    }

    override fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean { finish(); return true }
}
