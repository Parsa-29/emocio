package dev.emocio

import org.json.JSONObject
import java.util.Base64

data class GithubRepo(val name: String, val privateRepo: Boolean, val kb: Long)

val AgentState.canBrowse: Boolean
    get() = allows("LOGIN") || allows("LOGOUT") || status == AgentPhase.OFFLINE

/** Only session data. No credential, raw wire messages or saved instance state. */
data class ProjectState(
    val id: Int = 0,
    val op: String = "",
    val cancelling: Boolean = false,
    val result: String = "",
    val query: String = "",
    val page: Int = 0,
    val connected: Boolean = false,
    val repos: List<GithubRepo> = emptyList(),
    val name: String = "",
    val head: String = "",
    val files: Int = 0,
    val activity: String = "",
    val output: String = "",
    val finalAnswer: Boolean = false,
    val diff: String = "",
    val changes: Int = 0
) {
    override fun toString() = "ProjectState($id, $op)"
    val visibleDiff get() = diff.replace("\r", "␍")
    val busy get() = op.isNotEmpty()
    val canCancel get() = !cancelling && op in setOf("list", "open", "run")

    fun allows(action: String, signedIn: Boolean): Boolean {
        if (busy) return false
        if (changes > 0) return action == "discard" || (action == "apply" && diff.isNotEmpty())
        return when (action) {
            "list", "open" -> name.isEmpty()
            "run" -> signedIn && name.isNotEmpty()
            "close" -> name.isNotEmpty()
            "forget" -> connected
            else -> false
        }
    }

    fun start(action: String): ProjectState {
        val next = copy(id = id + 1, op = action, result = "", cancelling = false)
        return if (action in setOf("open", "run", "list"))
            next.copy(activity = "", output = "", diff = "", finalAnswer = false) else next
    }

    fun command(args: Map<String, Any>): String {
        val body = JSONObject(args).put("id", id).put("op", op).toString().toByteArray()
        return "PROJECT " + Base64.getEncoder().encodeToString(body)
    }

    fun append(kind: String, text: String): ProjectState = when (kind) {
        "delta" -> copy(output = (output + text).takeLast(24000))
        "answer" -> copy(output = ((if (finalAnswer) output else "") + text).take(24000), finalAnswer = true)
        "diff" -> copy(diff = (diff + text).also { check(it.length <= 32768) })
        "activity", "read", "propose" -> {
            val label = when (kind) { "read" -> "Read"; "propose" -> "Edit"; else -> "•" }
            copy(activity = (activity + label + "  " + text + "\n").takeLast(6000))
        }
        else -> error("Unknown update")
    }

    fun receive(encoded: String): ProjectState {
        val event = JSONObject(Base64.getDecoder().decode(encoded).decodeToString())
        check(busy && id == event.getInt("id"))
        val kind = event.getString("kind")
        val end = copy(op = "", result = kind, cancelling = false)
        if (kind == "error" || kind == "cancelled")
            return end.copy(result = event.optString("text", kind), diff = if (op == "run") "" else diff)
        return when (op to kind) {
            "list" to "list" -> {
                val items = event.getJSONArray("repos")
                check(items.length() <= 10)
                end.copy(query = event.getString("query"), page = event.getInt("page"),
                    connected = event.getBoolean("connected"),
                    repos = List(items.length()) { index ->
                        val row = items.getJSONObject(index)
                        GithubRepo(row.getString("name"), row.getBoolean("private"), row.getLong("size"))
                    })
            }
            "open" to "opened" -> end.copy(name = event.getString("name"),
                head = event.getString("head"), files = event.getInt("files"), activity = "")
            "run" to "done" -> end.copy(changes = event.getInt("changes").also {
                check(it in 0..8 && (it == 0 || diff.isNotEmpty()))
            })
            "apply" to "applied" -> end.copy(head = event.getString("head"), changes = 0,
                files = event.optInt("files", files))
            "discard" to "discarded" -> end.copy(changes = 0, diff = "")
            "close" to "closed" -> ProjectState(id = id, repos = repos, query = query,
                page = page, connected = connected)
            "forget" to "forgotten" -> ProjectState(id = id)
            else -> {
                check(op == "run" || (op == "open" && kind == "activity"))
                append(kind, event.getString("text"))
            }
        }
    }
}
