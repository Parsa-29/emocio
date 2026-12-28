package dev.emocio

import android.app.AlertDialog
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class AlwaysOnAndroidTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext

    private fun button(view: View, text: String): Button? = when (view) {
        is Button -> view.takeIf { it.text.toString() == text }
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { button(view.getChildAt(it), text) }
        else -> null
    }

    private fun await(check: () -> Boolean) {
        repeat(100) {
            var ready = false
            inst.runOnMainSync { ready = check() }
            if (ready) return
            Thread.sleep(100)
        }
        fail("Always-on controls did not reach the expected state")
    }

    @Test fun explicitStopClearsSavedChoiceEvenWithoutRunningRelay() {
        check(context.packageName.endsWith(".uitest"))
        if (!context.resources.getBoolean(R.bool.sealed_lab)) return
        inst.runOnMainSync {
            AlwaysOn.set(context, true)
            try {
                LocalRuntime.stop(context)
                assertFalse(AlwaysOn.enabled(context))
            } finally {
                AlwaysOn.set(context, false)
            }
        }
    }

    @Test fun revokingOneProfileClearsBootChoiceEvenWithAnotherApproved() {
        check(context.packageName.endsWith(".uitest"))
        if (!context.resources.getBoolean(R.bool.sealed_lab)) return
        check(TrustedDevices.list().isEmpty())
        try {
            val first = TrustedDevices.add(ByteArray(32))
            val second = TrustedDevices.add(ByteArray(32) { 1 })
            val result = java.util.concurrent.CompletableFuture<Boolean>()
            inst.runOnMainSync {
                AlwaysOn.set(context, true)
                LocalRuntime.revokeTrust(context, first) { result.complete(it) }
            }
            assertTrue(result.get(10, java.util.concurrent.TimeUnit.SECONDS))
            assertFalse(AlwaysOn.enabled(context))
            assertEquals(listOf(second), TrustedDevices.list())
        } finally {
            AlwaysOn.set(context, false)
            TrustedDevices.list().forEach(TrustedDevices::remove)
        }
    }

    @Test fun labOnlyAndRequiresBothTrustAndExplicitApproval() {
        check(context.packageName.endsWith(".uitest"))
        check(TrustedDevices.list().isEmpty() && !AlwaysOn.enabled(context))
        val activity = inst.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val view = activity.window.decorView
            val off = activity.getString(R.string.always_off)
            val start = if (BuildConfig.RUNTIME_BASE.isNotEmpty() && !LocalRuntime.installed(context))
                R.string.installer_setup else R.string.shell_start
            await { button(view, activity.getString(start)) != null }
            if (!context.resources.getBoolean(R.bool.sealed_lab)) {
                inst.runOnMainSync { assertNull(button(view, off)) }
                return
            }
            await { activity.hasWindowFocus() && button(view, off)?.performClick() == true }
            await { activity.trustDialog?.isShowing == true }
            inst.runOnMainSync {
                val dialog = requireNotNull(activity.trustDialog)
                assertEquals(activity.getString(R.string.always_need_trust),
                    requireNotNull(dialog.findViewById<TextView>(android.R.id.message)).text.toString())
                assertFalse(dialog.getButton(AlertDialog.BUTTON_POSITIVE)?.isShown == true)
                dialog.dismiss()
            }
            assertFalse(AlwaysOn.enabled(context))
            TrustedDevices.add(ByteArray(32))
            await { activity.hasWindowFocus() && button(view, off)?.performClick() == true }
            await { activity.trustDialog?.isShowing == true }
            inst.runOnMainSync {
                val dialog = requireNotNull(activity.trustDialog)
                assertEquals(activity.getString(R.string.always_warning),
                    requireNotNull(dialog.findViewById<TextView>(android.R.id.message)).text.toString())
                assertEquals(activity.getString(R.string.always_enable),
                    dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
                dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
            }
            assertFalse(AlwaysOn.enabled(context))
            assertFalse(LocalRuntime.state.serviceActive)
        } finally {
            inst.runOnMainSync { activity.finish() }
            TrustedDevices.list().forEach(TrustedDevices::remove)
        }
    }
}
