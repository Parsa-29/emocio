package dev.emocio

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.TextUtils
import android.util.Base64
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.view.WindowInsets
import android.view.WindowManager.LayoutParams.FLAG_SECURE
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputConnection
import android.view.inputmethod.InputMethodManager
import android.view.textclassifier.TextClassifier
import android.webkit.ConsoleMessage
import android.webkit.RenderProcessGoneDetail
import android.webkit.WebChromeClient
import android.webkit.WebMessage
import android.webkit.WebMessagePort
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

private const val ORIGIN = "https://terminal.invalid/"
private val mint = Color.rgb(101, 243, 202)
private val panel = Color.rgb(18, 28, 40)
private val ink = Color.rgb(11, 16, 24)

internal enum class StudioAction {
    STATUS, LOGIN, LOGOUT, RUN, REMOTE, PAIR, UNPAIR, SETUP, LIST, WHERE, NEW, USE, WORKTREE, CLONE, RECEIVE, PLAN, TOOLS, SPACE, DIFF, SUPERVISE, RECONNECT, DEV, VERIFY, COMPATIBILITY, OVERVIEW, HEALTH;

    fun command(argument: String = ""): String? {
        val valid = when (this) {
            NEW, USE, WORKTREE, RECEIVE -> safeName.matches(argument)
            PAIR, UNPAIR, RECONNECT -> argument == "codex"
            CLONE -> argument.split('/').let { it.size == 2 && it.all(safeName::matches) }
            LOGIN, LOGOUT, STATUS, RUN, REMOTE, SUPERVISE -> argument == "claude" || argument == "codex"
            else -> argument.isEmpty()
        }
        if (!valid) return null
        if (this == VERIFY) return "emocio dev verify"
        if (this == COMPATIBILITY) return "emocio harness compatibility /run/incoming"
        if (this == SETUP) return "setup-claude"
        return "emocio " + name.lowercase() + if (argument.isEmpty()) "" else " $argument"
    }

    companion object {
        private val safeName = Regex("[a-zA-Z0-9_][a-zA-Z0-9_.-]{0,63}")
    }
}

/** All commands go through a final preview. No shell state is inferred from terminal text. */
internal class StudioPalette(private val host: Activity, private val send: (String) -> Unit) {
    var dialog: AlertDialog? = null
        private set

    fun dismiss() {
        dialog?.dismiss()
        dialog = null
    }

    private fun show(builder: AlertDialog.Builder): AlertDialog {
        dismiss()
        val next = builder.setNegativeButton(android.R.string.cancel, null).create()
        dialog = next
        next.window?.addFlags(FLAG_SECURE)
        next.show()
        return next
    }

    private fun label(action: StudioAction) = when (action) {
        StudioAction.SUPERVISE -> R.string.studio_supervise
        StudioAction.RECONNECT -> R.string.studio_reconnect
        StudioAction.DEV -> R.string.studio_dev
        StudioAction.VERIFY -> R.string.studio_verify
        StudioAction.COMPATIBILITY -> R.string.studio_compatibility
        StudioAction.OVERVIEW -> R.string.studio_overview
        StudioAction.HEALTH -> R.string.studio_health
        StudioAction.NEW -> R.string.studio_new
        StudioAction.USE -> R.string.studio_use
        StudioAction.LIST -> R.string.studio_list
        StudioAction.WHERE -> R.string.studio_where
        StudioAction.CLONE -> R.string.studio_clone
        StudioAction.RECEIVE -> R.string.studio_receive
        StudioAction.PLAN -> R.string.studio_plan
        StudioAction.TOOLS -> R.string.studio_tools
        StudioAction.SPACE -> R.string.studio_space
        StudioAction.DIFF -> R.string.studio_diff
        StudioAction.PAIR -> R.string.studio_pair
        StudioAction.UNPAIR -> R.string.studio_unpair
        StudioAction.SETUP -> R.string.studio_setup
        StudioAction.WORKTREE -> R.string.studio_worktree
        StudioAction.LOGOUT -> R.string.studio_logout
        StudioAction.STATUS -> R.string.studio_status
        StudioAction.LOGIN -> R.string.studio_login
        StudioAction.RUN -> R.string.studio_run
        StudioAction.REMOTE -> R.string.studio_remote
    }

    fun open() {
        val actions = listOf(StudioAction.LIST, StudioAction.WHERE, StudioAction.NEW, StudioAction.USE,
            StudioAction.CLONE, StudioAction.RECEIVE, StudioAction.PLAN, StudioAction.TOOLS,
            StudioAction.SPACE, StudioAction.DIFF, StudioAction.WORKTREE,
            StudioAction.HEALTH, StudioAction.OVERVIEW, StudioAction.DEV, StudioAction.VERIFY, StudioAction.COMPATIBILITY)
        val options = listOf("Codex", "Claude Code") + actions.map { host.getString(label(it)) }
        show(AlertDialog.Builder(host).setTitle(R.string.studio_title).setItems(options.toTypedArray()) { _, index ->
            if (index < 2) agent(index == 0)
            else {
                val action = actions[index - 2]
                val command = action.command()
                if (command == null) prompt(action) else confirm(command, false)
            }
        })
    }

    private fun agent(codex: Boolean) {
        val actions = listOf(StudioAction.STATUS, StudioAction.LOGIN, StudioAction.RUN, StudioAction.REMOTE, StudioAction.SUPERVISE, StudioAction.LOGOUT) +
            if (codex) listOf(StudioAction.RECONNECT, StudioAction.PAIR, StudioAction.UNPAIR) else listOf(StudioAction.SETUP)
        val options = actions.map { host.getString(label(it)) }.toTypedArray()
        show(AlertDialog.Builder(host).setTitle(if (codex) "Codex" else "Claude Code").setItems(options) { _, index ->
            val action = actions[index]
            val argument = if (action == StudioAction.SETUP) "" else if (codex) "codex" else "claude"
            confirm(requireNotNull(action.command(argument)), argument.isNotEmpty())
        })
    }

    private fun prompt(action: StudioAction) {
        val input = EditText(host).apply {
            setHint(if (action == StudioAction.CLONE) R.string.studio_repo else R.string.studio_name)
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled = false
        }
        val box = show(AlertDialog.Builder(host).setTitle(label(action)).setView(input)
            .setPositiveButton(R.string.studio_preview, null))
        box.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            val command = action.command(input.text.toString())
            if (command == null) input.error = host.getString(R.string.studio_invalid)
            else confirm(command, false)
        }
    }

    private fun confirm(command: String, agent: Boolean) {
        val warning = host.getString(R.string.studio_warning, command) +
            if (agent) "\n\n" + host.getString(R.string.studio_agent) else ""
        val box = show(AlertDialog.Builder(host).setTitle(R.string.studio_preview)
            .setMessage(warning).setPositiveButton(R.string.studio_send, null))
        box.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            filterTouchesWhenObscured = true
            setOnClickListener {
                if (box === dialog && box.isShowing) {
                    dismiss()
                    send(command)
                }
            }
        }
    }
}

class TerminalActivity : Activity() {
    private val studio = StudioPalette(this) { command ->
        val state = LocalRuntime.state
        if (attached && !isFinishing && state.terminal && state.phase == LocalPhase.READY && !state.webEnabled) {
            TerminalIO.write((command + "\r").toByteArray())
        } else toast(R.string.terminal_error)
    }
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()
    private lateinit var holder: FrameLayout
    private lateinit var ctrl: Button
    private var screen: TerminalView? = null
    private var dialog: AlertDialog? = null
    private var attached = false
    private var replaying = false
    private val output: (ByteArray) -> Unit = { bytes ->
        screen?.send((if (replaying) "R" else "O") + Base64.encodeToString(bytes, Base64.NO_WRAP))
    }

    private fun showPrivateOutput(bytes: ByteArray) {
        if (!attached || !hasWindowFocus() || isFinishing) return
        val message = bytes.decodeToString().filter { it == '\n' || it in ' '..'~' }
        val box = AlertDialog.Builder(this)
            .setTitle(R.string.studio_pair)
            .setMessage(message)
            .setPositiveButton(android.R.string.ok, null)
            .create()
        box.window?.addFlags(FLAG_SECURE)
        dialog?.dismiss()
        dialog = box
        val expire = Runnable { box.dismiss() }
        box.setOnDismissListener {
            holder.removeCallbacks(expire)
            if (dialog === box) dialog = null
        }
        box.show()
        holder.postDelayed(expire, 90_000)
    }

    override fun attachBaseContext(base: Context) {
        val tag = base.getSharedPreferences("ui", MODE_PRIVATE).getString("locale", null)
        val config = Configuration(base.resources.configuration)
        if (tag != null) config.setLocale(Locale.forLanguageTag(tag))
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(FLAG_SECURE)
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(ink)
            if (Build.VERSION.SDK_INT >= 30) {
                if (Build.VERSION.SDK_INT < 35) {
                    @Suppress("DEPRECATION")
                    window.setDecorFitsSystemWindows(false)
                }
                setOnApplyWindowInsetsListener { view, insets ->
                    val pad = insets.getInsets(WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    view.setPadding(pad.left, pad.top, pad.right, pad.bottom)
                    WindowInsets.CONSUMED
                }
            }
        }
        val header = LinearLayout(this).apply {
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(panel)
            addView(button("‹", R.string.terminal_return) { finish() }.apply { textSize = 30f })
            addView(TextView(context).apply {
                setText(R.string.terminal_title)
                textSize = 16f
                setTypeface(typeface, Typeface.BOLD)
                setTextColor(Color.WHITE)
                setSingleLine(true)
                ellipsize = TextUtils.TruncateAt.END
            }, LayoutParams(0, -2, 1f))
            addView(button(getString(R.string.terminal_copy)) { screen?.send("T") })
            addView(button(getString(R.string.terminal_paste)) { paste() })
            addView(button("⌨", R.string.terminal_keyboard) { keyboard() }.apply { textSize = 20f })
            addView(button("?", R.string.terminal_help) {
                show(AlertDialog.Builder(context).setTitle(R.string.terminal_help)
                    .setMessage(R.string.terminal_guide).setPositiveButton(android.R.string.ok, null))
            })
        }
        holder = FrameLayout(this)
        val keys = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(2.dp, 4.dp, 2.dp, 4.dp)
            addView(button(getString(R.string.studio)) { studio.open() }, LayoutParams(-2, 48.dp))
            for ((label, name) in listOf("Esc" to "esc", "Tab" to "tab", "Ctrl" to "ctrl",
                "Ctrl+C" to "interrupt", "←" to "left", "↑" to "up", "↓" to "down",
                "→" to "right", "↵" to "enter")) {
                val key = button(label) { screen?.send("K$name") }
                if (name == "ctrl") ctrl = key
                if (label.length == 1) key.textSize = 20f
                addView(key, LayoutParams(-2, 48.dp).apply { marginStart = 3.dp })
            }
        }
        root.addView(header, LayoutParams(-1, -2))
        root.addView(holder, LayoutParams(-1, 0, 1f))
        root.addView(HorizontalScrollView(this).apply {
            isFillViewport = true
            addView(keys)
        }, LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun button(label: String, description: Int? = null, action: () -> Unit) = Button(this).apply {
        text = label
        if (description != null) contentDescription = getString(description)
        isAllCaps = false
        textSize = 13f
        setTextColor(mint)
        minimumWidth = 44.dp
        minWidth = 44.dp
        minHeight = 48.dp
        setPadding(8.dp, 0, 8.dp, 0)
        background = GradientDrawable().apply { setColor(panel); cornerRadius = 9.dp.toFloat() }
        setOnClickListener { action() }
    }

    private fun keyboard() {
        val view = screen ?: return
        view.requestFocus()
        view.send("Kfocus")
        getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    private fun show(builder: AlertDialog.Builder) {
        dialog = builder.create().apply {
            window?.addFlags(FLAG_SECURE)
            show()
        }
    }

    private fun select(text: String) {
        val scroll = ScrollView(this)
        scroll.addView(TextView(this).apply {
            setPadding(18.dp, 12.dp, 18.dp, 12.dp)
            typeface = Typeface.MONOSPACE
            setTextIsSelectable(true)
            setTextClassifier(TextClassifier.NO_OP)
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            isSaveEnabled = false
            this.text = text
        })
        show(AlertDialog.Builder(this).setTitle(R.string.terminal_select)
            .setView(scroll).setPositiveButton(android.R.string.ok, null))
        scroll.post { scroll.fullScroll(View.FOCUS_DOWN) }
    }

    private fun paste() {
        // Read plain text only on a tap. Never dereference clipboard URIs.
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.text?.toString()
        if (text.isNullOrEmpty()) return toast(R.string.terminal_empty)
        val bytes = text.toByteArray()
        if (bytes.size > 32768) return toast(R.string.terminal_limit)
        fun send() { screen?.send("P" + Base64.encodeToString(bytes, Base64.NO_WRAP)) }
        if (text.any { it.isISOControl() }) {
            show(AlertDialog.Builder(this).setMessage(R.string.terminal_confirm)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.terminal_paste) { _, _ -> send() })
        } else send()
    }

    private fun toast(id: Int) = Toast.makeText(this, id, Toast.LENGTH_SHORT).show()

    private fun check(state: LocalState) {
        if (state.phase != LocalPhase.READY || !state.terminal || state.webEnabled) finish()
    }

    override fun onStart() {
        super.onStart()
        LocalRuntime.observe(::check)
        check(LocalRuntime.state)
        if (isFinishing) return
        toggleCtrl(false)
        val view = TerminalView(this, ::receive)
        screen = view
        holder.addView(view)
        view.requestFocus()
    }

    private fun toggleCtrl(active: Boolean) {
        ctrl.isSelected = active
        ctrl.background.setTint(if (active) mint else panel)
        ctrl.setTextColor(if (active) ink else mint)
    }

    private fun receive(data: String) {
        if (isFinishing || screen == null) return
        val body = data.drop(1)
        when (data.firstOrNull()) {
            'S' -> {
                val cols = body.substringBefore(',').toIntOrNull() ?: return
                val rows = body.substringAfter(',').toIntOrNull() ?: return
                if (!attached) {
                    // The service replays one bounded snapshot synchronously on attach.
                    attached = true
                    replaying = true
                    TerminalIO.attach(output, ::showPrivateOutput)
                    replaying = false
                }
                TerminalIO.resize(cols, rows)
            }
            'I' -> if (attached) TerminalIO.write(Base64.decode(body, Base64.NO_WRAP))
            'T' -> select(String(Base64.decode(body, Base64.NO_WRAP), Charsets.UTF_8))
            'C' -> toggleCtrl(body == "1")
            '!' -> {
                toast(R.string.terminal_error)
                finish()
            }
        }
    }

    override fun onStop() {
        LocalRuntime.detach(::check)
        if (attached) TerminalIO.detach(output)
        attached = false
        studio.dismiss()
        dialog?.dismiss()
        dialog = null
        screen?.close()
        screen = null
        super.onStop()
    }
}

/** One local document and a message port scoped to its exact origin. No JavaScript interface. */
@SuppressLint("SetJavaScriptEnabled", "ViewConstructor")
internal class TerminalView(context: Context, private val receive: (String) -> Unit) : WebView(context) {
    private var port: WebMessagePort? = null
    @Volatile private var document: ByteArray? = null
    private var closed = false
    private val timeout = Runnable { if (!closed) receive("!") }

    init {
        setWebContentsDebuggingEnabled(false)
        setBackgroundColor(ink)
        importantForAutofill = IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = IMPORTANT_FOR_CONTENT_CAPTURE_NO_EXCLUDE_DESCENDANTS
        isSaveEnabled = false
        settings.apply {
            allowFileAccess = false
            allowContentAccess = false
            blockNetworkLoads = true
            cacheMode = WebSettings.LOAD_NO_CACHE
            mixedContentMode = WebSettings.MIXED_CONTENT_NEVER_ALLOW
            domStorageEnabled = false
            javaScriptEnabled = true
        }
        webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(consoleMessage: ConsoleMessage) = true
        }
        webViewClient = object : WebViewClient() {
            override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest) = true
            override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse {
                val page = document
                if (page != null && request.isForMainFrame && request.method == "GET" &&
                    request.url.toString() == ORIGIN) {
                    return WebResourceResponse("text/html", "UTF-8", 200, "OK",
                        mapOf("Cache-Control" to "no-store"), page.inputStream())
                }
                return WebResourceResponse("text/plain", "UTF-8", 403, "Blocked", emptyMap(), null)
            }

            override fun onPageFinished(view: WebView, url: String) {
                if (closed || port != null || url != ORIGIN) return
                val (local, remote) = createWebMessageChannel()
                port = local
                local.setWebMessageCallback(object : WebMessagePort.WebMessageCallback() {
                    override fun onMessage(port: WebMessagePort, message: WebMessage) {
                        if (closed) return
                        val data = message.data ?: return
                        if (data.startsWith("S")) removeCallbacks(timeout)
                        receive(data)
                    }
                })
                postWebMessage(WebMessage("connect", arrayOf(remote)), Uri.parse(ORIGIN))
            }

            override fun onRenderProcessGone(view: WebView, detail: RenderProcessGoneDetail): Boolean {
                if (!closed) receive("!")
                return true
            }
        }
        postDelayed(timeout, 15000)
        // Only static APK resources enter the document. A fresh nonce allows exactly these scripts.
        val assets = context.assets
        Thread {
            fun read(name: String) = assets.open("term/$name").bufferedReader().use { it.readText() }
            val page = read("index.html").replace("{{nonce}}", UUID.randomUUID().toString())
                .replace("{{xterm.css}}", read("xterm.css"))
                .replace("{{terminal.js}}", read("terminal.js"))
                .replace("{{addon-fit.js}}", read("addon-fit.js"))
                .replace("{{xterm.js}}", read("xterm.js"))
            val bytes = page.toByteArray()
            post {
                if (!closed) {
                    document = bytes
                    loadUrl(ORIGIN)
                }
            }
        }.start()
    }

    override fun onCreateInputConnection(info: EditorInfo): InputConnection? {
        val connection = super.onCreateInputConnection(info)
        info.imeOptions = info.imeOptions or EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or
            EditorInfo.IME_FLAG_NO_EXTRACT_UI
        info.inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD
        return connection
    }

    fun send(message: String) { port?.postMessage(WebMessage(message)) }

    fun close() {
        closed = true
        removeCallbacks(timeout)
        port?.close()
        port = null
        (parent as? ViewGroup)?.removeView(this)
        destroy()
    }
}
