package dev.emocio

import android.app.Activity
import android.content.Context
import android.content.res.Configuration
import android.content.res.ColorStateList
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.view.Gravity
import android.view.View
import android.view.ViewGroup.LayoutParams.MATCH_PARENT
import android.view.ViewGroup.LayoutParams.WRAP_CONTENT
import android.view.WindowInsets
import android.widget.Button
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.LinearLayout.LayoutParams
import android.widget.ScrollView
import android.widget.TextView
import java.io.File
import java.io.IOException
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.roundToInt

private const val PREFS = "ui"
private const val LOCALE = "locale"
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

class MainActivity : Activity() {
    private lateinit var scroll: ScrollView
    private lateinit var content: LinearLayout
    private lateinit var report: DeviceReport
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
                stage = next
                error = if (stage == Stage.CONFLICT) R.string.conflict else message
                screen = when {
                    error != null -> Screen.REPORT
                    target == Screen.SAMPLE && stage == Stage.EMPTY -> Screen.REPORT
                    target != null -> target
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
                                    compact: Boolean = false, click: () -> Unit) {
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
        content.removeAllViews()
        content.brand()
        when (screen) {
            Screen.INTRO -> intro()
            Screen.REPORT -> summary()
            Screen.SAMPLE -> sample()
        }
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
        spacer(0.7f)
        art((h * 0.34f).roundToInt().coerceIn(148, 294))
        label(getString(R.string.title), if (ka) 27 else 33, top = 9, bold = true, center = true)
        label(getString(R.string.intro), 16, GRAY, top = 16, center = true)
        spacer(1f)
        action(R.string.start, 30) { load(Screen.REPORT) }
        label(getString(R.string.offline), 13, GRAY, top = 16, center = true)
        spacer(0.4f)
    }

    private fun LinearLayout.metric(name: Int, value: String) {
        val col = block(weight = 1f)
        col.label(getString(name), if (ka) 12 else 13, GRAY)
        col.label(value, if (value.length > 12) 16 else 19, top = 5, bold = true)
    }

    private fun capacity(bytes: Long?) = bytes?.let { DeviceCheck.displayBytes(it, resources.configuration.locales[0]) }
        ?: getString(R.string.unknown)

    private fun summary() = with(content) {
        block(top = 16, horizontal = true).apply {
            label(getString(R.string.device_title), if (ka) 22 else 26, bold = true, weight = 1f)
            action(R.string.again, primary = false, compact = true) { load(Screen.REPORT) }
        }
        val details = block(18, card = true)
        details.label(getString(if (report.virtual) R.string.virtual else R.string.device), 14, MINT, bold = true)
        details.block(top = 17, horizontal = true).apply {
            metric(R.string.android, getString(R.string.android_release, report.release))
            metric(R.string.arch, report.architecture ?: getString(R.string.unknown))
        }
        details.block(top = 18, horizontal = true).apply {
            metric(R.string.ram, capacity(report.ram))
            metric(R.string.space, capacity(report.free))
        }
        details.label(getString(if (report.virtual) R.string.virtual_note else R.string.device_note), 13, GRAY, top = 17)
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
            }, 17) { load(Screen.SAMPLE, Action.PREPARE) }
        }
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

    private fun LinearLayout.labRow(name: Int, status: LabStatus, passed: Int = R.string.lab_passed) {
        val (result, color) = when (status) {
            LabStatus.PASSED -> passed to MINT
            LabStatus.FAILED -> R.string.lab_failed to ALERT
            LabStatus.UNTESTED -> R.string.unchecked to GRAY
            LabStatus.SERVER -> R.string.lab_server to MINT
            LabStatus.CLI_ONLY -> R.string.lab_cli_only to WHITE
        }
        val row = block(top = 10, horizontal = true)
        row.label(getString(name), 14, GRAY, weight = 1f)
        row.label(getString(result), 14, color, weight = 1.6f, bold = true).gravity = Gravity.END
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
