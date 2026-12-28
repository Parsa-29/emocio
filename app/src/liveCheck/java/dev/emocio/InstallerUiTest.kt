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
import org.junit.Assume.assumeTrue
import org.junit.Test

class InstallerUiTest {
    @Test fun setupAndProgress() {
        assumeTrue(BuildConfig.INSTALLER_LAB)
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(!LocalRuntime.state.serviceActive)
        val installed = LocalRuntime.installed(context)
        val activity = inst.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun labels(v: View): List<TextView> = when (v) {
            is TextView -> listOf(v)
            is ViewGroup -> (0 until v.childCount).flatMap { labels(v.getChildAt(it)) }
            else -> emptyList()
        }
        fun find(id: Int, vararg args: Any) = labels(activity.window.decorView)
            .firstOrNull { it.text == activity.getString(id, *args) }
        try {
            val deadline = SystemClock.elapsedRealtime() + 10_000
            var visible = false
            while (!visible && SystemClock.elapsedRealtime() < deadline) {
                inst.runOnMainSync {
                    val button = find(if (installed) R.string.shell_start else R.string.installer_setup)
                    visible = button is Button && button.isEnabled && button.getGlobalVisibleRect(Rect())
                }
                if (!visible) SystemClock.sleep(50)
            }
            assertTrue("Server action visible without scrolling", visible)
            inst.runOnMainSync {
                assertEquals(installed, find(R.string.installer_update) is Button)
                val loading = LocalState(LocalPhase.INSTALLING, 42, "fetch", terminal = true)
                activity.showRuntime(loading)
                assertNotNull(find(R.string.installer_fetch, 42))
                val stop = find(R.string.local_stop)
                assertTrue(stop is Button)
                activity.showRuntime(loading.copy(detail = "verify"))
                assertNotNull(find(R.string.installer_verify, 42))
                assertSame(stop, find(R.string.local_stop))
                for ((reason, message) in listOf("catalog" to R.string.installer_catalog,
                    "integrity" to R.string.installer_integrity, "download" to R.string.installer_download)) {
                    activity.showRuntime(LocalState(LocalPhase.FAILED, detail = reason, terminal = true))
                    assertNotNull(find(message))
                    assertTrue(find(R.string.local_retry) is Button)
                    assertTrue("Device report reachable after failure", find(R.string.start) is Button)
                    assertNotNull(find(R.string.home_accounts))
                }
            }
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
