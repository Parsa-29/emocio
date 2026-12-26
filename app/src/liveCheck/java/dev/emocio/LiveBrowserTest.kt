package dev.emocio

import android.content.Intent
import android.view.ViewGroup
import android.view.accessibility.AccessibilityNodeInfo
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/**
 * Optional AVD-only check. Start at a clean shell prompt with the primary pairing card
 * visible. The isolated browser reads only that card and types two fixed read-only commands.
 */
class LiveBrowserTest {
    private fun visibleCode(node: AccessibilityNodeInfo): String? {
        if (node.packageName?.toString() != "dev.emocio") return null
        val text = node.text?.toString().orEmpty()
        if (node.isVisibleToUser && text.matches(Regex("[0-9]{10}"))) return text
        for (i in 0 until node.childCount) {
            node.getChild(i)?.let { child -> visibleCode(child)?.let { return it } }
        }
        return null
    }

    @Test fun androidBrowserToRealPty() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        check(context.packageName == "dev.emocio.uitest" && LocalRuntime.available(context))
        val ui = inst.uiAutomation
        context.startActivity(Intent().setClassName("dev.emocio", "dev.emocio.MainActivity")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        val pin = checkNotNull((1..50).firstNotNullOfOrNull {
            Thread.sleep(150)
            ui.rootInActiveWindow?.let(::visibleCode)
        }) { "Display the primary Emocio pairing card" }
        val activity = inst.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val loaded = CountDownLatch(1)
        val url = "http://127.0.0.1:18787/"
        lateinit var view: WebView

        fun js(script: String): Boolean {
            val queue = ArrayBlockingQueue<Boolean>(1)
            inst.runOnMainSync {
                check(view.url == url)
                view.evaluateJavascript("location.href === '$url' && ($script)") { queue.offer(it == "true") }
            }
            return queue.poll(4, TimeUnit.SECONDS) == true
        }
        fun await(script: String) {
            repeat(60) {
                if (js(script)) return
                Thread.sleep(200)
            }
            fail("Browser did not reach expected state: $script")
        }
        try {
            inst.runOnMainSync {
                view = WebView(activity)
                view.settings.allowFileAccess = false
                view.settings.allowContentAccess = false
                @Suppress("SetJavaScriptEnabled")
                view.settings.javaScriptEnabled = true
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView, url: String) { loaded.countDown() }
                }
                activity.addContentView(view, ViewGroup.LayoutParams(-1, -1))
                view.loadUrl(url)
            }
            assertTrue(loaded.await(12, TimeUnit.SECONDS))
            await("!!document.querySelector('#pairing[open]')")
            js("document.querySelector('#pin').value='$pin',document.querySelector('#pair-submit').click()")
            await("document.querySelector('#status').textContent === 'Connected'")
            for ((cmd, expected) in listOf("tty" to "/dev/pts/", "uname -m" to "aarch64")) {
                js("""(() => {
                    const clip = new DataTransfer()
                    clip.setData('text/plain', '$cmd')
                    const area = document.querySelector('.xterm-helper-textarea')
                    area.dispatchEvent(new ClipboardEvent('paste', {clipboardData:clip,bubbles:true,cancelable:true}))
                })()""")
                await("document.querySelector('.xterm-rows').textContent.replaceAll('\\u00a0',' ').includes('$cmd')")
                js("document.querySelector('[data-key=enter]').click()")
                await("document.querySelector('.xterm-rows').textContent.includes('$expected')")
            }
            js("document.querySelector('#stop').click()")
            await("document.querySelector('#status').textContent === 'Stopped'")
        } finally {
            inst.runOnMainSync {
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                activity.finish()
            }
        }
    }
}
