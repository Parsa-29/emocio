package dev.emocio

enum class Stage { EMPTY, PREPARED, APPLIED, CONFLICT, NO_SPACE }

/** Single, offline exercise with a stable identity. No Python or agent runs on the device. */
class TrialRunner(private val store: RunStore, private val source: String) {
    private val corrected = source.replace("total > 10000", "total >= 10000")

    init {
        require(source != corrected)
    }

    fun state(): Stage = when (store.read()) {
        null -> Stage.EMPTY
        source -> Stage.PREPARED
        corrected -> Stage.APPLIED
        else -> Stage.CONFLICT
    }

    fun prepare(bytes: Long?) = advance(Stage.EMPTY, source, bytes)

    fun applyPatch(bytes: Long?) = advance(Stage.PREPARED, corrected, bytes)

    private fun advance(expected: Stage, text: String, bytes: Long?): Stage {
        val actual = state()
        if (actual != expected) return actual
        if (!DeviceCheck.canRunSample(bytes)) return Stage.NO_SPACE
        store.write(text)
        return state()
    }
}
