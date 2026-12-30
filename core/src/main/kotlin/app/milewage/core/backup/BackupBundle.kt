package app.milewage.core.backup

import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/**
 * Portable `.milewage` backup & future static Web-Viewer import schema (`schemaVersion = 1`).
 * Human-inspectable JSON (gzipped by `:data`, optionally wrapped in [EncryptedBackupEnvelope]).
 */
@Serializable
data class BackupBundle(
    val magic: String = MAGIC,
    val schemaVersion: Int = SCHEMA_VERSION,
    val exportedAt: Long,
    val profile: BackupProfile,
    val vehicles: List<BackupVehicle>,
    val shifts: List<BackupShift>,
) {
    companion object {
        const val MAGIC = "MILEWAGE"
        const val SCHEMA_VERSION = 1

        val json: Json = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }
    }
}

@Serializable
data class BackupProfile(
    val distanceUnit: String,
    val timeFormat: String,
    val timezone: String,
    val dateCountry: String = "CA",
    val weekStart: Int = 1,
    val currency: String = "CAD",
    val rateMinorPerUnit: Long? = null,
)

@Serializable
data class BackupVehicle(
    val id: String,
    val name: String,
    val kind: String = "car",
    val archivedAt: Long? = null,
    val createdAt: Long = 0L,
)

@Serializable
data class BackupShift(
    val id: String,
    val vehicleId: String,
    val startedAt: Long,
    val endedAt: Long,
    val localDate: String,
    val totalM: Long,
    val businessM: Long,
    val personalM: Long,
    val rawPolyline: String? = null,
    val matchedPolyline: String? = null,
    val startLabel: String? = null,
    val endLabel: String? = null,
    val notes: String? = null,
    val updatedAt: Long,
    val trips: List<BackupTrip> = emptyList(),
    val odometer: List<BackupOdometer> = emptyList(),
)

@Serializable
data class BackupTrip(
    val id: String,
    val kind: String,
    val source: String,
    val startedAt: Long,
    val endedAt: Long,
    val startLatE7: Long? = null,
    val startLonE7: Long? = null,
    val endLatE7: Long? = null,
    val endLonE7: Long? = null,
    val startLabel: String? = null,
    val endLabel: String? = null,
    val distanceM: Long,
    val purpose: String = "",
)

@Serializable
data class BackupOdometer(
    val kind: String,
    val readingM: Long,
    val recordedAt: Long,
)

/** Envelope written when the user ticks "Protect with password" during export. */
@Serializable
data class EncryptedBackupEnvelope(
    val magic: String = MAGIC_ENC,
    val schemaVersion: Int = 1,
    val kdf: String = "PBKDF2-HMAC-SHA256",
    val iterations: Int = 210_000,
    val saltBase64: String,
    val ivBase64: String,
    val cipher: String = "AES-256-GCM",
    val ciphertextBase64: String,
) {
    companion object {
        const val MAGIC_ENC = "MILEWAGE_ENC"
    }
}
