package dev.emocio

internal fun LocalPhase.refreshStorageAfter(previous: LocalPhase?) = this != previous && when (this) {
    LocalPhase.BOOTING, LocalPhase.READY, LocalPhase.STOPPED, LocalPhase.FAILED, LocalPhase.NO_SPACE -> true
    else -> false
}

/** Only coalesce previews of the same operation. The runtime still consumes every event. */
internal class ProjectPreview(
    private val schedule: (Runnable) -> Unit,
    private val remove: (Runnable) -> Unit,
    private val render: (ProjectState) -> Unit
) : Runnable {
    private var pending: ProjectState? = null

    fun defer(previous: ProjectState?, next: ProjectState): Boolean {
        if (!next.busy || previous?.op != next.op || next.id != previous.id || previous.cancelling != next.cancelling) {
            cancel()
            return false
        }
        val scheduled = pending != null
        pending = next
        if (!scheduled) schedule(this)
        return true
    }

    override fun run() {
        val latest = pending ?: return
        pending = null
        render(latest)
    }

    fun cancel() {
        if (pending != null) remove(this)
        pending = null
    }
}
