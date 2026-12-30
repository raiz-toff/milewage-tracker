package app.milewage.phone.platform

import app.milewage.core.shift.Recorder
import app.milewage.core.tracking.Interruption
import app.milewage.core.tracking.TrackingMode
import app.milewage.tracking.TrackingController

class TrackingRecorder(private val controller: () -> TrackingController) : Recorder {
    private val c: TrackingController get() = controller()

    override suspend fun start(shiftClientId: String, startedAt: Long): Boolean =
        c.startShift(shiftClientId, startedAt) == TrackingController.StartResult.STARTED

    override suspend fun stop() = c.stopShift()

    override suspend fun recording(): String? = c.status.value.takeIf { it.mode == TrackingMode.RECORDING }?.shiftClientId

    override suspend fun interruptions(shiftClientId: String): List<Interruption> = c.interruptions(shiftClientId)

    override fun gnssOffsetMs(): Long? = c.gnssOffsetMs()

    override suspend fun detachMovement(movementId: String) = c.detachMovement(movementId)
}
