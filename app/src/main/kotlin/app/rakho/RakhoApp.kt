package app.rakho

import android.app.Application
import app.rakho.diagnostics.CrashReports
import kotlinx.coroutines.launch

class RakhoApp : Application() {
    val graph: AppGraph by lazy { AppGraph(this) }

    override fun onCreate() {
        super.onCreate()
        CrashReports.install(this)
        // A job that was rendering when the process died is marked interrupted so it can be resumed.
        graph.scope.launch { graph.coordinator.recoverAfterRestart() }
    }
}

val android.content.Context.graph: AppGraph get() = (applicationContext as RakhoApp).graph
