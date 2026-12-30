package app.milewage.phone

import android.app.Application
import android.os.StrictMode
import androidx.lifecycle.DefaultLifecycleObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.ProcessLifecycleOwner
import app.milewage.data.prefs.UiPreferences
import app.milewage.tracking.TrackingDependencies
import app.milewage.tracking.TrackingDependenciesProvider
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class MileWageApp : Application(), TrackingDependenciesProvider {
    val scope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    val graph: AppGraph by lazy { AppGraph(this, scope) }

    val uiPreferences: UiPreferences get() = graph.uiPreferences

    override val trackingDependencies: TrackingDependencies get() = graph.trackingDependencies

    override fun onCreate() {
        super.onCreate()
        if (BuildConfig.DEBUG) {
            StrictMode.setThreadPolicy(StrictMode.ThreadPolicy.Builder().detectAll().penaltyLog().build())
        }
        graph.start()
        ProcessLifecycleOwner.get().lifecycle.addObserver(
            object : DefaultLifecycleObserver {
                override fun onStart(owner: LifecycleOwner) {
                    scope.launch {
                        if (graph.data.profile().onboardingDone) {
                            runCatching { graph.tracking.ensureRunning() }
                        }
                    }
                }
            },
        )
    }
}
