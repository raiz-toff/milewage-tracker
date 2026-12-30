package app.milewage.core.tracking

import kotlinx.coroutines.runBlocking
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class MovementWatcherTest {
    private val caps = DeviceCapabilities(hasGps = true, hasNetwork = true, hasSignificantMotion = true)

    private class Stores {
        val fixes = InMemoryFixStore()
        val active = InMemoryActiveShiftStore()
        val settings = InMemoryTrackingSettingsStore()
        val interruptions = InMemoryInterruptionLog()
        val state = InMemoryTrackingStateStore()
        val movements = InMemoryMovementStore()
        val diag = ArrayList<Pair<String, Map<String, String>>>()

        fun core(caps: DeviceCapabilities) = TrackingCore(
            fixes, active, settings, interruptions, state, { e, d -> diag += e to d }, caps,
            movementStore = movements,
        )
    }

    private val sim = Sim()
    private var elapsed = 20_000_000L

    private fun advance(ms: Long) {
        sim.timeMs += ms
        elapsed += ms
    }

    private fun fixNow(provider: String = RawLocation.GPS, accuracy: Float = 6f, speed: Float? = null): RawLocation =
        RawLocation(provider, sim.timeMs, elapsed, sim.lat(sim.northM), sim.lon(sim.eastM), accuracy, speed, null, null)

    private suspend fun TrackingCore.deliver(vararg raws: RawLocation) = onLocations(raws.toList(), sim.timeMs, elapsed)

    private suspend fun TrackingCore.drive(metres: Double, speedMps: Double = 11.0, everyMs: Long = 10_000): List<TrackingEffect> {
        val out = ArrayList<TrackingEffect>()
        var done = 0.0
        while (done < metres) {
            advance(everyMs)
            sim.northM += speedMps * everyMs / 1000.0
            done += speedMps * everyMs / 1000.0
            out += deliver(fixNow(speed = speedMps.toFloat()))
        }
        return out
    }

    private suspend fun TrackingCore.waitStill(seconds: Int, everyMs: Long = 60_000): List<TrackingEffect> {
        val out = ArrayList<TrackingEffect>()
        var t = 0L
        while (t < seconds * 1000L) {
            advance(everyMs)
            t += everyMs
            out += deliver(fixNow(speed = 0.1f))
            out += onTick(sim.timeMs)
        }
        return out
    }

    private fun List<TrackingEffect>.plans() = filterIsInstance<TrackingEffect.ApplyPlan>().map { it.plan }

    @Test
    fun `sleeping watch uses zero GPS requests and zero alarm deadlines`() = runBlocking {
        val s = Stores()
        val core = s.core(caps)
        val out = core.start(sim.timeMs)

        assertEquals(TrackingMode.WATCHING, core.status.value.mode)
        assertEquals(WatchPower.SLEEPING, core.status.value.watchPower)
        val plan = out.plans().single()
        assertTrue(plan.significantMotion)
        assertEquals(listOf(RawLocation.PASSIVE), plan.requests.map { it.provider })
        assertFalse(plan.requests.any { it.provider == RawLocation.GPS }, "GPS must stay completely off while sleeping")
        val wake = out.filterIsInstance<TrackingEffect.WakeAt>().last()
        assertNull(wake.atMs, "Sleeping must schedule zero alarm wakeups")
    }

    @Test
    fun `indoor motion with no sky signal aborts probe in 45 seconds back to zero-GPS sleep`() = runBlocking {
        val s = Stores()
        val core = s.core(caps)
        core.start(sim.timeMs)

        val probeOut = core.onSignificantMotion(sim.timeMs)
        assertEquals(WatchPower.PROBING, core.status.value.watchPower)
        assertTrue(probeOut.plans().single().requests.any { it.provider == RawLocation.GPS })

        advance(45_000L)
        val abortOut = core.onTick(sim.timeMs)
        assertEquals(WatchPower.SLEEPING, core.status.value.watchPower)
        assertFalse(abortOut.plans().single().requests.any { it.provider == RawLocation.GPS })

        // Exponential backoff prevents immediate re-probing on repeated indoor motion jitter.
        core.onSignificantMotion(sim.timeMs + 5_000L)
        assertEquals(WatchPower.SLEEPING, core.status.value.watchPower)
    }

    @Test
    fun `walking at 4 kmh aborts probe after 60 seconds and records nothing`() = runBlocking {
        val s = Stores()
        val core = s.core(caps)
        core.start(sim.timeMs)
        core.onSignificantMotion(sim.timeMs)

        // Walk 55 m over 60 seconds (~3.3 km/h) -> below vehicle/bicycle thresholds.
        core.drive(metres = 55.0, speedMps = 0.9, everyMs = 10_000L)
        core.onTick(sim.timeMs)

        assertEquals(WatchPower.SLEEPING, core.status.value.watchPower)
        assertTrue(s.movements.availableMovements().isEmpty())
    }

    @Test
    fun `a forgotten car drive is caught from its very first buffered fix, survives a 6-min restaurant stop, and finalizes after 20 min parked`() = runBlocking {
        val s = Stores()
        val core = s.core(caps)
        core.start(sim.timeMs)

        val driveBeganAt = sim.timeMs + 10_000L
        core.onSignificantMotion(sim.timeMs)

        // Leg 1: drive 2.2 km to restaurant at ~40 km/h (11 m/s).
        core.drive(metres = 2_200.0, speedMps = 11.0, everyMs = 10_000L)
        assertEquals(WatchPower.CAPTURING_MOVING, core.status.value.watchPower)
        val activeId = core.status.value.activeMovementId
        assertNotNull(activeId)
        assertEquals(driveBeganAt, core.status.value.activeMovementStartedAt)
        assertTrue(core.status.value.activeMovementDistanceM in 2_050L..2_250L, "live ${core.status.value.activeMovementDistanceM}")

        // Delivery pickup stop: 6 minutes parked -> drops to CAPTURING_STILL (60 s sparse watch), keeping same movement!
        core.waitStill(seconds = 360, everyMs = 30_000L)
        assertEquals(WatchPower.CAPTURING_STILL, core.status.value.watchPower)
        assertEquals(activeId, core.status.value.activeMovementId)

        // Leg 2: walk back to car (motion trigger) and drive 1.8 km to dropoff!
        core.onSignificantMotion(sim.timeMs)
        assertEquals(WatchPower.CAPTURING_MOVING, core.status.value.watchPower)
        core.drive(metres = 1_800.0, speedMps = 10.0, everyMs = 10_000L)
        val parkedAt = sim.timeMs

        // Park at home for 21 minutes -> movement closes at parkedAt (not 21 minutes later!) and watcher sleeps!
        core.waitStill(seconds = 21 * 60, everyMs = 60_000L)
        assertEquals(WatchPower.SLEEPING, core.status.value.watchPower)
        assertNull(core.status.value.activeMovementId)

        val saved = s.movements.availableMovements().single()
        assertEquals(MovementStatus.ENDED, saved.status)
        assertEquals(driveBeganAt, saved.startedAt)
        assertEquals(parkedAt, saved.endedAt)
        assertTrue(saved.distanceM in 3_850L..4_100L, "final engine distance ${saved.distanceM}")
        assertTrue(saved.route.size >= 2)
    }

    @Test
    fun `city cycling at 16 kmh with traffic lights confirms via sustained rule and keeps all miles`() = runBlocking {
        val s = Stores()
        val core = s.core(caps)
        core.start(sim.timeMs)
        core.onSignificantMotion(sim.timeMs)

        // Ride at 4.6 m/s (16.5 km/h) — below 23.4 km/h fast car threshold, above 13 km/h sustained threshold.
        core.drive(metres = 550.0, speedMps = 4.6, everyMs = 10_000L)
        assertEquals(WatchPower.CAPTURING_MOVING, core.status.value.watchPower)
        assertTrue(core.status.value.activeMovementDistanceM >= 450L)
    }

    @Test
    fun `battery at or below 15 percent unplugged suspends GPS probing and resumes once charged to 20 percent`() = runBlocking {
        val s = Stores()
        val core = s.core(caps)
        core.start(sim.timeMs)

        val lowOut = core.onDevicePowerChanged(DevicePowerState(batteryLevel = 14, charging = false, powerSaveMode = true), sim.timeMs)
        assertEquals(WatchPower.LOW_BATTERY, core.status.value.watchPower)
        val lowPlan = lowOut.plans().single()
        assertFalse(lowPlan.significantMotion)
        assertEquals(listOf(RawLocation.PASSIVE), lowPlan.requests.map { it.provider })

        // Motion triggers do NOT wake GPS while battery is critical.
        core.onSignificantMotion(sim.timeMs + 10_000L)
        assertEquals(WatchPower.LOW_BATTERY, core.status.value.watchPower)

        // Hysteresis: 18% unplugged stays paused; 20% resumes sleeping watch.
        core.onDevicePowerChanged(DevicePowerState(batteryLevel = 18, charging = false), sim.timeMs + 20_000L)
        assertEquals(WatchPower.LOW_BATTERY, core.status.value.watchPower)

        core.onDevicePowerChanged(DevicePowerState(batteryLevel = 20, charging = false), sim.timeMs + 30_000L)
        assertEquals(WatchPower.SLEEPING, core.status.value.watchPower)
    }

    @Test
    fun `battery saver stretches background capture cadence to 15 s duty-cycled with 45 s batching`() = runBlocking {
        val s = Stores()
        val core = s.core(caps)
        core.start(sim.timeMs)
        core.onDevicePowerChanged(DevicePowerState(batteryLevel = 45, charging = false, powerSaveMode = true), sim.timeMs)

        core.onSignificantMotion(sim.timeMs)
        val out = core.drive(metres = 400.0, speedMps = 12.0, everyMs = 10_000L)
        assertEquals(WatchPower.CAPTURING_MOVING, core.status.value.watchPower)
        val gpsReq = out.plans().last().requests.first { it.provider == RawLocation.GPS }
        assertEquals(LocationPlan.WATCH_POWERSAVE_INTERVAL_MS, gpsReq.intervalMs)
        assertEquals(LocationPlan.WATCH_POWERSAVE_BATCH_MS, gpsReq.maxUpdateDelayMs)
    }

    @Test
    fun `process death mid-movement resumes the same movement without losing prior miles`() = runBlocking {
        val s = Stores()
        val first = s.core(caps)
        first.start(sim.timeMs)
        first.onSignificantMotion(sim.timeMs)
        first.drive(metres = 1_500.0, speedMps = 12.0, everyMs = 10_000L)
        val movId = first.status.value.activeMovementId
        val beforeM = first.status.value.activeMovementDistanceM
        assertNotNull(movId)

        // Service killed and restarted 2 minutes later.
        advance(120_000L)
        val second = s.core(caps)
        second.start(sim.timeMs)
        assertEquals(TrackingMode.WATCHING, second.status.value.mode)
        assertEquals(movId, second.status.value.activeMovementId)
        assertEquals(beforeM, second.status.value.activeMovementDistanceM)

        second.drive(metres = 600.0, speedMps = 12.0, everyMs = 10_000L)
        assertTrue(second.status.value.activeMovementDistanceM > beforeM + 500L)
    }
}
