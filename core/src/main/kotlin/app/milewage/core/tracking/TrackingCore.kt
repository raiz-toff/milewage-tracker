package app.milewage.core.tracking

import app.milewage.core.format.DistanceUnit
import app.milewage.core.shift.newClientId
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** What the Android service must do after a call into [TrackingCore]. */
sealed interface TrackingEffect {
    /** Replace the location requests (and the significant-motion trigger) with these. */
    data class ApplyPlan(val plan: LocationPlan) : TrackingEffect

    /** Show (or update) the ongoing shift notification. */
    data class ShowShift(val notice: ShiftNotice, val text: ShiftNotice.Text) : TrackingEffect

    /** Show (or update) the quiet ongoing movement-watcher notification while no shift runs. */
    data class ShowWatch(val notice: WatchNotice) : TrackingEffect

    /** Post "Still on shift?". */
    data class PostNudge(val stillSinceMs: Long) : TrackingEffect

    data object CancelNudge : TrackingEffect

    /** Call [TrackingCore.onTick] at this phone time at the latest; null: no deadline (zero wakeups!). */
    data class WakeAt(val atMs: Long?) : TrackingEffect

    /** Nothing left to do: stop the service. */
    data object Stop : TrackingEffect
}

/**
 * The brain of the tracking service, in plain Kotlin so all of it is tested on the JVM: which
 * mode (recording a shift, watching quietly for forgotten-shift movements, or stopped), which
 * location requests, what is stored, the live distance, the low-power switch, the nudge, and what
 * survives a kill. The Android service feeds it fixes, sensor triggers, battery states and ticks
 * and applies the effects.
 *
 * Calls are serialised; each returns the effects to apply in order.
 */
class TrackingCore(
    private val fixStore: FixStore,
    private val activeShiftStore: ActiveShiftStore,
    private val settingsStore: TrackingSettingsStore,
    private val interruptions: InterruptionLog,
    private val stateStore: TrackingStateStore,
    private val diagnostics: TrackingDiagnostics,
    private val caps: DeviceCapabilities,
    private val movementStore: MovementStore? = null,
    private val watcherConfig: WatcherConfig = WatcherConfig(),
    private val newMovementId: () -> String = ::newClientId,
) {
    private val lock = Mutex()
    private val _status = MutableStateFlow(TrackingStatus())
    val status: StateFlow<TrackingStatus> = _status.asStateFlow()

    private var mode = TrackingMode.STOPPED
    private var settings = TrackingSettings()
    private var shift: ActiveShift? = null
    private var monitor: StillnessMonitor? = null
    private var live: LiveDistance? = null
    private var notice: ShiftNotice? = null
    private var shown: ShiftNotice.Text? = null
    private var shownWatch: WatchNotice? = null
    private var watchUnit: DistanceUnit = DistanceUnit.KM
    private var watchReady: Boolean = true
    private var devicePower: DevicePowerState = DevicePowerState()
    private var watcher: MovementWatcher = MovementWatcher(watcherConfig)
    private var activeMovement: MovementRecord? = null
    private var movementLive: LiveDistance? = null
    private var lastMovementRowSaveAt = Long.MIN_VALUE / 2
    private var applied: LocationPlan? = null
    private val dedupe = DuplicateFilter()
    private var storedFixes = 0
    private var lastFixAt: Long? = null
    private var gnssOffsetMs: Long? = null
    private var gnssOffsetAt: Long? = null
    private var outage: Pair<Long, InterruptionReason>? = null
    private var problem: TrackingProblem? = null
    private var lastSavedAt = Long.MIN_VALUE / 2

    val currentMode: TrackingMode get() = mode

    /** The provider whose fixes are stored, or null on a phone with no location provider. */
    private val recordingProvider: String? = when {
        caps.hasGps -> RawLocation.GPS
        caps.hasNetwork -> RawLocation.NETWORK
        else -> null
    }

    private fun shouldWatch(): Boolean =
        movementStore != null && settings.movementLogEnabled && watchReady && recordingProvider != null

    private fun isWatchFixStorable(raw: RawLocation, sample: Sample): Boolean =
        raw.provider == recordingProvider || (raw.provider == RawLocation.PASSIVE && sample.accuracyM <= PASSIVE_STORE_MAX_ACCURACY_M)

    /**
     * The service started (first start, a sticky restart, the restart alarm, boot). Reads what
     * was running and resumes it: the shift with its live distance and low-power state, or the
     * low-power movement watcher when enabled. A service found dead while a shift recorded at full
     * rate leaves a [InterruptionReason.SERVICE_RESTARTED] interruption from its last sign of life.
     */
    suspend fun start(nowMs: Long): List<TrackingEffect> = lock.withLock {
        val out = ArrayList<TrackingEffect>()
        applied = null // a new service holds no requests yet
        shown = null
        shownWatch = null
        settings = settingsStore.get()
        restoreGnss()
        watcher = MovementWatcher.restore(stateStore.load(K_WATCHER), watcherConfig)
        outage = decodeOutage(stateStore.load(K_OUTAGE))
        val active = activeShiftStore.get()
        if (active != null) {
            finalizeAnyStaleRecordingMovement(nowMs)
            watcher.configure(enabled = false, shiftRunning = true, devicePower = devicePower, nowMs = nowMs)
            resumeShift(active, nowMs)
            out += shiftNotification(force = true)
            out += plan()
            diagnostics.record("service_start", mapOf("mode" to "recording", "power" to monitor!!.power.name))
        } else if (shouldWatch()) {
            enterWatching(nowMs, fromStart = true)
            out += watchNotification(force = true)
            out += plan()
            diagnostics.record("service_start", mapOf("mode" to "watching", "power" to watcher.power.name))
        } else {
            finalizeAnyStaleRecordingMovement(nowMs)
            watcher.configure(enabled = false, shiftRunning = false, devicePower = devicePower, nowMs = nowMs)
            mode = TrackingMode.STOPPED
            out += stopEffects()
            diagnostics.record("service_start", mapOf("mode" to "stopped"))
        }
        out += save(nowMs, force = true)
        finish(out)
    }

    private suspend fun enterWatching(nowMs: Long, fromStart: Boolean) {
        mode = TrackingMode.WATCHING
        shown = null
        val store = movementStore ?: return
        var existing: MovementRecord? = null
        safely("read_recording_movement") { existing = store.recordingMovement() }
        val rec = existing
        if (rec != null && nowMs - rec.lastMovingAt >= watcherConfig.endMovementStillMs) {
            finalizeMovement(rec, rec.lastMovingAt, nowMs)
            activeMovement = null
            movementLive = null
        } else if (rec != null) {
            activeMovement = rec
            val acc = LiveDistance(rec.startedAt)
            safely("read_movement_fixes") { store.fixesFor(rec.movementId).forEach(acc::push) }
            movementLive = acc
        }
        val events = watcher.configure(
            enabled = true,
            shiftRunning = false,
            devicePower = devicePower,
            nowMs = nowMs,
            resumingActiveMovementStartMs = if (fromStart) activeMovement?.startedAt else null,
            resumingLastMovingAtMs = if (fromStart) activeMovement?.lastMovingAt else null,
        )
        handleWatcherEvents(events, emptyList(), nowMs)
        safely("prune_movements") { store.pruneOld(nowMs - watcherConfig.retentionMs) }
    }

    private suspend fun finalizeAnyStaleRecordingMovement(nowMs: Long) {
        val store = movementStore ?: return
        var rec: MovementRecord? = null
        safely("read_recording_movement") { rec = store.recordingMovement() }
        val m = rec ?: activeMovement
        if (m != null) {
            finalizeMovement(m, m.lastMovingAt, nowMs)
        }
        activeMovement = null
        movementLive = null
    }

    private suspend fun resumeShift(active: ActiveShift, nowMs: Long) {
        mode = TrackingMode.RECORDING
        shift = active
        monitor = StillnessMonitor.restore(stateStore.load(K_STILLNESS), StillnessConfig.of(settings), active.startedAt)
        notice = ShiftNotice.decode(stateStore.load(K_NOTICE), active.startedAt)
        val acc = LiveDistance(active.startedAt)
        safely("read_fixes") { fixStore.fixesFor(active.shiftClientId).forEach(acc::push) }
        live = acc
        val beat = Snapshot.decode(stateStore.load(K_HEARTBEAT))
        val beatAt = beat.long("at")
        if (beat.string("shift") == active.shiftClientId && beat.string("power") == PowerLevel.FULL.name &&
            beatAt != null && nowMs - beatAt > RESTART_GAP_MS
        ) {
            safely("record_interruption") {
                interruptions.record(active.shiftClientId, Interruption(beatAt, nowMs, InterruptionReason.SERVICE_RESTARTED))
            }
            diagnostics.record("interruption", mapOf("reason" to "service_restarted", "seconds" to ((nowMs - beatAt) / 1000).toString()))
        }
    }

    /**
     * Detaches [movementId] from live background capture without finalizing or deleting it, so
     * `ShiftModel` can atomically move its stored fixes into a shift.
     */
    suspend fun detachMovement(movementId: String, nowMs: Long): List<TrackingEffect> = lock.withLock {
        if (activeMovement?.movementId == movementId) {
            activeMovement = null
            movementLive = null
            watcher.detachForShiftAdoption()
            stateStore.save(K_WATCHER, null)
        }
        finish(save(nowMs, force = true))
    }

    /** Starts recording [newShift]. The same shift again is a no-op. */
    suspend fun startShift(newShift: ActiveShift, nowMs: Long): List<TrackingEffect> = lock.withLock {
        val out = ArrayList<TrackingEffect>()
        if (mode == TrackingMode.RECORDING && shift?.shiftClientId == newShift.shiftClientId) {
            out += shiftNotification(force = true)
            out += plan()
            return@withLock finish(out)
        }
        if (mode == TrackingMode.RECORDING) closeShift(nowMs) // a different shift: the old one stops here
        // If a background movement was capturing and was NOT adopted into this shift, close it cleanly at or before newShift.startedAt.
        val unAdopted = activeMovement
        if (unAdopted != null) {
            finalizeMovement(unAdopted, minOf(unAdopted.lastMovingAt, newShift.startedAt), nowMs)
            activeMovement = null
            movementLive = null
        }
        watcher.configure(enabled = settings.movementLogEnabled, shiftRunning = true, devicePower = devicePower, nowMs = nowMs)
        shownWatch = null
        settings = settingsStore.get()
        activeShiftStore.set(newShift)
        mode = TrackingMode.RECORDING
        shift = newShift
        stateStore.save(K_NOTICE, null)
        notice = ShiftNotice(startedAt = newShift.startedAt)
        val m = StillnessMonitor(StillnessConfig.of(settings), newShift.startedAt)
        monitor = m
        val acc = LiveDistance(newShift.startedAt)
        safely("read_fixes") { fixStore.fixesFor(newShift.shiftClientId).forEach(acc::push) }
        live = acc
        storedFixes = accFixesCount(newShift.shiftClientId)
        out += TrackingEffect.CancelNudge
        out += shiftNotification(force = true)
        out += plan()
        diagnostics.record("shift_start", emptyMap())
        out += save(nowMs, force = true)
        finish(out)
    }

    private suspend fun accFixesCount(shiftClientId: String): Int {
        var n = 0
        safely("count_fixes") { n = fixStore.fixesFor(shiftClientId).size }
        return n
    }

    /** Stops recording: returns to low-power [TrackingMode.WATCHING] when enabled, else stops the service. */
    suspend fun stopShift(nowMs: Long): List<TrackingEffect> = lock.withLock {
        val out = ArrayList<TrackingEffect>()
        if (mode != TrackingMode.RECORDING) {
            activeShiftStore.set(null)
            return@withLock finish(out)
        }
        closeShift(nowMs)
        out += TrackingEffect.CancelNudge
        settings = settingsStore.get()
        if (shouldWatch()) {
            enterWatching(nowMs, fromStart = false)
            out += watchNotification(force = true)
            out += plan()
        } else {
            watcher.configure(enabled = false, shiftRunning = false, devicePower = devicePower, nowMs = nowMs)
            mode = TrackingMode.STOPPED
            out += stopEffects()
        }
        out += save(nowMs, force = true)
        finish(out)
    }

    private suspend fun closeShift(nowMs: Long) {
        val s = shift ?: return
        activeShiftStore.set(null)
        outage?.let { (from, reason) ->
            safely("record_interruption") { interruptions.record(s.shiftClientId, Interruption(from, nowMs, reason)) }
        }
        outage = null
        stateStore.save(K_OUTAGE, null)
        stateStore.save(K_STILLNESS, null)
        stateStore.save(K_NOTICE, null)
        stateStore.save(K_HEARTBEAT, null)
        diagnostics.record("shift_stop", mapOf("stored" to storedFixes.toString()))
        shift = null
        monitor = null
        live = null
        notice = null
        shown = null
    }

    /** The cadence, nudge time or movement-log switch changed in the store: apply them now. */
    suspend fun reloadSettings(nowMs: Long): List<TrackingEffect> = lock.withLock {
        val out = ArrayList<TrackingEffect>()
        settings = settingsStore.get()
        monitor?.config = StillnessConfig.of(settings)
        applied = null
        if (mode == TrackingMode.RECORDING) {
            out += plan()
        } else if (shouldWatch()) {
            enterWatching(nowMs, fromStart = false)
            out += watchNotification(force = true)
            out += plan()
        } else {
            val events = watcher.configure(enabled = false, shiftRunning = false, devicePower = devicePower, nowMs = nowMs)
            handleWatcherEvents(events, emptyList(), nowMs)
            finalizeAnyStaleRecordingMovement(nowMs)
            mode = TrackingMode.STOPPED
            out += stopEffects()
        }
        out += save(nowMs, force = true)
        finish(out)
    }

    /** Updates whether background watching is allowed by pairing/setup state. */
    suspend fun setWatchReady(ready: Boolean, nowMs: Long): List<TrackingEffect> = lock.withLock {
        if (watchReady == ready) return@withLock emptyList()
        watchReady = ready
        if (mode == TrackingMode.RECORDING) return@withLock emptyList()
        val out = ArrayList<TrackingEffect>()
        settings = settingsStore.get()
        if (shouldWatch()) {
            enterWatching(nowMs, fromStart = false)
            out += watchNotification(force = true)
            out += plan()
        } else if (mode == TrackingMode.WATCHING) {
            val events = watcher.configure(enabled = false, shiftRunning = false, devicePower = devicePower, nowMs = nowMs)
            handleWatcherEvents(events, emptyList(), nowMs)
            finalizeAnyStaleRecordingMovement(nowMs)
            mode = TrackingMode.STOPPED
            out += stopEffects()
        }
        out += save(nowMs, force = true)
        finish(out)
    }

    /** Updates the distance unit used in the movement-watching notification. */
    suspend fun setWatchUnit(unit: DistanceUnit): List<TrackingEffect> = lock.withLock {
        if (watchUnit == unit) return@withLock emptyList()
        watchUnit = unit
        if (mode != TrackingMode.WATCHING) return@withLock emptyList()
        finish(watchNotification(force = true))
    }

    /** Battery level, charging state or Android Battery Saver changed: adjust background watch power. */
    suspend fun onDevicePowerChanged(powerState: DevicePowerState, nowMs: Long): List<TrackingEffect> = lock.withLock {
        if (devicePower == powerState) return@withLock emptyList()
        val prevSave = devicePower.powerSaveMode
        devicePower = powerState
        if (mode != TrackingMode.WATCHING) return@withLock emptyList()
        val out = ArrayList<TrackingEffect>()
        val beforePower = watcher.power
        val events = watcher.onDevicePowerChanged(powerState, nowMs)
        handleWatcherEvents(events, emptyList(), nowMs)
        if (watcher.power != beforePower || prevSave != powerState.powerSaveMode) {
            applied = null
            out += plan()
        }
        out += watchNotification(force = watcher.power != beforePower)
        out += save(nowMs, force = watcher.power != beforePower)
        finish(out)
    }

    /** The app's details for the notification (today's earlier shifts, start time, vehicle). */
    suspend fun setNotice(n: ShiftNotice): List<TrackingEffect> = lock.withLock {
        watchUnit = n.unit
        if (mode != TrackingMode.RECORDING) return@withLock emptyList()
        notice = n
        stateStore.save(K_NOTICE, n.encode())
        finish(shiftNotification(force = true))
    }

    /**
     * Fixes from any listener. [nowWallMs] and [nowElapsedMs] are the phone's clocks now; each
     * fix's phone time is worked out from its elapsed-realtime stamp.
     */
    suspend fun onLocations(raws: List<RawLocation>, nowWallMs: Long, nowElapsedMs: Long): List<TrackingEffect> = lock.withLock {
        val out = ArrayList<TrackingEffect>()
        if (mode == TrackingMode.STOPPED) return@withLock out
        val toStore = ArrayList<RecordedFix>()
        val beforePower = monitor?.power
        val beforeWatchPower = watcher.power
        for (raw in raws) {
            if (!dedupe.isNew(raw)) continue
            val at = raw.phoneTimeAt(nowWallMs, nowElapsedMs)
            val s = Sample.of(raw, at) ?: continue
            if (lastFixAt == null || at > lastFixAt!!) lastFixAt = at
            if (raw.isGnss) {
                gnssOffsetMs = FixMapper.gnssOffsetMs(raw.timeMs, at)
                gnssOffsetAt = at
            }
            when (mode) {
                TrackingMode.RECORDING -> {
                    val sh = shift!!
                    if (raw.provider == recordingProvider) FixMapper.toRecordedFix(sh.shiftClientId, raw, at)?.let(toStore::add)
                    out += stillnessEffects(monitor!!.onFix(s))
                }
                TrackingMode.WATCHING -> {
                    val hadMovementBefore = activeMovement != null
                    val events = watcher.onSample(s)
                    val confirmedHere = events.any { it is WatcherEvent.MovementConfirmed }
                    val ongoingStorable = if (hadMovementBefore && !confirmedHere && isWatchFixStorable(raw, s)) {
                        listOf(s)
                    } else {
                        emptyList()
                    }
                    handleWatcherEvents(events, ongoingStorable, nowWallMs)
                }
                TrackingMode.STOPPED -> Unit
            }
        }
        if (mode == TrackingMode.RECORDING) {
            store(toStore)
            out += shiftNotification(force = false)
            if (monitor?.power != beforePower) out += plan()
            out += save(nowWallMs, force = monitor?.power != beforePower)
        } else if (mode == TrackingMode.WATCHING) {
            out += watchNotification(force = watcher.power != beforeWatchPower)
            if (watcher.power != beforeWatchPower) out += plan()
            out += save(nowWallMs, force = watcher.power != beforeWatchPower)
        }
        finish(out)
    }

    suspend fun onSignificantMotion(nowMs: Long): List<TrackingEffect> = lock.withLock {
        val out = ArrayList<TrackingEffect>()
        val beforeWatchPower = watcher.power
        when (mode) {
            TrackingMode.RECORDING -> out += stillnessEffects(monitor!!.onSignificantMotion(nowMs))
            TrackingMode.WATCHING -> {
                val events = watcher.onSignificantMotion(nowMs)
                handleWatcherEvents(events, emptyList(), nowMs)
                out += watchNotification(force = watcher.power != beforeWatchPower)
            }
            TrackingMode.STOPPED -> Unit
        }
        diagnostics.record("significant_motion", mapOf("mode" to mode.name))
        out += plan()
        out += save(nowMs, force = true)
        finish(out)
    }

    suspend fun onTick(nowMs: Long): List<TrackingEffect> = lock.withLock {
        val out = ArrayList<TrackingEffect>()
        val beforePower = monitor?.power
        val beforeWatchPower = watcher.power
        when (mode) {
            TrackingMode.RECORDING -> out += stillnessEffects(monitor!!.onTick(nowMs))
            TrackingMode.WATCHING -> {
                val events = watcher.onTick(nowMs)
                handleWatcherEvents(events, emptyList(), nowMs)
                out += watchNotification(force = watcher.power != beforeWatchPower)
            }
            TrackingMode.STOPPED -> Unit
        }
        out += plan()
        val powerChanged = monitor?.power != beforePower || watcher.power != beforeWatchPower
        out += save(nowMs, force = powerChanged)
        finish(out)
    }

    /** "Keep going" on the nudge. */
    suspend fun keepGoing(nowMs: Long): List<TrackingEffect> = lock.withLock {
        val out = ArrayList<TrackingEffect>()
        monitor?.keepGoing()
        out += TrackingEffect.CancelNudge
        out += save(nowMs, force = true)
        finish(out)
    }

    /**
     * Location became unusable ([available] false: the Location switch is off or permission was
     * taken) or usable again. While a shift records, the span is kept as an interruption.
     */
    suspend fun locationAvailability(available: Boolean, reason: InterruptionReason, nowMs: Long): List<TrackingEffect> = lock.withLock {
        val s = shift
        if (!available) {
            problem = if (reason == InterruptionReason.LOCATION_OFF) TrackingProblem.LOCATION_OFF else TrackingProblem.NO_LOCATION_PERMISSION
            if (s != null && outage == null) {
                outage = nowMs to reason
                stateStore.save(K_OUTAGE, encodeOutage(nowMs, reason))
                diagnostics.record("location_unavailable", mapOf("reason" to reason.name))
            }
        } else {
            problem = null
            val o = outage
            if (s != null && o != null) {
                safely("record_interruption") { interruptions.record(s.shiftClientId, Interruption(o.first, nowMs, o.second)) }
                diagnostics.record("location_available", mapOf("reason" to o.second.name, "seconds" to ((nowMs - o.first) / 1000).toString()))
            }
            outage = null
            stateStore.save(K_OUTAGE, null)
        }
        finish(emptyList())
    }

    /** A problem the service found (start refused, no provider); null clears it. */
    fun reportProblem(p: TrackingProblem?) {
        problem = p
        publish()
    }

    // ------------------------------------------------------------ movement helpers

    private suspend fun handleWatcherEvents(events: List<WatcherEvent>, ongoingSamples: List<Sample>, nowMs: Long) {
        val store = movementStore ?: return
        var latestLastMove: Long? = null
        var endedEvent: WatcherEvent.MovementEnded? = null

        for (e in events) {
            when (e) {
                is WatcherEvent.MovementConfirmed -> {
                    // Close any orphaned movement first.
                    activeMovement?.let { finalizeMovement(it, it.lastMovingAt, nowMs) }
                    val id = newMovementId()
                    val acc = LiveDistance(e.startedAtMs)
                    val initialFixes = e.preBuffered
                        .filter { isWatchFixStorable(it.raw, it) }
                        .mapNotNull { FixMapper.toRecordedFix(id, it.raw, it.atMs) }
                    val baseMov = MovementRecord(
                        movementId = id,
                        status = MovementStatus.RECORDING,
                        startedAt = e.startedAtMs,
                        endedAt = null,
                        lastMovingAt = e.lastMovingAtMs,
                        distanceM = 0L,
                        fixCount = initialFixes.size,
                        updatedAt = nowMs,
                    )
                    var storedInitial: List<RecordedFix> = emptyList()
                    safely("create_movement") {
                        store.upsertMovement(baseMov)
                        storedInitial = store.appendFixes(id, initialFixes)
                    }
                    storedInitial.forEach(acc::push)
                    val mov = baseMov.copy(distanceM = acc.runningTotalM(), fixCount = storedInitial.size)
                    safely("update_initial_movement") { store.upsertMovement(mov) }
                    activeMovement = mov
                    movementLive = acc
                    lastMovementRowSaveAt = nowMs
                }
                is WatcherEvent.MovementProgress -> {
                    latestLastMove = maxOf(latestLastMove ?: 0L, e.lastMovingAtMs)
                }
                is WatcherEvent.MovementEnded -> {
                    endedEvent = e
                }
                is WatcherEvent.ProbeChanged -> Unit
            }
        }

        val current = activeMovement
        if (current != null && ongoingSamples.isNotEmpty()) {
            val acc = movementLive ?: LiveDistance(current.startedAt).also { movementLive = it }
            val fixes = ongoingSamples.mapNotNull { FixMapper.toRecordedFix(current.movementId, it.raw, it.atMs) }
            if (fixes.isNotEmpty()) {
                var stored: List<RecordedFix> = emptyList()
                safely("append_movement_fixes") { stored = store.appendFixes(current.movementId, fixes) }
                stored.forEach(acc::push)
                val nextDist = acc.runningTotalM()
                val nextMoveAt = maxOf(current.lastMovingAt, latestLastMove ?: current.lastMovingAt)
                val updated = current.copy(
                    lastMovingAt = nextMoveAt,
                    distanceM = nextDist,
                    fixCount = current.fixCount + stored.size,
                    updatedAt = nowMs,
                )
                activeMovement = updated
                // Throttle row metadata updates to every 15 s or >= 100 m change to minimize SQLite writes.
                if (nowMs - lastMovementRowSaveAt >= MOVEMENT_META_SAVE_MS || nextDist - current.distanceM >= 100L) {
                    lastMovementRowSaveAt = nowMs
                    safely("update_movement") { store.upsertMovement(updated) }
                }
            }
        } else if (current != null && latestLastMove != null && latestLastMove > current.lastMovingAt) {
            activeMovement = current.copy(lastMovingAt = latestLastMove, updatedAt = nowMs)
        }

        if (endedEvent != null) {
            val toFinalize = activeMovement
            activeMovement = null
            movementLive = null
            if (toFinalize != null) {
                finalizeMovement(toFinalize, endedEvent.endedAtMs, nowMs)
            }
        }
    }

    private suspend fun finalizeMovement(mov: MovementRecord, endedAtMs: Long, nowMs: Long) {
        val store = movementStore ?: return
        val trimCutoff = endedAtMs + MovementFinalizer.TAIL_MARGIN_MS
        var fixes: List<RecordedFix> = emptyList()
        safely("finalize_read_fixes") {
            store.trimFixesAfter(mov.movementId, trimCutoff)
            fixes = store.fixesFor(mov.movementId)
        }
        val summary = MovementFinalizer.summarize(
            movementId = mov.movementId,
            startedAtMs = mov.startedAt,
            endedAtMs = endedAtMs,
            fixes = fixes,
            minDistanceM = watcherConfig.minSavedDistanceM,
        )
        if (summary == null) {
            safely("discard_short_movement") { store.deleteMovement(mov.movementId) }
        } else {
            val completed = mov.copy(
                status = MovementStatus.ENDED,
                startedAt = summary.startedAt,
                endedAt = summary.endedAt,
                lastMovingAt = summary.endedAt,
                distanceM = summary.distanceM,
                fixCount = summary.fixCount,
                route = summary.route,
                updatedAt = nowMs,
            )
            safely("save_completed_movement") {
                store.upsertMovement(completed)
                store.pruneOld(nowMs - watcherConfig.retentionMs)
            }
        }
    }

    // ------------------------------------------------------------ shift helpers

    private suspend fun store(fixes: List<RecordedFix>) {
        if (fixes.isEmpty()) return
        val id = shift?.shiftClientId ?: return
        safely("append_fixes") {
            val stored = fixStore.append(id, fixes)
            stored.forEach { live?.push(it) }
            storedFixes += stored.size
        }
    }

    private fun stillnessEffects(events: List<StillnessEvent>): List<TrackingEffect> = events.mapNotNull { e ->
        when (e) {
            is StillnessEvent.EnterLowPower -> {
                diagnostics.record("power", mapOf("level" to "low", "reason" to e.reason.name))
                null
            }
            is StillnessEvent.WakeUp -> {
                diagnostics.record("power", mapOf("level" to "full", "reason" to e.reason.name))
                null
            }
            is StillnessEvent.PostNudge -> {
                diagnostics.record("nudge", mapOf("posted" to "true"))
                TrackingEffect.PostNudge(e.stillSinceMs)
            }
            StillnessEvent.CancelNudge -> TrackingEffect.CancelNudge
        }
    }

    /** The plan for the current state, only when it differs from the one applied. */
    private fun plan(): List<TrackingEffect> {
        val p = when (mode) {
            TrackingMode.RECORDING -> LocationPlan.recording(monitor!!.power, settings.cadence, caps)
            TrackingMode.WATCHING -> LocationPlan.watching(watcher.power, settings.cadence, caps, devicePower.powerSaveMode)
            TrackingMode.STOPPED -> LocationPlan.NONE
        }
        if (p == applied) return emptyList()
        applied = p
        if (mode != TrackingMode.STOPPED && p.requests.isEmpty() && !p.significantMotion && recordingProvider == null) {
            problem = TrackingProblem.NO_LOCATION_PROVIDER
        }
        return listOf(TrackingEffect.ApplyPlan(p))
    }

    private fun stopEffects(): List<TrackingEffect> = plan() + TrackingEffect.Stop

    /** The shift notification when what it shows changed (or [force]). */
    private fun shiftNotification(force: Boolean): List<TrackingEffect> {
        val n = notice ?: return emptyList()
        val t = n.text(live?.runningTotalM() ?: 0)
        if (!force && t == shown) return emptyList()
        shown = t
        return listOf(TrackingEffect.ShowShift(n, t))
    }

    /** The quiet movement-watcher notification when its state or 0.2-unit distance bucket changed. */
    private fun watchNotification(force: Boolean): List<TrackingEffect> {
        if (mode != TrackingMode.WATCHING) return emptyList()
        val mov = activeMovement
        val dist = movementLive?.runningTotalM() ?: mov?.distanceM ?: 0L
        val next = WatchNotice.of(watcher.power, mov?.startedAt, dist, watchUnit)
        if (!force && next == shownWatch) return emptyList()
        shownWatch = next
        return listOf(TrackingEffect.ShowWatch(next))
    }

    /** Persists the snapshots: at once on a state change, else at most every 30 s. */
    private suspend fun save(nowMs: Long, force: Boolean): List<TrackingEffect> {
        if (!force && nowMs - lastSavedAt < SAVE_EVERY_MS) return emptyList()
        lastSavedAt = nowMs
        val s = shift
        val m = monitor
        if (s != null && m != null) {
            stateStore.save(K_STILLNESS, m.snapshot())
            stateStore.save(
                K_HEARTBEAT,
                Snapshot.Builder().put("shift", s.shiftClientId).put("at", nowMs).put("power", m.power.name).encode(),
            )
        }
        if (mode == TrackingMode.WATCHING) {
            stateStore.save(K_WATCHER, watcher.snapshot())
            activeMovement?.let { mov -> safely("flush_movement_meta") { movementStore?.upsertMovement(mov) } }
        } else {
            stateStore.save(K_WATCHER, null)
        }
        val off = gnssOffsetMs
        val offAt = gnssOffsetAt
        if (off != null && offAt != null) stateStore.save(K_GNSS, Snapshot.Builder().put("offset", off).put("at", offAt).encode())
        return emptyList()
    }

    private suspend fun restoreGnss() {
        val g = Snapshot.decode(stateStore.load(K_GNSS))
        gnssOffsetMs = g.long("offset")
        gnssOffsetAt = g.long("at")
    }

    private fun finish(out: List<TrackingEffect>): List<TrackingEffect> {
        val deadline = when (mode) {
            TrackingMode.RECORDING -> monitor?.nextDeadlineMs()
            TrackingMode.WATCHING -> watcher.nextDeadlineMs()
            TrackingMode.STOPPED -> null
        }
        publish()
        return if (out.lastOrNull() is TrackingEffect.Stop) out else out + TrackingEffect.WakeAt(deadline)
    }

    private fun publish() {
        val s = shift
        val mov = activeMovement
        _status.value = TrackingStatus(
            mode = mode,
            shiftClientId = s?.shiftClientId,
            startedAt = s?.startedAt,
            distanceM = live?.runningTotalM() ?: 0,
            power = monitor?.power,
            watchPower = if (mode == TrackingMode.WATCHING) watcher.power else null,
            activeMovementId = if (mode == TrackingMode.WATCHING) mov?.movementId else null,
            activeMovementStartedAt = if (mode == TrackingMode.WATCHING) mov?.startedAt else null,
            activeMovementDistanceM = if (mode == TrackingMode.WATCHING) (movementLive?.runningTotalM() ?: mov?.distanceM ?: 0L) else 0L,
            storedFixes = storedFixes,
            lastFixAt = lastFixAt,
            gnssOffsetMs = gnssOffsetMs,
            gnssOffsetAt = gnssOffsetAt,
            problem = problem,
        )
    }

    /** Storage failures never stop the service; they are counted (the Expo tracker logged and went on). */
    private inline fun safely(what: String, block: () -> Unit) {
        try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            diagnostics.record("storage_error", mapOf("op" to what, "type" to (e::class.simpleName ?: "Exception")))
        }
    }

    private fun encodeOutage(from: Long, reason: InterruptionReason) =
        Snapshot.Builder().put("from", from).put("reason", reason.name).encode()

    private fun decodeOutage(text: String?): Pair<Long, InterruptionReason>? {
        val s = Snapshot.decode(text)
        val from = s.long("from") ?: return null
        val reason = InterruptionReason.entries.firstOrNull { it.name == s.string("reason") } ?: return null
        return from to reason
    }

    companion object {
        const val K_STILLNESS = "shift.stillness"
        const val K_NOTICE = "shift.notice"
        const val K_HEARTBEAT = "shift.heartbeat"
        const val K_WATCHER = "watch.detector"
        const val K_GNSS = "gnss"
        const val K_OUTAGE = "shift.outage"

        /** A full-rate shift with no sign of life for longer than this was interrupted. */
        const val RESTART_GAP_MS = 60_000L
        const val SAVE_EVERY_MS = 30_000L
        const val MOVEMENT_META_SAVE_MS = 15_000L
        const val PASSIVE_STORE_MAX_ACCURACY_M = 25.0
    }
}
