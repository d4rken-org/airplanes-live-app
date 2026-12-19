package eu.darken.apl.map.ui.settings

import dagger.hilt.android.lifecycle.HiltViewModel
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.datastore.value
import eu.darken.apl.common.datastore.valueBlocking
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.asLog
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.flow.combine
import eu.darken.apl.common.uix.ViewModel4
import eu.darken.apl.map.core.AircraftShapes
import eu.darken.apl.map.core.AircraftShapesRepo
import eu.darken.apl.map.core.MapSettings
import eu.darken.apl.map.core.NativeMapStyle
import eu.darken.apl.map.ui.MapSizeSteps
import eu.darken.apl.map.ui.RadarOpacitySteps
import eu.darken.apl.upgrade.UpgradeRepo
import eu.darken.apl.upgrade.ui.DestinationUpgrade
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import javax.inject.Inject

@HiltViewModel
class MapSettingsViewModel @Inject constructor(
    dispatcherProvider: DispatcherProvider,
    private val mapSettings: MapSettings,
    upgradeRepo: UpgradeRepo,
    shapesRepo: AircraftShapesRepo,
) : ViewModel4(
    dispatcherProvider = dispatcherProvider,
    tag = logTag("Settings", "Map", "VM"),
) {

    val state = combine(
        mapSettings.nativeMapStyle.flow,
        mapSettings.isRestoreLastViewEnabled.flow,
        upgradeRepo.upgradeInfo,
        mapSettings.mapTextScale.flow,
        mapSettings.mapIconScale.flow,
        mapSettings.radarOpacity.flow,
    ) { style, restoreLastView, upgrade, textScale, iconScale, radarOpacity ->
        State(
            nativeMapStyle = NativeMapStyle.fromKey(style).effective(upgrade),
            isRestoreLastViewEnabled = restoreLastView,
            isUpgraded = upgrade.isSettled && upgrade.isPro,
            textScaleStep = MapSizeSteps.nearestIndex(textScale),
            iconScaleStep = MapSizeSteps.nearestIndex(iconScale),
            radarOpacityStep = RadarOpacitySteps.nearestIndex(radarOpacity),
        )
    }.asStateFlow()

    // Without them the preview's aircraft keep the generic icon
    val shapes: StateFlow<AircraftShapes?> = flow<AircraftShapes?> { emit(shapesRepo.shapes()) }
        .catch { log(tag, WARN) { "Aircraft shapes unavailable: ${it.asLog()}" } }
        .stateIn(vmScope, SharingStarted.Lazily, null)

    fun setNativeMapStyle(style: NativeMapStyle) {
        log(tag) { "setNativeMapStyle($style)" }
        mapSettings.nativeMapStyle.valueBlocking = style.key
    }

    fun toggleRestoreLastView() {
        log(tag) { "toggleRestoreLastView()" }
        mapSettings.isRestoreLastViewEnabled.valueBlocking = !mapSettings.isRestoreLastViewEnabled.valueBlocking
    }

    fun setTextScale(factor: Float) = launch {
        log(tag) { "setTextScale($factor)" }
        mapSettings.mapTextScale.value(factor)
    }

    fun setIconScale(factor: Float) = launch {
        log(tag) { "setIconScale($factor)" }
        mapSettings.mapIconScale.value(factor)
    }

    fun setRadarOpacity(factor: Float) = launch {
        log(tag) { "setRadarOpacity($factor)" }
        mapSettings.radarOpacity.value(factor)
    }

    fun goUpgrade() = navTo(DestinationUpgrade)

    data class State(
        val nativeMapStyle: NativeMapStyle,
        val isRestoreLastViewEnabled: Boolean,
        val isUpgraded: Boolean,
        /** Indices into [MapSizeSteps.factors], the nearest step to what is stored. */
        val textScaleStep: Int,
        val iconScaleStep: Int,
        /** Index into [RadarOpacitySteps.factors], the nearest step to what is stored. */
        val radarOpacityStep: Int,
    )
}
