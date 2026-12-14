package app.rakho.export

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch

/**
 * At most one live run per export job in this process.
 *
 * The coordinator's lease cannot tell two runs of one process apart (they share its owner id),
 * so this bookkeeping decides which run a pause stops. Two rules keep it exact:
 * - a run is registered before its body starts, so a fast run can never leave a finished
 *   [Job] behind that later starts would return instead of running;
 * - a run removes only its own entry, so a cancelled run that is still unwinding cannot
 *   unregister the run that replaced it (which a pause would then miss).
 */
class RunRegistry(private val scope: CoroutineScope) {
    private val runs = HashMap<String, Job>()

    /** Returns the live run for [key], or starts [block] as its new run. */
    fun runOrGet(key: String, block: suspend () -> Unit): Job = synchronized(runs) {
        runs[key]?.takeIf { it.isActive }?.let { return it }
        lateinit var run: Job
        run = scope.launch(start = CoroutineStart.LAZY) {
            try {
                block()
            } finally {
                synchronized(runs) { if (runs[key] === run) runs.remove(key) }
            }
        }
        runs[key] = run
        run.start()
        run
    }

    /** Unregisters the run for [key] and returns it; a later [runOrGet] starts a fresh run. */
    fun remove(key: String): Job? = synchronized(runs) { runs.remove(key) }

    fun isRunning(key: String): Boolean = synchronized(runs) { runs[key]?.isActive == true }

    fun keys(): List<String> = synchronized(runs) { runs.keys.toList() }
}
