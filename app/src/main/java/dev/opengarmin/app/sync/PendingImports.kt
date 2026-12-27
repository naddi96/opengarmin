package dev.opengarmin.app.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.launch

/**
 * Tracks the database imports started by the current watch sync, so the sync
 * is reported as finished only once its files are stored. Main thread only.
 */
internal class PendingImports(private val scope: CoroutineScope) {
    private val jobs = ArrayList<Job>()

    fun track(job: Job) {
        jobs.removeAll { it.isCompleted }
        jobs += job
    }

    /** Runs [action] now when nothing is pending, otherwise after the last import. */
    fun whenIdle(action: () -> Unit) {
        if (jobs.none { !it.isCompleted }) {
            action()
            return
        }
        scope.launch {
            while (true) {
                val active = jobs.filter { !it.isCompleted }
                if (active.isEmpty()) break
                active.joinAll()
            }
            action()
        }
    }
}
