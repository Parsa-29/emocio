package dev.emocio

import android.app.AlertDialog
import android.content.Intent
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ClaudeConsentAndroidTest {
    @Test fun onlyExplicitConsentEnablesOrDeletesTheLogin() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val choices = mutableListOf<Boolean>()
        try {
            for (profile in LoginProfile.entries) for (status in ClaudeStatus.values()) {
                val enable = status == ClaudeStatus.OFF
                inst.runOnMainSync {
                    val dialog = activity.confirmClaude(status, profile) { choices.add(it) }
                    val message = if (profile == LoginProfile.SHELL) {
                        if (enable) R.string.claude_warning else R.string.claude_forget
                    } else if (enable) R.string.studio_login_warning else R.string.studio_login_forget
                    assertEquals(activity.getString(message),
                        requireNotNull(dialog.findViewById<TextView>(android.R.id.message)).text.toString())
                    dialog.getButton(AlertDialog.BUTTON_NEGATIVE).performClick()
                }
                inst.runOnMainSync {
                    assertTrue(choices.isEmpty())
                    val dialog = activity.confirmClaude(status, profile) { choices.add(it) }
                    val action = if (enable) R.string.claude_enable else R.string.claude_delete
                    val positive = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                    assertEquals(activity.getString(action), positive.text.toString())
                    positive.performClick()
                }
                inst.runOnMainSync {
                    assertEquals(listOf(enable), choices)
                    choices.clear()
                }
            }
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
