package dev.emocio

import android.os.ParcelFileDescriptor
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import androidx.test.platform.app.InstrumentationRegistry
import java.io.DataInputStream
import java.io.DataOutputStream
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assume.assumeTrue
import org.junit.Test

/** Headless, opt-in comparison on a private connected socket pair. Never starts an Activity. */
class SleepingTunnelTest {
    @Test fun compareFramesWhileAsleep() {
        assumeTrue(InstrumentationRegistry.getArguments().getString("sleepingTunnel") == "yes")
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        check(context.packageName == "dev.emocio.uitest")
        val power = context.getSystemService(PowerManager::class.java)
        assertFalse(power.isInteractive)
        val old = mutableListOf<Long>()
        val batched = mutableListOf<Long>()
        repeat(6) { trial ->
            for (fast in listOf(trial % 2 == 0, trial % 2 != 0)) {
                assertFalse(power.isInteractive)
                val elapsed = measure(fast)
                if (trial != 0) (if (fast) batched else old).add(elapsed)
            }
        }
        assertFalse(power.isInteractive)
        Log.i("EmocioFrames", "512 frames verified per run, microseconds old=$old batched=$batched")
    }

    private fun measure(batched: Boolean): Long {
        val pair = ParcelFileDescriptor.createSocketPair()
        val bytes = ByteArray(512) { it.toByte() }
        ParcelFileDescriptor.AutoCloseInputStream(pair[0]).use { source ->
            ParcelFileDescriptor.AutoCloseOutputStream(pair[1]).use { sink ->
                val legacy = DataOutputStream(sink)
                val current = TunnelFrameWriter(sink)
                val reader = FutureTask {
                    val input = DataInputStream(source)
                    val actual = ByteArray(bytes.size)
                    for (id in 1..512) {
                        check(input.readUnsignedByte() == 3 && input.readInt() == id)
                        check(input.readUnsignedShort() == bytes.size)
                        input.readFully(actual)
                        check(actual.contentEquals(bytes))
                    }
                    true
                }
                val writer = FutureTask {
                    for (id in 1..512) {
                        if (batched) {
                            current.write(3, id, bytes, bytes.size)
                        } else {
                            legacy.writeByte(3)
                            legacy.writeInt(id)
                            legacy.writeShort(bytes.size)
                            legacy.write(bytes)
                        }
                    }
                    true
                }
                val start = SystemClock.elapsedRealtimeNanos()
                Thread(reader).start()
                Thread(writer).start()
                assertTrue(writer.get(25, TimeUnit.SECONDS))
                assertTrue(reader.get(25, TimeUnit.SECONDS))
                return (SystemClock.elapsedRealtimeNanos() - start) / 1000
            }
        }
    }
}
