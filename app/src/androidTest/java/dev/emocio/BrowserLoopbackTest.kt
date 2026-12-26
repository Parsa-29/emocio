package dev.emocio

import android.content.Intent
import android.view.ViewGroup
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.*
import org.junit.Test

/** Run a complete browser and the Android HTTP listener on the same isolated AVD. */
class BrowserLoopbackTest {
    @Test fun browserPairsAndSendsInputOverLoopback() {
        val inst = InstrumentationRegistry.getInstrumentation()
        val context = inst.targetContext
        val activity = inst.startActivitySync(Intent(context, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        val ready = CountDownLatch(1)
        val loaded = CountDownLatch(1)
        val enter = CountDownLatch(1)
        val connected = CountDownLatch(1)
        val web = DirectTerminal(context.assets, { status ->
            if (status == BrowserStatus.PAIR) ready.countDown()
            if (status == BrowserStatus.CONNECTED) connected.countDown()
        }, {})
        val sink = TerminalSink { kind, bytes ->
            if (kind == 1 && bytes.contentEquals(byteArrayOf(13))) enter.countDown()
        }
        lateinit var view: WebView
        try {
            inst.runOnMainSync {
                TerminalIO.bind(sink)
                check(TerminalIO.enableWeb(web))
                view = WebView(activity)
                view.settings.allowFileAccess = false
                view.settings.allowContentAccess = false
                @Suppress("SetJavaScriptEnabled")
                view.settings.javaScriptEnabled = true
                view.webViewClient = object : WebViewClient() {
                    override fun onPageFinished(v: WebView, url: String) { loaded.countDown() }
                }
                activity.addContentView(view, ViewGroup.LayoutParams(-1, -1))
                web.start()
            }
            assertTrue(ready.await(5, TimeUnit.SECONDS))
            val url = "http://" + TerminalHttp.HOST + "/"
            inst.runOnMainSync { view.loadUrl(url) }
            assertTrue("page timeout", loaded.await(12, TimeUnit.SECONDS))
            val check = ArrayBlockingQueue<String>(1)
            inst.runOnMainSync {
                view.evaluateJavascript("String(document.querySelector('#pairing[open]') !== null) + ':' + typeof Terminal") { check.offer(it) }
            }
            assertEquals("client bundle", "\"true:function\"", check.poll(5, TimeUnit.SECONDS))
            val pin = requireNotNull(web.code)
            inst.runOnMainSync {
                check(view.url == url)
                view.evaluateJavascript("if(location.href === '$url' && document.querySelector('#pairing[open]')) {" +
                    "document.querySelector('#pin').value='$pin';document.querySelector('#pair-submit').click()}", null)
            }
            assertTrue("local browser not connected", connected.await(10, TimeUnit.SECONDS))
            inst.runOnMainSync {
                view.evaluateJavascript("const t=setInterval(()=>{if(!document.querySelector('#keys').disabled){" +
                    "clearInterval(t);document.querySelector('[data-key=enter]').click()}},100)", null)
            }
            assertTrue("terminal Enter missing", enter.await(8, TimeUnit.SECONDS))
        } finally {
            inst.runOnMainSync {
                TerminalIO.bind(null)
                (view.parent as? ViewGroup)?.removeView(view)
                view.destroy()
                activity.finish()
            }
        }
    }
}
