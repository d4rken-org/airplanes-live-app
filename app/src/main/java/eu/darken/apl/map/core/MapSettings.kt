package eu.darken.apl.map.core

import android.content.Context
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.booleanPreferencesKey
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringSetPreferencesKey
import androidx.datastore.preferences.preferencesDataStore
import dagger.hilt.android.qualifiers.ApplicationContext
import eu.darken.apl.common.datastore.DataStoreValue
import eu.darken.apl.common.datastore.createValue
import eu.darken.apl.common.debug.logging.logTag
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.serialization.json.Json
import javax.inject.Inject
import javax.inject.Singleton
import eu.darken.apl.common.datastore.createValue as createJsonValue

private val Context.settingsMapDataStore by preferencesDataStore(
    name = "settings_map",
    produceMigrations = { listOf(MapLabelMigration()) },
)

@Singleton
class MapSettings internal constructor(
    private val dataStore: DataStore<Preferences>,
    json: Json,
) {

    @Inject constructor(
        @ApplicationContext context: Context,
        json: Json,
    ) : this(context.settingsMapDataStore, json)

    val nativeMapStyle = dataStore.createValue("map.native.style", NativeMapStyle.AUTO.key)
    val isAllTracksEnabled = dataStore.createValue("map.native.tracks.all.enabled", false)
    val isPredictedPathEnabled = dataStore.createValue("map.native.predicted.path.enabled", false)
    val isMilitaryOnlyEnabled = dataStore.createValue("map.native.military.only.enabled", false)
    val isMilitaryHighlightEnabled = dataStore.createValue("map.native.military.highlight.enabled", true)
    val isWatchHighlightEnabled = dataStore.createValue("map.native.watch.highlight.enabled", true)
    val isRestoreLastViewEnabled = dataStore.createValue("map.restore.last.view.enabled", true)
    val mapTextScale = dataStore.createValue("map.native.text.scale", 1f)
    val mapIconScale = dataStore.createValue("map.native.icon.scale", 1f)
    val radarOpacity = dataStore.createValue("map.native.radar.opacity", DEFAULT_RADAR_OPACITY)
    val lastCamera = dataStore.createJsonValue<SavedCamera?>("map.last.camera", null, json)

    /** Empty means all kinds, a choice of every kind reads as empty too. */
    val aircraftKinds: DataStoreValue<Set<AircraftKind>> = dataStore.createValue<Set<AircraftKind>>(
        key = KEY_AIRCRAFT_KINDS,
        reader = { raw ->
            (raw as? Set<*>).orEmpty()
                .mapNotNull { value -> AircraftKind.entries.firstOrNull { it.wire == value } }
                .toSet()
                .allAsEmpty()
        },
        writer = { kinds -> kinds.toWire().toSet() },
    )

    /** Choosing a kind while all are shown shows only that kind; unchoosing the last shows all again. */
    suspend fun toggleAircraftKind(kind: AircraftKind) {
        aircraftKinds.update { current ->
            when {
                current.isEmpty() -> setOf(kind)
                kind in current -> current - kind
                else -> current + kind
            }.allAsEmpty()
        }
    }

    suspend fun showAllAircraftKinds() {
        aircraftKinds.update { emptySet() }
    }

    private fun Set<AircraftKind>.allAsEmpty(): Set<AircraftKind> =
        if (containsAll(AircraftKind.entries)) emptySet() else this

    /** Ids of the switched on map overlays. Kept even while the server doesn't list an overlay. */
    val enabledOverlays: DataStoreValue<Set<String>> = dataStore.createValue<Set<String>>(
        key = KEY_OVERLAYS_ENABLED,
        reader = { raw -> (raw as? Set<*>).orEmpty().filterIsInstance<String>().toSet() },
        writer = { ids -> ids },
    )

    suspend fun setOverlayEnabled(id: String, enabled: Boolean) {
        enabledOverlays.update { current -> if (enabled) current + id else current - id }
    }

    val labelFields: Flow<MapLabelFields> = dataStore.data.map { it.labelFields() }

    /** Returns false if the field already had that value. */
    suspend fun setLabelField(field: MapLabelField, enabled: Boolean): Boolean {
        var changed = false
        dataStore.edit { prefs ->
            val current = prefs.labelFields()
            if (current.isEnabled(field) == enabled) return@edit
            val updated = current.with(field, enabled)
            MapLabelField.entries.forEach { prefs[it.key] = updated.isEnabled(it) }
            changed = true
        }
        return changed
    }

    private fun Preferences.labelFields(): MapLabelFields {
        val defaults = MapLabelFields()
        return MapLabelFields(
            callsign = this[MapLabelField.CALLSIGN.key] ?: defaults.callsign,
            type = this[MapLabelField.TYPE.key] ?: defaults.type,
            altitude = this[MapLabelField.ALTITUDE.key] ?: defaults.altitude,
            speed = this[MapLabelField.SPEED.key] ?: defaults.speed,
            flag = this[MapLabelField.FLAG.key] ?: defaults.flag,
            registration = this[MapLabelField.REGISTRATION.key] ?: defaults.registration,
            airline = this[MapLabelField.AIRLINE.key] ?: defaults.airline,
        )
    }

    companion object {
        internal val TAG = logTag("Map", "Settings")

        /** Lets the base map's coastlines and place names show through rain. */
        const val DEFAULT_RADAR_OPACITY = 0.7f

        internal val KEY_LABELS_ENABLED = booleanPreferencesKey("map.native.labels.enabled")
        internal val KEY_LABELS_MIGRATED = booleanPreferencesKey("map.native.labels.migrated")

        internal val MapLabelField.key: Preferences.Key<Boolean>
            get() = when (this) {
                MapLabelField.CALLSIGN -> KEY_LABEL_CALLSIGN
                MapLabelField.TYPE -> KEY_LABEL_TYPE
                MapLabelField.ALTITUDE -> KEY_LABEL_ALTITUDE
                MapLabelField.SPEED -> KEY_LABEL_SPEED
                MapLabelField.FLAG -> KEY_LABEL_FLAG
                MapLabelField.REGISTRATION -> KEY_LABEL_REGISTRATION
                MapLabelField.AIRLINE -> KEY_LABEL_AIRLINE
            }

        private val KEY_LABEL_CALLSIGN = booleanPreferencesKey("map.native.labels.callsign")
        private val KEY_LABEL_TYPE = booleanPreferencesKey("map.native.labels.type")
        private val KEY_LABEL_ALTITUDE = booleanPreferencesKey("map.native.labels.altitude")
        private val KEY_LABEL_SPEED = booleanPreferencesKey("map.native.labels.speed")
        private val KEY_LABEL_FLAG = booleanPreferencesKey("map.native.labels.flag")
        private val KEY_LABEL_REGISTRATION = booleanPreferencesKey("map.native.labels.registration")
        private val KEY_LABEL_AIRLINE = booleanPreferencesKey("map.native.labels.airline")
        private val KEY_AIRCRAFT_KINDS = stringSetPreferencesKey("map.native.kinds")
        private val KEY_OVERLAYS_ENABLED = stringSetPreferencesKey("map.native.overlays.enabled")
    }
}
