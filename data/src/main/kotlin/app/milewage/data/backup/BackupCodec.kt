package app.milewage.data.backup

import app.milewage.core.backup.BackupBundle
import app.milewage.core.backup.BackupOdometer
import app.milewage.core.backup.BackupProfile
import app.milewage.core.backup.BackupShift
import app.milewage.core.backup.BackupTrip
import app.milewage.core.backup.BackupVehicle
import app.milewage.core.backup.EncryptedBackupEnvelope
import app.milewage.core.format.DistanceUnit
import app.milewage.core.format.TimeFormat
import app.milewage.core.shift.Distances
import app.milewage.core.shift.EnrichmentState
import app.milewage.core.shift.OdometerKind
import app.milewage.core.shift.OdometerRecord
import app.milewage.core.shift.ShiftRecord
import app.milewage.core.shift.ShiftStatus
import app.milewage.core.shift.StandaloneStore
import app.milewage.core.shift.TripKind
import app.milewage.core.shift.TripRecord
import app.milewage.core.shift.TripSource
import app.milewage.core.shift.VehicleRecord
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.security.SecureRandom
import java.util.Base64
import java.util.zip.GZIPInputStream
import java.util.zip.GZIPOutputStream
import javax.crypto.AEADBadTagException
import javax.crypto.Cipher
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.PBEKeySpec
import javax.crypto.spec.SecretKeySpec

sealed interface ImportOutcome {
    data class Imported(val shifts: Int, val vehicles: Int) : ImportOutcome
    data object NeedsPassword : ImportOutcome
    data object WrongPassword : ImportOutcome
    data object InvalidFile : ImportOutcome
}

/**
 * Portable `.milewage` backup & future Web-Viewer bundle codec.
 *
 * - Default (`password = null`): Gzipped UTF-8 JSON (`BackupBundle`), instant drag-and-drop in a web browser.
 * - Password-protected (`password != null`): UTF-8 JSON `EncryptedBackupEnvelope` containing PBKDF2-HMAC-SHA256
 *   (210,000 iterations) + AES-256-GCM encrypted gzipped `BackupBundle`.
 */
object BackupCodec {
    private const val PBKDF2_ITERS = 210_000
    private const val KEY_BITS = 256
    private const val GCM_TAG_BITS = 128

    suspend fun exportBytes(store: StandaloneStore, nowMs: Long, password: String? = null): ByteArray {
        val profile = store.profile()
        val vehicles = store.vehicles()
        val shifts = store.allShifts().filter { !it.running && it.endedAt != null }
        val bundle = BackupBundle(
            exportedAt = nowMs,
            profile = BackupProfile(
                distanceUnit = profile.distanceUnit.name,
                timeFormat = profile.timeFormat.name,
                timezone = profile.timezone,
                dateCountry = profile.dateCountry,
                weekStart = profile.weekStart,
                currency = profile.currency,
                rateMinorPerUnit = profile.rateMinorPerUnit,
            ),
            vehicles = vehicles.map { v ->
                BackupVehicle(v.id, v.name, v.kind, v.archivedAt, v.createdAt)
            },
            shifts = shifts.map { s ->
                val dist = s.distances ?: Distances(0L, 0L, 0L)
                val trips = store.trips(s.id).map { t ->
                    BackupTrip(
                        id = t.id,
                        kind = t.kind.wire,
                        source = t.source.wire,
                        startedAt = t.startedAt,
                        endedAt = t.endedAt,
                        startLatE7 = t.startLatE7,
                        startLonE7 = t.startLonE7,
                        endLatE7 = t.endLatE7,
                        endLonE7 = t.endLonE7,
                        startLabel = t.startLabel,
                        endLabel = t.endLabel,
                        distanceM = t.distanceM,
                        purpose = t.purpose,
                    )
                }
                val odo = store.odometer(s.id).map { o ->
                    BackupOdometer(o.kind.wire, o.readingM, o.recordedAt)
                }
                BackupShift(
                    id = s.id,
                    vehicleId = s.vehicleId,
                    startedAt = s.startedAt,
                    endedAt = s.endedAt!!,
                    localDate = s.localDate,
                    totalM = dist.totalM,
                    businessM = dist.businessM,
                    personalM = dist.personalM,
                    rawPolyline = s.rawPolyline,
                    matchedPolyline = s.matchedPolyline,
                    startLabel = s.startLabel,
                    endLabel = s.endLabel,
                    notes = s.notes,
                    updatedAt = s.updatedAt,
                    trips = trips,
                    odometer = odo,
                )
            },
        )
        val rawJson = BackupBundle.json.encodeToString(BackupBundle.serializer(), bundle).encodeToByteArray()
        val gzipped = gzip(rawJson)
        val cleanPassword = password?.takeIf { it.isNotEmpty() } ?: return gzipped

        val rng = SecureRandom()
        val salt = ByteArray(16).also(rng::nextBytes)
        val iv = ByteArray(12).also(rng::nextBytes)
        val key = deriveKey(cleanPassword, salt, PBKDF2_ITERS)
        val cipher = Cipher.getInstance("AES/GCM/NoPadding")
        cipher.init(Cipher.ENCRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
        val ciphertext = cipher.doFinal(gzipped)
        val b64 = Base64.getEncoder()
        val env = EncryptedBackupEnvelope(
            iterations = PBKDF2_ITERS,
            saltBase64 = b64.encodeToString(salt),
            ivBase64 = b64.encodeToString(iv),
            ciphertextBase64 = b64.encodeToString(ciphertext),
        )
        return BackupBundle.json.encodeToString(EncryptedBackupEnvelope.serializer(), env).encodeToByteArray()
    }

    suspend fun importBytes(store: StandaloneStore, bytes: ByteArray, password: String? = null): ImportOutcome {
        if (bytes.isEmpty() || bytes.size > 50 * 1024 * 1024) return ImportOutcome.InvalidFile
        val decodedJson = try {
            if (isGzip(bytes)) {
                gunzip(bytes).decodeToString()
            } else {
                val text = bytes.decodeToString().trim()
                if (text.contains("\"magic\":\"${EncryptedBackupEnvelope.MAGIC_ENC}\"") ||
                    text.contains("\"magic\": \"${EncryptedBackupEnvelope.MAGIC_ENC}\"")
                ) {
                    val pw = password?.takeIf { it.isNotEmpty() } ?: return ImportOutcome.NeedsPassword
                    val env = BackupBundle.json.decodeFromString(EncryptedBackupEnvelope.serializer(), text)
                    val b64 = Base64.getDecoder()
                    val salt = b64.decode(env.saltBase64)
                    val iv = b64.decode(env.ivBase64)
                    val ct = b64.decode(env.ciphertextBase64)
                    val key = deriveKey(pw, salt, env.iterations.coerceIn(10_000, 1_000_000))
                    val cipher = Cipher.getInstance("AES/GCM/NoPadding")
                    cipher.init(Cipher.DECRYPT_MODE, key, GCMParameterSpec(GCM_TAG_BITS, iv))
                    val plainBytes = try {
                        cipher.doFinal(ct)
                    } catch (_: AEADBadTagException) {
                        return ImportOutcome.WrongPassword
                    }
                    (if (isGzip(plainBytes)) gunzip(plainBytes) else plainBytes).decodeToString()
                } else {
                    text
                }
            }
        } catch (_: Exception) {
            return ImportOutcome.InvalidFile
        }

        val bundle = try {
            BackupBundle.json.decodeFromString(BackupBundle.serializer(), decodedJson)
        } catch (_: Exception) {
            return ImportOutcome.InvalidFile
        }
        if (bundle.magic != BackupBundle.MAGIC) return ImportOutcome.InvalidFile

        store.transaction {
            val cur = store.profile()
            store.saveProfile(
                cur.copy(
                    onboardingDone = true,
                    distanceUnit = runCatching { DistanceUnit.valueOf(bundle.profile.distanceUnit) }.getOrDefault(cur.distanceUnit),
                    timeFormat = runCatching { TimeFormat.valueOf(bundle.profile.timeFormat) }.getOrDefault(cur.timeFormat),
                    timezone = bundle.profile.timezone.ifBlank { cur.timezone },
                    dateCountry = bundle.profile.dateCountry.ifBlank { cur.dateCountry },
                    weekStart = bundle.profile.weekStart.coerceIn(0, 1),
                    currency = bundle.profile.currency.ifBlank { cur.currency },
                    rateMinorPerUnit = bundle.profile.rateMinorPerUnit?.takeIf { it > 0L },
                ),
            )
            for (v in bundle.vehicles) {
                store.upsertVehicle(VehicleRecord(v.id, v.name, v.kind, v.archivedAt, v.createdAt))
            }
            for (s in bundle.shifts) {
                val shift = ShiftRecord(
                    id = s.id,
                    vehicleId = s.vehicleId,
                    status = ShiftStatus.ENDED,
                    startedAt = s.startedAt,
                    endedAt = s.endedAt,
                    localDate = s.localDate,
                    distances = Distances(s.totalM, s.businessM, s.personalM),
                    rawPolyline = s.rawPolyline,
                    matchedPolyline = s.matchedPolyline,
                    startLabel = s.startLabel,
                    endLabel = s.endLabel,
                    enrichmentState = if (s.matchedPolyline != null) EnrichmentState.MATCHED else EnrichmentState.NONE,
                    notes = s.notes,
                    updatedAt = s.updatedAt,
                )
                store.upsertShift(shift)
                for (t in s.trips) {
                    store.upsertTrip(
                        TripRecord(
                            id = t.id,
                            shiftId = s.id,
                            kind = TripKind.of(t.kind),
                            source = TripSource.of(t.source),
                            startedAt = t.startedAt,
                            endedAt = t.endedAt,
                            startLatE7 = t.startLatE7,
                            startLonE7 = t.startLonE7,
                            endLatE7 = t.endLatE7,
                            endLonE7 = t.endLonE7,
                            startLabel = t.startLabel,
                            endLabel = t.endLabel,
                            distanceM = t.distanceM,
                            purpose = t.purpose,
                        ),
                    )
                }
                for (o in s.odometer) {
                    val kind = OdometerKind.of(o.kind) ?: continue
                    store.upsertOdometer(OdometerRecord(s.id, kind, o.readingM, o.recordedAt))
                }
            }
        }
        return ImportOutcome.Imported(shifts = bundle.shifts.size, vehicles = bundle.vehicles.size)
    }

    private fun isGzip(b: ByteArray): Boolean =
        b.size >= 2 && b[0] == 0x1f.toByte() && b[1] == 0x8b.toByte()

    private fun gzip(raw: ByteArray): ByteArray {
        val out = ByteArrayOutputStream()
        GZIPOutputStream(out).use { it.write(raw) }
        return out.toByteArray()
    }

    private fun gunzip(gz: ByteArray): ByteArray =
        GZIPInputStream(ByteArrayInputStream(gz)).use { it.readBytes() }

    private fun deriveKey(password: String, salt: ByteArray, iterations: Int): SecretKeySpec {
        val spec = PBEKeySpec(password.toCharArray(), salt, iterations, KEY_BITS)
        val bytes = SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        spec.clearPassword()
        return SecretKeySpec(bytes, "AES")
    }
}
