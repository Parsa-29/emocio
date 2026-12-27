package dev.emocio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.view.WindowManager
import android.content.Context
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputType
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.view.inputmethod.EditorInfo
import android.widget.Button
import android.widget.EditText
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ProgressBar
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val PREFS = "ui"
private const val LOCALE = "locale"
private const val NOTIFICATION_REQUEST = 1
private val MINT = Color.rgb(101, 243, 202)
private val INK = Color.rgb(10, 25, 29)
private val WHITE = Color.rgb(241, 247, 252)
private val GRAY = Color.rgb(161, 177, 195)
private val EDGE = Color.rgb(41, 55, 70)
private val CARD = Color.rgb(18, 28, 40)
private val ALERT = Color.rgb(255, 183, 143)

private enum class Screen { INTRO, REPORT, SAMPLE }
private enum class Action { READ, PREPARE, PATCH }

// Serialize check-and-write operations even while the activity is being recreated.
private val worker = Executors.newSingleThreadExecutor()
// All start and consent handlers run on the main thread, including after activity recreation.
private var changingClaude = false

class MainActivity : Activity() {
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var report: DeviceReport
    private var freeStorage: TextView? = null
    private var readings: LinearLayout? = null
    private var localAvailable = false
    private var installed = false
    private var lastPhase: LocalPhase? = null
    private var localCard: RuntimeCard? = null
    private var remoteDialog: AlertDialog? = null
    private var claudeDialog: AlertDialog? = null
    private var alwaysButton: Button? = null
    internal var trustDialog: AlertDialog? = null
        private set
    private var screen = Screen.INTRO
    private var stage = Stage.EMPTY
    private var busy = false
    private var error: Int? = null
    private val ka get() = resources.configuration.locales[0].language == "ka"
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()

    override fun attachBaseContext(base: Context) {
        val tag = base.getSharedPreferences(PREFS, MODE_PRIVATE).getString(LOCALE, null)
        val config = Configuration(base.resources.configuration)
        if (tag != null) config.setLocale(Locale.forLanguageTag(tag))
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (resources.getBoolean(R.bool.hosted_relay)) {
            val app = applicationContext
            worker.execute {
                // Provision locally, without connecting. StartSealed retries and reports an unavailable key.
                if (LocalRuntime.available(app)) runCatching { HostedRelay.prepare(app.noBackupFilesDir) }
            }
        }
        scroll = ScrollView(this).apply {
            isVerticalScrollBarEnabled = false
            isFillViewport = true
            if (Build.VERSION.SDK_INT >= 30) {
                if (Build.VERSION.SDK_INT < 35) {
                    @Suppress("DEPRECATION")
                    window.setDecorFitsSystemWindows(false)
                }
                setOnApplyWindowInsetsListener { v, insets ->
                    val pad = insets.getInsets(WindowInsets.Type.systemBars() or WindowInsets.Type.displayCutout())
                    v.setPadding(pad.left, pad.top, pad.right, pad.bottom)
                    insets
                }
            }
        }
        content = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(22.dp, 14.dp, 22.dp, 24.dp)
        }
        scroll.addView(content, android.widget.FrameLayout.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        setContentView(scroll)
        if (Build.VERSION.SDK_INT >= 33) {
            onBackInvokedDispatcher.registerOnBackInvokedCallback(
                android.window.OnBackInvokedDispatcher.PRIORITY_DEFAULT, ::goBack)
        }
        val last = savedInstanceState?.getString("screen")
        load(last?.let { Screen.valueOf(it) })
    }

    override fun onStart() {
        super.onStart()
        LocalRuntime.observe(::showRuntime)
        showRuntime(LocalRuntime.state)
    }

    override fun onStop() {
        trustDialog?.dismiss()
        claudeDialog?.dismiss()
        remoteDialog?.dismiss()
        LocalRuntime.detach(::showRuntime)
        super.onStop()
    }

    private fun showRuntime(state: LocalState) {
        if (state.serviceActive) claudeDialog?.dismiss()
        if (state.phase != LocalPhase.READY || !state.terminal || state.webEnabled || state.alwaysOn) remoteDialog?.dismiss()
        refreshAlwaysButton()
        val secure = WindowManager.LayoutParams.FLAG_SECURE
        val hideCode = state.agent.code != null || state.browser == BrowserStatus.PAIR
        if (hideCode != (window.attributes.flags and secure != 0)) {
            if (hideCode) window.addFlags(secure) else window.clearFlags(secure)
        }
        val keepOn = when (state.phase) {
            LocalPhase.READY -> state.project.busy || when (state.agent.status) {
                AgentPhase.LOGIN, AgentPhase.CODE, AgentPhase.RUNNING -> true
                else -> false
            }
            LocalPhase.INSTALLING, LocalPhase.BOOTING, LocalPhase.GIT,
            LocalPhase.DOCKER, LocalPhase.CODEX, LocalPhase.STOPPING -> true
            else -> false
        }
        if (scroll.keepScreenOn != keepOn) scroll.keepScreenOn = keepOn
        if (state.phase == LocalPhase.BOOTING || state.phase == LocalPhase.READY) installed = true
        if (localAvailable && state.phase.refreshStorageAfter(lastPhase)) {
            // A stop can race with installing the marker just before boot.
            if (screen != Screen.INTRO || !installed) refreshStorage()
        }
        lastPhase = state.phase
        localCard?.show(state)
    }

    // Recheck the space used by the guest without rebuilding the screen or interrupting Stop.
    private fun refreshStorage() {
        val app = applicationContext
        val readReport = screen != Screen.INTRO
        worker.execute {
            val snapshot = if (readReport) DeviceReport.read(app) else null
            val hasMarker = LocalRuntime.installed(app)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                if (snapshot != null) {
                    report = snapshot
                    freeStorage?.text = capacity(snapshot.free)
                    readings?.apply { removeAllViews(); diagnostics() }
                }
                if (!installed && hasMarker) {
                    installed = true
                    localCard?.show(LocalRuntime.state)
                }
            }
        }
    }

    internal fun setupGuide(): AlertDialog {
        val context = this
        val steps = listOf(R.string.setup_linux, R.string.setup_project, R.string.setup_agent)
        val ready = LocalRuntime.state.let { it.phase == LocalPhase.READY && it.terminal }
        var index = if (ready) 1 else 0
        val box = AlertDialog.Builder(context).setTitle(R.string.setup_guide)
            .setMessage("").setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.setup_previous, null)
            .setPositiveButton(R.string.setup_next, null).show()
        fun page() {
            val copy = if (index == 0) getString(steps[index], capacity(report.free),
                capacity(report.terminalStorage?.needed)) else getString(steps[index])
            box.setMessage(getString(R.string.setup_position, index + 1) + "\n\n" + copy)
            box.getButton(AlertDialog.BUTTON_NEUTRAL).visibility = if (index == 0) View.GONE else View.VISIBLE
            box.getButton(AlertDialog.BUTTON_POSITIVE).setText(when {
                index < steps.lastIndex -> R.string.setup_next
                ready -> R.string.shell_open
                else -> R.string.shell_start
            })
        }
        box.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { if (index > 0) index--; page() }
        box.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (index < steps.lastIndex) {
                index++
                page()
            } else {
                box.dismiss()
                val state = LocalRuntime.state
                if (ready && state.phase == LocalPhase.READY && state.terminal && !state.webEnabled && !state.alwaysOn)
                    startActivity(Intent(context, TerminalActivity::class.java))
                else if (!ready && !state.serviceActive) startMode(true)
            }
        }
        page()
        return box
    }

    private fun startLinux() = startMode(false)

    private fun startMode(terminal: Boolean) {
        if (changingClaude || LocalRuntime.state.serviceActive) return
        LocalRuntime.start(applicationContext, terminal)
        requestNotification()
    }

    private fun requestNotification() {
        // Notification visibility is optional. Denying the prompt must not block the session.
        if (Build.VERSION.SDK_INT >= 33 &&
            checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
            !shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS)) {
            requestPermissions(arrayOf(Manifest.permission.POST_NOTIFICATIONS), NOTIFICATION_REQUEST)
        }
    }

    override fun onSaveInstanceState(outState: Bundle) {
        outState.putString("screen", screen.name)
        super.onSaveInstanceState(outState)
    }

    private fun load(target: Screen?, action: Action = Action.READ) {
        if (busy) return
        busy = true
        val app = applicationContext
        val previous = stage
        worker.execute {
            val snapshot = DeviceReport.read(app)
            val available = snapshot.target.blocker() == null
            val hasMarker = available && LocalRuntime.installed(app)
            var message: Int? = null
            val next = try {
                val source = app.assets.open("shipping.py").bufferedReader().use { it.readText() }
                val trial = TrialRunner(RunStore(File(app.filesDir, "sample")), source)
                val outcome = when (action) {
                    Action.READ -> trial.state()
                    Action.PREPARE -> trial.prepare(snapshot.free)
                    Action.PATCH -> trial.applyPatch(snapshot.free)
                }
                if (outcome == Stage.NO_SPACE) {
                    message = R.string.low_space
                    trial.state()
                } else outcome
            } catch (_: IOException) {
                message = R.string.error
                previous
            }
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                busy = false
                report = snapshot
                localAvailable = available
                installed = installed || hasMarker
                stage = next
                error = if (stage == Stage.CONFLICT) R.string.conflict else message
                screen = when {
                    error != null -> Screen.REPORT
                    target == Screen.SAMPLE && stage == Stage.EMPTY -> Screen.REPORT
                    target != null -> target
                    BuildConfig.PHONE_PILOT -> Screen.REPORT
                    localAvailable && LocalRuntime.state.phase != LocalPhase.IDLE -> Screen.INTRO
                    stage == Stage.PREPARED -> Screen.SAMPLE
                    stage == Stage.APPLIED -> Screen.REPORT
                    else -> Screen.INTRO
                }
                render()
            }
        }
    }

    private fun shape(fill: Int, radius: Int, border: Int = Color.TRANSPARENT) =
        GradientDrawable().apply {
            setColor(fill)
            cornerRadius = radius.dp.toFloat()
            if (border != Color.TRANSPARENT) setStroke(1.dp, border)
        }

    private fun LinearLayout.block(top: Int = 0, horizontal: Boolean = false, card: Boolean = false,
                                   weight: Float = 0f): LinearLayout {
        val col = LinearLayout(context).apply {
            orientation = if (horizontal) LinearLayout.HORIZONTAL else LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            if (card) {
                background = shape(CARD, 20, EDGE)
                setPadding(18.dp, 17.dp, 18.dp, 17.dp)
            }
        }
        addView(col, LayoutParams(if (weight > 0) 0 else MATCH_PARENT, WRAP_CONTENT, weight).apply { topMargin = top.dp })
        return col
    }

    private fun LinearLayout.label(textValue: String, sp: Int, color: Int = WHITE,
                                   top: Int = 0, bold: Boolean = false, center: Boolean = false,
                                   mono: Boolean = false, weight: Float = 0f): TextView {
        val view = TextView(context).apply {
            text = textValue
            textSize = sp.toFloat()
            setTextColor(color)
            includeFontPadding = false
            typeface = Typeface.create(if (mono) "monospace" else "sans-serif", if (bold) Typeface.BOLD else Typeface.NORMAL)
            if (center) gravity = Gravity.CENTER
            setLineSpacing(3.dp.toFloat(), 1f)
        }
        addView(view, LayoutParams(if (weight > 0) 0 else MATCH_PARENT, WRAP_CONTENT, weight).apply { topMargin = top.dp })
        return view
    }

    private fun LinearLayout.action(id: Int, top: Int = 0, primary: Boolean = true,
                                    compact: Boolean = false, click: () -> Unit): Button {
        val b = Button(context).apply {
            isAllCaps = false
            textSize = if (compact) 13f else 16f
            minWidth = 48.dp
            minHeight = if (compact) 48.dp else 54.dp
            setText(id)
            setTextColor(if (primary) INK else MINT)
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setPadding(12.dp, 10.dp, 12.dp, 10.dp)
            background = RippleDrawable(ColorStateList.valueOf(0x28329988),
                shape(if (primary) MINT else Color.TRANSPARENT, 15), null)
            setOnClickListener { if (!busy) click() }
        }
        addView(b, LayoutParams(if (compact) WRAP_CONTENT else MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top.dp })
        return b
    }

    private fun LinearLayout.brand() {
        val row = block(horizontal = true)
        row.addView(ImageView(this@MainActivity).apply {
            setImageResource(R.drawable.mark)
            scaleX = 2.15f
            scaleY = 2.15f
        }, LayoutParams(32.dp, 32.dp).apply { marginEnd = 10.dp })
        row.label(getString(R.string.app_name), 20, bold = true, weight = 1f)
        row.action(R.string.language, primary = false, compact = true) {
            getSharedPreferences(PREFS, MODE_PRIVATE).edit().putString(LOCALE, if (ka) "en" else "ka").apply()
            recreate()
        }
    }

    private fun LinearLayout.art(height: Int) {
        addView(StackArt(this@MainActivity), LayoutParams(MATCH_PARENT, height.dp))
    }

    private fun render() {
        localCard = null
        freeStorage = null
        readings = null
        content.removeAllViews()
        content.brand()
        if (resources.getBoolean(R.bool.sealed_lab)) {
            val row = content.block(horizontal = true)
            row.action(R.string.trusted_devices, primary = false, compact = true, click = ::manageTrust)
                .layoutParams = LayoutParams(0, WRAP_CONTENT, 1f)
            alwaysButton = row.action(R.string.always_off, primary = false, compact = true, click = ::manageAlways).apply {
                layoutParams = LayoutParams(0, WRAP_CONTENT, 1f)
                filterTouchesWhenObscured = true
                accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            }
            refreshAlwaysButton()
        }
        when (screen) {
            Screen.INTRO -> intro()
            Screen.REPORT -> summary()
            Screen.SAMPLE -> sample()
        }
        localCard?.show(LocalRuntime.state)
        scroll.scrollTo(0, 0)
    }

    // Android 13+ uses the callback registered in onCreate. Older releases still call this method.
    @android.annotation.SuppressLint("GestureBackNavigation")
    @Deprecated("For API 26 through 32")
    override fun onBackPressed() = goBack()

    private fun goBack() {
        if (busy) return
        screen = when (screen) {
            Screen.INTRO -> { finish(); return }
            Screen.REPORT -> Screen.INTRO
            Screen.SAMPLE -> Screen.REPORT
        }
        render()
    }

    private fun LinearLayout.spacer(weight: Float) {
        addView(View(context), LayoutParams(MATCH_PARENT, 0, weight))
    }

    private fun intro() = with(content) {
        val h = resources.configuration.screenHeightDp
        if (localAvailable) {
            spacer(0.7f)
            if (h >= 560) art((h * 0.23f).roundToInt().coerceAtMost(220) - 48)
            localCard = RuntimeCard(block(14, card = true))
            action(R.string.start, 8, primary = false) { load(Screen.REPORT) }
            spacer(1f)
            return@with
        }
        spacer(0.7f)
        art((h * 0.34f).roundToInt().coerceIn(148, 294))
        label(getString(R.string.title), if (ka) 27 else 33, top = 9, bold = true, center = true)
        label(getString(R.string.intro), 16, GRAY, top = 16, center = true)
        spacer(1f)
        action(R.string.start, 30) { load(Screen.REPORT) }
        label(getString(R.string.offline), 13, GRAY, top = 16, center = true)
        spacer(0.4f)
    }

    private fun LinearLayout.metric(name: Int, value: String): TextView {
        val col = block(weight = 1f)
        col.label(getString(name), if (ka) 12 else 13, GRAY)
        return col.label(value, if (value.length > 12) 16 else 19, top = 5, bold = true)
    }

    private fun capacity(bytes: Long?) = bytes?.let { DeviceCheck.displayBytes(it, resources.configuration.locales[0]) }
        ?: getString(R.string.unknown)

    private fun summary() = with(content) {
        block(top = 16, horizontal = true).apply {
            label(getString(R.string.device_title), if (ka) 22 else 26, bold = true, weight = 1f)
            action(R.string.again, primary = false, compact = true) { load(Screen.REPORT) }
        }
        if (localAvailable) localCard = RuntimeCard(block(14, card = true))
        val details = block(18, card = true)
        details.label(getString(if (report.virtual) R.string.virtual else R.string.device), 14, MINT, bold = true)
        details.block(top = 17, horizontal = true).apply {
            metric(R.string.android, getString(R.string.android_release, report.release))
            metric(R.string.arch, report.architecture ?: getString(R.string.unknown))
        }
        details.block(top = 18, horizontal = true).apply {
            metric(R.string.ram, capacity(report.ram))
            freeStorage = metric(R.string.space, capacity(report.free))
        }
        details.label(getString(if (report.virtual) R.string.virtual_note else R.string.device_note), 13, GRAY, top = 17)
        readings = block(14, card = true).apply { diagnostics() }
        val demo = block(14, card = true)
        val saved = stage == Stage.APPLIED
        demo.label(getString(R.string.sample_title), 19, bold = true)
        val issue = error ?: if (!saved && !DeviceCheck.canRunSample(report.free)) R.string.low_space else null
        demo.label(getString(issue ?: if (saved) R.string.sample_saved else R.string.sample_sub),
            14, if (issue != null) ALERT else if (saved) MINT else GRAY, top = 8)
        if (issue == null) {
            demo.action(when (stage) {
                Stage.APPLIED -> R.string.result
                Stage.PREPARED -> R.string.continue_sample
                else -> R.string.preview
            }, 17, primary = !localAvailable) { load(Screen.SAMPLE, Action.PREPARE) }
        }
        if (localAvailable) return@with
        val agent = getString(when (DeviceCheck.agentStatus) {
            AgentStatus.UNTESTED -> R.string.unchecked
        })
        val lab = report.lab
        if (lab == null) {
            val runtime = block(top = 25)
            runtime.label(getString(R.string.runtime), 15, bold = true, center = true)
            runtime.label(agent, 14, GRAY, top = 5, center = true)
        } else {
            val card = block(14, card = true)
            card.label(getString(R.string.lab_title), 16, bold = true)
            card.labRow(R.string.lab_linux, lab.linux)
            card.labRow(R.string.lab_git, lab.git)
            card.labRow(R.string.lab_docker, lab.docker, R.string.lab_docker_passed)
            card.labRow(R.string.lab_codex, lab.codex)
            card.label(getString(R.string.lab_agent, agent), 14, GRAY, top = 14)
        }
    }

    private fun LinearLayout.diagnostics() {
        val current = report
        val target = current.target
        val unknown = getString(R.string.unknown)
        label(getString(R.string.check_linux), 17, bold = true)
        label(getString(R.string.check_platform, target.sdk, capacity(target.pageBytes.takeIf { it > 0 }), current.cores),
            14, GRAY, top = 8)
        label(getString(R.string.check_ram, capacity(current.available)), 14, GRAY, top = 4)
        val blocker = when (target.blocker()) {
            RuntimeBlock.BUILD -> R.string.check_build
            RuntimeBlock.SDK -> R.string.check_sdk
            RuntimeBlock.ABI -> R.string.check_abi
            RuntimeBlock.PAGES -> R.string.check_pages
            RuntimeBlock.FILES -> R.string.check_files
            null -> null
        }
        if (blocker != null) label(getString(blocker), 14, ALERT, top = 8)
        else if (!LocalRuntime.state.serviceActive) {
            val limits = current.limits
            if (limits == null) label(getString(R.string.check_low), 14, ALERT, top = 8)
            else label(getString(R.string.check_profile, limits.ramMiB, limits.cores), 14, MINT, top = 8)
        }
        label(getString(if (current.notifications) R.string.check_notify_ok else R.string.check_notify),
            13, GRAY, top = 6)
        label(getString(R.string.check_power), 16, bold = true, top = 18)
        val charge = getString(when (current.charging) {
            true -> R.string.check_charging
            false -> R.string.check_unplugged
            null -> R.string.unknown
        })
        val temperature = current.batteryTenths?.let { getString(R.string.check_temperature, it / 10.0) } ?: unknown
        label("$charge · $temperature", 14, GRAY, top = 6)
        val heat = current.thermal?.let { resources.getStringArray(R.array.thermal_levels).getOrNull(it) }
        label(getString(R.string.check_heat, heat ?: unknown), 14,
            if ((current.thermal ?: 0) >= 3) ALERT else GRAY, top = 4)
        if (current.terminalStorage != null || current.projectStorage != null) {
            label(getString(R.string.check_storage), 16, bold = true, top = 18)
            fun disk(name: Int, plan: StoragePlan?) {
                if (plan == null) return
                label(getString(R.string.check_disk, getString(name), capacity(plan.needed),
                    capacity(plan.fresh), capacity(plan.replacement)), 14,
                    if (current.free != null && current.free < plan.needed) ALERT else GRAY, top = 8)
            }
            disk(R.string.check_shell, current.terminalStorage)
            disk(R.string.check_project, current.projectStorage)
        }
        label(getString(R.string.check_bench), 16, bold = true, top = 18)
        val benchmark = LocalRuntime.latestBenchmark?.takeIf { it.virtual == current.virtual }
        if (benchmark == null) label(getString(R.string.check_wait), 14, GRAY, top = 6)
        else {
            val sample = benchmark.sample
            val time = java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                java.text.DateFormat.MEDIUM, resources.configuration.locales[0]).format(java.util.Date(benchmark.measuredAt))
            label(getString(R.string.check_result, getString(if (benchmark.virtual) R.string.virtual else R.string.device),
                time, benchmark.bootMs, sample.ptyMs, sample.gitMs, sample.computeMs,
                sample.memoryKiB / 1024, benchmark.limits.ramMiB, sample.cores), 14, MINT, top = 8)
        }
        label(getString(R.string.check_short), 13, GRAY, top = 8)
    }

    private fun LinearLayout.labRow(name: Int, status: LabStatus, passed: Int = R.string.lab_passed) {
        val (result, color) = when (status) {
            LabStatus.PASSED -> passed to MINT
            LabStatus.FAILED -> R.string.lab_failed to ALERT
            LabStatus.UNTESTED -> R.string.unchecked to GRAY
            LabStatus.SERVER -> R.string.lab_server to MINT
            LabStatus.CLI_ONLY -> R.string.lab_cli_only to WHITE
        }
        statusRow(name, result, color)
    }

    private fun LinearLayout.statusRow(name: Int, result: Int, color: Int) {
        val row = block(top = 10, horizontal = true)
        row.label(getString(name), 14, GRAY, weight = 1f)
        row.label(getString(result), 14, color, weight = 1.6f, bold = true).gravity = Gravity.END
    }

    private fun showTrust(builder: AlertDialog.Builder): AlertDialog {
        trustDialog?.dismiss()
        val dialog = builder.setNegativeButton(android.R.string.cancel, null).create()
        trustDialog = dialog
        dialog.setOnDismissListener { if (trustDialog === dialog) trustDialog = null }
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.show()
        return dialog
    }

    private fun refreshAlwaysButton() {
        alwaysButton?.apply {
            val label = getString(if (AlwaysOn.enabled(applicationContext)) R.string.always_on else R.string.always_off)
            if (text != label) text = label
        }
    }

    private fun manageAlways() {
        if (AlwaysOn.enabled(applicationContext)) return confirmAlways(false)
        val button = alwaysButton ?: return
        button.isEnabled = false
        worker.execute {
            val trusted = runCatching { TrustedDevices.list().isNotEmpty() }.getOrNull()
            runOnUiThread {
                button.isEnabled = true
                if (isDestroyed || isFinishing || !button.isShown || !hasWindowFocus()) return@runOnUiThread
                val state = LocalRuntime.state
                val message = when {
                    trusted == null -> R.string.trust_failed
                    !trusted -> R.string.always_need_trust
                    changingClaude || state.serviceActive &&
                        (!state.terminal || state.phase != LocalPhase.READY || state.webEnabled) -> R.string.always_wait
                    else -> return@runOnUiThread confirmAlways(true)
                }
                showTrust(AlertDialog.Builder(this).setTitle(R.string.always_enable).setMessage(message))
            }
        }
    }

    private fun confirmAlways(enable: Boolean) {
        val action = if (enable) R.string.always_enable else R.string.always_disable
        val dialog = showTrust(AlertDialog.Builder(this)
            .setTitle(action)
            .setMessage(if (enable) R.string.always_warning else R.string.always_leave_running)
            .setPositiveButton(action) { current, _ ->
                if (current !== trustDialog || trustDialog?.isShowing != true) return@setPositiveButton
                changeAlways(enable)
            })
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private fun changeAlways(enable: Boolean) {
        alwaysButton?.isEnabled = false
        LocalRuntime.configureAlwaysOn(applicationContext, enable) { success ->
            if (!success) android.widget.Toast.makeText(applicationContext,
                R.string.always_failed, android.widget.Toast.LENGTH_LONG).show()
            if (!isDestroyed && !isFinishing) {
                alwaysButton?.isEnabled = true
                refreshAlwaysButton()
                if (success && enable && hasWindowFocus()) requestNotification()
            }
        }
    }

    private fun manageTrust() {
        val body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(24.dp, 12.dp, 24.dp, 8.dp)
        }
        val description = body.label(getString(R.string.trust_loading), 15)
        val dialog = showTrust(AlertDialog.Builder(this)
            .setTitle(R.string.trusted_devices)
            .setView(ScrollView(this).apply { addView(body) })
            .setNeutralButton(R.string.again) { _, _ -> manageTrust() })
        worker.execute {
            val ids = runCatching { TrustedDevices.list() }.getOrNull()
            runOnUiThread {
                if (dialog !== trustDialog || !dialog.isShowing) return@runOnUiThread
                val request = LocalRuntime.trustRequest
                description.setText(when {
                    ids == null -> R.string.trust_failed
                    ids.size >= TrustedDevices.LIMIT -> R.string.trust_full
                    request != null -> R.string.trust_requested
                    ids.isEmpty() -> R.string.trust_empty
                    else -> R.string.trust_saved
                })
                if (ids == null) return@runOnUiThread
                if (request != null && ids.size < TrustedDevices.LIMIT) {
                    body.action(R.string.trust_review, 12) { confirmTrust(request.fingerprint, request) }
                        .text = getString(R.string.trust_review, request.fingerprint)
                }
                ids.forEach { id ->
                    body.action(R.string.trust_revoke_device, 6, primary = false) {
                        confirmTrust(id, null)
                    }.apply {
                        text = getString(R.string.trust_revoke_device, id)
                        setTextColor(ALERT)
                    }
                }
            }
        }
    }

    private fun confirmTrust(id: String, request: SealedTerminal.TrustRequest?) {
        val approve = request != null
        val action = if (approve) R.string.trust_approve else R.string.trust_revoke
        val message = if (approve) R.string.trust_compare else R.string.trust_remove
        val dialog = showTrust(AlertDialog.Builder(this)
            .setTitle(action)
            .setMessage(getString(message, id))
            .setPositiveButton(action) { current, _ ->
                if (current !== trustDialog || trustDialog?.isShowing != true) return@setPositiveButton
                val done: (Boolean) -> Unit = { success ->
                    if (!approve && !isDestroyed && !isFinishing) refreshAlwaysButton()
                    val notice = when {
                        !success -> R.string.trust_failed
                        approve -> R.string.trust_added
                        else -> R.string.trust_removed
                    }
                    android.widget.Toast.makeText(applicationContext, notice, android.widget.Toast.LENGTH_LONG).show()
                }
                if (request != null) LocalRuntime.approveTrust(request, done)
                else LocalRuntime.revokeTrust(applicationContext, id, done)
            })
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
    }

    private val LoginProfile.agentName get() = if (this == LoginProfile.STUDIO_CODEX) "Codex" else "Claude"

    internal fun confirmClaude(status: ClaudeStatus, profile: LoginProfile = LoginProfile.SHELL,
                              change: (Boolean) -> Unit): AlertDialog {
        val enable = status == ClaudeStatus.OFF
        val shell = profile == LoginProfile.SHELL
        val title = if (shell) getString(if (enable) R.string.claude_enable_title else R.string.claude_delete_title)
            else getString(if (enable) R.string.studio_login_enable else R.string.studio_login_delete, profile.agentName)
        val message = if (shell) {
            if (enable) R.string.claude_warning else R.string.claude_forget
        } else if (enable) R.string.studio_login_warning else R.string.studio_login_forget
        val dialog = AlertDialog.Builder(this)
            .setTitle(title)
            .setMessage(message)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (enable) R.string.claude_enable else R.string.claude_delete) { current, _ ->
                if (current === claudeDialog && claudeDialog?.isShowing == true && !changingClaude &&
                    !LocalRuntime.state.serviceActive) change(enable)
            }.create()
        claudeDialog = dialog
        dialog.setOnDismissListener { if (claudeDialog === dialog) claudeDialog = null }
        dialog.show()
        dialog.getButton(AlertDialog.BUTTON_POSITIVE).filterTouchesWhenObscured = true
        return dialog
    }

    private inner class LoginSetting(body: LinearLayout, private val profile: LoginProfile) {
        private val shell = profile == LoginProfile.SHELL
        private val checking = if (shell) R.string.claude_pending else R.string.studio_login_pending
        private var status: ClaudeStatus? = null
        private val button = body.action(checking, primary = false, compact = true) {
            if (!changingClaude && !LocalRuntime.state.serviceActive && claudeDialog == null) {
                status?.let { confirmClaude(it, profile, ::refresh) }
            }
        }

        init {
            button.layoutParams.width = MATCH_PARENT
            button.accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
            refresh()
        }

        private fun refresh(enable: Boolean? = null) {
            if (enable != null) changingClaude = true
            button.isEnabled = false
            button.setText(checking)
            val app = applicationContext
            worker.execute {
                val success = enable == null || ClaudeVault.configure(app, enable, profile)
                val result = ClaudeVault.status(app, profile)
                runOnUiThread {
                    if (enable != null) changingClaude = false
                    if (isDestroyed || isFinishing || button.parent == null) return@runOnUiThread
                    status = result
                    val label = when (result) {
                        ClaudeStatus.OFF -> if (shell) R.string.claude_off else R.string.studio_login_off
                        ClaudeStatus.EMPTY -> if (shell) R.string.claude_empty else R.string.studio_login_empty
                        ClaudeStatus.SAVED -> if (shell) R.string.claude_saved else R.string.studio_login_saved
                        ClaudeStatus.ERROR -> if (shell) R.string.claude_error else R.string.studio_login_error
                    }
                    button.text = if (shell) getString(label) else getString(label, profile.agentName)
                    button.setTextColor(if (result == ClaudeStatus.ERROR) ALERT else MINT)
                    button.isEnabled = true
                    if (!success) android.widget.Toast.makeText(this@MainActivity,
                        if (shell) R.string.claude_failed else R.string.studio_login_failed,
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    internal inner class RemoteSetup(private val connect: (String, String) -> Unit) {
        private fun field(hintId: Int, type: Int) = EditText(this@MainActivity).apply {
            setHint(hintId)
            setSingleLine()
            inputType = type
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }

        val address = field(R.string.web_remote_address, InputType.TYPE_CLASS_TEXT or
            InputType.TYPE_TEXT_VARIATION_URI or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS)
        val code = field(R.string.web_remote_code, InputType.TYPE_CLASS_NUMBER or
            InputType.TYPE_NUMBER_VARIATION_PASSWORD)
        val dialog: AlertDialog

        init {
            val fields = LinearLayout(this@MainActivity).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(22.dp, 12.dp, 22.dp, 8.dp)
                label(getString(R.string.web_remote_warning), 15, ALERT)
                addView(address, LayoutParams(MATCH_PARENT, WRAP_CONTENT).apply { topMargin = 12.dp })
                addView(code, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
            }
            dialog = AlertDialog.Builder(this@MainActivity)
                .setTitle(R.string.web_remote)
                .setView(ScrollView(this@MainActivity).apply { addView(fields) })
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.web_remote_connect, null)
                .create()
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.setOnDismissListener {
                address.text.clear()
                code.text.clear()
                if (remoteDialog === dialog) remoteDialog = null
            }
        }

        fun show() {
            remoteDialog = dialog
            dialog.show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val origin = address.text.toString().trim()
                val enrollment = code.text.toString()
                when {
                    !RemoteTerminal.validOrigin(origin) -> {
                        address.requestFocus()
                        address.error = getString(R.string.web_remote_bad_address)
                    }
                    !enrollment.matches(Regex("[0-9]{12}")) -> {
                        code.requestFocus()
                        code.error = getString(R.string.web_remote_bad_code)
                    }
                    else -> {
                        dialog.dismiss()
                        connect(origin, enrollment)
                    }
                }
            }
        }
    }

    private inner class RuntimeCard(card: LinearLayout) {
        private val title: TextView
        private val progress = ProgressBar(this@MainActivity, null, android.R.attr.progressBarStyleHorizontal)
        private val body: LinearLayout
        private var phase: LocalPhase? = null
        private var webEnabled = false
        private var alwaysOn = false
        private var waitingNetwork = false
        private var browser = BrowserStatus.OFF
        private var remoteOrigin: String? = null
        private var sealedAddress: String? = null
        private var currentAgent: AgentState? = null
        private var projectBusy = false
        private var agentBody: LinearLayout? = null
        private var wasInstalled = false
        private var percent = -1
        private var installTitle = R.string.local_installing

        init {
            card.label(getString(if (BuildConfig.PHONE_PILOT) R.string.phone_pilot else R.string.local_offline), 13, MINT, bold = true)
            title = card.label("", if (ka) 21 else 24, top = 8, bold = true)
            card.addView(progress, LayoutParams(MATCH_PARENT, 12.dp).apply { topMargin = 12.dp })
            body = card.block()
        }

        private fun showAddress(address: String) {
            body.label(getString(R.string.web_sealed_address), 13, GRAY, top = 12)
            body.label(address.substringBefore('#'), 15, MINT, top = 4, mono = true)
        }

        private fun showSealed(address: String) {
            val hint = when (browser) {
                BrowserStatus.STARTING -> R.string.web_sealed_starting
                BrowserStatus.PAIR -> if (resources.getBoolean(R.bool.hosted_relay))
                    R.string.web_hosted_pair else R.string.web_sealed_pair
                BrowserStatus.CONNECTED -> R.string.web_sealed_connected
                BrowserStatus.RECONNECT -> R.string.web_sealed_reconnect
                BrowserStatus.FAILED -> R.string.web_failed
                BrowserStatus.EXPIRED -> R.string.web_expired
                BrowserStatus.OFF -> return
            }
            body.label(getString(hint), 14, WHITE, top = 10)
            if (browser == BrowserStatus.PAIR) {
                LocalRuntime.sealedPairingUrl?.let { url ->
                    val qr = ImageView(this@MainActivity).apply {
                        isSaveEnabled = false
                        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                        if (Build.VERSION.SDK_INT >= 30) importantForContentCapture = View.IMPORTANT_FOR_CONTENT_CAPTURE_NO
                        contentDescription = getString(R.string.web_sealed_qr)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        setImageBitmap(QrPairing.bitmap(url))
                    }
                    body.addView(qr, LayoutParams(MATCH_PARENT, 224.dp).apply { topMargin = 12.dp })
                }
            }
            showAddress(address)
            if (browser == BrowserStatus.PAIR) {
                body.label(getString(R.string.web_sealed_desktop), 14, GRAY, top = 8)
            }
        }

        private fun showBrowser() {
            if (alwaysOn) {
                val hint = when {
                    waitingNetwork -> R.string.always_offline
                    browser == BrowserStatus.CONNECTED -> R.string.web_sealed_connected
                    browser == BrowserStatus.PAIR || browser == BrowserStatus.RECONNECT -> R.string.always_waiting
                    else -> R.string.web_sealed_starting
                }
                body.label(getString(hint), 14, WHITE, top = 10)
                sealedAddress?.let { showAddress(it) }
                return
            }
            sealedAddress?.let { return showSealed(it) }
            val remote = remoteOrigin != null
            val hint = when (browser) {
                BrowserStatus.OFF -> if (webEnabled) R.string.web_active else return
                BrowserStatus.STARTING -> if (remote) R.string.web_remote_starting else R.string.web_starting
                BrowserStatus.PAIR -> if (remote) R.string.web_remote_pair else R.string.web_pair
                BrowserStatus.CONNECTED -> if (remote) R.string.web_remote_connected else R.string.web_connected
                BrowserStatus.RECONNECT -> if (remote) R.string.web_remote_reconnect else R.string.web_reconnect
                BrowserStatus.FAILED -> R.string.web_failed
                BrowserStatus.EXPIRED -> R.string.web_expired
            }
            body.label(getString(hint), 14, WHITE, top = 10)
            remoteOrigin?.let { body.label(it, 16, MINT, top = 6) }
            if (browser == BrowserStatus.PAIR) {
                if (!remote) body.label("http://" + TerminalHttp.HOST, 16, MINT, top = 6)
                LocalRuntime.pairingCode?.let { pin ->
                    body.label(pin, 24, WHITE, top = 4, bold = true).apply {
                        typeface = Typeface.MONOSPACE
                        isSaveEnabled = false
                        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                    }
                }
                if (remote) return
                body.action(R.string.web_open, 8, primary = false) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("http://" + TerminalHttp.HOST)))
                    } catch (_: ActivityNotFoundException) {
                        android.widget.Toast.makeText(this@MainActivity,
                            R.string.web_no_browser, android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }

        fun show(state: LocalState) {
            val installing = state.phase == LocalPhase.INSTALLING
            if (installing && (phase != state.phase || percent != state.percent)) {
                if (phase != state.phase) {
                    installTitle = if (installed) R.string.local_verifying
                        else R.string.local_installing
                }
                percent = state.percent
                progress.isIndeterminate = false
                progress.progress = state.percent.coerceIn(0, 100)
                title.text = getString(installTitle, progress.progress)
            }
            // Keep the same Stop button and scroll position throughout the installation.
            if (phase == state.phase && wasInstalled == installed && phase != LocalPhase.FAILED && currentAgent == state.agent &&
                projectBusy == state.project.busy && webEnabled == state.webEnabled && browser == state.browser &&
                remoteOrigin == state.remoteOrigin && sealedAddress == state.sealedAddress &&
                alwaysOn == state.alwaysOn && waitingNetwork == state.waitingNetwork) return
            alwaysOn = state.alwaysOn
            waitingNetwork = state.waitingNetwork
            sealedAddress = state.sealedAddress
            remoteOrigin = state.remoteOrigin
            browser = state.browser
            webEnabled = state.webEnabled
            projectBusy = state.project.busy
            currentAgent = state.agent
            wasInstalled = installed
            if (!state.terminal && phase == LocalPhase.READY && state.phase == LocalPhase.READY) {
                agentBody?.apply {
                    removeAllViews()
                    showAgent(state.agent)
                }
                return
            }
            phase = state.phase
            agentBody = null
            body.removeAllViews()
            val failed = phase == LocalPhase.FAILED || phase == LocalPhase.NO_SPACE
            val idle = phase == LocalPhase.IDLE || phase == LocalPhase.STOPPED
            val stopping = phase == LocalPhase.STOPPING
            title.setTextColor(if (failed) ALERT else WHITE)
            title.accessibilityLiveRegion = if (installing) View.ACCESSIBILITY_LIVE_REGION_NONE
                else View.ACCESSIBILITY_LIVE_REGION_POLITE
            // The live check rows convey boot progress without a continuous render loop.
            progress.visibility = if (installing) View.VISIBLE else View.GONE

            when (state.phase) {
                LocalPhase.IDLE -> title.setText(R.string.local_title)
                LocalPhase.INSTALLING -> Unit
                LocalPhase.BOOTING -> title.setText(R.string.local_booting)
                LocalPhase.GIT -> title.setText(R.string.local_git)
                LocalPhase.DOCKER -> title.setText(R.string.local_docker)
                LocalPhase.CODEX -> title.setText(R.string.local_codex)
                LocalPhase.READY -> title.setText(if (state.terminal) R.string.shell_ready else R.string.local_ready)
                LocalPhase.STOPPING -> title.setText(R.string.local_stopping)
                LocalPhase.STOPPED -> title.setText(R.string.local_stopped)
                LocalPhase.FAILED -> title.setText(R.string.local_failed)
                LocalPhase.NO_SPACE -> title.setText(R.string.local_no_space)
            }
            if (idle || (failed && !state.terminal)) {
                body.label(getString(R.string.shell_details), 14, GRAY, top = 12)
                body.action(R.string.shell_start, 12) { startMode(true) }
                body.action(R.string.setup_guide, 6, primary = false, compact = true) { setupGuide() }
                LoginProfile.entries.forEach { LoginSetting(body, it) }
            }
            when {
                idle -> {
                    body.label(getString(R.string.local_summary), 15, GRAY, top = 12)
                    if (!installed) body.label(getString(R.string.local_storage), 14, WHITE, top = 12)
                    body.action(if (installed) R.string.local_start else R.string.local_install, 18, click = ::startLinux)
                }
                failed -> {
                    val reason = if (phase == LocalPhase.NO_SPACE) {
                        getString(when {
                            state.terminal -> R.string.shell_storage
                            installed -> R.string.local_reclaim
                            else -> R.string.local_storage
                        })
                    } else if (state.detail == "memory") getString(R.string.check_low)
                    else if (state.detail == "payload") getString(R.string.check_files)
                    else state.detail.take(160).replace(Regex("[\\p{C}\\s]+"), " ").trim()
                    if (reason.isNotEmpty()) body.label(reason, 14, GRAY, top = 12)
                    body.action(R.string.local_retry, 18) { startMode(state.terminal) }
                    if (state.terminal) {
                        LoginProfile.entries.forEach { LoginSetting(body, it) }
                        body.action(R.string.local_start, 10, primary = false, click = ::startLinux)
                    }
                }
                state.terminal && !stopping -> {
                    if (phase == LocalPhase.READY) {
                        if (alwaysOn) {
                            body.action(R.string.web_disable, 10) { changeAlways(false) }
                        } else if (!webEnabled) {
                            body.action(R.string.shell_open, 14) {
                                startActivity(Intent(this@MainActivity, TerminalActivity::class.java))
                            }
                            body.action(R.string.setup_guide, 6, primary = false, compact = true) { setupGuide() }
                            body.action(R.string.web_enable, 10, primary = false) {
                                LocalRuntime.startBrowser(applicationContext)
                            }
                            if (!BuildConfig.PHONE_PILOT) {
                                body.action(R.string.web_sealed, 8, primary = false) {
                                    if (resources.getBoolean(R.bool.sealed_lab) || resources.getBoolean(R.bool.hosted_relay)) {
                                        LocalRuntime.startSealed(applicationContext)
                                    } else {
                                        AlertDialog.Builder(this@MainActivity).setTitle(R.string.web_sealed)
                                            .setMessage(R.string.sealed_lab_required)
                                            .setPositiveButton(android.R.string.ok, null).show()
                                    }
                                }
                                body.action(R.string.web_remote, 8, primary = false) {
                                    RemoteSetup { origin, enrollment ->
                                        LocalRuntime.startRemote(applicationContext, origin, enrollment)
                                    }.show()
                                }
                                body.action(R.string.web_legacy, 8, primary = false) {
                                    LocalRuntime.setWebEnabled(applicationContext, true)
                                }
                            }
                        } else {
                            body.action(R.string.web_disable, 10) {
                                LocalRuntime.setWebEnabled(applicationContext, false)
                            }
                        }
                        showBrowser()
                    }
                    body.label(getString(R.string.shell_details), 14, GRAY, top = 12)
                    body.action(R.string.local_stop, 10, primary = false) { LocalRuntime.stop(applicationContext) }
                }
                !stopping -> {
                    if (!installing) checks(state.phase)
                    if (phase == LocalPhase.READY) agentBody = body.block().apply { showAgent(state.agent) }
                    else body.label(getString(R.string.local_no_job), 14, GRAY, top = 14)
                    body.action(R.string.local_stop, 10, primary = phase != LocalPhase.READY) { LocalRuntime.stop(applicationContext) }
                }
            }
            if (!failed && !alwaysOn && remoteOrigin == null && sealedAddress == null) {
                body.label(getString(R.string.local_caution), 13, GRAY, top = 14)
            }
        }

        private fun checks(current: LocalPhase) {
            val active = listOf(LocalPhase.BOOTING, LocalPhase.GIT, LocalPhase.DOCKER,
                LocalPhase.CODEX, LocalPhase.READY).indexOf(current)
            fun check(index: Int, name: Int, passed: Int) {
                when {
                    index < active -> body.statusRow(name, passed, MINT)
                    index == active -> body.statusRow(name, R.string.local_checking, WHITE)
                    else -> body.statusRow(name, R.string.local_waiting, GRAY)
                }
            }
            check(0, R.string.lab_linux, R.string.local_running)
            check(1, R.string.lab_git, R.string.lab_passed)
            check(2, R.string.lab_docker, R.string.local_container)
            if (current != LocalPhase.READY) check(3, R.string.lab_codex, R.string.local_signed_out)
        }

        private fun LinearLayout.showAgent(agent: AgentState) {
            val signedIn = agent.allows("LOGOUT") || agent.status in setOf(AgentPhase.RUNNING, AgentPhase.LOGOUT)
            statusRow(R.string.lab_codex, if (signedIn) R.string.agent_signed_in else R.string.local_signed_out,
                if (signedIn) MINT else GRAY)
            val net = when (agent.status) {
                AgentPhase.CHECKING -> R.string.local_checking
                AgentPhase.OFFLINE -> R.string.agent_offline
                else -> R.string.agent_online
            }
            statusRow(R.string.agent_network, net, if (net == R.string.agent_online) MINT else GRAY)
            if (agent.canBrowse) {
                action(if (projectBusy) R.string.project_live else R.string.project_github, 16) {
                    startActivity(Intent(this@MainActivity, ProjectsActivity::class.java))
                }
            }
            if (projectBusy) return
            if (agent.commit.isNotEmpty()) label("shipping.py  ·  " + agent.commit.take(10), 13, GRAY, top = 14, mono = true)
            if (agent.fixed) {
                label(getString(if (agent.status == AgentPhase.SAVED) R.string.agent_saved else R.string.agent_file),
                    14, MINT, top = 9, bold = true)
                label("total > 10000  →  total >= 10000", 13, WHITE, top = 6, mono = true)
            }
            val message = when (agent.status) {
                AgentPhase.LOGIN -> R.string.agent_wait
                AgentPhase.CODE -> R.string.agent_code
                AgentPhase.LOGIN_ERROR -> R.string.agent_login_error
                AgentPhase.RUNNING -> R.string.agent_running
                AgentPhase.TASK_ERROR -> R.string.agent_task_error
                AgentPhase.RESULT_ERROR -> R.string.agent_result_error
                AgentPhase.LOGOUT, AgentPhase.CANCELLING -> R.string.agent_logging_out
                else -> null
            }
            if (message != null) label(getString(message), 14, WHITE, top = 14)
            agent.code?.let {
                label(it, 25, MINT, top = 13, mono = true, center = true, bold = true).apply {
                    isSaveEnabled = false
                    importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO
                }
                action(R.string.agent_open, 12) {
                    try {
                        startActivity(Intent(Intent.ACTION_VIEW, Uri.parse("https://auth.openai.com/codex/device")))
                    } catch (_: ActivityNotFoundException) {
                        android.widget.Toast.makeText(this@MainActivity, R.string.agent_code,
                            android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
            if (agent.allows("RUN")) label(getString(R.string.agent_task), 14, WHITE, top = 12)
            fun button(command: String, id: Int, primary: Boolean = true) {
                if (agent.allows(command)) action(id, 10, primary) { LocalRuntime.send(command) }
            }
            button("LOGIN", R.string.agent_login)
            button("CANCEL", R.string.agent_cancel, false)
            button("PROBE", R.string.agent_probe, agent.status == AgentPhase.OFFLINE)
            button("RUN", R.string.agent_run)
            button("LOGOUT", R.string.agent_logout, false)
        }
    }

    private fun sample() = with(content) {
        val saved = stage == Stage.APPLIED
        label(getString(if (saved) R.string.done else R.string.sample_title), 25, top = 25, bold = true)
        label(getString(R.string.problem), 16, GRAY, top = 12)
        val preview = block(22, card = true)
        preview.label("shipping.py", 14, WHITE, mono = true)
        preview.label(getString(R.string.original), 13, GRAY, top = 22)
        preview.label("−  total > 10000", 17, ALERT, top = 6, mono = true)
        preview.label(getString(if (saved) R.string.changed else R.string.suggested), 13, GRAY, top = 20)
        preview.label("+  total >= 10000", 17, MINT, top = 6, mono = true)
        label(getString(if (saved) R.string.done_note else R.string.pending_note), 14, GRAY, top = 19)
        if (!saved) action(R.string.patch, top = 24) { load(Screen.SAMPLE, Action.PATCH) }
        action(R.string.back, if (saved) 24 else 6, primary = saved) { goBack() }
    }
}
