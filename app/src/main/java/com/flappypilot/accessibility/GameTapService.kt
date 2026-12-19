package com.flappypilot.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Path
import android.view.accessibility.AccessibilityEvent
import android.util.DisplayMetrics
import android.view.WindowManager

class GameTapService : AccessibilityService() {
    override fun onAccessibilityEvent(event: AccessibilityEvent?) = Unit
    override fun onInterrupt() = Unit
    override fun onServiceConnected() { instance = this }
    override fun onDestroy() { if (instance === this) instance = null; super.onDestroy() }
    fun tap() {
        val dm = DisplayMetrics(); @Suppress("DEPRECATION") (getSystemService(WINDOW_SERVICE) as WindowManager).defaultDisplay.getRealMetrics(dm)
        val path = Path().apply { moveTo(dm.widthPixels * 0.5f, dm.heightPixels * 0.55f) }
        val stroke = GestureDescription.StrokeDescription(path, 0, 45)
        dispatchGesture(GestureDescription.Builder().addStroke(stroke).build(), null, null)
    }
    companion object { @Volatile var instance: GameTapService? = null }
}
