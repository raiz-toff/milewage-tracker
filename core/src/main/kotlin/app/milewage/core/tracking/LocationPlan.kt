package app.milewage.core.tracking

/** What the phone has, read once by the service. */
data class DeviceCapabilities(
    /** `LocationManager.GPS_PROVIDER` exists. */
    val hasGps: Boolean,
    /** `LocationManager.NETWORK_PROVIDER` exists (often missing on de-Googled phones). */
    val hasNetwork: Boolean,
    /** `Sensor.TYPE_SIGNIFICANT_MOTION` exists (no permission needed). */
    val hasSignificantMotion: Boolean,
)

/** `LocationRequestCompat` quality. */
enum class RequestQuality { HIGH_ACCURACY, BALANCED_POWER_ACCURACY, LOW_POWER }

/** One `LocationManager` request. */
data class ProviderRequest(
    val provider: String,
    val intervalMs: Long,
    val minDistanceM: Float,
    val maxUpdateDelayMs: Long,
    val quality: RequestQuality,
)

/**
 * The location requests for one state, and which fixes are stored. The service only applies it;
 * the choices are here so they are tested.
 *
 * Provider strategy (platform `LocationManager` only, no Google Play Services):
 *
 * - Recording uses the `gps` provider (the GNSS receiver): raw satellite fixes with GNSS time,
 *   so the engine and the server work from the same kind of fix the Expo app stored and the clock
 *   skew can be measured. Not `fused` (API 31+): on a phone with Google services it is Google's
 *   fused provider, elsewhere AOSP's; it may hand out Wi-Fi and cell positions in place of GNSS
 *   ones, smooths, and is missing below Android 12. A phone without a GNSS receiver records from
 *   `network` instead.
 * - Only fixes from the recording provider are stored ([recordingProvider]). Network positions
 *   (Wi-Fi, cell) feed the stillness decisions but are not stored: indoors a Wi-Fi
 *   position can sit 40 m off with a 30 m radius, which the engine would count as a move.
 * - `passive` delivers fixes other apps asked for at no cost; GNSS ones among them are stored too.
 */
data class LocationPlan(
    val requests: List<ProviderRequest>,
    /** Arm the significant-motion sensor (where the phone has one). */
    val significantMotion: Boolean,
    /** Fixes from this provider are stored while a shift records; null stores nothing. */
    val recordingProvider: String?,
) {
    companion object {
        val NONE = LocationPlan(emptyList(), significantMotion = false, recordingProvider = null)

        /** Passive fixes at most this often. */
        const val PASSIVE_INTERVAL_MS = 5_000L

        /** While sleeping with no shift running: passive fixes only when moved >= 25 m (zero GNSS wakeups). */
        const val SLEEP_PASSIVE_INTERVAL_MS = 10_000L
        const val SLEEP_PASSIVE_DISPLACEMENT_M = 25f

        /** Fallback sparse checks only for phones lacking `Sensor.TYPE_SIGNIFICANT_MOTION`. */
        const val FALLBACK_NETWORK_INTERVAL_MS = 180_000L
        const val FALLBACK_GPS_INTERVAL_MS = 300_000L
        const val FALLBACK_DISPLACEMENT_M = 80f

        /** Duty-cycled GNSS interval (>= 10 s lets AOSP duty-cycle the GNSS receiver between fixes). */
        const val WATCH_PROBE_INTERVAL_MS = 10_000L
        const val WATCH_CAPTURE_INTERVAL_MS = 10_000L
        const val WATCH_CAPTURE_BATCH_MS = 30_000L
        const val WATCH_POWERSAVE_INTERVAL_MS = 15_000L
        const val WATCH_POWERSAVE_BATCH_MS = 45_000L

        /** During a shift. */
        fun recording(level: PowerLevel, cadence: CadenceConfig, caps: DeviceCapabilities): LocationPlan {
            val provider = recordingProviderOf(caps) ?: return NONE
            return when (level) {
                PowerLevel.FULL -> LocationPlan(
                    listOf(
                        ProviderRequest(
                            provider, cadence.intervalMs, cadence.minDisplacementM, cadence.maxUpdateDelayMs,
                            RequestQuality.HIGH_ACCURACY,
                        ),
                    ),
                    significantMotion = false,
                    recordingProvider = provider,
                )
                PowerLevel.LOW -> LocationPlan(
                    buildList {
                        // GNSS at the sparse interval: AOSP duty-cycles the receiver at 10 s and over.
                        add(
                            ProviderRequest(
                                provider, cadence.lowPowerIntervalMs, 0f, cadence.lowPowerIntervalMs,
                                RequestQuality.HIGH_ACCURACY,
                            ),
                        )
                        if (caps.hasNetwork && provider != RawLocation.NETWORK) {
                            add(networkRequest(cadence.lowPowerIntervalMs))
                        }
                        add(passiveRequest())
                    },
                    significantMotion = caps.hasSignificantMotion,
                    recordingProvider = provider,
                )
            }
        }

        /**
         * While watching for forgotten-shift movements ([TrackingMode.WATCHING]).
         *
         * Battery discipline:
         * - [WatchPower.SLEEPING]: 0 GNSS requests. Hardware `TYPE_SIGNIFICANT_MOTION` + zero-power `passive`
         *   listener only (sparse fallback only on phones lacking `TYPE_SIGNIFICANT_MOTION`).
         * - [WatchPower.LOW_BATTERY]: 0 GNSS requests, 0 sensor trigger; `passive` only.
         * - [WatchPower.PROBING]: 10 s duty-cycled GNSS for at most 45–60 s unless driving speed is seen.
         * - [WatchPower.CAPTURING_MOVING]: 10 s (15 s in Battery Saver) duty-cycled GNSS batched to 30 s (45 s).
         * - [WatchPower.CAPTURING_STILL]: 60 s sparse watch + motion trigger during delivery stops.
         */
        fun watching(level: WatchPower, cadence: CadenceConfig, caps: DeviceCapabilities, powerSaveMode: Boolean = false): LocationPlan {
            val provider = recordingProviderOf(caps) ?: return NONE
            return when (level) {
                WatchPower.NONE -> NONE
                WatchPower.LOW_BATTERY -> LocationPlan(
                    requests = listOf(sleepPassiveRequest()),
                    significantMotion = false,
                    recordingProvider = provider,
                )
                WatchPower.SLEEPING -> LocationPlan(
                    requests = buildList {
                        add(sleepPassiveRequest())
                        if (!caps.hasSignificantMotion) {
                            if (caps.hasNetwork) {
                                add(
                                    ProviderRequest(
                                        RawLocation.NETWORK, FALLBACK_NETWORK_INTERVAL_MS, FALLBACK_DISPLACEMENT_M,
                                        FALLBACK_NETWORK_INTERVAL_MS, RequestQuality.LOW_POWER,
                                    ),
                                )
                            } else if (caps.hasGps) {
                                add(
                                    ProviderRequest(
                                        RawLocation.GPS, FALLBACK_GPS_INTERVAL_MS, FALLBACK_DISPLACEMENT_M,
                                        FALLBACK_GPS_INTERVAL_MS, RequestQuality.BALANCED_POWER_ACCURACY,
                                    ),
                                )
                            }
                        }
                    },
                    significantMotion = caps.hasSignificantMotion,
                    recordingProvider = provider,
                )
                WatchPower.PROBING -> LocationPlan(
                    requests = buildList {
                        add(
                            ProviderRequest(
                                provider, WATCH_PROBE_INTERVAL_MS, 0f, WATCH_PROBE_INTERVAL_MS,
                                RequestQuality.HIGH_ACCURACY,
                            ),
                        )
                        if (caps.hasNetwork && provider != RawLocation.NETWORK) {
                            add(networkRequest(cadence.lowPowerIntervalMs))
                        }
                        add(passiveRequest())
                    },
                    significantMotion = false,
                    recordingProvider = provider,
                )
                WatchPower.CAPTURING_MOVING -> {
                    val interval = if (powerSaveMode) WATCH_POWERSAVE_INTERVAL_MS else WATCH_CAPTURE_INTERVAL_MS
                    val batch = if (powerSaveMode) WATCH_POWERSAVE_BATCH_MS else WATCH_CAPTURE_BATCH_MS
                    LocationPlan(
                        requests = listOf(
                            ProviderRequest(provider, interval, 0f, batch, RequestQuality.HIGH_ACCURACY),
                            passiveRequest(),
                        ),
                        significantMotion = false,
                        recordingProvider = provider,
                    )
                }
                WatchPower.CAPTURING_STILL -> LocationPlan(
                    requests = buildList {
                        add(
                            ProviderRequest(
                                provider, cadence.lowPowerIntervalMs, 0f, cadence.lowPowerIntervalMs,
                                RequestQuality.HIGH_ACCURACY,
                            ),
                        )
                        if (caps.hasNetwork && provider != RawLocation.NETWORK) {
                            add(networkRequest(cadence.lowPowerIntervalMs))
                        }
                        add(passiveRequest())
                    },
                    significantMotion = caps.hasSignificantMotion,
                    recordingProvider = provider,
                )
            }
        }

        private fun recordingProviderOf(caps: DeviceCapabilities): String? = when {
            caps.hasGps -> RawLocation.GPS
            caps.hasNetwork -> RawLocation.NETWORK
            else -> null
        }

        private fun networkRequest(intervalMs: Long) =
            ProviderRequest(RawLocation.NETWORK, intervalMs, 0f, intervalMs, RequestQuality.BALANCED_POWER_ACCURACY)

        private fun passiveRequest() =
            ProviderRequest(RawLocation.PASSIVE, PASSIVE_INTERVAL_MS, 0f, PASSIVE_INTERVAL_MS, RequestQuality.LOW_POWER)

        private fun sleepPassiveRequest() =
            ProviderRequest(RawLocation.PASSIVE, SLEEP_PASSIVE_INTERVAL_MS, SLEEP_PASSIVE_DISPLACEMENT_M, SLEEP_PASSIVE_INTERVAL_MS, RequestQuality.LOW_POWER)
    }
}
