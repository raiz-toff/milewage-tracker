package app.milewage.data

import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import app.milewage.core.format.DistanceUnit
import app.milewage.core.ports.Clock
import app.milewage.core.shift.OdometerKind
import app.milewage.core.shift.Recorder
import app.milewage.core.shift.TripKind
import app.milewage.core.tracking.Interruption
import app.milewage.data.backup.BackupCodec
import app.milewage.data.backup.ImportOutcome
import app.milewage.data.db.DurableDriver
import app.milewage.data.db.RoomStandaloneStore
import app.milewage.data.db.StandaloneDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import org.junit.After
import java.nio.file.Files
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

class BackupAndStoreTest {
    private val openDbs = ArrayList<StandaloneDatabase>()
    private val scopes = ArrayList<CoroutineScope>()

    @After
    fun tearDown() {
        scopes.forEach { it.cancel() }
        openDbs.forEach { it.close() }
    }

    private fun newData(nowMs: Long = 1_765_000_000_000L): StandaloneData {
        val file = Files.createTempDirectory("mw-standalone-test").toFile().resolve(StandaloneDatabase.FILE_NAME)
        val db = Room.databaseBuilder<StandaloneDatabase>(file.absolutePath)
            .setDriver(DurableDriver(BundledSQLiteDriver()))
            .setJournalMode(RoomDatabase.JournalMode.WRITE_AHEAD_LOGGING)
            .build()
            .also(openDbs::add)
        val store = RoomStandaloneStore(db)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Unconfined).also(scopes::add)
        val rec = object : Recorder {
            override suspend fun start(shiftClientId: String, startedAt: Long): Boolean = true
            override suspend fun stop() = Unit
            override suspend fun recording(): String? = null
            override suspend fun interruptions(shiftClientId: String): List<Interruption> = emptyList()
            override fun gnssOffsetMs(): Long? = null
        }
        return StandaloneData(db, store, rec, scope, Clock { nowMs }, Dispatchers.Unconfined)
    }

    @Test
    fun onboardingDefaultsVehicleAndExportsPlainAndEncryptedMilewageBackups() = runBlocking {
        val src = newData()
        src.completeOnboarding(
            unit = DistanceUnit.KM,
            vehicleName = "",
            rateMinorPerUnit = null,
            currency = "CAD",
        )
        val prof = src.profile()
        assertTrue(prof.onboardingDone)
        assertNull(prof.rateMinorPerUnit)
        val vehicles = src.store.vehicles()
        assertEquals(1, vehicles.size)
        assertEquals("My car", vehicles.first().name)

        val shift = src.addManualShift(
            vehicleId = vehicles.first().id,
            startedAt = 1_764_900_000_000L,
            endedAt = 1_764_903_600_000L,
            distanceM = 24_300L,
            kind = TripKind.BUSINESS,
            notes = "Downtown shift",
        )
        assertNotNull(shift)
        assertTrue(src.setOdometer(shift.id, OdometerKind.SHIFT_START, 100_000_000L))
        assertTrue(src.setOdometer(shift.id, OdometerKind.SHIFT_END, 100_024_300L))

        // 1. Plain compressed .milewage backup round-trip
        val plainBytes = src.exportBackupBytes(password = null)
        assertTrue(plainBytes.isNotEmpty())
        val dstPlain = newData()
        val plainRes = dstPlain.importBackupBytes(plainBytes, password = null)
        assertIs<ImportOutcome.Imported>(plainRes)
        assertEquals(1, plainRes.shifts)
        assertEquals(1, plainRes.vehicles)
        assertEquals(24_300L, dstPlain.store.shift(shift.id)?.distances?.businessM)
        assertEquals(2, dstPlain.store.odometer(shift.id).size)

        // 2. Password-encrypted AES-256-GCM .milewage backup round-trip
        val encBytes = BackupCodec.exportBytes(src.store, 1_765_000_000_000L, password = "correct-horse-battery")
        val dstEnc = newData()
        assertEquals(ImportOutcome.NeedsPassword, dstEnc.importBackupBytes(encBytes, password = null))
        assertEquals(ImportOutcome.WrongPassword, dstEnc.importBackupBytes(encBytes, password = "wrong-password"))
        val encRes = dstEnc.importBackupBytes(encBytes, password = "correct-horse-battery")
        assertIs<ImportOutcome.Imported>(encRes)
        assertEquals(1, encRes.shifts)
        assertEquals("Downtown shift", dstEnc.store.shift(shift.id)?.notes)
    }
}
