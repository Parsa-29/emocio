package dev.emocio

import android.content.ComponentName
import android.content.Intent
import android.view.ViewGroup
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

class TerminalAndroidTest {
    @Test fun localPageFitsAndExchangesBytesWithoutAGuest() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val ctx = inst.targetContext
        assertFalse(ctx.packageManager.getActivityInfo(ComponentName(ctx, TerminalActivity::class.java), 0).exported)
        val host = inst.startActivitySync(Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val events = LinkedBlockingQueue<String>()
        lateinit var screen: TerminalView
        fun next(prefix: String): String {
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(15)
            while (true) {
                val data = events.poll(deadline - System.nanoTime(), TimeUnit.NANOSECONDS)
                    ?: error("Timed out waiting for terminal message $prefix")
                if (data.startsWith(prefix)) return data.substring(prefix.length)
            }
        }
        try {
            inst.runOnMainSync {
                screen = TerminalView(host) { events.offer(it) }
                host.addContentView(screen, ViewGroup.LayoutParams(-1, -1))
                assertFalse(screen.settings.allowFileAccess)
                assertFalse(screen.settings.allowContentAccess)
                assertTrue(screen.settings.blockNetworkLoads)
                assertFalse(screen.settings.domStorageEnabled)
            }
            val size = next("S").split(',').map(String::toInt)
            assertTrue(size.first() > 8 && size.last() > 2)
            inst.runOnMainSync {
                screen.send("Kinterrupt")
                screen.send("O" + android.util.Base64.encodeToString(
                    "ტესტი\u001b[6n".toByteArray(), android.util.Base64.NO_WRAP))
            }
            assertEquals("Aw==", next("I"))
            // The live cursor report follows the five UTF-8 characters.
            assertEquals("\u001b[1;6R", String(android.util.Base64.decode(next("I"), 0)))
            inst.runOnMainSync { screen.send("T") }
            assertEquals("ტესტი", String(android.util.Base64.decode(next("T"), 0)))
        } finally {
            inst.runOnMainSync {
                screen.close()
                host.finish()
            }
        }
    }
}
