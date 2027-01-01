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
    }

    override fun onInterrupt() {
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
            // 1. Get exact screen coordinates BEFORE hiding the dot
            val center = dotService.getDotCenterOnScreen() ?: return@post

            pendingGestureRunnable?.let { mainHandler.removeCallbacks(it) }
            pendingRestoreRunnable?.let { mainHandler.removeCallbacks(it) }

            // 2. Hide the dot so it doesn't block the touch
            dotService.setDotVisibleForTap(false)

            // 3. Tap at the exact screen coordinates
            val gestureRunnable = Runnable {
                val path = Path().apply {
                    moveTo(center.first, center.second)
                }
                val stroke = GestureDescription.StrokeDescription(path, 0L, 120L)
                val gesture = GestureDescription.Builder()
                    .addStroke(stroke)
                    .build()

                dispatchGesture(gesture, null, null)
            }
            pendingGestureRunnable = gestureRunnable
            mainHandler.postDelayed(gestureRunnable, 80L)

            // 4. Show the dot again after 250ms
            val restoreRunnable = Runnable {
                FloatingDotService.instance?.setDotVisibleForTap(true)
            }
            pendingRestoreRunnable = restoreRunnable
            mainHandler.postDelayed(restoreRunnable, 250L)
        }
    }
}
