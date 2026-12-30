package app.milewage.data.gis

import app.milewage.core.backup.BackupBundle
import app.milewage.core.shift.EnrichmentState
import app.milewage.core.shift.Polyline
import app.milewage.core.shift.RoutePoint
import app.milewage.core.shift.StandaloneStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.TimeUnit

@Serializable
data class MapMatchRequest(
    val polyline: String,
    val tripEndpoints: List<TripEndpointIn> = emptyList(),
)

@Serializable
data class TripEndpointIn(
    val tripId: String,
    val startLatE7: Long,
    val startLonE7: Long,
    val endLatE7: Long,
    val endLonE7: Long,
)

@Serializable
data class MapMatchResponse(
    val matchedPolyline: String? = null,
    val startLabel: String? = null,
    val endLabel: String? = null,
    val tripLabels: List<TripLabelOut> = emptyList(),
)

@Serializable
data class TripLabelOut(
    val tripId: String,
    val startLabel: String? = null,
    val endLabel: String? = null,
)

/**
 * Stateless, anonymous road-snapping & street-name client (`POST <mapMatchUrl>/v1/map-match`).
 * Sends ONLY the shift's anonymous polyline + trip endpoints (zero user, device, or vehicle IDs).
 * Fails silently offline so the phone's local GPS polyline always displays without interruption.
 */
class MapMatcherClient(
    private val store: StandaloneStore,
    private val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(12, TimeUnit.SECONDS)
        .build(),
) {
    suspend fun enrichShiftIfEnabled(shiftId: String): Boolean = withContext(Dispatchers.IO) {
        val profile = store.profile()
        if (!profile.snapToRoads) return@withContext false
        val baseUrl = profile.mapMatchUrl.trim().trimEnd('/').takeIf { it.startsWith("https://") || it.startsWith("http://") }
            ?: return@withContext false
        val shift = store.shift(shiftId) ?: return@withContext false
        val rawPoly = shift.rawPolyline?.takeIf { it.isNotBlank() } ?: return@withContext false
        if (shift.matchedPolyline != null) return@withContext true

        // Downsample to at most 800 vertices so request stays well below 48 KB.
        val points = Polyline.decode(rawPoly)
        val sampled = downsample(points, maxPoints = 800)
        val trips = store.trips(shiftId)
        val reqPayload = MapMatchRequest(
            polyline = Polyline.encode(sampled),
            tripEndpoints = trips.mapNotNull { t ->
                val sLat = t.startLatE7 ?: return@mapNotNull null
                val sLon = t.startLonE7 ?: return@mapNotNull null
                val eLat = t.endLatE7 ?: return@mapNotNull null
                val eLon = t.endLonE7 ?: return@mapNotNull null
                TripEndpointIn(t.id, sLat, sLon, eLat, eLon)
            },
        )
        val bodyBytes = BackupBundle.json.encodeToString(MapMatchRequest.serializer(), reqPayload).encodeToByteArray()
        if (bodyBytes.size > 48 * 1024) return@withContext false

        val req = Request.Builder()
            .url("$baseUrl/v1/map-match")
            .post(bodyBytes.toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()
        val parsed = try {
            http.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use null
                val txt = resp.body.string()
                BackupBundle.json.decodeFromString(MapMatchResponse.serializer(), txt)
            }
        } catch (_: Exception) {
            null
        } ?: return@withContext false

        store.transaction {
            val fresh = store.shift(shiftId) ?: return@transaction
            store.upsertShift(
                fresh.copy(
                    matchedPolyline = parsed.matchedPolyline?.takeIf { it.isNotBlank() } ?: fresh.matchedPolyline,
                    startLabel = parsed.startLabel?.takeIf { it.isNotBlank() } ?: fresh.startLabel,
                    endLabel = parsed.endLabel?.takeIf { it.isNotBlank() } ?: fresh.endLabel,
                    enrichmentState = EnrichmentState.MATCHED,
                ),
            )
            if (parsed.tripLabels.isNotEmpty()) {
                val byId = parsed.tripLabels.associateBy { it.tripId }
                for (t in store.trips(shiftId)) {
                    val lbl = byId[t.id] ?: continue
                    store.upsertTrip(
                        t.copy(
                            startLabel = lbl.startLabel?.takeIf { it.isNotBlank() } ?: t.startLabel,
                            endLabel = lbl.endLabel?.takeIf { it.isNotBlank() } ?: t.endLabel,
                        ),
                    )
                }
            }
        }
        true
    }

    private fun downsample(points: List<RoutePoint>, maxPoints: Int): List<RoutePoint> {
        if (points.size <= maxPoints) return points
        val out = ArrayList<RoutePoint>(maxPoints)
        val last = points.size - 1
        for (i in 0 until maxPoints) {
            val idx = ((i.toLong() * last) / (maxPoints - 1)).toInt()
            out += points[idx]
        }
        return out
    }
}
