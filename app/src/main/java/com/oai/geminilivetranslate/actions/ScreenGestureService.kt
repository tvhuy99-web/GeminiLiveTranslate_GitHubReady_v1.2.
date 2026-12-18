package com.oai.geminilivetranslate.actions

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.app.KeyguardManager
import android.content.Intent
import android.graphics.Path
import android.os.PowerManager
import android.view.accessibility.AccessibilityEvent

/** No node inspection, overlays, network or persistent screen data. */
class ScreenGestureService : AccessibilityService() {
    companion object {
        @Volatile internal var connected: ScreenGestureService? = null
            private set
    }
    internal var windowEpoch = 0L
        private set
    internal var touchEpoch = 0L
        private set
    private var foreground = ""
    private var touching = false

    override fun onServiceConnected() { connected = this }
    override fun onUnbind(intent: Intent?): Boolean {
        if (connected === this) connected = null
        windowEpoch++
        return super.onUnbind(intent)
    }
    override fun onInterrupt() { windowEpoch++ }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        when (event.eventType) {
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_START -> {
                touching = true
                touchEpoch++
            }
            AccessibilityEvent.TYPE_TOUCH_INTERACTION_END -> touching = false
            AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED -> {
                foreground = event.packageName?.toString().orEmpty()
                windowEpoch++
            }
        }
    }

    @Suppress("DEPRECATION")
    internal fun ready(): Boolean = connected === this && !touching &&
        foreground.isNotEmpty() && foreground != packageName &&
        foreground !in setOf("android", "com.android.systemui", "com.android.settings") &&
        !foreground.contains("permissioncontroller") && !foreground.contains("packageinstaller") &&
        getSystemService(PowerManager::class.java)?.isInteractive == true &&
        getSystemService(KeyguardManager::class.java)?.isKeyguardLocked == false &&
        magnificationController.scale <= 1f

    internal fun perform(command: ScreenCommand, width: Int, height: Int, result: (String) -> Unit) {
        if (!ready()) return result("blocked")
        if (command.navigation) {
            val action = if (command.name == "home") GLOBAL_ACTION_HOME else GLOBAL_ACTION_BACK
            result(if (performGlobalAction(action)) "sent_unverified" else "failed")
            return
        }
        val path = Path().apply {
            moveTo(ScreenCommand.pixel(command.x, width), ScreenCommand.pixel(command.y, height))
            if (command.name == "swipe") {
                lineTo(ScreenCommand.pixel(command.x2, width), ScreenCommand.pixel(command.y2, height))
            }
        }
        val gesture = GestureDescription.Builder()
            .addStroke(GestureDescription.StrokeDescription(path, 0L, command.duration))
        if (command.name == "double_tap") {
            gesture.addStroke(GestureDescription.StrokeDescription(path, 155L, 65L))
        }
        val sent = dispatchGesture(gesture.build(), object : GestureResultCallback() {
            override fun onCompleted(gestureDescription: GestureDescription) = result("sent_unverified")
            override fun onCancelled(gestureDescription: GestureDescription) = result("cancelled")
        }, null)
        if (!sent) result("failed")
    }
}
