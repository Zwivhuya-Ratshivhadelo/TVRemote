package com.livingroom.home

import android.service.dreams.DreamService

/**
 * Screensaver = the TV is asleep: the sleepy eyes, on a black screen. The phone shows the same eyes,
 * and tapping them there wakes the TV (wake() below).
 */
class ClockDream : DreamService() {

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        isInteractive = false
        isFullscreen = true
        isScreenBright = false
        setContentView(SleepEyes(this))
    }

    override fun onDreamingStarted() { super.onDreamingStarted(); current = this }
    override fun onDreamingStopped() { if (current === this) current = null; super.onDreamingStopped() }
    override fun onDetachedFromWindow() { if (current === this) current = null; super.onDetachedFromWindow() }

    companion object {
        @Volatile var current: ClockDream? = null
    }
}
