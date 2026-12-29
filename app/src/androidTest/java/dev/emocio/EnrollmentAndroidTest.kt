package dev.emocio

import android.app.AlertDialog
import android.content.Intent
import android.text.method.PasswordTransformationMethod
import android.view.WindowManager
import androidx.test.platform.app.InstrumentationRegistry
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class EnrollmentAndroidTest {
    @Test fun protectsAndClearsInvitation() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val activity = inst.startActivitySync(Intent(inst.targetContext, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        var submissions = 0
        lateinit var setup: MainActivity.Registration
        try {
            inst.runOnMainSync {
                setup = activity.Registration { submissions++ }
                setup.show()
                assertFalse(setup.field.isSaveEnabled)
                assertTrue(setup.field.transformationMethod is PasswordTransformationMethod)
                assertTrue(setup.dialog.window!!.attributes.flags and WindowManager.LayoutParams.FLAG_SECURE != 0)
                val button = setup.dialog.getButton(AlertDialog.BUTTON_POSITIVE)
                setup.field.setText("invalid")
                button.performClick()
                assertEquals(0, submissions)
                setup.field.setText(SealedCrypto.encode(ByteArray(32)))
                button.performClick()
                assertEquals(1, submissions)
            }
            inst.runOnMainSync { assertTrue(setup.field.text.isEmpty()) }
        } finally { inst.runOnMainSync { activity.finish() } }
    }

    @Test fun localRelayAcceptsKeystoreIdentity() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val joint = BuildConfig.ENROLLMENT_LAB
        assumeTrue(InstrumentationRegistry.getArguments().getString("relayCheck") == if (joint) "joint" else "1")
        assertEquals(if (BuildConfig.SELF_SERVICE) "dev.emocio.onboardinglab" else if (joint) "dev.emocio.enrollmentlab" else "dev.emocio.uitest", inst.targetContext.packageName)
        if (!joint) assertTrue(inst.targetContext.resources.getBoolean(R.bool.hosted_relay))
        val dir = inst.targetContext.noBackupFilesDir
        val (id, device) = HostedRelay.prepare(dir)
        val base = "http://127.0.0.1:19446"
        fun request(path: String) = URL(base + path).openConnection() as HttpURLConnection
        if (!joint) {
            val code = request("/fixture").inputStream.bufferedReader().use { it.readText() }
            val client = RelayEnrollment { request(it.path) }
            assertTrue(client.enroll(code, id, File(dir, "relay-public.der").readBytes()))
        } else {
            check(RelayEnrollment.registered(dir))
            check(request("/fixture").responseCode == 410)
        }
        val challenge = request("/d/$id/challenge").run {
            requestMethod = "POST"
            inputStream.bufferedReader().use { it.readText() }
        }
        val proof = ByteArray(32) { 7 }
        val stream = request("/d/$id/open")
        try {
            stream.requestMethod = "POST"
            stream.doOutput = true
            stream.readTimeout = 10000
            stream.setRequestProperty("X-Device-Challenge", challenge)
            stream.setRequestProperty("X-Device-Signature", device.sign(id, challenge, proof, "relay.emocio.dev"))
            stream.outputStream.use { it.write(proof) }
            assertEquals(200, stream.responseCode)
        } finally { stream.disconnect() }
    }
}
