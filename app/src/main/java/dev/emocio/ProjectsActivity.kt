package dev.emocio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.ColorStateList
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.graphics.drawable.RippleDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.text.style.RelativeSizeSpan
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.LinearLayout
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
import kotlin.math.roundToInt

private const val EXAMPLE = "Read README and propose appending a new line containing exactly Hello from Emocio! to README. Keep all original text and the trailing newline. Change nothing else."

class ProjectsActivity : Activity() {
    private val added = Color.rgb(145, 234, 169)
    private val removed = Color.rgb(255, 182, 179)
    private val Int.dp get() = (this * resources.displayMetrics.density).roundToInt()
    private lateinit var scroll: ScrollView
    private lateinit var body: LinearLayout
    private var logView: TextView? = null
    private var outputView: TextView? = null
    private var last: ProjectState? = null
    private var prompt = ""
    private val preview = ProjectPreview(
        schedule = { scroll.postDelayed(it, 100L) },
        remove = { scroll.removeCallbacks(it) },
        render = { next ->
            updateLive(next, last)
            last = next
        }
    )

    override fun attachBaseContext(base: Context) {
        val tag = base.getSharedPreferences("ui", MODE_PRIVATE).getString("locale", null)
        val config = Configuration(base.resources.configuration)
        if (tag != null) config.setLocale(Locale.forLanguageTag(tag))
        super.attachBaseContext(base.createConfigurationContext(config))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        body = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(20.dp, 4.dp, 20.dp, 36.dp)
        }
        scroll = ScrollView(this).apply {
            setBackgroundColor(black)
            if (Build.VERSION.SDK_INT >= 30) {
                if (Build.VERSION.SDK_INT < 35) {
                    @Suppress("DEPRECATION")
                    window.setDecorFitsSystemWindows(false)
                }
                setOnApplyWindowInsetsListener { v, insets ->
                    val pad = insets.getInsets(WindowInsets.Type.systemBars() or
                        WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                    v.setPadding(pad.left, pad.top, pad.right, pad.bottom)
                    insets
                }
            }
            addView(body)
        }
        setContentView(scroll)
    }

    override fun onStart() {
        super.onStart()
        LocalRuntime.observe(::show)
        show(LocalRuntime.state)
    }

    override fun onStop() {
        LocalRuntime.detach(::show)
        preview.cancel()
        super.onStop()
    }

    private fun panel(fill: Int = surface, border: Int = edge) = GradientDrawable().apply {
        cornerRadius = 10.dp.toFloat()
        setColor(fill)
        setStroke(1.dp, ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_focused), intArrayOf()),
            intArrayOf(accent, border)
        ))
    }

    private fun divider() {
        body.addView(View(this).apply { setBackgroundColor(edge) },
            LinearLayout.LayoutParams(-1, 1).apply { topMargin = 8.dp })
    }

    private fun <V : View> put(v: V, gap: Int = 10): V {
        body.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = gap.dp })
        return v
    }

    private fun label(value: CharSequence, color: Int = muted, size: Int = 15, mono: Boolean = false): TextView {
        val heading = size >= 18
        return put(TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            setLineSpacing(if (heading) 0f else 3.dp.toFloat(), 1f)
            typeface = when {
                mono -> Typeface.MONOSPACE
                heading -> EmocioStyle.font(context, 580)
                else -> EmocioStyle.font(context)
            }
            if (heading) {
                letterSpacing = -0.03f
                if (Build.VERSION.SDK_INT >= 28) isAccessibilityHeading = true
            }
            if (mono) {
                background = panel()
                setPadding(14.dp, 12.dp, 14.dp, 12.dp)
            }
        }, if (heading) 20 else 8)
    }

    private fun button(title: CharSequence, primary: Boolean = false, link: Boolean = false,
                       action: () -> Unit) = put(Button(this).apply {
        isAllCaps = false
        text = title
        textSize = 15f
        typeface = EmocioStyle.font(context, if (primary) 580 else 500)
        letterSpacing = -0.015f
        minHeight = 48.dp
        stateListAnimator = null
        setTextColor(when {
            primary -> ink
            link -> accent
            else -> white
        })
        val base = when {
            primary -> panel(white, white)
            link -> panel(black, black)
            else -> panel()
        }
        val ripple = if (primary) 0x22000000 else 0x22ffffff
        background = RippleDrawable(ColorStateList.valueOf(ripple), base, null)
        setPadding(14.dp, 12.dp, 14.dp, 12.dp)
        setOnClickListener { action() }
    }, if (link) 2 else 10)

    private fun field(hintId: Int, lines: Int, limit: Int) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filters = arrayOf(InputFilter.LengthFilter(limit))
        minLines = lines
        gravity = Gravity.TOP or Gravity.START
        background = panel()
        setPadding(14.dp, 16.dp, 14.dp, 16.dp)
        setTextColor(white)
        setHintTextColor(muted)
        typeface = EmocioStyle.font(context)
        textSize = 16f
        setHint(hintId)
    }

    private fun request(op: String, args: Map<String, Any> = emptyMap()) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(body.windowToken, 0)
        if (ThermalGuard.level >= 2 && op in setOf("open", "run"))
            Toast.makeText(this, R.string.thermal_restricted, Toast.LENGTH_LONG).show()
        else if (!LocalRuntime.project(op, args)) invalid()
    }

    private fun invalid() = Toast.makeText(this, R.string.project_bad, Toast.LENGTH_LONG).show()

    private fun connect() {
        val secret = field(R.string.project_token, 1, 260).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val input = FrameLayout(this).apply {
            setPadding(20.dp, 0, 20.dp, 8.dp)
            addView(secret, FrameLayout.LayoutParams(-1, -2))
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.project_connect)
            .setMessage(R.string.project_tokeninfo).setView(input)
            .setNegativeButton(android.R.string.cancel, null)
            .setPositiveButton(R.string.project_connect) { _, _ ->
                val token = secret.text.toString().trim()
                if (token.matches(Regex("github_pat_[A-Za-z0-9_]{20,240}")))
                    request("list", mapOf("token" to token))
                else invalid()
            }.create()
        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        dialog.setOnDismissListener { secret.text.clear() }
        dialog.show()
    }

    private fun picker(p: ProjectState) {
        label(getString(R.string.project_pick), white, 28)
        label(getString(R.string.project_browse))
        val query = put(field(R.string.project_hint, 1, 256)).apply { setText(p.query) }
        button(getString(R.string.project_search), true) {
            request("list", mapOf("query" to query.text.toString().trim()))
        }
        if (p.connected) button(getString(R.string.project_forget)) { request("forget") }
        else button(getString(R.string.project_connect)) { connect() }
        if (p.page == 0) button(getString(R.string.project_example), link = true) { request("list") }
        else if (p.repos.isEmpty()) label(getString(R.string.project_empty))
        if (p.repos.isNotEmpty()) divider()
        for (repo in p.repos) {
            val visibility = getString(if (repo.privateRepo) R.string.project_private else R.string.project_public)
            val row = SpannableString("${repo.name}\n$visibility  ·  ${repo.kb} KiB").apply {
                val start = repo.name.length + 1
                setSpan(ForegroundColorSpan(muted), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
                setSpan(RelativeSizeSpan(0.87f), start, length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            }
            button(row) { request("open", mapOf("name" to repo.name)) }.apply {
                gravity = Gravity.START or Gravity.CENTER_VERTICAL
                setLineSpacing(4.dp.toFloat(), 1f)
            }
        }
        fun page(n: Int) = request("list", mapOf("query" to p.query, "page" to n))
        if (p.page in 1..99 && p.repos.size == 10) button(getString(R.string.project_next)) { page(p.page + 1) }
        if (p.page > 1) button(getString(R.string.project_previous)) { page(p.page - 1) }
    }

    private fun composeTask(p: ProjectState, agent: AgentState) {
        if (agent.allows("LOGOUT")) {
            label(getString(R.string.project_info))
            val task = put(field(R.string.project_task, 4, 6000)).apply { setText(prompt) }
            button(getString(R.string.project_run), true) {
                val value = task.text.toString().trim()
                if (value.isEmpty() || value.toByteArray().size > 6000) invalid()
                else {
                    prompt = value
                    request("run", mapOf("prompt" to value))
                }
            }
            if (p.name == "octocat/Hello-World") {
                button(getString(R.string.project_suggest), link = true) { task.setText(EXAMPLE) }
            }
        } else {
            label(getString(R.string.project_auth))
            if (agent.allows("LOGIN")) button(getString(R.string.agent_login), true) {
                finish()
                LocalRuntime.send("LOGIN")
            }
        }
        button(getString(R.string.project_change)) { prompt = ""; request("close") }
    }

    private fun diff(text: String): SpannableString {
        val value = SpannableString(text)
        var offset = 0
        for (line in text.lineSequence()) {
            val color = when (line.firstOrNull()) {
                '+' -> added
                '-' -> removed
                '@' -> accent
                else -> null
            }
            if (color != null) value.setSpan(ForegroundColorSpan(color), offset,
                offset + line.length, Spanned.SPAN_EXCLUSIVE_EXCLUSIVE)
            offset += line.length + 1
        }
        return value
    }

    private fun status(p: ProjectState) {
        val message = when (p.result) {
            "ACCESS" -> R.string.project_access
            "RATE_LIMIT" -> R.string.project_rate
            "LIMIT" -> R.string.project_limit
            "NETWORK" -> R.string.project_network
            "GIT" -> R.string.project_git
            "AUTH" -> R.string.project_auth
            "CODEX" -> R.string.agent_task_error
            "INVALID", "PENDING" -> R.string.project_bad
            "cancelled" -> R.string.project_cancelled
            "applied" -> R.string.project_applied
            "discarded" -> R.string.project_discarded
            "done" -> if (p.changes == 0) R.string.project_finished else return
            else -> return
        }
        label(getString(message), if (p.result.first().isUpperCase()) removed else accent, 16)
    }

    private fun live(p: ProjectState) {
        label(getString(when (p.op) {
            "open" -> R.string.project_opening
            "list" -> R.string.project_loading
            "run" -> R.string.project_working
            else -> R.string.project_saving
        }), accent, 20)
        if (p.canCancel) button(getString(R.string.project_cancel)) { LocalRuntime.cancelProject() }
        if (p.cancelling) label(getString(R.string.project_cancelling))
        logView = label("", muted, 14, true)
        outputView = label("", white)
        updateLive(p)
    }

    private fun updateLive(p: ProjectState, previous: ProjectState? = null) {
        if (p.activity !== previous?.activity) {
            logView?.text = p.activity.trimEnd().lines().takeLast(7).joinToString("\n")
            logView?.visibility = if (p.activity.isBlank()) View.GONE else View.VISIBLE
        }
        if (p.output !== previous?.output) {
            outputView?.text = if (p.op == "run" && p.output.isBlank())
                getString(R.string.project_waiting) else p.output.takeLast(1600)
        }
    }

    private fun show(state: LocalState) {
        if (state.phase != LocalPhase.READY || !state.agent.canBrowse) {
            preview.cancel()
            finish()
            return
        }
        val p = state.project
        if (last === p) return // Returning from another app keeps the unsent draft.
        if (preview.defer(last, p)) return
        last = p
        if (p.result in setOf("done", "applied", "discarded")) prompt = ""
        scroll.keepScreenOn = p.busy
        body.removeAllViews()
        logView = null
        outputView = null
        button(getString(R.string.project_back), link = true) { finish() }.apply {
            gravity = Gravity.START or Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, 0)
            layoutParams.width = LinearLayout.LayoutParams.WRAP_CONTENT
        }
        divider()
        if (p.name.isNotEmpty()) {
            label(p.name, white, 24)
            label(getString(R.string.project_snapshot, p.head.take(10)), muted, 14)
        }
        status(p)
        when {
            p.busy -> live(p)
            p.name.isEmpty() -> picker(p)
            else -> {
                if (p.diff.isNotEmpty()) {
                    if (p.changes > 0) label(getString(R.string.project_review, p.changes), white, 18)
                    label(diff(p.visibleDiff), white, 14, true)
                }
                if (p.changes > 0) {
                    button(getString(R.string.project_apply), true) { request("apply") }
                    button(getString(R.string.project_discard)) { request("discard") }
                }
                if (p.output.isNotBlank()) {
                    label(getString(R.string.project_answer), white, 18)
                    label(p.output, white)
                }
                if (p.activity.isNotBlank()) label(p.activity.trimEnd(), muted, 14, true)
                if (p.changes == 0) {
                    if (p.output.isNotEmpty()) label(getString(R.string.project_again), white, 20)
                    composeTask(p, state.agent)
                }
            }
        }
        scroll.scrollTo(0, 0)
    }
}
