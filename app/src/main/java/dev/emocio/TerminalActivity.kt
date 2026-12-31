package dev.emocio

import android.annotation.SuppressLint
import android.app.Activity
import android.app.AlertDialog
import android.content.ClipboardManager
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.TypefaceSpan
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
import android.widget.ArrayAdapter
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import dev.emocio.EmocioStyle.accent
import dev.emocio.EmocioStyle.black
import dev.emocio.EmocioStyle.edge
import dev.emocio.EmocioStyle.ink
import dev.emocio.EmocioStyle.muted
import dev.emocio.EmocioStyle.surface
import dev.emocio.EmocioStyle.white
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt

private const val ORIGIN = "https://terminal.invalid/"

private fun Button.styleControl(primary: Boolean = false, key: Boolean = false) {
    val density = resources.displayMetrics.density
    val states = arrayOf(intArrayOf(android.R.attr.state_selected), intArrayOf(android.R.attr.state_pressed),
        intArrayOf(android.R.attr.state_focused), intArrayOf())
    val fill = if (primary) white else if (key) surface else black
    val label = if (primary) ink else if (key) white else muted
    isAllCaps = false
    typeface = EmocioStyle.font(context, if (primary) 600 else 500)
    letterSpacing = -0.015f
    stateListAnimator = null
    setTextColor(ColorStateList(states, intArrayOf(ink, ink, if (primary) ink else white, label)))
    background = GradientDrawable().apply {
        cornerRadius = 10 * density
        color = ColorStateList(states, intArrayOf(accent, accent, fill, fill))
        setStroke(density.roundToInt(), ColorStateList(states,
            intArrayOf(accent, accent, accent, if (key) edge else fill)))
    }
}

private fun AlertDialog.showSecure() {
    window?.addFlags(FLAG_SECURE)
    show()
    getButton(AlertDialog.BUTTON_POSITIVE)?.styleControl(primary = true)
    getButton(AlertDialog.BUTTON_NEGATIVE)?.apply {
        typeface = EmocioStyle.font(context, 500)
        isAllCaps = false
        setTextColor(muted)
    }
    findViewById<TextView>(android.R.id.message)?.typeface = EmocioStyle.font(context)
}

internal enum class StudioAction {
    UPGRADE_CLAUDE, STATUS, LOGIN, LOGOUT, RUN, REMOTE, PAIR, UNPAIR, SETUP, LIST, WHERE, NEW, USE, WORKTREE, CLONE, RECEIVE, PLAN, TOOLS, SPACE, DIFF, SUPERVISE, RECONNECT, DEV, VERIFY, COMPATIBILITY, OVERVIEW, HEALTH;

    fun command(argument: String = ""): String? {
        val valid = when (this) {
            NEW, USE, WORKTREE, RECEIVE -> safeName.matches(argument)
            PAIR, UNPAIR, RECONNECT -> argument == "codex"
            CLONE -> argument.split('/').let { it.size == 2 && it.all(safeName::matches) }
            LOGIN, LOGOUT, STATUS, RUN, REMOTE, SUPERVISE -> argument == "claude" || argument == "codex"
            else -> argument.isEmpty()
        }
        if (!valid) return null
        if (this == UPGRADE_CLAUDE) return "apk add --no-cache --upgrade claude-code && claude --version"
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
        next.showSecure()
        return next
    }

    private fun label(action: StudioAction) = when (action) {
        StudioAction.UPGRADE_CLAUDE -> R.string.update_claude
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

    private fun menu(title: Int, items: List<Int>, root: Boolean = false, select: (Int) -> Unit) {
        val adapter = object : ArrayAdapter<String>(host, android.R.layout.simple_list_item_1,
            items.map { host.getString(it) }) {
            override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
                val row = super.getView(position, convertView, parent) as TextView
                val density = host.resources.displayMetrics.density
                val icon = when (items[position]) {
                    R.string.home_codex -> R.drawable.agent_openai
                    R.string.home_claude -> R.drawable.agent_claude
                    R.string.studio_projects -> R.drawable.home_guide
                    R.string.studio_files -> R.drawable.home_update
                    R.string.studio_system -> R.drawable.home_checks
                    else -> 0
                }
                row.setSingleLine(false)
                row.typeface = EmocioStyle.font(host, if (root) 580 else 450)
                row.textSize = 16f
                row.setTextColor(white)
                row.compoundDrawablePadding = (12 * density).roundToInt()
                row.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, R.drawable.home_angle, 0)
                val x = (20 * density).roundToInt()
                val y = (14 * density).roundToInt()
                row.setPadding(x, y, x, y)
                return row
            }
        }
        val builder = AlertDialog.Builder(host).setTitle(title).setAdapter(adapter) { _, index -> select(index) }
        if (!root) builder.setNeutralButton(R.string.studio_back) { _, _ -> open() }
        show(builder)
    }

    fun open() {
        val sections = listOf(
            R.string.studio_projects to listOf(StudioAction.LIST, StudioAction.WHERE, StudioAction.NEW,
                StudioAction.USE, StudioAction.CLONE, StudioAction.RECEIVE),
            R.string.studio_files to listOf(StudioAction.DIFF, StudioAction.WORKTREE, StudioAction.VERIFY,
                StudioAction.PLAN, StudioAction.COMPATIBILITY),
            R.string.studio_system to listOf(StudioAction.HEALTH, StudioAction.OVERVIEW, StudioAction.DEV,
                StudioAction.TOOLS, StudioAction.SPACE)
        )
        val items = listOf(R.string.home_codex, R.string.home_claude) + sections.map { it.first } + R.string.vars_title
        menu(R.string.studio_title, items, root = true) { index ->
            if (index == items.lastIndex) dialog = ProjectVariables.dialog(host)
            else if (index < 2) agent(index == 0)
            else {
                val (title, actions) = sections[index - 2]
                menu(title, actions.map(::label)) { selected ->
                    val action = actions[selected]
                    val command = action.command()
                    if (command == null) prompt(action) else confirm(command, false)
                }
            }
        }
    }

    private fun agent(codex: Boolean) {
        val actions = listOf(StudioAction.STATUS, StudioAction.LOGIN, StudioAction.RUN, StudioAction.REMOTE, StudioAction.SUPERVISE, StudioAction.LOGOUT) +
            if (codex) listOf(StudioAction.RECONNECT, StudioAction.PAIR, StudioAction.UNPAIR) else listOf(StudioAction.SETUP)
        menu(if (codex) R.string.home_codex else R.string.home_claude, actions.map(::label)) { index ->
            val action = actions[index]
            val argument = if (action == StudioAction.SETUP) "" else if (codex) "codex" else "claude"
            confirm(requireNotNull(action.command(argument)), argument.isNotEmpty())
        }
    }

    private fun prompt(action: StudioAction) {
        val input = EditText(host).apply {
            typeface = EmocioStyle.font(host)
            setTextColor(white)
            setHintTextColor(muted)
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

    fun previewAction(name: String, action: StudioAction) {
        val command = ControlCenter.command(LocalRuntime.state, name, action) ?: return
        confirm(command, action !in listOf(StudioAction.SETUP, StudioAction.UPGRADE_CLAUDE, StudioAction.TOOLS)) {
            ControlCenter.command(LocalRuntime.state, name, action) == command
        }
    }

    private fun confirm(command: String, agent: Boolean, current: () -> Boolean = { true }) {
        val warning = host.getString(R.string.studio_warning, command) +
            if (agent) "\n\n" + host.getString(R.string.studio_agent) else ""
        val preview = SpannableString(warning).apply {
            val start = warning.indexOf(command)
            if (start >= 0) {
                setSpan(TypefaceSpan("monospace"), start, start + command.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(ForegroundColorSpan(accent), start, start + command.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
        }
        val box = show(AlertDialog.Builder(host).setTitle(R.string.studio_preview)
            .setMessage(preview).setPositiveButton(R.string.studio_send, null))
        box.getButton(AlertDialog.BUTTON_POSITIVE).apply {
            filterTouchesWhenObscured = true
            setOnClickListener {
                if (box === dialog && box.isShowing) {
                    dismiss()
                    if (current()) send(command) else Toast.makeText(host, R.string.terminal_error, Toast.LENGTH_SHORT).show()
                }
            }
        }
    }
}

class TerminalActivity : Activity() {
    internal val studio = StudioPalette(this) { command ->
        val state = LocalRuntime.state
        if (ThermalGuard.level >= 2 && command.substringBeforeLast(" ", command) !in
            setOf("emocio status", "emocio logout", "emocio unpair") && command !in
            setOf("emocio where", "emocio list", "emocio health", "emocio overview")) {
            toast(R.string.thermal_restricted)
        } else if (attached && !isFinishing && state.terminal && state.phase == LocalPhase.READY && !state.webEnabled) {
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
        dialog?.dismiss()
        dialog = box
        val expire = Runnable { box.dismiss() }
        box.setOnDismissListener {
            holder.removeCallbacks(expire)
            if (dialog === box) dialog = null
        }
        box.showSecure()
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
            setBackgroundColor(black)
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
            setPadding(8.dp, 4.dp, 4.dp, 4.dp)
            addView(button(getString(R.string.terminal_back), R.string.terminal_return, key = true) { finish() }.apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.terminal_back, 0, 0, 0)
                compoundDrawablePadding = 4.dp
                compoundDrawableTintList = textColors
                setSingleLine(true)
            })
            // Reserve Back first. At large font sizes only the action strip needs to scroll.
            val tools = LinearLayout(context).apply {
                gravity = Gravity.CENTER_VERTICAL
                addView(TextView(context).apply {
                    setText(R.string.terminal_title)
                    textSize = 17f
                    typeface = EmocioStyle.font(context, 600)
                    letterSpacing = -0.025f
                    setTextColor(white)
                    gravity = Gravity.CENTER
                    setSingleLine(true)
                    addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
                        visibility = if (paint.measureText(text.toString()) <= width) View.VISIBLE else View.INVISIBLE
                    }
                }, LayoutParams(0, -2, 1f))
                val actions = LinearLayout(context).apply {
                    addView(toolbarIcon(R.drawable.terminal_copy, R.string.terminal_copy) { screen?.send("T") })
                    addView(toolbarIcon(R.drawable.terminal_paste, R.string.terminal_paste) { paste() })
                    addView(toolbarIcon(R.drawable.terminal_keyboard, R.string.terminal_keyboard) { keyboard() })
                    addView(toolbarIcon(R.drawable.terminal_help, R.string.terminal_help) {
                        show(AlertDialog.Builder(context).setTitle(R.string.terminal_help)
                            .setMessage(R.string.terminal_guide).setPositiveButton(android.R.string.ok, null))
                    })
                }
                addView(HorizontalScrollView(context).apply { addView(actions) }, LayoutParams(-2, -2))
            }
            addView(tools, LayoutParams(0, -2, 1f))
        }
        holder = FrameLayout(this)
        val keys = LinearLayout(this).apply {
            gravity = Gravity.CENTER
            setPadding(10.dp, 8.dp, 10.dp, 8.dp)
            addView(button(getString(R.string.studio), primary = true) { studio.open() })
            for ((label, name) in listOf("Esc" to "esc", "Tab" to "tab", "Ctrl" to "ctrl",
                "Ctrl+C" to "interrupt", "←" to "left", "↑" to "up", "↓" to "down",
                "→" to "right", "↵" to "enter")) {
                val key = button(label, key = true) { screen?.send("K$name") }
                if (name == "ctrl") ctrl = key
                if (label.length == 1) key.textSize = 20f
                addView(key, LayoutParams(-2, -2).apply { marginStart = 6.dp })
            }
        }
        root.addView(header, LayoutParams(-1, -2))
        root.addView(View(this).apply { setBackgroundColor(edge) }, LayoutParams(-1, 1.dp))
        root.addView(holder, LayoutParams(-1, 0, 1f))
        root.addView(View(this).apply { setBackgroundColor(edge) }, LayoutParams(-1, 1.dp))
        root.addView(HorizontalScrollView(this).apply {
            isFillViewport = true
            addView(keys)
        }, LayoutParams(-1, -2))
        setContentView(root)
    }

    private fun button(
        label: String, description: Int? = null, primary: Boolean = false, key: Boolean = false,
        action: () -> Unit
    ) = Button(this).apply {
        text = label
        if (description != null) contentDescription = getString(description)
        styleControl(primary, key)
        textSize = if (key || primary) 14f else 13f
        minimumWidth = 48.dp
        minWidth = 48.dp
        minHeight = 48.dp
        val inset = if (primary) 16.dp else if (key) 10.dp else 6.dp
        setPadding(inset, 0, inset, 0)
        setOnClickListener { action() }
    }

    private fun toolbarIcon(icon: Int, description: Int, action: () -> Unit) =
        button("", description, action = action).apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0)
            compoundDrawableTintList = textColors
            setPadding(12.dp, 0, 12.dp, 0)
            tooltipText = contentDescription
        }

    private fun keyboard() {
        val view = screen ?: return
        view.requestFocus()
        view.send("Kfocus")
        getSystemService(InputMethodManager::class.java).showSoftInput(view, 0)
    }

    private fun show(builder: AlertDialog.Builder) {
        dialog = builder.create().apply { showSecure() }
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
        ctrl.isSelected = false
        val view = TerminalView(this, ::receive)
        screen = view
        holder.addView(view)
        view.requestFocus()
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
                    intent.getStringExtra("agentName")?.let { name ->
                        val requested = intent.getStringExtra("agentAction")
                        intent.removeExtra("agentName")
                        intent.removeExtra("agentAction")
                        StudioAction.entries.firstOrNull { it.name == requested }?.let { studio.previewAction(name, it) }
                    }
                }
                TerminalIO.resize(cols, rows)
            }
            'I' -> if (attached) TerminalIO.write(Base64.decode(body, Base64.NO_WRAP))
            'T' -> select(String(Base64.decode(body, Base64.NO_WRAP), Charsets.UTF_8))
            'C' -> ctrl.isSelected = body == "1"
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
        setBackgroundColor(black)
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
