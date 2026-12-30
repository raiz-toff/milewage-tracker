package app.milewage.phone

import android.content.Context
import app.milewage.data.StandaloneData
import app.milewage.data.prefs.UiPreferences
import app.milewage.phone.platform.ShiftNoticeSync
import app.milewage.phone.platform.TrackingRecorder
import app.milewage.tracking.TrackingController
import app.milewage.tracking.TrackingDependencies
import app.milewage.tracking.trackingDependencies
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.launch

class AppGraph(
    context: Context,
    private val scope: CoroutineScope,
) {
    private val appContext = context.applicationContext

    val uiPreferences = UiPreferences(appContext)

    val tracking: TrackingController by lazy { TrackingController.get(appContext) }

    val data: StandaloneData = StandaloneData.create(
        context = appContext,
        recorder = TrackingRecorder { tracking },
        scope = scope,
    )

    val trackingDependencies: TrackingDependencies = trackingDependencies(
        context = appContext,
        fixStore = data.fixStore,
        shiftCommands = data.shiftCommands,
        movementStore = data.movementStore,
        watchAllowed = { data.profile().onboardingDone },
    )

    fun start() {
        ShiftNoticeSync(data, tracking).start(scope)
        scope.launch {
            runCatching { data.closeUnfinishedIfStale() }
            runCatching { data.pruneOldRawData() }
            if (data.profile().onboardingDone) {
                runCatching { tracking.ensureRunning() }
            }
        }
    }
}
