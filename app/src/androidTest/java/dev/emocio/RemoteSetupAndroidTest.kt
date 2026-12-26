package dev.emocio

import android.app.AlertDialog
import android.content.Intent
import android.text.method.PasswordTransformationMethod
import android.view.View
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class RemoteSetupAndroidTest {
    @Test fun setupProtectsInputAndOnlySubmitsAValidOriginAndCode() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        val origin = "https://relay.example.com"
        val code = "0".repeat(12)
        var submissions = 0
        lateinit var cancelled: MainActivity.RemoteSetup
        try {
            inst.runOnMainSync {
                val setup = activity.RemoteSetup { address, digits ->
                    assertEquals(origin, address)
                    assertTrue(code == digits)
                    submissions++
                }
                val dialog = setup.dialog
                setup.show()
                val flags = requireNotNull(dialog.window).attributes.flags
                assertTrue(flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                for (field in listOf(setup.address, setup.code)) {
                    assertFalse(field.isSaveEnabled)
                    assertEquals(View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS, field.importantForAutofill)
                }
                assertTrue(setup.code.transformationMethod is PasswordTransformationMethod)
                val connect = dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                setup.code.setText(code)
                for (invalid in listOf("http://relay.example.com", "$origin/", "$origin/path")) {
                    setup.address.setText(invalid)
                    connect.performClick()
                    assertNotNull(setup.address.error)
                    assertTrue(dialog.isShowing)
                }
                setup.address.setText(origin)
                for (invalid in listOf(code.drop(1), code + "0")) {
                    setup.code.setText(invalid)
                    connect.performClick()
                    assertNotNull(setup.code.error)
                    assertTrue(dialog.isShowing)
                }
                assertEquals(0, submissions)
                setup.code.setText(code)
                connect.performClick()
                assertEquals(1, submissions)
                assertFalse(dialog.isShowing)
                cancelled = activity.RemoteSetup { _, _ -> fail("Cancellation submitted setup") }
                cancelled.show()
                cancelled.address.setText(origin)
                cancelled.code.setText(code)
                cancelled.dialog.cancel()
            }
            inst.runOnMainSync {
                assertTrue(cancelled.address.text.isEmpty())
                assertTrue(cancelled.code.text.isEmpty())
            }
        } finally {
            inst.runOnMainSync { activity.finish() }
        }
    }
}
