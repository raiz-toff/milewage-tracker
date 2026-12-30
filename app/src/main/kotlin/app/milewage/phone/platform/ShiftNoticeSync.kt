package app.milewage.phone.platform

import app.milewage.core.tracking.NoticeShiftRow
import app.milewage.core.tracking.shiftNotice
import app.milewage.data.StandaloneData
import app.milewage.tracking.TrackingController
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/**
 * Keeps the foreground shift notification and background movement-watcher unit in sync with
 * the driver's local profile and today's shifts.
 */
class ShiftNoticeSync(
    private val data: StandaloneData,
    private val tracking: TrackingController,
) {
    private data class Key(val id: String, val startedAt: Long, val localDate: String, val vehicle: String?)

    fun start(scope: CoroutineScope) {
        scope.launch {
            val running = data.runningShiftFlow()
                .map { r -> r?.let { Key(it.shift.id, it.shift.startedAt, it.shift.localDate, it.vehicle?.name) } }
                .distinctUntilChanged()
            combine(running, data.profileFlow()) { k, prof -> k to prof }.collectLatest { (k, prof) ->
                runCatching { tracking.setWatchUnit(prof.distanceUnit) }
                if (prof.onboardingDone) {
                    runCatching { tracking.ensureRunning() }
                }
                if (k == null) return@collectLatest
                runCatching {
                    val rows = data.store.shiftsInDateRange(k.localDate, k.localDate).map {
                        NoticeShiftRow(it.id, it.localDate, it.status.wire, it.distances?.totalM)
                    }
                    tracking.setNotice(
                        shiftNotice(k.id, k.startedAt, k.vehicle, rows, prof.distanceUnit, prof.timezone, prof.timeFormat),
                    )
                }
            }
        }
    }
}
