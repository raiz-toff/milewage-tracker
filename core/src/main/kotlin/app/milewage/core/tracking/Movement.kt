package app.milewage.core.tracking

import app.milewage.core.format.DistanceUnit
import app.milewage.core.format.formatDistance
import app.milewage.core.shift.RoutePoint
import app.milewage.core.shift.ShiftRun
import app.milewage.engine.Segmenter
import app.milewage.engine.ShiftInput
import app.milewage.engine.processShift

/** Lifecycle of a locally recorded background movement (never sent to the server unless claimed into a shift). */
enum class MovementStatus(val wire: String) {
    /** Currently capturing fixes as the phone moves. */
    RECORDING("recording"),

    /** Ended and waiting in the phone's movement log for the driver to claim or dismiss. */
    ENDED("ended"),

    /** Adopted into a running shift or saved as an ended shift. Its raw fixes were moved to the shift. */
    CLAIMED("claimed"),

    /** Dismissed by the driver (for example personal driving). */
    DISMISSED("dismissed"),
    ;

    companion object {
        fun of(wire: String): MovementStatus = entries.firstOrNull { it.wire == wire } ?: ENDED
    }
}

/**
 * One movement stretch recorded privately on the phone while no shift was running.
 * Nothing in the movement log ever leaves the phone unless the driver turns it into a shift.
 */
data class MovementRecord(
    val movementId: String,
    val status: MovementStatus,
    val startedAt: Long,
    val endedAt: Long? = null,
    val lastMovingAt: Long,
    /** Whole metres: live accumulator while [MovementStatus.RECORDING], track-engine total once [MovementStatus.ENDED]. */
    val distanceM: Long = 0,
    val fixCount: Int = 0,
    val route: List<RoutePoint> = emptyList(),
    val claimedShiftId: String? = null,
    val updatedAt: Long,
) {
    val recording: Boolean get() = status == MovementStatus.RECORDING
    val available: Boolean get() = status == MovementStatus.RECORDING || status == MovementStatus.ENDED
}

/** Battery and power-saver facts read from the phone so background watching protects low batteries. */
data class DevicePowerState(
    /** 0..100, or null when unknown. */
    val batteryLevel: Int? = null,
    val charging: Boolean = false,
    /** Android Battery Saver (`PowerManager.isPowerSaveMode`). */
    val powerSaveMode: Boolean = false,
) {
    companion object {
        /** Below or at this percentage (while unplugged), background GPS probing pauses automatically. */
        const val LOW_BATTERY_PAUSE_PCT = 15

        /** Once battery rises back to this percentage (or is plugged in), background watching resumes. */
        const val LOW_BATTERY_RESUME_PCT = 20
    }
}

/**
 * Power stage of [MovementWatcher] while no shift is running.
 *
 * - [SLEEPING]: 0 GPS requests, 0 periodic alarms; hardware significant-motion trigger + passive listener only.
 * - [LOW_BATTERY]: battery <= 15 % unplugged; 0 GPS, 0 sensor trigger, 0 alarms; passive listener only.
 * - [PROBING]: short 10 s duty-cycled GNSS look (aborts in 45 s indoors with no signal or 60 s if walking).
 * - [CAPTURING_MOVING]: confirmed vehicle/ride movement; 10 s (15 s in Battery Saver) duty-cycled GNSS with 30 s batching.
 * - [CAPTURING_STILL]: stopped at a pickup/dropoff/light after 150 s; 60 s sparse watch + motion trigger; closes after 20 min.
 */
enum class WatchPower {
    NONE,
    LOW_BATTERY,
    SLEEPING,
    PROBING,
    CAPTURING_MOVING,
    CAPTURING_STILL,
}

/** Low-importance silent ongoing notification state while [TrackingMode.WATCHING]. */
data class WatchNotice(
    val power: WatchPower,
    val activeStartedAt: Long? = null,
    /** Whole metres of the currently recording movement, bucketed so notifications update quietly. */
    val distanceText: String? = null,
    val capturing: Boolean = false,
) {
    companion object {
        /** Rounds live movement distance to 0.2-unit steps so the silent notification rarely updates. */
        fun of(power: WatchPower, startedAt: Long?, distanceM: Long, unit: DistanceUnit): WatchNotice {
            val capturing = power == WatchPower.CAPTURING_MOVING || power == WatchPower.CAPTURING_STILL
            if (!capturing) return WatchNotice(power = power)
            val stepM = if (unit == DistanceUnit.MI) 322L else 200L
            val bucketM = if (distanceM < stepM) distanceM else (distanceM / stepM) * stepM
            return WatchNotice(
                power = power,
                activeStartedAt = startedAt,
                distanceText = formatDistance(bucketM, unit),
                capturing = true,
            )
        }
    }
}

/** Thresholds of [MovementWatcher], tuned for near-zero idle battery drain and zero lost drive miles. */
data class WatcherConfig(
    /** Fast confirmation (cars, motorcycles, fast e-bikes): 3 usable fixes at >= 23.4 km/h (6.5 m/s). */
    val fastSpeedMps: Double = 6.5,
    val fastSpanMinMs: Long = 4_000L,
    val fastSpanMaxMs: Long = 120_000L,
    val fastStraightness: Double = 0.65,
    /** Two-fix fast confirmation when passive + GNSS cover >= 120 m at >= 6.5 m/s. */
    val fastPairMinDistanceM: Double = 120.0,
    /** Sustained confirmation (bicycles, scooters, slow city traffic): >= 13 km/h moving speed over >= 250 m. */
    val sustainedSpeedMps: Double = 13.0 / 3.6,
    val sustainedWindowMs: Long = 180_000L,
    val sustainedMinFixes: Int = 5,
    val sustainedMinMovingMs: Long = 60_000L,
    val sustainedMinNetM: Double = 250.0,
    /** A step at >= 10 km/h (2.8 m/s) keeps a probe alive and traces back to the drive's true start. */
    val promisingSpeedMps: Double = 2.8,
    /** Reaches back across red lights of up to 60 s to capture the very beginning of the drive. */
    val startPauseMs: Long = 60_000L,
    /** Implied speeds above 70 m/s (252 km/h) are GPS glitches. */
    val maxPlausibleSpeedMps: Double = 70.0,
    val stepJitterM: Double = 10.0,
    /** Passive / sparse move threshold while sleeping. */
    val sleepMinDisplacementM: Double = 60.0,
    val sleepTriggerSpeedMps: Double = 2.8,
    /** Passive fix speed (>= 16.2 km/h) or displacement (>= 200 m) that bypasses probe backoff immediately. */
    val strongPassiveSpeedMps: Double = 4.5,
    val strongPassiveDisplacementM: Double = 200.0,
    /** Abort indoor probes with no qualified GNSS fix after 45 s so the chip never hunts indoors. */
    val probeNoFixMs: Long = 45_000L,
    /** Abort walking / stationary probes after 60 s with < 75 m net move and no >= 10 km/h step. */
    val probeWalkingEvalMs: Long = 60_000L,
    val probeQuietMs: Long = 45_000L,
    val probeWalkingMaxNetM: Double = 75.0,
    /** Hard cap on any unconfirmed probe. */
    val probeMaxMs: Long = 180_000L,
    /** Exponential backoff after failed probes: 2m -> 4m -> 8m -> 15m (doubled in Battery Saver). */
    val backoffBaseMs: Long = 2 * 60_000L,
    val backoffMaxMs: Long = 15 * 60_000L,
    val backoffResetMs: Long = 90 * 60_000L,
    /** Pre-confirmation GNSS buffer so confirmed drives keep every fix from t=0. */
    val preBufferMaxMs: Long = 10 * 60_000L,
    val preBufferMaxFixes: Int = 200,
    /** In-movement stillness: drop to 60 s sparse watch after 150 s at a restaurant or stop. */
    val stopStillTimeoutMs: Long = 150_000L,
    val stopNoSignalMs: Long = 180_000L,
    val stopRadiusM: Double = 40.0,
    val wakeSpeedMps: Double = 2.5,
    /** End the movement and return to 0-GPS SLEEPING after 20 minutes parked (or 20 minutes no signal). */
    val endMovementStillMs: Long = 20 * 60_000L,
    val endMovementNoSignalMs: Long = 20 * 60_000L,
    /** Minimum engine distance (250 m) for a finished movement to be kept in the log. */
    val minSavedDistanceM: Long = 250L,
    /** Unclaimed movements older than 14 days are automatically pruned. */
    val retentionMs: Long = 14 * 86_400_000L,
)

sealed interface WatcherEvent {
    /** A real vehicle/ride movement was confirmed; [preBuffered] holds all fixes from [startedAtMs] onward. */
    data class MovementConfirmed(val startedAtMs: Long, val lastMovingAtMs: Long, val preBuffered: List<Sample>) : WatcherEvent

    /** Fixes arrived during an active movement; [lastMovingAtMs] is updated when movement continues. */
    data class MovementProgress(val lastMovingAtMs: Long) : WatcherEvent

    /** The driver has been parked for [WatcherConfig.endMovementStillMs]; finalize the movement at [endedAtMs]. */
    data class MovementEnded(val endedAtMs: Long, val reason: String) : WatcherEvent

    /** A short probe started or ended without confirming a drive. */
    data class ProbeChanged(val started: Boolean, val reason: String) : WatcherEvent
}

/**
 * Pure-Kotlin 4-stage adaptive movement detector and lifecycle tracker.
 *
 * Designed for minimal battery impact without Google Play Services or `ACTIVITY_RECOGNITION`:
 * - Sleeps at 0 % GPS (hardware `TYPE_SIGNIFICANT_MOTION` + zero-power `PASSIVE_PROVIDER` only).
 * - Aborts indoor satellite searches in 45 s and walking triggers in 60 s with exponential backoff.
 * - Suspends GPS probing automatically when battery is <= 15 % unplugged.
 * - Buffers probe fixes from the first movement so 0.0 km are lost when a drive confirms.
 * - Drops to sparse 60 s duty-cycled watch during 2.5–20 min delivery stops so one shift stays one movement.
 */
class MovementWatcher(val config: WatcherConfig = WatcherConfig()) {
    var power: WatchPower = WatchPower.NONE
        private set

    private var enabled = false
    private var pausedForShift = false
    private var lowBatteryLatched = false
    private var powerSaveMode = false

    // Sleeping & probe state
    private var sleepAnchor: Sample? = null
    private var probeStartedAtMs: Long = 0L
    private var lastPromisingAtMs: Long = 0L
    private var failedProbes: Int = 0
    private var lastFailedAtMs: Long = Long.MIN_VALUE / 2
    private var backoffUntilMs: Long = Long.MIN_VALUE / 2
    private val preBuffer = ArrayList<Sample>()

    // Active capturing state
    var movementStartedAtMs: Long? = null
        private set
    var lastMovingAtMs: Long = 0L
        private set
    private var stillAnchor: Sample? = null
    private var stillSinceMs: Long? = null
    private var fullSinceMs: Long = 0L
    private var lastUsableAtMs: Long = Long.MIN_VALUE / 2

    fun configure(
        enabled: Boolean,
        shiftRunning: Boolean,
        devicePower: DevicePowerState,
        nowMs: Long,
        resumingActiveMovementStartMs: Long? = null,
        resumingLastMovingAtMs: Long? = null,
    ): List<WatcherEvent> {
        val out = ArrayList<WatcherEvent>()
        this.enabled = enabled
        this.pausedForShift = shiftRunning
        this.powerSaveMode = devicePower.powerSaveMode
        updateLowBatteryLatch(devicePower)

        if (!enabled || shiftRunning) {
            if (power == WatchPower.CAPTURING_MOVING || power == WatchPower.CAPTURING_STILL) {
                val endAt = if (lastMovingAtMs > 0L) lastMovingAtMs else nowMs
                out += WatcherEvent.MovementEnded(endAt, if (shiftRunning) "shift_started" else "disabled")
            }
            clearActive()
            preBuffer.clear()
            power = WatchPower.NONE
            return out
        }

        if (resumingActiveMovementStartMs != null && movementStartedAtMs == null) {
            val lastMove = resumingLastMovingAtMs ?: resumingActiveMovementStartMs
            if (nowMs - lastMove < config.endMovementStillMs) {
                movementStartedAtMs = resumingActiveMovementStartMs
                lastMovingAtMs = lastMove
                stillSinceMs = lastMove
                fullSinceMs = nowMs
                lastUsableAtMs = nowMs
                power = if (lowBatteryLatched) WatchPower.LOW_BATTERY else WatchPower.CAPTURING_MOVING
                return out
            }
        }

        if (lowBatteryLatched) {
            if (power == WatchPower.PROBING) {
                preBuffer.clear()
                out += WatcherEvent.ProbeChanged(started = false, reason = "low_battery")
            } else if (power == WatchPower.CAPTURING_MOVING || power == WatchPower.CAPTURING_STILL) {
                val endAt = if (lastMovingAtMs > 0L) lastMovingAtMs else nowMs
                clearActive()
                out += WatcherEvent.MovementEnded(endAt, "low_battery")
            }
            power = WatchPower.LOW_BATTERY
            return out
        }

        if (power == WatchPower.NONE || power == WatchPower.LOW_BATTERY) {
            power = if (movementStartedAtMs != null) WatchPower.CAPTURING_MOVING else WatchPower.SLEEPING
        }
        return out
    }

    fun onDevicePowerChanged(devicePower: DevicePowerState, nowMs: Long): List<WatcherEvent> {
        powerSaveMode = devicePower.powerSaveMode
        val wasLow = lowBatteryLatched
        updateLowBatteryLatch(devicePower)
        if (wasLow == lowBatteryLatched) return emptyList()
        return configure(enabled, pausedForShift, devicePower, nowMs)
    }

    /** Drops any active capture without emitting [WatcherEvent.MovementEnded] (when adopted straight into a shift). */
    fun detachForShiftAdoption() {
        clearActive()
        preBuffer.clear()
        pausedForShift = true
        power = WatchPower.NONE
    }

    fun onSignificantMotion(nowMs: Long): List<WatcherEvent> {
        if (!enabled || pausedForShift || lowBatteryLatched) return emptyList()
        return when (power) {
            WatchPower.SLEEPING -> {
                if (failedProbes > 0 && nowMs - lastFailedAtMs >= config.backoffResetMs) {
                    failedProbes = 0
                    backoffUntilMs = Long.MIN_VALUE / 2
                }
                if (nowMs < backoffUntilMs) return emptyList()
                startProbe(nowMs, "significant_motion")
            }
            WatchPower.CAPTURING_STILL -> {
                power = WatchPower.CAPTURING_MOVING
                fullSinceMs = nowMs
                emptyList()
            }
            else -> emptyList()
        }
    }

    fun onSample(s: Sample): List<WatcherEvent> {
        if (!enabled || pausedForShift) return emptyList()
        return when (power) {
            WatchPower.NONE -> emptyList()
            WatchPower.LOW_BATTERY -> onPassiveWhileLowBattery(s)
            WatchPower.SLEEPING -> onSleepingSample(s)
            WatchPower.PROBING -> onProbingSample(s)
            WatchPower.CAPTURING_MOVING, WatchPower.CAPTURING_STILL -> onCapturingSample(s)
        }
    }

    fun onTick(nowMs: Long): List<WatcherEvent> {
        if (!enabled || pausedForShift) return emptyList()
        return when (power) {
            WatchPower.PROBING -> evaluateProbeTimeout(nowMs)
            WatchPower.CAPTURING_MOVING, WatchPower.CAPTURING_STILL -> evaluateCaptureTimeouts(nowMs, fixInRadius = false)
            else -> emptyList()
        }
    }

    /** Next deadline requiring an alarm/timer wakeup; **null** in [WatchPower.SLEEPING] and [WatchPower.LOW_BATTERY]! */
    fun nextDeadlineMs(): Long? {
        if (!enabled || pausedForShift) return null
        return when (power) {
            WatchPower.NONE, WatchPower.LOW_BATTERY, WatchPower.SLEEPING -> null
            WatchPower.PROBING -> {
                val hasGnssFix = preBuffer.any { it.qualified && it.atMs >= probeStartedAtMs }
                val c = ArrayList<Long>(3)
                if (!hasGnssFix) c += probeStartedAtMs + config.probeNoFixMs
                c += maxOf(probeStartedAtMs + config.probeWalkingEvalMs, lastPromisingAtMs + config.probeQuietMs)
                c += probeStartedAtMs + config.probeMaxMs
                c.minOrNull()
            }
            WatchPower.CAPTURING_MOVING -> {
                val c = ArrayList<Long>(2)
                c += maxOf(lastUsableAtMs, fullSinceMs) + config.stopNoSignalMs
                val since = stillSinceMs ?: lastMovingAtMs
                c += since + config.endMovementStillMs
                c.minOrNull()
            }
            WatchPower.CAPTURING_STILL -> {
                val since = stillSinceMs ?: lastMovingAtMs
                minOf(since + config.endMovementStillMs, maxOf(lastUsableAtMs, since) + config.endMovementNoSignalMs)
            }
        }
    }

    // ------------------------------------------------------------ internal stages

    private fun updateLowBatteryLatch(d: DevicePowerState) {
        val lvl = d.batteryLevel
        lowBatteryLatched = when {
            d.charging || lvl == null -> false
            lvl <= DevicePowerState.LOW_BATTERY_PAUSE_PCT -> true
            lowBatteryLatched && lvl < DevicePowerState.LOW_BATTERY_RESUME_PCT -> true
            else -> false
        }
    }

    private fun onPassiveWhileLowBattery(s: Sample): List<WatcherEvent> {
        // Zero-power passive collection: only if another app (Maps/Uber) is already running GNSS at driving speed!
        if (!s.qualified) return emptyList()
        pushPreBuffer(s)
        val confirmation = checkConfirmed() ?: return emptyList()
        // Even in low battery, passive fixes cost 0 mW; if confirmed, we can record passive fixes without turning GPS on,
        // or keep them buffered. Keeping power = LOW_BATTERY avoids turning on our own GNSS request while still saving fixes!
        if (movementStartedAtMs == null) {
            movementStartedAtMs = confirmation.first
            lastMovingAtMs = confirmation.second
            return listOf(WatcherEvent.MovementConfirmed(confirmation.first, confirmation.second, ArrayList(preBuffer)).also { preBuffer.clear() })
        }
        lastMovingAtMs = s.atMs
        return listOf(WatcherEvent.MovementProgress(lastMovingAtMs))
    }

    private fun onSleepingSample(s: Sample): List<WatcherEvent> {
        if (s.qualified) pushPreBuffer(s)
        // Did passive GNSS fixes from another app (Maps, Uber, DoorDash) already confirm a drive directly?
        if (s.qualified) {
            checkConfirmed()?.let { (startAt, lastMoveAt) ->
                return enterCapturing(startAt, lastMoveAt, s)
            }
        }
        val anchor = sleepAnchor
        if (anchor == null) {
            if (s.qualified) sleepAnchor = s
            val fastNow = s.qualified && (s.speedMps ?: 0.0) >= config.sleepTriggerSpeedMps
            return if (fastNow && canStartProbe(s.atMs, strong = (s.speedMps ?: 0.0) >= config.strongPassiveSpeedMps)) {
                startProbe(s.atMs, "passive_speed")
            } else {
                emptyList()
            }
        }
        val distM = anchor.metresTo(s)
        val dtS = (s.atMs - anchor.atMs) / 1000.0
        val impliedMps = if (dtS >= 1.0) distM / dtS else 0.0
        val speedMps = s.speedMps ?: impliedMps
        val moved = distM > maxOf(config.sleepMinDisplacementM, anchor.accuracyM + s.accuracyM)
        val fast = s.qualified && speedMps >= config.sleepTriggerSpeedMps && impliedMps <= config.maxPlausibleSpeedMps
        val strong = s.qualified && (
            (s.speedMps ?: 0.0) >= config.strongPassiveSpeedMps ||
                (distM >= config.strongPassiveDisplacementM && impliedMps in config.sleepTriggerSpeedMps..config.maxPlausibleSpeedMps)
            )
        if (s.qualified && moved) sleepAnchor = s
        if ((moved || fast) && canStartProbe(s.atMs, strong)) {
            return startProbe(s.atMs, if (strong) "strong_passive" else "passive_move")
        }
        return emptyList()
    }

    private fun canStartProbe(nowMs: Long, strong: Boolean): Boolean {
        if (failedProbes > 0 && nowMs - lastFailedAtMs >= config.backoffResetMs) {
            failedProbes = 0
            backoffUntilMs = Long.MIN_VALUE / 2
        }
        return strong || nowMs >= backoffUntilMs
    }

    private fun startProbe(nowMs: Long, reason: String): List<WatcherEvent> {
        power = WatchPower.PROBING
        probeStartedAtMs = nowMs
        lastPromisingAtMs = nowMs
        return listOf(WatcherEvent.ProbeChanged(started = true, reason = reason))
    }

    private fun onProbingSample(s: Sample): List<WatcherEvent> {
        if (s.qualified) {
            val prev = preBuffer.lastOrNull { it.qualified }
            pushPreBuffer(s)
            val stepSpeed = stepSpeedMps(prev, s)
            if ((s.speedMps ?: 0.0) >= config.promisingSpeedMps || stepSpeed >= config.promisingSpeedMps) {
                lastPromisingAtMs = s.atMs
            }
            checkConfirmed()?.let { (startAt, lastMoveAt) ->
                return enterCapturing(startAt, lastMoveAt, s)
            }
        }
        return evaluateProbeTimeout(s.atMs)
    }

    private fun evaluateProbeTimeout(nowMs: Long): List<WatcherEvent> {
        if (power != WatchPower.PROBING) return emptyList()
        val probeFixes = preBuffer.filter { it.qualified && it.atMs >= probeStartedAtMs }
        if (probeFixes.isEmpty() && nowMs - probeStartedAtMs >= config.probeNoFixMs) {
            return failProbe(nowMs, "indoor_no_signal")
        }
        if (nowMs - probeStartedAtMs >= config.probeWalkingEvalMs && nowMs - lastPromisingAtMs >= config.probeQuietMs) {
            val first = probeFixes.firstOrNull()
            val last = probeFixes.lastOrNull()
            val netM = if (first != null && last != null) first.metresTo(last) else 0.0
            if (netM < config.probeWalkingMaxNetM) {
                return failProbe(nowMs, "walking_or_still")
            }
        }
        if (nowMs - probeStartedAtMs >= config.probeMaxMs) {
            return failProbe(nowMs, "timeout")
        }
        return emptyList()
    }

    private fun failProbe(nowMs: Long, reason: String): List<WatcherEvent> {
        failedProbes++
        lastFailedAtMs = nowMs
        val shiftBits = (failedProbes - 1).coerceIn(0, 10)
        val mult = if (powerSaveMode) 2L else 1L
        val backoff = minOf(config.backoffMaxMs * mult, (config.backoffBaseMs * mult) shl shiftBits)
        backoffUntilMs = nowMs + backoff
        sleepAnchor = preBuffer.lastOrNull { it.qualified } ?: sleepAnchor
        // Keep only the very last qualified fix as anchor; drop the unconfirmed probe buffer.
        preBuffer.clear()
        power = WatchPower.SLEEPING
        return listOf(WatcherEvent.ProbeChanged(started = false, reason = reason))
    }

    private fun enterCapturing(startedAtMs: Long, lastMoveAt: Long, latest: Sample): List<WatcherEvent> {
        failedProbes = 0
        backoffUntilMs = Long.MIN_VALUE / 2
        power = WatchPower.CAPTURING_MOVING
        movementStartedAtMs = startedAtMs
        lastMovingAtMs = lastMoveAt
        stillAnchor = latest.takeIf { it.qualified }
        stillSinceMs = lastMoveAt
        fullSinceMs = latest.atMs
        lastUsableAtMs = latest.atMs
        val buffered = preBuffer.filter { it.atMs >= startedAtMs - 15_000L }
        preBuffer.clear()
        return listOf(WatcherEvent.MovementConfirmed(startedAtMs, lastMoveAt, buffered))
    }

    private fun onCapturingSample(s: Sample): List<WatcherEvent> {
        val out = ArrayList<WatcherEvent>()
        if (s.qualified && s.atMs > lastUsableAtMs) lastUsableAtMs = s.atMs
        val a = stillAnchor
        if (a == null) {
            if (s.qualified) {
                stillAnchor = s
                if (stillSinceMs == null) stillSinceMs = s.atMs
                if ((s.speedMps ?: 0.0) >= config.wakeSpeedMps) {
                    lastMovingAtMs = s.atMs
                    stillSinceMs = s.atMs
                    out += WatcherEvent.MovementProgress(lastMovingAtMs)
                }
            }
            return out + evaluateCaptureTimeouts(s.atMs, fixInRadius = false)
        }
        val moved = a.metresTo(s) > maxOf(config.stopRadiusM, a.accuracyM + s.accuracyM)
        val fast = s.qualified && (s.speedMps ?: 0.0) >= config.wakeSpeedMps
        if (moved || fast) {
            stillAnchor = if (s.qualified) s else null
            stillSinceMs = s.atMs
            lastMovingAtMs = s.atMs
            if (power == WatchPower.CAPTURING_STILL) {
                power = WatchPower.CAPTURING_MOVING
                fullSinceMs = s.atMs
            }
            out += WatcherEvent.MovementProgress(lastMovingAtMs)
        }
        return out + evaluateCaptureTimeouts(s.atMs, fixInRadius = s.qualified && !moved && !fast)
    }

    private fun evaluateCaptureTimeouts(nowMs: Long, fixInRadius: Boolean): List<WatcherEvent> {
        val out = ArrayList<WatcherEvent>()
        val since = stillSinceMs ?: lastMovingAtMs
        // 1. Complete end of movement after 20 minutes still (or 20 minutes without any usable fix).
        val endedStill = nowMs - since >= config.endMovementStillMs && (fixInRadius || power == WatchPower.CAPTURING_STILL)
        val endedNoSignal = nowMs - maxOf(lastUsableAtMs, since) >= config.endMovementNoSignalMs
        if (endedStill || endedNoSignal) {
            val endAt = if (lastMovingAtMs > 0L) lastMovingAtMs else nowMs
            val anchor = stillAnchor
            clearActive()
            sleepAnchor = anchor
            power = if (lowBatteryLatched) WatchPower.LOW_BATTERY else WatchPower.SLEEPING
            out += WatcherEvent.MovementEnded(endAt, if (endedStill) "parked" else "no_signal")
            return out
        }
        // 2. Drop from 10 s GNSS to 60 s sparse watch during delivery stops (after 150 s still or 180 s indoor no-signal).
        if (power == WatchPower.CAPTURING_MOVING) {
            val stillAtStop = fixInRadius && nowMs - maxOf(since, fullSinceMs) >= config.stopStillTimeoutMs
            val indoorStop = nowMs - maxOf(lastUsableAtMs, fullSinceMs) >= config.stopNoSignalMs
            if (stillAtStop || indoorStop) {
                power = WatchPower.CAPTURING_STILL
            }
        }
        return out
    }

    private fun checkConfirmed(): Pair<Long, Long>? {
        val usable = preBuffer.filter { it.qualified }
        if (usable.size < 2) return null

        // 1. Fast vehicle confirmation: 3 usable fixes in a row at >= 6.5 m/s with straightness >= 0.65.
        if (usable.size >= 3) {
            val a = usable[usable.size - 3]
            val b = usable[usable.size - 2]
            val c = usable[usable.size - 1]
            val spanMs = c.atMs - a.atMs
            if (spanMs in config.fastSpanMinMs..config.fastSpanMaxMs) {
                val v1 = effectiveSpeedMps(a, b)
                val v2 = effectiveSpeedMps(b, c)
                val pathM = a.metresTo(b) + b.metresTo(c)
                val netM = a.metresTo(c)
                val straightEnough = pathM > 25.0 && netM >= pathM * config.fastStraightness
                if (v1 >= config.fastSpeedMps && v2 >= config.fastSpeedMps && straightEnough) {
                    return traceMovementStart(usable, usable.size - 3) to c.atMs
                }
            }
        }

        // 2. Fast pair (for example passive + first probe fix >= 120 m apart at >= 6.5 m/s).
        val prev = usable[usable.size - 2]
        val last = usable.last()
        val pairDtMs = last.atMs - prev.atMs
        val pairDistM = prev.metresTo(last)
        if (pairDtMs in config.fastSpanMinMs..config.fastSpanMaxMs && pairDistM >= config.fastPairMinDistanceM) {
            val v = effectiveSpeedMps(prev, last)
            if (v >= config.fastSpeedMps && (last.speedMps == null || last.speedMps >= config.promisingSpeedMps)) {
                return traceMovementStart(usable, usable.size - 2) to last.atMs
            }
        }

        // 3. Sustained confirmation (bicycles, scooters, heavy stop-and-go city traffic).
        val windowStart = last.atMs - config.sustainedWindowMs
        val win = usable.filter { it.atMs >= windowStart }
        if (win.size >= config.sustainedMinFixes) {
            var movingMs = 0L
            var movingDistM = 0.0
            var firstMovingIdx = -1
            for (i in 1 until win.size) {
                val p = win[i - 1]
                val q = win[i]
                val dt = q.atMs - p.atMs
                if (dt <= 0L) continue
                val d = p.metresTo(q)
                val implied = d / (dt / 1000.0)
                if (implied > config.maxPlausibleSpeedMps) continue
                val v = maxOf(implied, q.speedMps ?: 0.0)
                val jitter = maxOf(config.stepJitterM, maxOf(p.accuracyM, q.accuracyM) * 0.5)
                if (v >= config.promisingSpeedMps && d >= jitter) {
                    movingMs += dt
                    movingDistM += d
                    if (firstMovingIdx < 0) firstMovingIdx = i - 1
                }
            }
            val netM = win.first().metresTo(win.last())
            val avgMovingMps = if (movingMs > 0L) movingDistM / (movingMs / 1000.0) else 0.0
            if (movingMs >= config.sustainedMinMovingMs &&
                avgMovingMps >= config.sustainedSpeedMps &&
                netM >= config.sustainedMinNetM &&
                firstMovingIdx >= 0
            ) {
                val idxInUsable = usable.indexOf(win[firstMovingIdx]).coerceAtLeast(0)
                return traceMovementStart(usable, idxInUsable) to last.atMs
            }
        }
        return null
    }

    /** Walks backward to include the start of acceleration and brief red-light stops. */
    private fun traceMovementStart(usable: List<Sample>, confirmedStartIdx: Int): Long {
        var idx = confirmedStartIdx
        while (idx > 0) {
            val prev = usable[idx - 1]
            val cur = usable[idx]
            val dt = cur.atMs - prev.atMs
            if (dt <= 0L || dt > config.startPauseMs) break
            val d = prev.metresTo(cur)
            val implied = d / (dt / 1000.0)
            if (implied > config.maxPlausibleSpeedMps) break
            val moving = implied >= config.promisingSpeedMps || (cur.speedMps ?: 0.0) >= config.promisingSpeedMps || d >= 20.0
            if (!moving) break
            idx--
        }
        return usable[idx].atMs
    }

    private fun stepSpeedMps(a: Sample?, b: Sample): Double {
        if (a == null) return 0.0
        val dtS = (b.atMs - a.atMs) / 1000.0
        if (dtS < 1.0) return 0.0
        val v = a.metresTo(b) / dtS
        return if (v <= config.maxPlausibleSpeedMps) v else 0.0
    }

    private fun effectiveSpeedMps(a: Sample, b: Sample): Double {
        val dtS = (b.atMs - a.atMs) / 1000.0
        if (dtS < 1.0) return 0.0
        val implied = a.metresTo(b) / dtS
        if (implied > config.maxPlausibleSpeedMps) return 0.0
        val reported = b.speedMps?.takeIf { it <= config.maxPlausibleSpeedMps }
        // Require implied speed to back up reported speed so a stationary Doppler spike cannot false-confirm.
        return if (reported != null) minOf(maxOf(reported, implied), implied * 1.5 + 1.5) else implied
    }

    private fun pushPreBuffer(s: Sample) {
        preBuffer.add(s)
        val cutoff = s.atMs - config.preBufferMaxMs
        while (preBuffer.isNotEmpty() && (preBuffer[0].atMs < cutoff || preBuffer.size > config.preBufferMaxFixes)) {
            preBuffer.removeAt(0)
        }
    }

    private fun clearActive() {
        movementStartedAtMs = null
        lastMovingAtMs = 0L
        stillAnchor = null
        stillSinceMs = null
        fullSinceMs = 0L
        lastUsableAtMs = Long.MIN_VALUE / 2
    }

    fun snapshot(): String = Snapshot.Builder()
        .put("v", 1)
        .put("power", power.name)
        .put("lowBattery", lowBatteryLatched)
        .put("sleepAnchor", Snapshot.encodeSample(sleepAnchor))
        .put("probeStart", probeStartedAtMs)
        .put("lastPromising", lastPromisingAtMs)
        .put("failedProbes", failedProbes)
        .put("lastFailed", lastFailedAtMs)
        .put("backoffUntil", backoffUntilMs)
        .put("moveStart", movementStartedAtMs)
        .put("lastMoving", lastMovingAtMs)
        .put("stillAnchor", Snapshot.encodeSample(stillAnchor))
        .put("stillSince", stillSinceMs)
        .put("fullSince", fullSinceMs)
        .put("lastUsable", lastUsableAtMs)
        .put("preBuffer", Snapshot.encodeSamples(preBuffer))
        .encode()

    companion object {
        fun restore(text: String?, config: WatcherConfig = WatcherConfig()): MovementWatcher {
            val w = MovementWatcher(config)
            val s = Snapshot.decode(text)
            if (s.int("v") != 1) return w
            w.power = WatchPower.entries.firstOrNull { it.name == s.string("power") } ?: WatchPower.NONE
            w.lowBatteryLatched = s.bool("lowBattery") ?: false
            w.sleepAnchor = Snapshot.decodeSample(s.string("sleepAnchor"))
            w.probeStartedAtMs = s.long("probeStart") ?: 0L
            w.lastPromisingAtMs = s.long("lastPromising") ?: 0L
            w.failedProbes = s.int("failedProbes") ?: 0
            w.lastFailedAtMs = s.long("lastFailed") ?: (Long.MIN_VALUE / 2)
            w.backoffUntilMs = s.long("backoffUntil") ?: (Long.MIN_VALUE / 2)
            w.movementStartedAtMs = s.long("moveStart")
            w.lastMovingAtMs = s.long("lastMoving") ?: 0L
            w.stillAnchor = Snapshot.decodeSample(s.string("stillAnchor"))
            w.stillSinceMs = s.long("stillSince")
            w.fullSinceMs = s.long("fullSince") ?: 0L
            w.lastUsableAtMs = s.long("lastUsable") ?: (Long.MIN_VALUE / 2)
            w.preBuffer.addAll(Snapshot.decodeSamples(s.string("preBuffer")))
            return w
        }
    }
}

/** Computes canonical engine distance and route for a completed movement, or null when below [minDistanceM]. */
object MovementFinalizer {
    /** Trailing parked margin kept after [endedAtMs] so the last moving fix is never clipped by GNSS/wall skew. */
    const val TAIL_MARGIN_MS = 60_000L

    data class Summary(
        val startedAt: Long,
        val endedAt: Long,
        val distanceM: Long,
        val fixCount: Int,
        val route: List<RoutePoint>,
    )

    fun summarize(
        movementId: String,
        startedAtMs: Long,
        endedAtMs: Long,
        fixes: List<RecordedFix>,
        minDistanceM: Long = 250L,
    ): Summary? {
        if (fixes.isEmpty()) return null
        val numbered = fixes.mapIndexed { idx, f -> if (f.seq > 0L) f else f.copy(seq = idx + 1L) }
        val firstFixAt = numbered.minOf { it.recordedAt }
        val lastFixAt = numbered.maxOf { it.recordedAt }
        val effectiveStart = minOf(startedAtMs, firstFixAt)
        val effectiveEnd = maxOf(effectiveStart, minOf(maxOf(endedAtMs, firstFixAt), lastFixAt))
        val input = ShiftInput(
            shiftClientId = movementId,
            startedAt = effectiveStart,
            endedAt = maxOf(effectiveEnd, lastFixAt),
            fixes = numbered.map(ShiftRun::toFix),
            segmenter = Segmenter.WHOLE_SHIFT,
            clockSkewMs = ClockSkew.medianPhoneMinusGnssMs(numbered),
        )
        val result = try {
            processShift(input)
        } catch (_: RuntimeException) {
            return null
        }
        if (result.totals.totalM < minDistanceM) return null
        return Summary(
            startedAt = effectiveStart,
            endedAt = effectiveEnd,
            distanceM = result.totals.totalM,
            fixCount = numbered.size,
            route = result.route.map { RoutePoint(it.latE7.toLong(), it.lonE7.toLong(), it.t) },
        )
    }
}
