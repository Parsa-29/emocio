package dev.emocio

import android.app.Activity
import android.app.AlertDialog
import android.content.Context
import android.content.res.Configuration
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.text.InputFilter
import android.text.InputType
import android.text.SpannableString
import android.text.Spanned
import android.text.style.ForegroundColorSpan
import android.view.Gravity
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inputmethod.EditorInfo
import android.view.inputmethod.InputMethodManager
import android.widget.Button
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import java.util.Locale
import kotlin.math.roundToInt

private const val EXAMPLE = "Read README and propose appending a new line containing exactly Hello from Emocio! to README. Keep all original text and the trailing newline. Change nothing else."

class ProjectsActivity : Activity() {
    private val mint = Color.rgb(101, 243, 202)
    private val ink = Color.rgb(10, 25, 29)
    private val white = Color.rgb(241, 247, 252)
    private val gray = Color.rgb(161, 177, 195)
    private val card = Color.rgb(18, 28, 40)
    private val alert = Color.rgb(255, 183, 143)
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
            setBackgroundColor(Color.rgb(10, 18, 27))
            if (Build.VERSION.SDK_INT >= 30) setOnApplyWindowInsetsListener { v, insets ->
                val pad = insets.getInsets(WindowInsets.Type.systemBars() or
                    WindowInsets.Type.displayCutout() or WindowInsets.Type.ime())
                v.setPadding(pad.left, pad.top, pad.right, pad.bottom)
                insets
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

    private fun surface(color: Int) = GradientDrawable().apply {
        cornerRadius = 14.dp.toFloat()
        setColor(color)
        if (color == card) setStroke(1.dp, Color.rgb(41, 55, 70))
    }

    private fun <V : View> put(v: V): V {
        body.addView(v, LinearLayout.LayoutParams(-1, -2).apply { topMargin = 10.dp })
        return v
    }

    private fun label(value: CharSequence, color: Int = gray, size: Int = 15, mono: Boolean = false) =
        put(TextView(this).apply {
            text = value
            textSize = size.toFloat()
            setTextColor(color)
            setLineSpacing(3.dp.toFloat(), 1f)
            if (size >= 20) setTypeface(typeface, Typeface.BOLD)
            if (mono) {
                typeface = Typeface.MONOSPACE
                background = surface(card)
                setPadding(14.dp, 12.dp, 14.dp, 12.dp)
            }
        })

    private fun button(title: String, primary: Boolean = false, action: () -> Unit) =
        put(Button(this).apply {
            isAllCaps = false
            text = title
            textSize = 15f
            minHeight = 50.dp
            setTextColor(if (primary) ink else mint)
            background = surface(if (primary) mint else card)
            setPadding(12.dp, 10.dp, 12.dp, 10.dp)
            setOnClickListener { action() }
        })

    private fun field(hintId: Int, lines: Int, limit: Int) = EditText(this).apply {
        inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS or
            (if (lines > 1) InputType.TYPE_TEXT_FLAG_MULTI_LINE else 0)
        isSaveEnabled = false
        importantForAutofill = View.IMPORTANT_FOR_AUTOFILL_NO_EXCLUDE_DESCENDANTS
        imeOptions = EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
        filters = arrayOf(InputFilter.LengthFilter(limit))
        minLines = lines
        gravity = Gravity.TOP or Gravity.START
        background = surface(card)
        setPadding(14.dp, 16.dp, 14.dp, 16.dp)
        setTextColor(white)
        setHintTextColor(gray)
        textSize = 16f
        setHint(hintId)
    }

    private fun request(op: String, args: Map<String, Any> = emptyMap()) {
        getSystemService(InputMethodManager::class.java).hideSoftInputFromWindow(body.windowToken, 0)
        if (!LocalRuntime.project(op, args)) invalid()
    }

    private fun invalid() = Toast.makeText(this, R.string.project_bad, Toast.LENGTH_LONG).show()

    private fun connect() {
        val secret = field(R.string.project_token, 1, 260).apply {
            inputType = InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
        }
        val dialog = AlertDialog.Builder(this).setTitle(R.string.project_connect)
            .setMessage(R.string.project_tokeninfo).setView(secret)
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
        label(getString(R.string.project_pick), white, 24)
        label(getString(R.string.project_browse))
        val query = put(field(R.string.project_hint, 1, 256)).apply { setText(p.query) }
        button(getString(R.string.project_search), true) {
            request("list", mapOf("query" to query.text.toString().trim()))
        }
        if (p.connected) button(getString(R.string.project_forget)) { request("forget") }
        else button(getString(R.string.project_connect)) { connect() }
        if (p.page == 0) button(getString(R.string.project_example)) { request("list") }
        else if (p.repos.isEmpty()) label(getString(R.string.project_empty))
        for (repo in p.repos) {
            val visibility = getString(if (repo.privateRepo) R.string.project_private else R.string.project_public)
            button(repo.name + "\n" + visibility + "  ·  " + repo.kb + " KiB") {
                request("open", mapOf("name" to repo.name))
            }.apply { gravity = Gravity.START or Gravity.CENTER_VERTICAL; setTextColor(white) }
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
                button(getString(R.string.project_suggest)) { task.setText(EXAMPLE) }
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
                '+' -> mint
                '-' -> alert
                '@' -> Color.rgb(145, 191, 255)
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
        label(getString(message), if (p.result.first().isUpperCase()) alert else mint, 16)
    }

    private fun live(p: ProjectState) {
        label(getString(when (p.op) {
            "open" -> R.string.project_opening
            "list" -> R.string.project_loading
            "run" -> R.string.project_working
            else -> R.string.project_saving
        }), mint, 20)
        if (p.canCancel) button(getString(R.string.project_cancel)) { LocalRuntime.cancelProject() }
        if (p.cancelling) label(getString(R.string.project_cancelling))
        logView = label("", gray, 14, true)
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
        button(getString(R.string.project_back)) { finish() }
        if (p.name.isNotEmpty()) {
            label(p.name, white, 22)
            label(getString(R.string.project_snapshot, p.head.take(10)), gray, 14)
        }
        status(p)
        when {
            p.busy -> live(p)
            p.name.isEmpty() -> picker(p)
            else -> {
                if (p.diff.isNotEmpty()) {
                    if (p.changes > 0) label(getString(R.string.project_review, p.changes), mint, 18)
                    label(diff(p.visibleDiff), white, 14, true)
                }
                if (p.changes > 0) {
                    button(getString(R.string.project_apply), true) { request("apply") }
                    button(getString(R.string.project_discard)) { request("discard") }
                }
                if (p.output.isNotBlank()) {
                    label(getString(R.string.project_answer), mint)
                    label(p.output, white)
                }
                if (p.activity.isNotBlank()) label(p.activity.trimEnd(), gray, 14, true)
                if (p.changes == 0) {
                    if (p.output.isNotEmpty()) label(getString(R.string.project_again), mint, 20)
                    composeTask(p, state.agent)
                }
            }
        }
        scroll.scrollTo(0, 0)
    }
}
