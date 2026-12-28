package dev.emocio

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class ServerHomeTest {
    @Test fun clearDefaultActionAndAgentSettings() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun texts(view: View): List<TextView> = when (view) {
            is TextView -> listOf(view)
            is ViewGroup -> (0 until view.childCount).flatMap { texts(view.getChildAt(it)) }
            else -> emptyList()
        }
        try {
            val deadline = SystemClock.elapsedRealtime() + 12000
            var visible = false
            while (!visible && SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    val labels = texts(activity.window.decorView)
                    val start = labels.filterIsInstance<Button>().firstOrNull {
                        it.text == activity.getString(R.string.shell_start) ||
                            it.text == activity.getString(R.string.installer_setup)
                    }
                    if (start != null && start.getGlobalVisibleRect(Rect())) {
                        visible = true
                        assertFalse("Language belongs in settings", labels.any {
                            it.text.toString() in setOf("ქართული", "English",
                                activity.getString(R.string.language_ka), activity.getString(R.string.language_en))
                        })
                        assertTrue("Guide accessible from home", labels.any { it.text == activity.getString(R.string.setup_guide) })
                        assertTrue("Server heading", labels.any { it.text == "Agent server" || it.text == "აგენტების სერვერი" })
                        assertEquals("One primary server action", 1, labels.count {
                            it is Button && it.currentTextColor == android.graphics.Color.BLACK && it.isShown
                        })
                        for (name in listOf("Claude Code", "Codex")) {
                            val agent = labels.single { it.text == name }
                            fun shownButtons() = texts(activity.window.decorView).count { it is Button && it.isShown }
                            val before = shownButtons()
                            assertTrue(agent.isShown)
                            assertTrue((agent.parent as View).performClick())
                            assertEquals(before + (if (name == "Claude Code") 2 else 1), shownButtons())
                            assertTrue("No work before explicit consent", !LocalRuntime.state.serviceActive)
                            assertTrue((agent.parent as View).performClick())
                            assertEquals(before, shownButtons())
                        }
                    }
                }
                if (!visible) SystemClock.sleep(100)
            }
            assertTrue("Start should be on screen", visible)
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
