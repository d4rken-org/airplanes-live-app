package eu.darken.apl.backup.core

import android.content.Context
import android.net.Uri
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.datastore.value
import eu.darken.apl.common.debug.logging.Logging.Priority.ERROR
import eu.darken.apl.common.debug.logging.Logging.Priority.INFO
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.feeder.core.config.FeederSettings
import eu.darken.apl.server.api.WatchDefinition
import eu.darken.apl.watch.core.db.WatchDatabase
import eu.darken.apl.watch.core.db.types.LegacyWatchTypes
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.decodedFilter
import eu.darken.apl.watch.core.filter.WatchAlertSettings
import eu.darken.apl.watch.core.filter.WatchFilter
import eu.darken.apl.watch.core.filter.WatchFilterCodec
import eu.darken.apl.watch.core.server.WatchListSyncScheduler
import eu.darken.apl.watch.core.server.WatchServerMode
import eu.darken.apl.watch.core.singletonHex
import eu.darken.apl.watch.core.types.AircraftWatch
import eu.darken.apl.watch.core.types.FilterWatch
import eu.darken.apl.watch.core.types.FlightWatch
import eu.darken.apl.watch.core.types.LocationWatch
import eu.darken.apl.watch.core.types.SquawkWatch
import eu.darken.apl.watch.core.types.Watch
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import java.io.EOFException
import java.io.FileNotFoundException
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipInputStream
import java.util.zip.ZipOutputStream
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class BackupRepo @Inject constructor(
    @ApplicationContext private val context: Context,
    private val watchDatabase: WatchDatabase,
    private val feederSettings: FeederSettings,
    private val json: Json,
    private val dispatcherProvider: DispatcherProvider,
    private val serverMode: WatchServerMode,
    private val syncScheduler: WatchListSyncScheduler,
) {

    enum class BackupStep {
        WATCHES,
        FEEDERS,
        WRITING_FILE,
        READING_FILE,
    }

    @Volatile
    private var cachedBackupData: BackupData? = null

    data class BackupPreview(
        val watchCount: Int,
        val feederCount: Int,
    )

    data class BackupOptions(
        val includeWatches: Boolean = true,
        val includeFeeders: Boolean = true,
    )

    data class RestorePreview(
        val appVersion: String,
        val appVersionCode: Long,
        val createdAt: Instant,
        val watchCount: Int,
        val feederCount: Int,
        val versionMismatch: Boolean,
    )

    data class RestoreOptions(
        val includeWatches: Boolean = true,
        val includeFeeders: Boolean = true,
    )

    data class RestoreResult(
        val watchesImported: Int = 0,
        val watchesExisted: Int = 0,
        val watchesFailed: Int = 0,
        val watchAlertsImported: Int = 0,
        val feedersImported: Int = 0,
        val feedersExisted: Int = 0,
        val errors: List<RestoreError> = emptyList(),
    )

    data class RestoreError(
        val section: Section,
        val cause: Throwable,
    ) {
        enum class Section { WATCHES, FEEDERS }
    }

    suspend fun getBackupPreview(): BackupPreview = withContext(dispatcherProvider.IO) {
        BackupPreview(
            watchCount = watchDatabase.watchCount(),
            feederCount = feederSettings.feederGroup.value().configs.size,
        )
    }

    suspend fun createBackup(
        uri: Uri,
        options: BackupOptions,
        onProgress: (suspend (BackupStep) -> Unit)? = null,
    ) = withContext(dispatcherProvider.IO) {
        log(TAG) { "createBackup($uri, $options)" }

        onProgress?.invoke(BackupStep.WATCHES)
        val watchBackup = if (options.includeWatches) {
            WatchBackup(items = backupItemsOf(watchDatabase.snapshot()))
        } else null

        onProgress?.invoke(BackupStep.FEEDERS)
        val feederBackup = if (options.includeFeeders) {
            FeederBackup(configs = feederSettings.feederGroup.value().configs.toList())
        } else null

        onProgress?.invoke(BackupStep.WRITING_FILE)
        val backupData = BackupData(
            version = backupVersionFor(watchBackup),
            createdAt = Instant.now(),
            appVersion = BuildConfigWrap.VERSION_NAME,
            appVersionCode = BuildConfigWrap.VERSION_CODE,
            watches = watchBackup,
            feeders = feederBackup,
        )

        val jsonString = json.encodeToString(BackupData.serializer(), backupData)

        val output = try {
            context.contentResolver.openOutputStream(uri)
        } catch (e: FileNotFoundException) {
            throw BackupException.CannotOpen("Could not open output stream for $uri", e)
        } ?: throw BackupException.CannotOpen("Could not open output stream for $uri")

        output.use { outputStream ->
            ZipOutputStream(outputStream).use { zipOut ->
                zipOut.putNextEntry(ZipEntry(BACKUP_ENTRY_NAME))
                zipOut.write(jsonString.toByteArray(Charsets.UTF_8))
                zipOut.closeEntry()
            }
        }

        log(TAG, INFO) { "Backup created successfully" }
    }

    suspend fun readBackup(uri: Uri): RestorePreview = withContext(dispatcherProvider.IO) {
        log(TAG) { "readBackup($uri)" }

        val input = try {
            context.contentResolver.openInputStream(uri)
        } catch (e: FileNotFoundException) {
            throw BackupException.CannotOpen("Could not open input stream for $uri", e)
        } ?: throw BackupException.CannotOpen("Could not open input stream for $uri")

        val jsonString = input.use { inputStream ->
            try {
                ZipInputStream(inputStream).use { zipIn ->
                    val entry = zipIn.nextEntry ?: throw BackupException.Invalid("Empty zip file")

                    if (entry.name != BACKUP_ENTRY_NAME) {
                        throw BackupException.Invalid("Invalid backup: expected $BACKUP_ENTRY_NAME, got ${entry.name}")
                    }

                    val bytes = zipIn.readBytesLimited(MAX_UNCOMPRESSED_SIZE)

                    if (zipIn.nextEntry != null) {
                        throw BackupException.Invalid("Invalid backup: zip contains multiple entries")
                    }

                    String(bytes, Charsets.UTF_8)
                }
            } catch (e: ZipException) {
                throw BackupException.Invalid("Corrupt zip file", e)
            } catch (e: EOFException) {
                throw BackupException.Invalid("Corrupt zip file", e)
            }
        }

        val data = try {
            json.decodeFromString(BackupData.serializer(), jsonString)
        } catch (e: SerializationException) {
            throw BackupException.Invalid("Backup JSON does not decode", e)
        } catch (e: DateTimeParseException) {
            throw BackupException.Invalid("Backup JSON has an invalid timestamp", e)
        }

        if (data.version > BACKUP_VERSION) throw BackupException.NewerVersion(data.version)

        cachedBackupData = data

        log(TAG, INFO) {
            "Parsed backup: version=${data.version}, watches=${data.watches?.items?.size ?: 0}, " +
                    "feeders=${data.feeders?.configs?.size ?: 0}, " +
                    "beastStats=${data.feeders?.beastStats?.size ?: 0}, mlatStats=${data.feeders?.mlatStats?.size ?: 0}"
        }

        RestorePreview(
            appVersion = data.appVersion,
            appVersionCode = data.appVersionCode,
            createdAt = data.createdAt,
            watchCount = data.watches?.items?.size ?: 0,
            feederCount = data.feeders?.configs?.size ?: 0,
            versionMismatch = data.appVersionCode != BuildConfigWrap.VERSION_CODE,
        )
    }

    suspend fun restoreBackup(
        options: RestoreOptions,
        onProgress: (suspend (BackupStep) -> Unit)? = null,
    ): RestoreResult = withContext(NonCancellable + dispatcherProvider.IO) {
        val data = cachedBackupData ?: throw IllegalStateException("No backup data cached. Call readBackup() first.")
        log(TAG) { "restoreBackup($options)" }

        var watchesImported = 0
        var watchesExisted = 0
        var watchesFailed = 0
        var watchAlertsImported = 0
        var feedersImported = 0
        var feedersExisted = 0
        val errors = mutableListOf<RestoreError>()

        // Watches
        onProgress?.invoke(BackupStep.WATCHES)
        if (options.includeWatches && data.watches != null) {
            try {
                log(TAG, INFO) { "Watch import: ${data.watches.items.size} items" }
                val mode = serverMode.current()
                val legacyRegistrations = data.aircraftCache?.items.orEmpty()
                    .mapNotNull { cached ->
                        cached.registration?.takeIf { it.isNotBlank() }?.let { cached.hex.uppercase() to it }
                    }
                    .toMap()

                val items = data.watches.items
                watchDatabase.importing {
                    // counterpart: WatchRepo.findAircraft
                    val known = watches().mapNotNullTo(mutableSetOf()) { watch ->
                        watch.decodedFilter?.let { WatchFilterCodec.encodeCanonical(it) }
                    }
                    // Oldest first, so a sync running meanwhile uploads the watches in the order they were created
                    items.withIndex().sortedBy { it.value.createdAt }.forEach { (index, item) ->
                        try {
                            val row = item.toRow(legacyRegistrations)
                            if (row.filter in known) {
                                watchesExisted++
                            } else {
                                insert(row)
                                // A backup holding the same watch twice imports it once
                                known += row.filter
                                watchesImported++
                                if (item.notificationEnabled) watchAlertsImported++
                            }
                        } catch (e: CancellationException) {
                            throw e
                        } catch (e: Exception) {
                            log(TAG, WARN) { "Failed to import watch at index $index: ${e.message}" }
                            watchesFailed++
                        }
                    }
                }

                log(TAG, INFO) {
                    "Watch import: imported=$watchesImported, existed=$watchesExisted, failed=$watchesFailed, " +
                            "alerts imported=$watchAlertsImported, server mode=${mode.isActive}"
                }
                if (mode.isActive && watchesImported > 0) syncScheduler.requestSync("restore")
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(TAG, ERROR) { "Watch restore failed: ${e.message}" }
                errors.add(RestoreError(RestoreError.Section.WATCHES, e))
            }
        }

        // Feeders
        onProgress?.invoke(BackupStep.FEEDERS)
        if (options.includeFeeders && data.feeders != null) {
            try {
                log(TAG, INFO) { "Feeder import: ${data.feeders.configs.size} configs in backup" }
                val existingGroup = feederSettings.feederGroup.value()
                val existingIds = existingGroup.configs.map { it.receiverId }.toSet()
                log(TAG, INFO) { "Feeder import: ${existingIds.size} existing feeders: $existingIds" }
                val newConfigs = data.feeders.configs.filter { it.receiverId !in existingIds }
                val newIds = newConfigs.map { it.receiverId }.toSet()
                log(TAG, INFO) { "Feeder import: ${newConfigs.size} new configs to import: $newIds" }

                if (newConfigs.isNotEmpty()) {
                    val result = feederSettings.feederGroup.update { current ->
                        log(TAG, INFO) { "Feeder import: current configs=${current.configs.size}, adding ${newConfigs.size}" }
                        current.copy(configs = current.configs + newConfigs)
                    }
                    log(TAG, INFO) { "Feeder import: update result old=${result.old.configs.size}, new=${result.new.configs.size}" }
                }

                feedersImported = newConfigs.size
                feedersExisted = data.feeders.configs.size - newConfigs.size
                log(TAG, INFO) { "Feeder import: imported=$feedersImported, skipped=$feedersExisted" }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log(TAG, ERROR) { "Feeder restore failed: ${e.message}" }
                errors.add(RestoreError(RestoreError.Section.FEEDERS, e))
            }
        } else {
            log(TAG, INFO) { "Feeder import: skipped (includeFeeders=${options.includeFeeders}, hasFeeders=${data.feeders != null})" }
        }

        RestoreResult(
            watchesImported = watchesImported,
            watchesExisted = watchesExisted,
            watchesFailed = watchesFailed,
            watchAlertsImported = watchAlertsImported,
            feedersImported = feedersImported,
            feedersExisted = feedersExisted,
            errors = errors,
        ).also { log(TAG, INFO) { "Restore completed: $it" } }
    }

    /** The row a restore inserts for [this], under a new id; throws for an item that is incomplete or invalid. */
    private fun WatchItemBackup.toRow(legacyRegistrations: Map<String, String>): WatchEntity {
        val settings = alertSettings?.takeUnless { it is JsonNull }?.let {
            WatchAlertSettings.decode(it.toString()) ?: throw IllegalArgumentException("Watch has invalid alert settings")
        }
        val filterObject = filter?.takeUnless { it is JsonNull }
        if (filterObject != null) {
            val decoded = when (val result = WatchFilterCodec.decodeStrict(filterObject)) {
                is WatchFilterCodec.StrictResult.Valid -> result.filter
                is WatchFilterCodec.StrictResult.Invalid -> throw IllegalArgumentException("Filter watch invalid: ${result.error}")
            }
            val singleHex = decoded.singletonHex
            val registration = singleHex?.let { hex ->
                lastRegistration?.takeIf { it.isNotBlank() } ?: legacyRegistrations[hex]
            }
            return WatchEntity.of(
                filter = decoded,
                createdAt = createdAt,
                name = name,
                note = userNote,
                notificationEnabled = notificationEnabled,
                lastRegistration = registration,
                alertSettings = settings.storedEncoding(),
                settingsGeneration = settings.restoredGeneration(),
            )
        }

        return when (type) {
            LegacyWatchTypes.AIRCRAFT -> {
                val hex = hexCode ?: throw IllegalArgumentException("Aircraft watch missing hexCode")
                val registration = lastRegistration?.takeIf { it.isNotBlank() } ?: legacyRegistrations[hex.uppercase()]
                row(LegacyWatchTypes.aircraft(hex), settings, name = name, lastRegistration = registration)
            }

            LegacyWatchTypes.FLIGHT -> {
                val value = callsign ?: throw IllegalArgumentException("Flight watch missing callsign")
                row(LegacyWatchTypes.flight(value), settings, name = name)
            }

            LegacyWatchTypes.SQUAWK -> {
                val code = squawkCode ?: throw IllegalArgumentException("Squawk watch missing squawkCode")
                row(LegacyWatchTypes.squawk(code), settings, name = name)
            }

            LegacyWatchTypes.LOCATION -> {
                val label = locationLabel ?: throw IllegalArgumentException("Location watch missing label")
                val lat = latitude ?: throw IllegalArgumentException("Location watch missing latitude")
                val lon = longitude ?: throw IllegalArgumentException("Location watch missing longitude")
                val radius = radiusInMeters ?: throw IllegalArgumentException("Location watch missing radius")
                if (!LocationWatch.altitudeBandAllowed(minAltitudeFt, maxAltitudeFt)) {
                    throw IllegalArgumentException("Location watch altitude band $minAltitudeFt..$maxAltitudeFt ft is invalid")
                }
                row(LegacyWatchTypes.location(lat, lon, radius, minAltitudeFt, maxAltitudeFt), settings, name = name ?: label)
            }

            else -> throw IllegalArgumentException("Unknown watch type: $type")
        }
    }

    private fun WatchItemBackup.row(
        definition: WatchDefinition,
        settings: WatchAlertSettings?,
        name: String? = null,
        lastRegistration: String? = null,
    ) = WatchEntity.legacy(
        definition = definition,
        createdAt = createdAt,
        name = name,
        note = userNote,
        notificationEnabled = notificationEnabled,
        lastRegistration = lastRegistration,
        alertSettings = settings.storedEncoding(),
        settingsGeneration = settings.restoredGeneration(),
    )

    private fun WatchAlertSettings?.storedEncoding(): String? = this?.takeIf { it != WatchAlertSettings() }?.encode()

    /** 1 for settings the server has yet to learn about, see BackupRestoreSyncTest. */
    private fun WatchAlertSettings?.restoredGeneration(): Long = if (storedEncoding() != null) 1 else 0

    /**
     * Today's items of backup version 1 or 2 while they restore every watch as it is, else version 3 items: the
     * legacy item with a name and alert settings, or a filter item. Throws for a watch no item restores.
     */
    private fun backupItemsOf(watches: List<Watch>): List<WatchItemBackup> {
        val expected = watches.map { watch ->
            watch.backupContent() ?: throw IllegalStateException("Watch ${watch.id} has no backup representation")
        }
        val legacy = watches.zip(expected).map { (watch, content) -> watch.legacyItem()?.takeIf { it.restoresAs(content) } }
        if (legacy.all { it != null }) return legacy.map { it!! }

        return watches.zip(expected).map { (watch, content) ->
            watch.legacyItem()?.withNameAndSettings(watch, content)?.takeIf { it.restoresAs(content) }
                ?: watch.filterItem(watch.decodedFilter!!, content).takeIf { it.restoresAs(content) }
                ?: throw IllegalStateException("Watch ${watch.id} has no backup representation")
        }
    }

    /** What a backup has to bring back of a watch. */
    private data class BackupContent(
        val filter: String,
        val name: String?,
        val note: String,
        val notificationEnabled: Boolean,
        val alertSettings: WatchAlertSettings,
        val registration: String?,
        val createdAt: Instant,
    )

    /** Null for a watch no backup can bring back: its filter or alert settings don't decode. */
    private fun Watch.backupContent(): BackupContent? {
        val decoded = decodedFilter ?: return null
        return BackupContent(
            filter = WatchFilterCodec.encodeCanonical(decoded),
            // A location item always carries a label, "" for none
            name = if (this is LocationWatch) name.orEmpty() else name,
            note = note,
            notificationEnabled = isNotificationEnabled,
            alertSettings = alertSettings?.let { WatchAlertSettings.decode(it) ?: return null } ?: WatchAlertSettings(),
            registration = (this as? AircraftWatch)?.lastRegistration?.takeIf { it.isNotBlank() },
            createdAt = addedAt,
        )
    }

    /** Written, read back and restored as [restoreBackup] would, without the old aircraft cache. */
    private fun WatchItemBackup.restoresAs(content: BackupContent): Boolean {
        val serializer = WatchItemBackup.serializer()
        val readBack = json.decodeFromString(serializer, json.encodeToString(serializer, this))
        val row = try {
            readBack.toRow(emptyMap())
        } catch (e: IllegalArgumentException) {
            return false
        }
        return Watch.from(row).backupContent() == content
    }

    private fun WatchItemBackup.withNameAndSettings(watch: Watch, content: BackupContent) = copy(
        // A location item's label is its name
        name = watch.name.takeIf { watch !is LocationWatch },
        alertSettings = content.alertSettings.encodedElement(),
    )

    private fun Watch.filterItem(filter: WatchFilter, content: BackupContent) = WatchItemBackup(
        type = FILTER_ITEM_TYPE,
        createdAt = addedAt,
        notificationEnabled = isNotificationEnabled,
        userNote = note,
        lastRegistration = (this as? AircraftWatch)?.lastRegistration,
        name = name,
        alertSettings = content.alertSettings.encodedElement(),
        filter = WatchFilterCodec.canonicalObject(filter),
    )

    private fun WatchAlertSettings.encodedElement(): JsonElement? =
        storedEncoding()?.let { json.parseToJsonElement(it) }

    fun clearCache() {
        cachedBackupData = null
    }

    /** Older apps read what they can: version 1 has no altitude bands, version 2 no filters, names or alert settings. */
    private fun backupVersionFor(watches: WatchBackup?): Int {
        val items = watches?.items.orEmpty()
        return when {
            items.any { it.filter != null || it.name != null || it.alertSettings != null } -> BACKUP_VERSION
            items.any { it.minAltitudeFt != null || it.maxAltitudeFt != null } -> BACKUP_VERSION_WITHOUT_FILTERS
            else -> BACKUP_VERSION_WITHOUT_ALTITUDE_BANDS
        }
    }

    companion object {
        private const val BACKUP_VERSION = 3
        private const val BACKUP_VERSION_WITHOUT_FILTERS = 2
        private const val BACKUP_VERSION_WITHOUT_ALTITUDE_BANDS = 1
        private const val FILTER_ITEM_TYPE = "filter"
        private const val BACKUP_ENTRY_NAME = "backup.json"
        private const val MAX_UNCOMPRESSED_SIZE = 50L * 1024 * 1024 // 50MB
        internal val TAG = logTag("Backup", "Repo")
    }
}

/** The item backup versions 1 and 2 write; it holds a location radius only as Float metres. */
private fun Watch.legacyItem(): WatchItemBackup? {
    return when (this) {
        is AircraftWatch -> WatchItemBackup(
            type = LegacyWatchTypes.AIRCRAFT,
            createdAt = addedAt,
            notificationEnabled = isNotificationEnabled,
            userNote = note,
            hexCode = hex,
            lastRegistration = lastRegistration,
        )

        is FlightWatch -> WatchItemBackup(
            type = LegacyWatchTypes.FLIGHT,
            createdAt = addedAt,
            notificationEnabled = isNotificationEnabled,
            userNote = note,
            callsign = callsign,
        )

        is SquawkWatch -> WatchItemBackup(
            type = LegacyWatchTypes.SQUAWK,
            createdAt = addedAt,
            notificationEnabled = isNotificationEnabled,
            userNote = note,
            squawkCode = code,
        )

        is LocationWatch -> WatchItemBackup(
            type = LegacyWatchTypes.LOCATION,
            createdAt = addedAt,
            notificationEnabled = isNotificationEnabled,
            userNote = note,
            locationLabel = label,
            latitude = latitude,
            longitude = longitude,
            radiusInMeters = radiusInMeters,
            minAltitudeFt = minAltitudeFt,
            maxAltitudeFt = maxAltitudeFt,
        )

        // Writing it as one of the four types would change what it matches
        is FilterWatch -> null
    }
}

private fun ZipInputStream.readBytesLimited(maxSize: Long): ByteArray {
    val buffer = ByteArray(8192)
    var totalRead = 0L
    val output = java.io.ByteArrayOutputStream()

    while (true) {
        val bytesRead = read(buffer)
        if (bytesRead == -1) break
        totalRead += bytesRead
        if (totalRead > maxSize) {
            throw BackupException.TooLarge(maxSizeMb = maxSize / 1024 / 1024)
        }
        output.write(buffer, 0, bytesRead)
    }

    return output.toByteArray()
}
