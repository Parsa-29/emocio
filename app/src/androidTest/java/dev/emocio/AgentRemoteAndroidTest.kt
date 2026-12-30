package dev.emocio

import android.app.AlertDialog
import android.content.Intent
import android.view.WindowManager
import android.widget.TextView
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class AgentRemoteAndroidTest {
    @Test fun commandPreviewIsSecureAndOnlyExplicitConfirmationWritesOnce() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val host = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val writes = mutableListOf<String>()
        val studio = StudioPalette(host, writes::add)
        fun choose(index: Int) {
            val list = requireNotNull(studio.dialog).listView
            list.performItemClick(null, index, list.adapter.getItemId(index))
        }
        try {
            inst.runOnMainSync { studio.open() }
            for ((index, first) in listOf(2 to R.string.studio_list, 3 to R.string.studio_diff,
                4 to R.string.studio_health)) {
                inst.runOnMainSync {
                    assertEquals(6, requireNotNull(studio.dialog).listView.count)
                    choose(index)
                    val menu = requireNotNull(studio.dialog)
                    assertEquals(host.getString(first), menu.listView.adapter.getItem(0))
                    menu.getButton(AlertDialog.BUTTON_NEUTRAL).performClick()
                }
                // AlertDialog posts button callbacks to the main event queue.
                inst.waitForIdleSync()
            }
            inst.runOnMainSync {
                assertEquals(6, requireNotNull(studio.dialog).listView.count)
                assertTrue(writes.isEmpty())
                choose(5)
                val vault = requireNotNull(studio.dialog)
                assertTrue(requireNotNull(vault.window).attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                vault.cancel()
                assertTrue(writes.isEmpty())
                studio.open()
                choose(0)
                choose(3)
                val preview = requireNotNull(studio.dialog)
                val flags = requireNotNull(preview.window).attributes.flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                val text = requireNotNull(preview.findViewById<TextView>(android.R.id.message)).text.toString()
                assertTrue(text.startsWith("emocio remote codex\n"))
                preview.cancel()
                assertTrue(writes.isEmpty())
                studio.open()
                choose(1)
                choose(0)
                assertTrue(writes.isEmpty())
                val submit = requireNotNull(studio.dialog).getButton(AlertDialog.BUTTON_POSITIVE)
                submit.performClick()
                submit.performClick()
                assertEquals(listOf("emocio status claude"), writes)
                studio.open()
                choose(1)
                choose(4)
                val supervisor = requireNotNull(studio.dialog)
                val message = supervisor.findViewById<TextView>(android.R.id.message)!!.text.toString()
                assertTrue(message.startsWith("emocio supervise claude"))
                supervisor.cancel()
                assertEquals(1, writes.size)
            }
        } finally {
            inst.runOnMainSync {
                studio.dismiss()
                host.finish()
            }
        }
    }
}
