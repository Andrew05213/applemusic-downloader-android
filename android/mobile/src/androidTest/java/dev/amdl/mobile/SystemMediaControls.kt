package dev.amdl.mobile

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Instrumentation
import android.app.KeyguardManager
import android.app.UiAutomation
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.ParcelFileDescriptor
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import java.io.File

/** Exercise the actual SystemUI surfaces on the fresh offline CI emulator only. */
internal class SystemMediaControls(instrumentation: Instrumentation) {
    private val context = instrumentation.targetContext
    private val automation: UiAutomation = instrumentation.uiAutomation
    private val keyguard = context.getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager

    private fun shell(command: String) {
        ParcelFileDescriptor.AutoCloseInputStream(automation.executeShellCommand(command)).use { it.readBytes() }
    }

    private fun capture(name: String) {
        val bitmap = checkNotNull(automation.takeScreenshot())
        try {
            File(context.filesDir, "ci-$name.png").outputStream().use {
                check(bitmap.compress(Bitmap.CompressFormat.PNG, 100, it))
            }
        } finally {
            bitmap.recycle()
        }
    }

    // The animated media scrubber can prevent the command-line UI dumper from
    // ever observing an idle window. Inspect the live accessibility tree instead.
    private fun control(title: String, name: String, action: String, locked: Boolean): Rect {
        val deadline = SystemClock.elapsedRealtime() + 18_000
        var labels = emptyList<String>()
        do {
            SystemClock.sleep(350)
            val roots = automation.windows.mapNotNull { it.root }.filter {
                it.packageName?.toString() == "com.android.systemui"
            }
            val nodes = mutableListOf<AccessibilityNodeInfo>()
            fun visit(node: AccessibilityNodeInfo) {
                if (node.isVisibleToUser) nodes.add(node)
                for (i in 0 until node.childCount) node.getChild(i)?.let { visit(it) }
            }
            roots.forEach { visit(it) }
            labels = nodes.flatMap { listOfNotNull(it.text?.toString(), it.contentDescription?.toString()) }
            if (keyguard.isKeyguardLocked != locked || labels.none { it.contains(title) }) continue
            val button = nodes.firstOrNull {
                it.contentDescription?.toString()?.equals(action, ignoreCase = true) == true && it.isEnabled
            } ?: continue
            val bounds = Rect().also { button.getBoundsInScreen(it) }
            if (bounds.isEmpty) continue
            capture(name)
            return bounds
        } while (SystemClock.elapsedRealtime() < deadline)
        capture("failure")
        error("Missing $action on $name (locked=${keyguard.isKeyguardLocked}, labels=${labels.take(35)})")
    }

    fun verify(title: String, awaitPlaying: (Boolean) -> Unit) {
        check(BuildConfig.M3_FIXTURE && context.packageName == "dev.amdl.mobile.fixture")
        val info = checkNotNull(automation.serviceInfo)
        val originalFlags = info.flags
        info.flags = originalFlags or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        automation.serviceInfo = info
        try {
            for (locked in listOf(false, true)) {
                val name = if (locked) "lockscreen" else "notification"
                if (locked) {
                    // On a freshly provisioned emulator the initial sleep event
                    // can race SystemUI. Confirm an actual lock after waking too.
                    for (attempt in 1..3) {
                        shell("locksettings set-disabled false")
                        shell("input keyevent KEYCODE_SLEEP")
                        SystemClock.sleep(3000)
                        val deadline = SystemClock.elapsedRealtime() + 8000
                        while (!keyguard.isKeyguardLocked && SystemClock.elapsedRealtime() < deadline) {
                            SystemClock.sleep(250)
                        }
                        shell("input keyevent KEYCODE_WAKEUP")
                        SystemClock.sleep(1200)
                        if (keyguard.isKeyguardLocked) break
                    }
                } else {
                    shell("cmd statusbar expand-notifications")
                }
                SystemClock.sleep(1800)
                val pause = control(title, name, "Pause", locked)
                shell("input tap ${pause.centerX()} ${pause.centerY()}")
                awaitPlaying(false)
                val play = control(title, "$name-paused", "Play", locked)
                shell("input tap ${play.centerX()} ${play.centerY()}")
                awaitPlaying(true)
                if (!locked) {
                    shell("cmd statusbar collapse")
                    SystemClock.sleep(800)
                }
            }
        } finally {
            info.flags = originalFlags
            automation.serviceInfo = info
            shell("input keyevent KEYCODE_WAKEUP")
            shell("wm dismiss-keyguard")
            shell("cmd statusbar collapse")
        }
    }
}
