package eu.darken.apl.map.ui

import kotlinx.coroutines.Job

/**
 * The explanation of a replay note chip that was tapped last. A new tap replaces it instead of queueing behind it, and
 * it goes once its chip is no longer on screen.
 */
internal class ReplayNoteExplanations(private val launch: (String) -> Job) {
    private var note: ReplayNote? = null
    private var job: Job? = null

    fun show(note: ReplayNote, text: String) {
        job?.cancel()
        this.note = note
        job = launch(text)
    }

    /** [shown] holds the notes whose chips are on screen. */
    fun keepOnly(shown: Set<ReplayNote>) {
        val current = note ?: return
        if (current !in shown) clear()
    }

    fun clear() {
        job?.cancel()
        job = null
        note = null
    }
}
