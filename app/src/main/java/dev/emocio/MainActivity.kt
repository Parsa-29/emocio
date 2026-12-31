package dev.emocio

import android.Manifest
import android.app.Activity
import android.app.AlertDialog
import android.content.ActivityNotFoundException
import android.content.Intent
import android.net.Uri
import android.provider.Settings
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
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.ScrollView
import android.widget.Toast
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val PREFS = "ui"
private const val LOCALE = "locale"
private const val NOTIFICATION_REQUEST = 1
private val ACCENT = EmocioStyle.accent
private val INK = EmocioStyle.ink
private val WHITE = EmocioStyle.white
private val GRAY = EmocioStyle.muted
private val EDGE = EmocioStyle.edge
private val CARD = EmocioStyle.surface
private val ALERT = Color.rgb(255, 183, 143)

private enum class Screen { INTRO, MANAGE, REPORT, SAMPLE, HISTORY }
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
    private var heatNotice: TextView? = null
    private var localAvailable = false
    private val runtimeInstaller = BuildConfig.RUNTIME_BASE.isNotEmpty()
    private var openWhenReady = false
    private var reportOrigin = Screen.INTRO
    private var overlay: AlertDialog? = null
    private var installed = false
    private var pendingSetup: RestartSetup? = null
    private var lastPhase: LocalPhase? = null
    private var localCard: RuntimeCard? = null
    private var history: PerformanceHistory? = null
    private var rangeMinutes = 60

    private fun powerChanged(row: Reading) {
        localCard?.bindPower(row)
        history?.update(row)
    }
    internal var registration: Registration? = null
        private set
    private var registering = false
    private var registrationGeneration = 0
    private var remoteDialog: AlertDialog? = null
    private var claudeDialog: AlertDialog? = null
    private var alwaysButton: Button? = null
    internal var trustDialog: AlertDialog? = null
        private set
    private var screen = Screen.INTRO
    private var stage = Stage.EMPTY
    private var foreground = false
    private var checkedRecovery = false
    private fun checkRecovery() {
        if (!foreground || checkedRecovery || busy || !localAvailable || error != null) return
        checkedRecovery = true
        LocalRuntime.recoverInterrupted(applicationContext)
    }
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
        if (savedInstanceState?.getBoolean("reportFromControls") == true) reportOrigin = Screen.MANAGE
        openWhenReady = savedInstanceState?.getBoolean("openWhenReady") == true
        rangeMinutes = savedInstanceState?.getInt("rangeMinutes", 60) ?: 60
        val last = savedInstanceState?.getString("screen")
        load(last?.let { Screen.valueOf(it) })
    }

    override fun onStart() {
        super.onStart()
        foreground = true
        checkRecovery()
        ThermalGuard.observe(::showProtection)
        showProtection(ThermalGuard.level)
        PerformanceMonitor.watch(application, ::powerChanged)
        LocalRuntime.observe(::showRuntime)
        showRuntime(LocalRuntime.state)
        if (localAvailable) refreshStorage()
        AppUpdates.offerIfDue(this) { track(it) }
    }

    override fun onStop() {
        foreground = false
        registrationGeneration++
        registration?.dialog?.dismiss()
        overlay?.dismiss()
        trustDialog?.dismiss()
        claudeDialog?.dismiss()
        remoteDialog?.dismiss()
        if (!isChangingConfigurations) openWhenReady = false
        ThermalGuard.detach(::showProtection)
        PerformanceMonitor.unwatch(::powerChanged)
        LocalRuntime.detach(::showRuntime)
        super.onStop()
    }

    internal fun showRuntime(state: LocalState) {
        if (state.serviceActive) {
            registration?.dialog?.dismiss()
            claudeDialog?.dismiss()
        }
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
        if ((!runtimeInstaller && state.phase == LocalPhase.BOOTING) || state.phase == LocalPhase.READY) installed = true
        if (state.phase == LocalPhase.READY || state.phase == LocalPhase.STOPPED) pendingSetup = null
        if (localAvailable && state.phase.refreshStorageAfter(lastPhase)) refreshStorage()
        if (screen == Screen.MANAGE && state.phase == LocalPhase.STOPPED && localAvailable) {
            screen = Screen.INTRO
            render()
        }
        lastPhase = state.phase
        localCard?.show(state)
        if (openWhenReady && (state.phase == LocalPhase.READY || !state.serviceActive)) {
            openWhenReady = false
            if (state.phase == LocalPhase.READY && state.terminal && !state.webEnabled &&
                !state.alwaysOn && !isFinishing && !isDestroyed) {
                startActivity(Intent(this, TerminalActivity::class.java))
            }
        }
    }

    // Recheck the space used by the guest without rebuilding the screen or interrupting Stop.
    private fun refreshStorage() {
        val app = applicationContext
        worker.execute {
            val snapshot = DeviceReport.read(app)
            val hasMarker = LocalRuntime.installed(app)
            runOnUiThread {
                if (isDestroyed || isFinishing) return@runOnUiThread
                report = snapshot
                freeStorage?.text = capacity(snapshot.free)
                localCard?.refreshMetrics()
                readings?.apply { removeAllViews(); diagnostics() }
                val newInstall = !installed && hasMarker
                if (newInstall) installed = true
                if (newInstall || (!installed && BuildConfig.SELF_SERVICE)) localCard?.show(LocalRuntime.state)
            }
        }
    }

    private fun track(dialog: AlertDialog): AlertDialog {
        overlay?.dismiss()
        overlay = dialog
        dialog.setOnDismissListener { if (overlay === dialog) overlay = null }
        return dialog
    }

    internal fun setupGuide(): AlertDialog {
        val context = this
        val steps = listOf(R.string.setup_linux, R.string.setup_project, R.string.setup_agent)
        fun ready() = LocalRuntime.state.let {
            it.phase == LocalPhase.READY && it.terminal && !it.webEnabled && !it.alwaysOn
        }
        var index = 0
        var action = R.string.setup_next
        val box = AlertDialog.Builder(context).setTitle(R.string.home_guide)
            .setMessage("").setNegativeButton(android.R.string.cancel, null)
            .setNeutralButton(R.string.setup_previous, null)
            .setPositiveButton(R.string.setup_next, null).show()
        fun page() {
            val copy = when {
                index > 0 -> getString(steps[index])
                ready() -> getString(R.string.home_guide_ready)
                LocalRuntime.state.serviceActive -> getString(R.string.home_guide_busy)
                installed -> getString(R.string.home_guide_installed)
                else -> getString(steps[index], capacity(report.free), capacity(report.terminalStorage?.needed))
            }
            box.setMessage(getString(R.string.setup_position, index + 1) + "\n\n" + copy)
            box.getButton(AlertDialog.BUTTON_NEUTRAL).visibility = if (index == 0) View.GONE else View.VISIBLE
            box.getButton(AlertDialog.BUTTON_NEGATIVE).visibility = if (index == 0) View.VISIBLE else View.GONE
            action = when {
                index < steps.lastIndex -> R.string.setup_next
                ready() -> R.string.shell_open
                LocalRuntime.state.serviceActive -> android.R.string.ok
                runtimeInstaller && !installed -> R.string.installer_setup
                else -> R.string.shell_start
            }
            box.getButton(AlertDialog.BUTTON_POSITIVE).setText(action)
        }
        box.getButton(AlertDialog.BUTTON_NEUTRAL).setOnClickListener { if (index > 0) index--; page() }
        box.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
            if (index < steps.lastIndex) {
                index++
                page()
            } else {
                when {
                    action == android.R.string.ok -> box.dismiss()
                    ready() && action == R.string.shell_open -> {
                        box.dismiss()
                        openTerminal()
                    }
                    !LocalRuntime.state.serviceActive && action != R.string.shell_open -> {
                        box.dismiss()
                        startMode(true)
                    }
                    else -> page()
                }
            }
        }
        page()
        return track(box)
    }

    private fun manage() {
        screen = Screen.MANAGE
        render()
    }

    private fun previewAgent(agent: String, action: StudioAction) {
        if (ControlCenter.command(LocalRuntime.state, agent, action) == null) return
        startActivity(Intent(this, TerminalActivity::class.java)
            .putExtra("agentName", agent).putExtra("agentAction", action.name))
    }

    private fun agentMenu(agent: String) {
        val choices = listOf(StudioAction.STATUS to R.string.studio_status, StudioAction.LOGIN to R.string.studio_login,
            StudioAction.RUN to R.string.studio_run, StudioAction.REMOTE to R.string.studio_remote,
            StudioAction.PAIR to R.string.studio_pair, StudioAction.UNPAIR to R.string.studio_unpair,
            StudioAction.LOGOUT to R.string.studio_logout)
            .filter { ControlCenter.command(LocalRuntime.state, agent, it.first) != null }
        if (choices.isEmpty()) return
        track(AlertDialog.Builder(this).setTitle(if (agent == "codex") R.string.home_codex else R.string.home_claude)
            .setItems(choices.map { getString(it.second) }.toTypedArray()) { _, index ->
                previewAgent(agent, choices[index].first)
            }.setNegativeButton(android.R.string.cancel, null).show())
    }

    private fun openTerminal() {
        val state = LocalRuntime.state
        if (state.phase != LocalPhase.READY || !state.terminal || state.webEnabled || state.alwaysOn) return
        if (screen == Screen.REPORT) goBack()
        startActivity(Intent(this, TerminalActivity::class.java))
    }

    private fun deviceReport() {
        if (busy) return
        openWhenReady = false
        reportOrigin = screen
        load(Screen.REPORT)
    }

    private fun startLinux() = startMode(false)

    private fun startMode(terminal: Boolean, update: Boolean = false) {
        if (changingClaude || LocalRuntime.state.serviceActive || registering) return
        if (ThermalGuard.level >= 2) {
            scroll.scrollTo(0, 0)
            showProtection(ThermalGuard.level)
            return
        }
        if (BuildConfig.SELF_SERVICE && terminal && !installed && !SetupReadiness.check(report).ready) {
            deviceReport()
            return
        }
        if (BuildConfig.DEVICE_ENROLLMENT && !installed && !RelayEnrollment.registered(noBackupFilesDir)) {
            showRegistration { startMode(terminal, update) }
            return
        }
        if (screen == Screen.REPORT) goBack()
        scroll.scrollTo(0, 0)
        if (terminal && screen != Screen.MANAGE) manage()
        openWhenReady = terminal && !BuildConfig.SELF_SERVICE
        LocalRuntime.start(applicationContext, terminal = terminal, update = update)
        if (!BuildConfig.INSTALLER_LAB) requestNotification()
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
        outState.putBoolean("openWhenReady", openWhenReady)
        outState.putString("screen", screen.name)
        outState.putInt("rangeMinutes", rangeMinutes)
        outState.putBoolean("reportFromControls", reportOrigin == Screen.MANAGE)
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
            val pending = if (runtimeInstaller) SetupJournal(app.noBackupFilesDir.resolve("runtime")).pending() else null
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
                pendingSetup = pending
                localAvailable = available
                installed = installed || hasMarker
                stage = next
                error = if (stage == Stage.CONFLICT) R.string.conflict else message
                if (action == Action.READ) checkRecovery()
                screen = when {
                    error != null -> Screen.REPORT
                    target == Screen.SAMPLE && stage == Stage.EMPTY -> Screen.REPORT
                    target == Screen.MANAGE && (!available || !LocalRuntime.state.serviceActive) -> Screen.INTRO
                    target != null -> target
                    localAvailable && LocalRuntime.state.let { it.terminal && it.serviceActive } -> Screen.MANAGE
                    localAvailable -> Screen.INTRO
                    BuildConfig.PHONE_PILOT -> Screen.REPORT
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
                background = shape(CARD, 14, EDGE)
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
            typeface = if (mono) Typeface.create("monospace", if (bold) Typeface.BOLD else Typeface.NORMAL)
                else EmocioStyle.font(context, if (bold) 650 else 450)
            if (!mono && bold) letterSpacing = -.025f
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
            setTextColor(if (primary) INK else WHITE)
            typeface = EmocioStyle.font(context, if (primary) 620 else 500)
            letterSpacing = -.012f
            stateListAnimator = null
            setPadding(14.dp, 10.dp, 14.dp, 10.dp)
            background = RippleDrawable(ColorStateList.valueOf(0x33ff820c),
                if (primary) shape(WHITE, 11) else shape(CARD, 11, EDGE), null)
            setOnClickListener { if (!busy) click() }
        }
        addView(b, LayoutParams(if (compact) WRAP_CONTENT else MATCH_PARENT, WRAP_CONTENT).apply { topMargin = top.dp })
        return b
    }

    private fun LinearLayout.brand() {
        val row = block(horizontal = true)
        if (screen == Screen.MANAGE || screen == Screen.HISTORY || (screen == Screen.REPORT && localAvailable)) {
            val back = if (screen != Screen.MANAGE && reportOrigin == Screen.MANAGE)
                R.string.setup_previous else R.string.home_menu
            row.action(back, primary = false, compact = true, click = ::goBack).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.home_return, 0, 0, 0)
                compoundDrawablePadding = 9.dp
                setPadding(2.dp, 6.dp, 6.dp, 6.dp)
                textSize = 15f
                background = RippleDrawable(ColorStateList.valueOf(0x33ff820c), shape(INK, 10), null)
                layoutParams = LayoutParams(0, WRAP_CONTENT, 1f)
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
            }
        } else {
            row.addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.emocio_wordmark)
                contentDescription = getString(R.string.app_name)
            }, LayoutParams(137.dp, 46.dp).apply { marginStart = (-16).dp })
            row.addView(View(context), LayoutParams(0, 1, 1f))
        }
        row.addView(android.widget.ImageButton(context).apply {
            setImageResource(R.drawable.home_settings)
            contentDescription = getString(R.string.home_settings)
            background = RippleDrawable(ColorStateList.valueOf(0x33ff820c), shape(CARD, 24, EDGE), null)
            setOnClickListener { if (!busy) languageSettings() }
        }, LayoutParams(48.dp, 48.dp))
    }

    private fun languageSettings() {
        val languages = arrayOf(getString(R.string.language_ka), getString(R.string.language_en))
        val dialog = AlertDialog.Builder(this).setTitle(R.string.home_language)
            .setSingleChoiceItems(languages, if (ka) 0 else 1) { box, choice ->
                box.dismiss()
                if ((choice == 0) != ka) {
                    getSharedPreferences(PREFS, MODE_PRIVATE).edit()
                        .putString(LOCALE, if (choice == 0) "ka" else "en").apply()
                    recreate()
                }
            }.setNeutralButton(R.string.updates) { _, _ ->
                updates()
            }.setNegativeButton(android.R.string.cancel, null).show()
        track(dialog)
    }

    private fun showProtection(level: Int) {
        val notice = heatNotice ?: return
        if (level == 0) {
            notice.visibility = View.GONE
            return
        }
        notice.setText(when (level) {
            1 -> R.string.thermal_reduced
            2 -> R.string.thermal_restricted
            3 -> R.string.thermal_held
            else -> R.string.thermal_critical
        })
        notice.visibility = View.VISIBLE
    }

    internal fun powerSettings(): AlertDialog {
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 8.dp, 20.dp, 8.dp)
        }
        val modes = RadioGroup(this)
        panel.addView(modes, LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        val names = resources.getStringArray(R.array.power_profiles)
        val selected = ThermalGuard.mode(this)
        for (mode in PowerMode.entries) {
            val detail = when (mode) {
                PowerMode.ECO -> R.string.power_eco
                PowerMode.BALANCED -> R.string.power_balanced
                PowerMode.PERFORMANCE -> R.string.power_performance
            }
            val option = RadioButton(this).apply {
                id = View.generateViewId()
                text = getString(R.string.power_option, names[mode.ordinal], getString(detail))
                setTextColor(WHITE)
                minHeight = 56.dp
                setPaddingRelative(8.dp, 6.dp, 0, 6.dp)
                isChecked = mode == selected
                setOnClickListener {
                    ThermalGuard.select(this@MainActivity, mode)
                    localCard?.bindMode()
                }
            }
            modes.addView(option, RadioGroup.LayoutParams(MATCH_PARENT, WRAP_CONTENT))
        }
        panel.label(getString(R.string.power_next), 14, GRAY, top = 8)
        panel.divider()
        panel.label(getString(R.string.power_battery), 16, top = 12, bold = true)
        panel.label(getString(R.string.power_guide), 14, GRAY, top = 8)
        panel.label(getString(R.string.power_warning), 14, ALERT, top = 10)
        return track(AlertDialog.Builder(this).setTitle(R.string.power_title)
            .setView(ScrollView(this).apply { addView(panel) })
            .setNeutralButton(R.string.power_settings) { _, _ -> batterySettings() }
            .setPositiveButton(android.R.string.ok, null).show())
    }

    private fun batterySettings() {
        for (action in listOf(Intent.ACTION_POWER_USAGE_SUMMARY, Settings.ACTION_SETTINGS)) {
            try {
                startActivity(Intent(action))
                return
            } catch (_: ActivityNotFoundException) {
                // Some phones omit the battery panel.
            } catch (_: SecurityException) {
                // A device policy may restrict Settings.
            }
        }
        Toast.makeText(this, R.string.power_fallback, Toast.LENGTH_LONG).show()
    }

    internal fun updates(): AlertDialog {
        val state = LocalRuntime.state
        val panel = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 8.dp, 20.dp, 8.dp)
        }
        val box = track(AlertDialog.Builder(this).setTitle(R.string.updates)
            .setView(ScrollView(this).apply { addView(panel) })
            .setNegativeButton(android.R.string.cancel, null).show())
        with(panel) {
            label("Emocio " + BuildConfig.VERSION_NAME, 16, bold = true)
            tool(R.string.app_update_check, R.drawable.home_update, true) {
                box.dismiss()
                track(AppUpdates.show(this@MainActivity))
            }
            divider()
            label(getString(R.string.update_runtime), 16, top = 12, bold = true)
            if (installed && runtimeInstaller) {
                val catalog = label("", 13, ACCENT, top = 5)
                val active = noBackupFilesDir.resolve("runtime/active")
                worker.execute {
                    val version = runCatching {
                        require(active.length() in 1..4096L)
                        RuntimeCatalog.verify(active.readText(), BuildConfig.RUNTIME_KEY).version
                    }.getOrNull()
                    runOnUiThread {
                        if (box.isShowing) catalog.text = if (version == null) getString(R.string.installer_integrity)
                            else getString(R.string.update_catalog, version)
                    }
                }
                label(getString(R.string.update_catalog_note), 14, GRAY, top = 5)
                if (ControlCenter.canUpdateLinux(state, installed, runtimeInstaller)) {
                    tool(R.string.installer_update, R.drawable.home_update, true) {
                        box.dismiss()
                        if (ControlCenter.canUpdateLinux(LocalRuntime.state, installed, runtimeInstaller))
                            startMode(true, update = true)
                    }
                }
            } else label(getString(if (runtimeInstaller) R.string.installer_setup else R.string.shell_start), 14, GRAY, top = 5)
            divider()
            label(getString(R.string.home_claude), 16, top = 12, bold = true)
            val action = if (state.dashboard?.claude?.installed == false) StudioAction.SETUP else StudioAction.UPGRADE_CLAUDE
            if (ControlCenter.command(state, "claude", action) != null) {
                label(getString(R.string.update_stop), 14, GRAY, top = 5)
                tool(if (action == StudioAction.SETUP) R.string.dashboard_setup else R.string.update_claude,
                    R.drawable.agent_claude, true) { box.dismiss(); previewAgent("claude", action) }
            } else label(getString(if (ControlCenter.occupied(state.dashboard))
                R.string.update_stop else R.string.update_local), 14, GRAY, top = 5)
            val provider = if (state.dashboard?.codex?.installed == true) "codex" else "claude"
            if (ControlCenter.command(state, provider, StudioAction.TOOLS) != null)
                tool(R.string.studio_tools, R.drawable.home_checks, true) {
                    box.dismiss()
                    previewAgent(provider, StudioAction.TOOLS)
                }
        }
        return box
    }

    private fun LinearLayout.guideLink() {
        action(R.string.setup_guide, 2, primary = false, compact = true) { setupGuide() }.apply {
            setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.home_guide, 0, 0, 0)
            compoundDrawablePadding = 8.dp
            setTextColor(0xffc5c5ca.toInt())
            background = RippleDrawable(ColorStateList.valueOf(0x33ff820c), shape(INK, 8), null)
            (layoutParams as LayoutParams).gravity = Gravity.CENTER_HORIZONTAL
        }
    }

    private fun render() {
        localCard = null
        history = null
        freeStorage = null
        readings = null
        content.removeAllViews()
        content.brand()
        heatNotice = content.label("", 14, ALERT, top = 8).apply {
            accessibilityLiveRegion = View.ACCESSIBILITY_LIVE_REGION_POLITE
        }
        showProtection(ThermalGuard.level)
        if (AlwaysOn.supported(this)) {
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
            Screen.INTRO, Screen.MANAGE -> intro()
            Screen.REPORT -> summary()
            Screen.SAMPLE -> sample()
            Screen.HISTORY -> {
                history = PerformanceHistory(content, rangeMinutes) { rangeMinutes = it }
            }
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
        openWhenReady = false
        screen = when (screen) {
            Screen.INTRO -> { finish(); return }
            Screen.MANAGE -> Screen.INTRO
            Screen.HISTORY, Screen.REPORT -> if (reportOrigin == Screen.MANAGE && LocalRuntime.state.serviceActive)
                Screen.MANAGE else Screen.INTRO
            Screen.SAMPLE -> Screen.REPORT
        }
        render()
    }

    private fun LinearLayout.spacer(weight: Float) {
        addView(View(context), LayoutParams(MATCH_PARENT, 0, weight))
    }

    private fun intro() = with(content) {
        if (localAvailable) {
            localCard = RuntimeCard(block())
            return@with
        }
        spacer(0.7f)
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

    private fun availableRam(bytes: Long?) = bytes?.let { DeviceCheck.availableRam(it, resources.configuration.locales[0]) }
        ?: getString(R.string.unknown)

    private fun capacity(bytes: Long?) = bytes?.let { DeviceCheck.displayBytes(it, resources.configuration.locales[0]) }
        ?: getString(R.string.unknown)

    private fun summary() = with(content) {
        block(top = 16, horizontal = true).apply {
            label(getString(R.string.device_title), if (ka) 22 else 26, bold = true, weight = 1f)
            action(R.string.again, primary = false, compact = true) { load(Screen.REPORT) }
        }
        action(R.string.support_preview, 12, primary = false) {
            track(SupportReport.preview(this@MainActivity, report, LocalRuntime.state, installed))
        }
        if (localAvailable) {
            guideLink()
        }
        val details = block(18, card = true)
        details.label(getString(if (report.virtual) R.string.virtual else R.string.device), 14, ACCENT, bold = true)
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
            14, if (issue != null) ALERT else if (saved) ACCENT else GRAY, top = 8)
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

    private fun LinearLayout.recommendation() {
        val state = LocalRuntime.state
        val repair = ControlCenter.repair(report, state, installed)
        label(getString(R.string.fix_title), 17, bold = true)
        val advice = when (repair) {
            Repair.CLEAR -> R.string.fix_clear
            Repair.COOL -> R.string.fix_cool
            Repair.NOTIFICATIONS -> R.string.check_notify
            Repair.NETWORK -> R.string.fix_network
            Repair.MEMORY -> R.string.check_low
            Repair.SPACE -> R.string.installer_space
            Repair.REVIEW, Repair.RETRY -> if (state.phase == LocalPhase.FAILED)
                SupportReport.failureMessage(state) else R.string.fix_review
        }
        label(getString(advice), 14, if (repair == Repair.CLEAR) GRAY else ALERT, top = 6)
        fun settings(title: Int, page: String) {
            tool(title, R.drawable.home_settings, true) {
                val intent = Intent(page).putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                try { startActivity(intent) } catch (_: ActivityNotFoundException) { deviceReport() }
            }
        }
        when (repair) {
            Repair.SPACE -> settings(R.string.fix_storage, Settings.ACTION_INTERNAL_STORAGE_SETTINGS)
            Repair.NOTIFICATIONS -> settings(R.string.fix_notifications, Settings.ACTION_APP_NOTIFICATION_SETTINGS)
            Repair.NETWORK -> settings(R.string.fix_wifi, Settings.ACTION_WIFI_SETTINGS)
            Repair.RETRY -> tool(R.string.local_retry, R.drawable.home_update, true) {
                if (LocalRuntime.state === state && ControlCenter.repair(report, state, installed) == Repair.RETRY)
                    startMode(true, state.retryUpdate)
                else deviceReport()
            }
            else -> Unit
        }
        divider()
    }

    private fun LinearLayout.diagnostics() {
        recommendation()
        val current = report
        val target = current.target
        val unknown = getString(R.string.unknown)
        label(getString(R.string.check_linux), 17, bold = true)
        label(getString(R.string.check_platform, target.sdk, capacity(target.pageBytes.takeIf { it > 0 }), current.cores),
            14, GRAY, top = 8)
        label(getString(R.string.check_ram, availableRam(current.available)), 14, GRAY, top = 4)
        val blocker = when (target.blocker()) {
            RuntimeBlock.BUILD -> R.string.setup_wrong_build
            RuntimeBlock.SDK -> R.string.check_sdk
            RuntimeBlock.ABI -> R.string.check_abi
            RuntimeBlock.PAGES -> R.string.check_pages
            RuntimeBlock.FILES -> R.string.setup_missing_files
            null -> null
        }
        if (blocker != null) label(getString(blocker), 14, ALERT, top = 8)
        else if (!LocalRuntime.state.serviceActive) {
            val limits = current.limits
            if (limits == null) label(getString(R.string.check_low), 14, ALERT, top = 8)
            else label(getString(R.string.check_profile, limits.ramMiB, limits.cores), 14, ACCENT, top = 8)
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
        if (runtimeInstaller && installed) {
            // The packaged manifest describes a new install, not the active versioned image.
            label(getString(R.string.check_storage), 16, bold = true, top = 18)
            label(getString(R.string.home_existing_disk, capacity(current.free)), 14, GRAY, top = 8)
        } else if (runtimeInstaller && current.stagedInstall) {
            label(getString(R.string.setup_resume), 14, GRAY, top = 8)
        } else if (current.terminalStorage != null || current.projectStorage != null) {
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
                sample.memoryKiB / 1024, benchmark.limits.ramMiB, sample.cores), 14, ACCENT, top = 8)
        }
        label(getString(R.string.check_short), 13, GRAY, top = 8)
    }

    private fun LinearLayout.labRow(name: Int, status: LabStatus, passed: Int = R.string.lab_passed) {
        val (result, color) = when (status) {
            LabStatus.PASSED -> passed to ACCENT
            LabStatus.FAILED -> R.string.lab_failed to ALERT
            LabStatus.UNTESTED -> R.string.unchecked to GRAY
            LabStatus.SERVER -> R.string.lab_server to ACCENT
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

    private fun LinearLayout.divider(inset: Int = 0) {
        addView(View(context).apply { setBackgroundColor(EDGE) },
            LayoutParams(MATCH_PARENT, 1.dp).apply { marginStart = inset.dp })
    }

    private fun LinearLayout.tool(id: Int, icon: Int, grouped: Boolean = false, click: () -> Unit) {
        action(id, primary = false, click = click).apply {
            textSize = 15f
            minHeight = 48.dp
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            background = RippleDrawable(ColorStateList.valueOf(0x33ff820c), shape(if (grouped) CARD else INK, 8), null)
            setPadding(2.dp, 12.dp, 2.dp, 12.dp)
            compoundDrawablePadding = 13.dp
            setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, R.drawable.home_angle, 0)
        }
        if (!grouped) divider(35)
    }

    private fun LinearLayout.agentSettings() {
        label(getString(R.string.home_accounts), 13, GRAY, top = 12)
        block(10).apply {
            background = shape(CARD, 14, EDGE)
            agentRow(R.string.home_claude, R.drawable.agent_claude, LoginProfile.SHELL, LoginProfile.STUDIO_CLAUDE)
            divider(56)
            agentRow(R.string.home_codex, R.drawable.agent_openai, LoginProfile.STUDIO_CODEX)
        }
    }

    private fun LinearLayout.agentRow(name: Int, icon: Int, vararg profiles: LoginProfile) {
        val row = block(horizontal = true).apply {
            setPadding(16.dp, 15.dp, 14.dp, 15.dp)
            background = RippleDrawable(ColorStateList.valueOf(0x22ff820c), null, shape(WHITE, 14))
            isFocusable = true
        }
        row.addView(ImageView(context).apply { setImageResource(icon) },
            LayoutParams(26.dp, 26.dp).apply { marginEnd = 14.dp })
        row.label(getString(name), 16, weight = 1f, bold = true)
        val arrow = ImageView(context).apply { setImageResource(R.drawable.home_angle) }
        row.addView(arrow, LayoutParams(20.dp, 20.dp))
        val options = block().apply {
            visibility = View.GONE
            setPadding(12.dp, 0, 12.dp, 12.dp)
        }
        fun expand(open: Boolean) {
            if (open && options.childCount == 0) profiles.forEach { LoginSetting(options, it) }
            options.visibility = if (open) View.VISIBLE else View.GONE
            arrow.rotation = if (open) 90f else 0f
            val state = getString(if (open) R.string.home_expanded else R.string.home_collapsed)
            row.contentDescription = getString(name) + ", " + state
        }
        expand(false)
        row.setOnClickListener { expand(options.visibility != View.VISIBLE) }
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
                    button.setTextColor(if (result == ClaudeStatus.ERROR) ALERT else ACCENT)
                    button.isEnabled = true
                    if (!success) android.widget.Toast.makeText(this@MainActivity,
                        if (shell) R.string.claude_failed else R.string.studio_login_failed,
                        android.widget.Toast.LENGTH_LONG).show()
                }
            }
        }
    }

    internal inner class Registration(private val submit: (String) -> Unit) {
        val field = EditText(this@MainActivity).apply {
            setHint(R.string.relay_invite)
            setSingleLine()
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD or
                InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS
            isSaveEnabled = false
            importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
            imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING or EditorInfo.IME_FLAG_NO_EXTRACT_UI
        }
        val dialog = AlertDialog.Builder(this@MainActivity).setTitle(
            if (BuildConfig.SELF_SERVICE && !installed) R.string.onboard_title else R.string.relay_register)
            .setMessage(when {
                BuildConfig.SELF_SERVICE && !installed -> R.string.onboard_detail
                BuildConfig.DEVICE_ENROLLMENT -> R.string.device_enrollment
                else -> R.string.relay_explain
            }).setView(field)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(if (BuildConfig.SELF_SERVICE && !installed) R.string.onboard_install else R.string.relay_register, null).create()

        fun show() {
            dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
            dialog.setOnDismissListener {
                field.text.clear()
                if (registration === this) registration = null
            }
            registration = this
            dialog.show()
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener {
                val invite = field.text.toString().trim()
                if (!SealedCrypto.canonical(invite, 32)) {
                    field.error = getString(R.string.relay_invalid)
                    return@setOnClickListener
                }
                dialog.dismiss()
                submit(invite)
            }
        }
    }

    private fun showRegistration(continueSetup: (() -> Unit)? = null) {
        if ((!BuildConfig.PRODUCTION_RELAY && !BuildConfig.DEVICE_ENROLLMENT) ||
            registration != null || registering) return
        Registration { invite ->
            val app = applicationContext
            val generation = registrationGeneration
            registering = true
            worker.execute {
                val success = runCatching {
                    RelayEnrollment().register(app.noBackupFilesDir, invite)
                }.getOrDefault(false)
                runOnUiThread {
                    registering = false
                    if (generation != registrationGeneration || isFinishing || isDestroyed) return@runOnUiThread
                    if (success && continueSetup != null) {
                        continueSetup()
                    } else {
                        val message = when {
                            !success && BuildConfig.SELF_SERVICE -> R.string.onboard_denied
                            !success -> R.string.relay_failed
                            BuildConfig.DEVICE_ENROLLMENT -> R.string.device_registered
                            else -> R.string.relay_registered
                        }
                        android.widget.Toast.makeText(app, message, android.widget.Toast.LENGTH_LONG).show()
                    }
                }
            }
        }.show()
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
        private var readinessLabel: String? = null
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
        private var installStep = ""
        private var installTitle = R.string.local_installing

        private val disk: TextView
        private val ram: TextView
        private val diskBar = CapacityBar(this@MainActivity)
        private val ramBar = CapacityBar(this@MainActivity)
        private val temperature: TextView
        private val thermal: TextView
        private val level: TextView
        private val charge: TextView
        private val modeButton: Button

        init {
            val heading = if (screen == Screen.MANAGE) R.string.home_manage else R.string.home_title
            card.label(getString(heading), if (ka) 25 else 31, top = 19, bold = true)
            val status = card.block(16, card = true).apply {
                background = RippleDrawable(ColorStateList.valueOf(0x22ff820c), shape(CARD, 15, EDGE), null)
                isFocusable = true
                setOnClickListener { deviceReport() }
            }
            val row = status.block(horizontal = true)
            row.addView(ImageView(this@MainActivity).apply {
                background = shape(0xff321c0c.toInt(), 11)
                setPadding(8.dp, 8.dp, 8.dp, 8.dp)
                setImageResource(R.drawable.home_server)
            }, LayoutParams(40.dp, 40.dp).apply { marginEnd = 12.dp })
            val caption = row.block(weight = 1f)
            caption.label(getString(R.string.local_title), 16, bold = true)
            title = caption.label("", 13, GRAY, top = 4).apply { compoundDrawablePadding = 7.dp }
            row.addView(ImageView(this@MainActivity).apply {
                setImageResource(R.drawable.home_angle)
                contentDescription = getString(R.string.start)
            }, LayoutParams(20.dp, 20.dp))
            progress.progressTintList = ColorStateList.valueOf(ACCENT)
            status.addView(progress, LayoutParams(MATCH_PARENT, 10.dp).apply { topMargin = 8.dp })
            val metrics = status.block(17, horizontal = true).apply { gravity = Gravity.BOTTOM }
            fun reading(name: Int, bar: CapacityBar): TextView {
                val group = metrics.block(weight = 1f)
                group.label(getString(name), 12, GRAY)
                val value = group.label("", 17, top = 4, bold = true)
                group.addView(bar, LayoutParams(MATCH_PARENT, 8.dp).apply { topMargin = 7.dp })
                return value
            }
            disk = reading(R.string.home_storage, diskBar)
            metrics.addView(View(this@MainActivity), LayoutParams(20.dp, 1))
            ram = reading(R.string.home_memory, ramBar)
            val power = status.block(14, horizontal = true).apply { gravity = Gravity.TOP }
            val heat = power.block(weight = 1f)
            heat.label(getString(R.string.perf_temp), 12, GRAY)
            temperature = heat.label("", 17, top = 4, bold = true)
            thermal = heat.label("", 12, GRAY, top = 2)
            power.addView(View(this@MainActivity), LayoutParams(20.dp, 1))
            val battery = power.block(weight = 1f)
            battery.label(getString(R.string.perf_battery), 12, GRAY)
            level = battery.label("", 17, top = 4, bold = true)
            charge = battery.label("", 12, GRAY, top = 2)
            fun openHistory() {
                if (busy) return
                reportOrigin = screen
                screen = Screen.HISTORY
                render()
            }
            power.isFocusable = true
            power.contentDescription = getString(R.string.perf_open)
            power.setOnClickListener { openHistory() }
            fun link(id: Int, click: () -> Unit) = status.action(id, primary = false, compact = true, click = click).apply {
                gravity = Gravity.CENTER_VERTICAL or Gravity.START
                setTextColor(ACCENT)
                setPadding(0, 0, 0, 0)
                layoutParams = LayoutParams(MATCH_PARENT, WRAP_CONTENT)
                background = RippleDrawable(ColorStateList.valueOf(0x33ff820c), shape(CARD, 8), null)
                setCompoundDrawablesRelativeWithIntrinsicBounds(0, 0, R.drawable.home_angle, 0)
            }
            link(R.string.perf_title, ::openHistory)
            modeButton = link(R.string.power_title) { powerSettings() }
            bindMode()
            status.setPadding(18.dp, 17.dp, 18.dp, 4.dp)
            refreshMetrics()
            body = card.block()
        }

        fun bindMode() {
            val mode = ThermalGuard.mode(this@MainActivity)
            modeButton.text = getString(R.string.power_current, resources.getStringArray(R.array.power_profiles)[mode.ordinal])
        }

        fun refreshMetrics() {
            disk.text = capacity(report.free)
            ram.text = availableRam(report.available)
            diskBar.bind(report.free, report.storageTotal)
            ramBar.bind(report.available, report.ram)
            bindPower(PerformanceMonitor.latest)
        }

        fun bindPower(row: Reading?) {
            val unknown = getString(R.string.unknown)
            val heat = if (row == null) report.thermal else row.thermal
            val temp = if (row == null) report.batteryTenths else row.temperature
            val charging = if (row == null) report.charging else row.charging
            temperature.text = temp?.let { getString(R.string.check_temperature, it / 10.0) } ?: unknown
            thermal.text = heat?.let { resources.getStringArray(R.array.thermal_levels).getOrNull(it) } ?: unknown
            thermal.setTextColor(thermalColor(heat))
            level.text = row?.level?.let { getString(R.string.perf_percent, it) } ?: unknown
            charge.setText(when {
                charging == false -> R.string.perf_power
                charging == null -> R.string.unknown
                row?.level == 100 -> R.string.perf_full
                else -> R.string.perf_charging
            })
            row?.availableMiB?.let {
                val bytes = it * 1048576L
                ram.text = capacity(bytes)
                ramBar.bind(bytes, report.ram)
            }
        }

        private fun connections() {
            body.label(getString(R.string.home_connections), 13, GRAY, top = 12)
            val group = body.block(10).apply {
                background = shape(CARD, 14, EDGE)
                setPadding(12.dp, 3.dp, 12.dp, 3.dp)
            }
            fun connect(id: Int, icon: Int, click: () -> Unit) {
                if (group.childCount > 0) group.divider(35)
                group.tool(id, icon, grouped = true, click = click)
            }
            connect(R.string.web_enable, R.drawable.home_web) { LocalRuntime.startBrowser(applicationContext) }
            if (BuildConfig.PRODUCTION_RELAY || BuildConfig.ENROLLMENT_LAB) {
                connect(R.string.web_sealed, R.drawable.home_relay) {
                    LocalRuntime.startSealed(applicationContext)
                }
                if (BuildConfig.DEVICE_ENROLLMENT) connect(R.string.relay_register, R.drawable.home_relay) { showRegistration() }
            }
            if (BuildConfig.PHONE_PILOT || BuildConfig.PRODUCTION_RELAY || BuildConfig.ENROLLMENT_LAB) return
            connect(R.string.web_sealed, R.drawable.home_relay) {
                if (resources.getBoolean(R.bool.sealed_lab) || resources.getBoolean(R.bool.hosted_relay)) {
                    LocalRuntime.startSealed(applicationContext)
                } else {
                    AlertDialog.Builder(this@MainActivity).setTitle(R.string.web_sealed)
                        .setMessage(R.string.sealed_lab_required)
                        .setPositiveButton(android.R.string.ok, null).show()
                }
            }
            connect(R.string.web_remote, R.drawable.home_https) {
                RemoteSetup { origin, enrollment ->
                    LocalRuntime.startRemote(applicationContext, origin, enrollment)
                }.show()
            }
            connect(R.string.web_legacy, R.drawable.home_adb) { LocalRuntime.setWebEnabled(applicationContext, true) }
        }

        private var dashboard: AgentDashboard? = null

        private fun terminalButton() {
            val snapshot = dashboard
            if (BuildConfig.SELF_SERVICE || snapshot != null) {
                body.label(getString(R.string.dashboard_title), 16, bold = true, top = 16)
                fun row(name: String, agent: AgentHint?, login: Int, icon: Int) {
                    val card = body.block(top = 8, card = true)
                    card.label(if (name == "codex") "Codex" else "Claude Code", 15, bold = true)
                    val details = if (agent == null) getString(R.string.dashboard_unavailable)
                    else listOf(
                        if (agent.installed) R.string.dashboard_installed else R.string.dashboard_missing,
                        if (agent.credentials) R.string.dashboard_credentials else R.string.dashboard_anonymous,
                        when (agent.remote) {
                            RemoteHint.IDLE -> R.string.dashboard_idle
                            RemoteHint.ACTIVE -> R.string.dashboard_active
                            RemoteHint.REQUESTED -> R.string.dashboard_managed
                        }
                    ).joinToString(" · ") { getString(it) }
                    card.label(details, 13, GRAY, top = 5)
                    when {
                        agent == null || ControlCenter.occupied(snapshot) -> Unit
                        !agent.installed && name == "claude" ->
                            card.tool(R.string.dashboard_setup, icon, true) { previewAgent(name, StudioAction.SETUP) }
                        !agent.installed -> card.tool(R.string.updates, R.drawable.home_update, true) { updates() }
                        else -> {
                            card.tool(if (agent.credentials) R.string.dashboard_check else login, icon, true) {
                                previewAgent(name, if (agent.credentials) StudioAction.STATUS else StudioAction.LOGIN)
                            }
                            card.tool(R.string.agent_manage, R.drawable.home_manage, true) { agentMenu(name) }
                        }
                    }
                }
                row("claude", snapshot?.claude, R.string.onboard_login_claude, R.drawable.agent_claude)
                row("codex", snapshot?.codex, R.string.onboard_login_codex, R.drawable.agent_openai)
                if (ControlCenter.occupied(snapshot)) body.label(getString(R.string.agent_busy), 14, ALERT, top = 8)
                if (snapshot != null) body.label(getString(R.string.dashboard_note), 12, GRAY, top = 8)
            }
            body.action(R.string.shell_open, 16, click = ::openTerminal).apply {
                setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.home_shell, 0, R.drawable.home_forward, 0)
                compoundDrawablePadding = 6.dp
            }
            body.tool(R.string.updates, R.drawable.home_update) { updates() }
            body.guideLink()
        }

        private fun showAddress(address: String) {
            body.label(getString(R.string.web_sealed_address), 13, GRAY, top = 12)
            body.label(address.substringBefore('#'), 15, ACCENT, top = 4, mono = true)
        }

        private fun showSealed(address: String) {
            val hint = when (browser) {
                BrowserStatus.STARTING -> R.string.web_sealed_starting
                BrowserStatus.PAIR -> if (resources.getBoolean(R.bool.hosted_relay) && !BuildConfig.DEVICE_ENROLLMENT)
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
            remoteOrigin?.let { body.label(it, 16, ACCENT, top = 6) }
            if (browser == BrowserStatus.PAIR) {
                if (!remote) body.label("http://" + TerminalHttp.HOST, 16, ACCENT, top = 6)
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

        private fun stoppedTools(offerUpdate: Boolean, offerChecks: Boolean) {
            body.agentSettings()
            if (BuildConfig.DEVICE_ENROLLMENT) {
                body.tool(R.string.relay_register, R.drawable.home_relay) {
                    if (BuildConfig.SELF_SERVICE && !installed) showRegistration { startMode(true) }
                    else showRegistration()
                }
            }
            body.label(getString(R.string.home_tools), 13, GRAY, top = 22)
            body.tool(R.string.updates, R.drawable.home_update) { updates() }
            if (offerUpdate && runtimeInstaller && installed) {
                body.tool(R.string.installer_update, R.drawable.home_update) { startMode(true, update = true) }
            }
            if (offerChecks) {
                val checks = when {
                    runtimeInstaller -> R.string.installer_checks
                    installed -> R.string.local_start
                    else -> R.string.local_install
                }
                body.tool(checks, R.drawable.home_checks, click = ::startLinux)
            }
            body.tool(R.string.start, R.drawable.home_device, click = ::deviceReport)
        }

        private fun bootLabel(step: String) = when (step) {
            "codex" -> R.string.onboard_codex
            "claude" -> R.string.onboard_claude
            else -> R.string.local_booting
        }

        fun show(state: LocalState) {
            val installing = state.phase == LocalPhase.INSTALLING
            if (installing) {
                if (phase != state.phase || installStep != state.detail) {
                    installStep = state.detail
                    installTitle = when {
                        runtimeInstaller && installStep == "retry" -> R.string.install_retrying
                        runtimeInstaller && installStep == "catalog" -> R.string.install_catalog
                        runtimeInstaller && installStep == "fetch" -> R.string.installer_fetch
                        runtimeInstaller && installStep == "verify" -> R.string.installer_verify
                        installed -> R.string.local_verifying
                        else -> R.string.local_installing
                    }
                }
                percent = state.percent
                progress.isIndeterminate = false
                progress.progress = state.percent.coerceIn(0, 100)
                title.text = state.estimate?.let {
                    getString(R.string.installer_rate, progress.progress, it.bytesPerSecond / 1048576.0, it.secondsLeft)
                } ?: getString(installTitle, progress.progress)
            }
            if (runtimeInstaller && state.phase == LocalPhase.BOOTING) {
                progress.progress = InstallMeter.boot(state.detail)
            }
            // Keep the same Stop button and scroll position throughout the installation.
            if (state.phase == LocalPhase.BOOTING && phase == state.phase) {
                title.setText(bootLabel(state.detail))
            }
            val readiness = if (!installed && runtimeInstaller && BuildConfig.SELF_SERVICE &&
                state.phase in listOf(LocalPhase.IDLE, LocalPhase.STOPPED)) SetupReadiness.check(report) else null
            val advice = readiness?.message(this@MainActivity, report)
            if (readinessLabel == advice && dashboard == state.dashboard && phase == state.phase && wasInstalled == installed && phase != LocalPhase.FAILED && currentAgent == state.agent &&
                projectBusy == state.project.busy && webEnabled == state.webEnabled && browser == state.browser &&
                remoteOrigin == state.remoteOrigin && sealedAddress == state.sealedAddress &&
                alwaysOn == state.alwaysOn && waitingNetwork == state.waitingNetwork) return
            readinessLabel = advice
            alwaysOn = state.alwaysOn
            waitingNetwork = state.waitingNetwork
            sealedAddress = state.sealedAddress
            remoteOrigin = state.remoteOrigin
            browser = state.browser
            webEnabled = state.webEnabled
            projectBusy = state.project.busy
            currentAgent = state.agent
            dashboard = state.dashboard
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
            title.setTextColor(if (failed) ALERT else GRAY)
            val dot = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(when {
                    phase == LocalPhase.READY -> 0xff60df93.toInt()
                    failed -> ALERT
                    idle && installed -> GRAY
                    else -> ACCENT
                })
                setSize(7.dp, 7.dp)
            }
            title.setCompoundDrawablesRelativeWithIntrinsicBounds(dot, null, null, null)
            title.accessibilityLiveRegion = if (installing) View.ACCESSIBILITY_LIVE_REGION_NONE
                else View.ACCESSIBILITY_LIVE_REGION_POLITE
            // The live check rows convey boot progress without a continuous render loop.
            val justFinished = runtimeInstaller && state.phase == LocalPhase.READY && state.detail == "ok"
            progress.visibility = if (installing || justFinished || (runtimeInstaller && phase == LocalPhase.BOOTING))
                View.VISIBLE else View.GONE
            if (justFinished) {
                progress.isIndeterminate = false
                progress.progress = InstallMeter.boot("ok")
                progress.postDelayed({ if (phase == LocalPhase.READY) progress.visibility = View.GONE }, 1200)
            }

            when (state.phase) {
                LocalPhase.IDLE -> title.setText(if (installed) R.string.home_ready else R.string.home_setup)
                LocalPhase.INSTALLING -> Unit
                LocalPhase.BOOTING -> title.setText(bootLabel(state.detail))
                LocalPhase.GIT -> title.setText(R.string.local_git)
                LocalPhase.DOCKER -> title.setText(R.string.local_docker)
                LocalPhase.CODEX -> title.setText(R.string.local_codex)
                LocalPhase.READY -> title.setText(when {
                    state.terminal && state.detail == "ok" -> R.string.onboard_ready
                    state.terminal -> R.string.shell_ready
                    else -> R.string.local_ready
                })
                LocalPhase.STOPPING -> title.setText(
                    if (state.detail == "claude" || state.detail == "codex") R.string.onboard_stopping
                    else R.string.local_stopping)
                LocalPhase.STOPPED -> title.setText(R.string.local_stopped)
                LocalPhase.FAILED -> title.setText(R.string.local_failed)
                LocalPhase.NO_SPACE -> title.setText(R.string.local_no_space)
            }
            val shellDetails = if (runtimeInstaller) R.string.installer_disk else R.string.shell_details
            if (BuildConfig.SELF_SERVICE) {
                val enrolled = installed || RelayEnrollment.registered(noBackupFilesDir)
                FirstRun.next(state, installed, enrolled, readiness)?.let { step ->
                    body.label(getString(R.string.path_title, step.index), 13, ACCENT, top = 12, bold = true)
                    body.label(getString(step.advice), 14, WHITE, top = 5)
                }
            }
            when {
                idle -> {
                    val setup = runtimeInstaller && !installed
                    val resume = pendingSetup
                    if (resume == RestartSetup.UPDATE && installed) {
                        body.action(R.string.resume_update, 12, primary = false) { startMode(true, update = true) }
                    }
                    if (readiness != null && advice != null) {
                        body.label(advice, 14, if (readiness.ready) GRAY else ALERT, top = 12)
                        if (!readiness.ready) {
                            body.action(R.string.start, 14, click = ::deviceReport)
                            body.action(R.string.again, 12, primary = false) { load(Screen.INTRO) }
                            return
                        }
                    }
                    if (setup && !BuildConfig.SELF_SERVICE) body.label(getString(R.string.installer_intro), 14, GRAY, top = 14, center = true)
                    body.action(when {
                        setup && BuildConfig.SELF_SERVICE && !RelayEnrollment.registered(noBackupFilesDir) -> R.string.onboard_enter
                        resume == RestartSetup.INSTALL -> R.string.resume_install
                        setup && BuildConfig.SELF_SERVICE -> R.string.onboard_install
                        setup -> R.string.installer_setup
                        else -> R.string.shell_start
                    }, 22) {
                        startMode(true)
                    }.apply {
                        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.home_shell, 0, R.drawable.home_forward, 0)
                        compoundDrawablePadding = 6.dp
                    }
                    if (!setup || !BuildConfig.SELF_SERVICE) {
                        body.guideLink()
                        stoppedTools(offerUpdate = true, offerChecks = true)
                    } else if (BuildConfig.DEVICE_ENROLLMENT && RelayEnrollment.registered(noBackupFilesDir)) {
                        body.tool(R.string.relay_register, R.drawable.home_relay) { showRegistration() }
                    }
                }
                failed -> {
                    val reason = if (phase == LocalPhase.NO_SPACE) {
                        getString(when {
                            runtimeInstaller -> R.string.installer_space
                            state.terminal -> R.string.shell_storage
                            installed -> R.string.local_reclaim
                            else -> R.string.local_storage
                        })
                    } else getString(SupportReport.failureMessage(state))
                    body.label(reason, 14, GRAY, top = 12)
                    if (state.detail != "access" || state.retryUpdate) {
                        body.action(R.string.local_retry, 18) { startMode(state.terminal, state.retryUpdate) }
                    }
                    body.action(R.string.support_preview, 12, primary = false) {
                        track(SupportReport.preview(this@MainActivity, report, state, installed))
                    }
                    if (!state.terminal || (installed && state.retryUpdate)) {
                        val start = if (runtimeInstaller && !installed) R.string.installer_setup else R.string.shell_start
                        body.action(start, 10, primary = false) { startMode(true) }
                    }
                    stoppedTools(offerUpdate = !state.retryUpdate, offerChecks = state.terminal)
                }
                state.terminal && !stopping -> {
                    if (phase == LocalPhase.READY && screen == Screen.INTRO) {
                        if (!webEnabled && !alwaysOn) {
                            terminalButton()
                            body.tool(R.string.home_manage, R.drawable.home_manage, click = ::manage)
                        } else {
                            body.action(R.string.home_manage, 16, click = ::manage)
                            body.label(getString(R.string.home_access), 14, GRAY, top = 12)
                        }
                        body.tool(R.string.start, R.drawable.home_device, click = ::deviceReport)
                        body.label(getString(R.string.home_active_note), 13, GRAY, top = 15)
                        return
                    }
                    if (phase == LocalPhase.READY) {
                        when {
                            alwaysOn -> body.action(R.string.web_disable, 16) { changeAlways(false) }
                            webEnabled -> body.action(R.string.web_disable, 16) {
                                LocalRuntime.setWebEnabled(applicationContext, false)
                            }
                            else -> {
                                terminalButton()
                                connections()
                            }
                        }
                        showBrowser()
                    }
                    body.action(R.string.local_stop, 18, primary = false) { LocalRuntime.stop(applicationContext) }.apply {
                        setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.home_power, 0, 0, 0)
                        setPadding(16.dp, 10.dp, 36.dp, 10.dp)
                        setTextColor(0xffffa488.toInt())
                    }
                    if (phase == LocalPhase.READY && !webEnabled && !alwaysOn) {
                        body.label(getString(R.string.home_manage_note), 13, GRAY, top = 14, center = true)
                        if (runtimeInstaller) return
                    }
                    if (!runtimeInstaller || phase == LocalPhase.READY) {
                        body.label(getString(shellDetails), 13, GRAY, top = 10, center = true)
                    }
                }
                !stopping -> {
                    if (!installing) checks(state.phase)
                    if (phase == LocalPhase.READY) agentBody = body.block().apply { showAgent(state.agent) }
                    else body.label(getString(R.string.local_no_job), 14, GRAY, top = 14)
                    body.action(R.string.local_stop, 10, primary = phase != LocalPhase.READY) { LocalRuntime.stop(applicationContext) }
                }
            }
            if (!idle && !failed && !alwaysOn && remoteOrigin == null && sealedAddress == null) {
                body.label(getString(R.string.local_caution), 13, GRAY, top = 14)
            }
        }

        private fun checks(current: LocalPhase) {
            val active = listOf(LocalPhase.BOOTING, LocalPhase.GIT, LocalPhase.DOCKER,
                LocalPhase.CODEX, LocalPhase.READY).indexOf(current)
            fun check(index: Int, name: Int, passed: Int) {
                when {
                    index < active -> body.statusRow(name, passed, ACCENT)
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
                if (signedIn) ACCENT else GRAY)
            val net = when (agent.status) {
                AgentPhase.CHECKING -> R.string.local_checking
                AgentPhase.OFFLINE -> R.string.agent_offline
                else -> R.string.agent_online
            }
            statusRow(R.string.agent_network, net, if (net == R.string.agent_online) ACCENT else GRAY)
            if (agent.canBrowse) {
                val prompt = agent.allows("LOGIN") || agent.allows("RUN") || agent.status == AgentPhase.OFFLINE
                action(if (projectBusy) R.string.project_live else R.string.project_github, 16,
                    primary = projectBusy || !prompt) {
                    startActivity(Intent(this@MainActivity, ProjectsActivity::class.java))
                }
            }
            if (projectBusy) return
            if (agent.commit.isNotEmpty()) label("shipping.py  ·  " + agent.commit.take(10), 13, GRAY, top = 14, mono = true)
            if (agent.fixed) {
                label(getString(if (agent.status == AgentPhase.SAVED) R.string.agent_saved else R.string.agent_file),
                    14, ACCENT, top = 9, bold = true)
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
                label(it, 25, ACCENT, top = 13, mono = true, center = true, bold = true).apply {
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
        preview.label("+  total >= 10000", 17, ACCENT, top = 6, mono = true)
        label(getString(if (saved) R.string.done_note else R.string.pending_note), 14, GRAY, top = 19)
        if (!saved) action(R.string.patch, top = 24) { load(Screen.SAMPLE, Action.PATCH) }
        action(R.string.back, if (saved) 24 else 6, primary = saved) { goBack() }
    }
}
