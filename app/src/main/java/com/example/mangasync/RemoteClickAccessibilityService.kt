package com.example.mangasync

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.ComponentName
import android.content.Context
import android.graphics.Path
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent

class RemoteClickAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: RemoteClickAccessibilityService? = null
            private set

        fun isEnabled(context: Context): Boolean {
            if (instance != null) return true
            val expectedComponent = ComponentName(
                context,
                RemoteClickAccessibilityService::class.java
            ).flattenToString()
            val enabledServices = Settings.Secure.getString(
                context.contentResolver,
                Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES
            ) ?: return false
            return enabledServices.split(':').any { it.equals(expectedComponent, ignoreCase = true) }
        }
    }

    private val mainHandler = Handler(Looper.getMainLooper())
    private var pendingGestureRunnable: Runnable? = null
    private var pendingRestoreRunnable: Runnable? = null

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // No event inspection needed; gestures are dispatched on demand
    }

    override fun onInterrupt() {
        // No-op
    }

    override fun onDestroy() {
        super.onDestroy()
        pendingGestureRunnable?.let { mainHandler.removeCallbacks(it) }
        pendingRestoreRunnable?.let { mainHandler.removeCallbacks(it) }
        instance = null
    }

    fun performDotTap() {
        mainHandler.post {
            val dotService = FloatingDotService.instance ?: return@post
            val center = dotService.getDotCenterOnScreen() ?: return@post

            pendingGestureRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingRestoreRunnable?.let { mainHandler.removeCallbacks(it) }

            // 1. Temporarily set FLAG_NOT_TOUCHABLE for 150ms
            dotService.setDotTouchable(false)

            // 2. Dispatch a 50ms tap gesture at the exact center (x, y) of the dot
            val gestureRunnable = Runnable {
                val path = Path().apply {
                    moveTo(center.first, center.second)
                }
                val stroke = GestureDescription.StrokeDescription(path, 0L, 50L)
                val gesture = GestureDescription.Builder()
                    .addStroke(stroke)
                    .build()

                dispatchGesture(gesture, null, null)
            }
            pendingGestureRunnable = gestureRunnable
            mainHandler.postDelayed(gestureRunnable, 25L)

            // 3. Restore touchable state after 150ms
            val restoreRunnable = Runnable {
                FloatingDotService.instance?.setDotTouchable(true)
            }
            pendingRestoreRunnable = restoreRunnable
            mainHandler.postDelayed(restoreRunnable, 150L)
        }
    }
}