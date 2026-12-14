package app.rakho

import app.rakho.export.RunRegistry
import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class RunRegistryTest {

    @Test
    fun `a paused run that is still unwinding does not unregister the run that replaced it`() = runTest {
        val registry = RunRegistry(CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
        val unwound = CompletableDeferred<Unit>()
        // Run A: renders until cancelled, then takes a while to release the codec.
        val a = registry.runOrGet("job") {
            try {
                awaitCancellation()
            } finally {
                withContext(NonCancellable) { unwound.await() }
            }
        }
        advanceUntilIdle()

        // Pause: unregister and cancel A. Resume at once: B starts while A still unwinds.
        registry.remove("job")!!.cancel()
        val b = registry.runOrGet("job") { awaitCancellation() }
        advanceUntilIdle()
        assertThat(b).isNotSameInstanceAs(a)

        unwound.complete(Unit)
        advanceUntilIdle()
        assertThat(a.isCompleted).isTrue()

        // B must still be registered, or the next pause (app sent to the background) misses it.
        assertThat(registry.isRunning("job")).isTrue()
        assertThat(registry.keys()).containsExactly("job")
        assertThat(registry.remove("job")).isSameInstanceAs(b)
        b.cancel()
    }

    @Test
    fun `a run that finishes at once leaves nothing behind, so the next start runs again`() = runTest {
        val registry = RunRegistry(CoroutineScope(SupervisorJob() + UnconfinedTestDispatcher(testScheduler)))
        var runs = 0

        val first = registry.runOrGet("job") { runs++ }
        assertThat(first.isCompleted).isTrue()
        assertThat(registry.isRunning("job")).isFalse()
        assertThat(registry.keys()).isEmpty()

        registry.runOrGet("job") { runs++ }
        assertThat(runs).isEqualTo(2)
    }

    @Test
    fun `a second start while the job runs returns the same run instead of starting another`() = runTest {
        val registry = RunRegistry(CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
        var starts = 0
        val first = registry.runOrGet("job") { starts++; awaitCancellation() }
        val second = registry.runOrGet("job") { starts++; awaitCancellation() }
        advanceUntilIdle()

        assertThat(second).isSameInstanceAs(first)
        assertThat(starts).isEqualTo(1)
        first.cancel()
    }

    @Test
    fun `jobs are independent and a finished run unregisters itself`() = runTest {
        val registry = RunRegistry(CoroutineScope(SupervisorJob() + StandardTestDispatcher(testScheduler)))
        val done = CompletableDeferred<Unit>()
        registry.runOrGet("a") { done.await() }
        val b = registry.runOrGet("b") { awaitCancellation() }
        advanceUntilIdle()
        assertThat(registry.keys()).containsExactly("a", "b")

        done.complete(Unit)
        advanceUntilIdle()
        assertThat(registry.isRunning("a")).isFalse()
        assertThat(registry.keys()).containsExactly("b")
        assertThat(registry.remove("missing")).isNull()
        b.cancel()
    }
}
