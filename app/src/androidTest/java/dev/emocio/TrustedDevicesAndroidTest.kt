package dev.emocio

import android.app.AlertDialog
import android.content.Intent
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test
import javax.crypto.Mac
import javax.crypto.spec.SecretKeySpec

class TrustedDevicesAndroidTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val context = inst.targetContext

    private fun isolated(test: () -> Unit) {
        check(context.packageName.endsWith(".uitest"))
        check(TrustedDevices.list().isEmpty())
        try {
            test()
        } finally {
            TrustedDevices.list().forEach(TrustedDevices::remove)
        }
    }

    @Test fun importedKeysAreNonExportableBoundedAndIndividuallyRevocable() = isolated {
        val sample = ByteArray(32)
        val id = TrustedDevices.add(sample)
        assertEquals("66687AADF862", id)
        val key = TrustedDevices.key(id)
        assertNull(key.encoded)
        val message = "test".toByteArray()
        val expected = Mac.getInstance("HmacSHA256").apply { init(SecretKeySpec(sample, "HmacSHA256")) }
        val actual = Mac.getInstance("HmacSHA256").apply { init(key) }
        assertArrayEquals(expected.doFinal(message), actual.doFinal(message))
        assertTrue(runCatching { TrustedDevices.add(ByteArray(31)) }.isFailure)
        assertTrue(runCatching { TrustedDevices.add(sample) }.isFailure)
        assertTrue(runCatching { TrustedDevices.remove("emocio-claude-v1") }.isFailure)
        val others = (1..4).map { index -> TrustedDevices.add(ByteArray(32) { index.toByte() }) }
        assertTrue(runCatching { TrustedDevices.add(ByteArray(32) { 5 }) }.isFailure)
        assertEquals((others + id).sorted(), TrustedDevices.list())
        TrustedDevices.remove(id)
        assertTrue(runCatching { TrustedDevices.key(id) }.isFailure)
        assertEquals(others.sorted(), TrustedDevices.list())
    }

    private fun button(view: View, label: String): Button? = when (view) {
        is Button -> view.takeIf { it.text.toString() == label }
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { button(view.getChildAt(it), label) }
        else -> null
    }

    private fun await(check: () -> Boolean) {
        repeat(100) {
            var ready = false
            inst.runOnMainSync { ready = check() }
            if (ready) return
            Thread.sleep(100)
        }
        fail("Device manager did not reach the expected state")
    }

    @Test fun offlineManagementRequiresConfirmationAndRespectsBuildMode() = isolated {
        val id = TrustedDevices.add(ByteArray(32))
        val activity = inst.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        try {
            val manage = activity.getString(R.string.trusted_devices)
            val revoke = activity.getString(R.string.trust_revoke_device, id)
            val start = if (BuildConfig.RUNTIME_BASE.isNotEmpty() && !LocalRuntime.installed(context))
                R.string.installer_setup else R.string.shell_start
            await { button(activity.window.decorView, activity.getString(start)) != null }
            if (!context.resources.getBoolean(R.bool.sealed_lab)) {
                inst.runOnMainSync { assertNull(button(activity.window.decorView, manage)) }
                return@isolated
            }
            for (choice in listOf(AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_POSITIVE)) {
                inst.runOnMainSync { requireNotNull(button(activity.window.decorView, manage)).performClick() }
                await { activity.trustDialog?.window?.decorView?.let { button(it, revoke)?.performClick() } == true }
                inst.runOnMainSync {
                    val dialog = requireNotNull(activity.trustDialog)
                    assertEquals(activity.getString(R.string.trust_revoke),
                        dialog.getButton(AlertDialog.BUTTON_POSITIVE).text.toString())
                    dialog.getButton(choice).performClick()
                }
                if (choice == AlertDialog.BUTTON_NEGATIVE) assertEquals(listOf(id), TrustedDevices.list())
            }
            repeat(100) {
                if (TrustedDevices.list().isEmpty()) return@isolated
                Thread.sleep(100)
            }
            fail("Device was not revoked")
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
