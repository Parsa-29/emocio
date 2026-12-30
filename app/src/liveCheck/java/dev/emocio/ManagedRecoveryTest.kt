package dev.emocio

import android.content.Intent
import android.os.SystemClock
import androidx.test.platform.app.InstrumentationRegistry
import com.google.zxing.BinaryBitmap
import com.google.zxing.RGBLuminanceSource
import com.google.zxing.common.HybridBinarizer
import com.google.zxing.qrcode.QRCodeReader
import java.net.InetSocketAddress
import java.net.Socket
import android.view.View
import android.view.ViewGroup
import android.widget.Button
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Explicitly selected disposable enrollmentLab and loopback browser only. */
class ManagedRecoveryTest {
    private val inst = InstrumentationRegistry.getInstrumentation()
    private val ctx = inst.targetContext

    private fun await(label: String, condition: () -> Boolean) {
        val start = SystemClock.elapsedRealtime()
        while (SystemClock.elapsedRealtime() - start < 180000) {
            var ready = false
            inst.runOnMainSync { ready = condition() }
            if (ready) return
            SystemClock.sleep(250)
        }
        error("Timeout $label at ${LocalRuntime.state.phase} / ${LocalRuntime.state.browser}")
    }

    private fun button(view: View, label: String): Button? = when (view) {
        is Button -> view.takeIf { it.text.toString() == label && it.isEnabled && it.isShown }
        is ViewGroup -> (0 until view.childCount).firstNotNullOfOrNull { button(view.getChildAt(it), label) }
        else -> null
    }

    @Test fun pairForBoot() {
        val port = InstrumentationRegistry.getArguments().getString("managedFixture")?.toIntOrNull()
        assumeTrue(port != null && port in 1024..65535)
        check(BuildConfig.ENROLLMENT_LAB && BuildConfig.INSTALLER_LAB && !BuildConfig.PRODUCTION_RELAY)
        check(ctx.packageName == "dev.emocio.enrollmentlab" && android.os.Build.HARDWARE.startsWith("ranchu"))
        check(RelayEnrollment.registered(ctx.noBackupFilesDir) && TrustedDevices.list().isEmpty())
        check(!AlwaysOn.enabled(ctx) && !ctx.resources.getBoolean(R.bool.sealed_lab))
        val catalog = ctx.noBackupFilesDir.resolve("runtime/active").readText()
        check(RuntimeCatalog.verify(catalog, BuildConfig.RUNTIME_KEY).version == 6L)
        val activity = inst.startActivitySync(Intent(ctx, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) as MainActivity
        fun tap(id: Int, dialog: Boolean = false, vararg args: String) {
            val label = activity.getString(id, *args)
            await("button $id") {
                val view = if (dialog) activity.trustDialog?.window?.decorView else activity.window.decorView
                view != null && view.hasWindowFocus() && button(view, label)?.performClick() == true
            }
        }
        var keep = false
        try {
            inst.runOnMainSync { LocalRuntime.start(ctx, terminal = true) }
            await("live CPU") { LocalRuntime.state.phase == LocalPhase.READY && LocalRuntime.guestLoad() != null }
            await("workspace channel") { TerminalIO.workspace }
            val sample = "EMOCIO_FIXTURE=synthetic".toByteArray()
            val second = "OTHER=fixture".toByteArray()
            ProjectVariables.record(ctx, "starter.tmp", second)
            ProjectVariables.record(ctx, "starter", sample)
            check(ProjectVariables.record(ctx, "starter.tmp").contentEquals(second))
            ProjectVariables.record(ctx, "starter.tmp", byteArrayOf())
            val sealed = ctx.noBackupFilesDir.resolve("emocio.variables.v1.starter").readBytes()
            check(!sealed.toString(Charsets.UTF_8).contains("synthetic"))
            check(ProjectVariables.record(ctx, "starter").contentEquals(sample))
            val applied = java.util.concurrent.atomic.AtomicBoolean()
            inst.runOnMainSync {
                check(TerminalIO.variables("starter\n".toByteArray() + sample) { applied.set(it) })
            }
            await("private variable application") { applied.get() }
            ProjectVariables.record(ctx, "starter", byteArrayOf())
            check(runCatching { ProjectVariables.record(ctx, "starter") }.isFailure)
            inst.runOnMainSync { LocalRuntime.startSealed(ctx) }
            await("managed QR") { LocalRuntime.sealedPairingUrl != null }
            val url = checkNotNull(LocalRuntime.sealedPairingUrl)
            check(url.startsWith("https://127.0.0.1:19444/d/"))
            val image = QrPairing.bitmap(url)
            val pixels = IntArray(image.width * image.height)
            image.getPixels(pixels, 0, image.width, 0, 0, image.width, image.height)
            val qr = BinaryBitmap(HybridBinarizer(RGBLuminanceSource(image.width, image.height, pixels)))
            val decoded = QRCodeReader().decode(qr).text
            check(decoded == url)
            Socket().use { socket ->
                socket.connect(InetSocketAddress("127.0.0.1", checkNotNull(port)), 4000)
                socket.soTimeout = 110000
                val writer = socket.getOutputStream().bufferedWriter()
                val reader = socket.getInputStream().bufferedReader()
                fun send(value: String) { writer.write(value + "\n"); writer.flush() }
                send(decoded)
                if (InstrumentationRegistry.getArguments().getString("workspaceOnly") == "true") {
                    socket.soTimeout = 600000
                    check(reader.readLine() == "finished")
                    return
                }
                val code = reader.readLine()
                await("matching approval") { LocalRuntime.trustRequest?.fingerprint == code && code != null }
                tap(R.string.trusted_devices)
                tap(R.string.trust_review, true, checkNotNull(code))
                tap(R.string.trust_approve, true)
                check(reader.readLine() == "trusted")
                check(TrustedDevices.list() == listOf(code))
                inst.runOnMainSync { LocalRuntime.setWebEnabled(ctx, false) }
                await("manual stop") { !LocalRuntime.state.webEnabled }
                tap(R.string.always_off)
                tap(R.string.always_enable, true)
                await("trusted only") { LocalRuntime.state.browser == BrowserStatus.PAIR }
                check(LocalRuntime.sealedPairingUrl == null)
                send("ready")
                check(reader.readLine() == "connected")
                await("attach") { LocalRuntime.state.browser == BrowserStatus.CONNECTED }
                keep = true
            }
        } finally {
            inst.runOnMainSync { LocalRuntime.stop(ctx, preservePreference = keep) }
            await("unmount") { LocalRuntime.state.phase == LocalPhase.STOPPED }
            inst.runOnMainSync { activity.finish() }
        }
        check(AlwaysOn.enabled(ctx))
    }
}
