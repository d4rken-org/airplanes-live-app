package eu.darken.apl.main.ui.settings.acks

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.ArrowBack
import androidx.compose.material.icons.automirrored.twotone.Article
import androidx.compose.material.icons.twotone.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.repeatOnLifecycle
import eu.darken.apl.R
import eu.darken.apl.common.compose.aplContentWindowInsets
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.navigation.NavigationEventHandler
import eu.darken.apl.common.settings.SettingsCategoryHeader
import eu.darken.apl.common.settings.SettingsPreferenceItem

@Composable
fun AcknowledgementsScreenHost(
    vm: AcknowledgementsViewModel = hiltViewModel(),
) {
    NavigationEventHandler(vm)
    ErrorEventHandler(vm)

    val dataSources by vm.dataSources.collectAsStateWithLifecycle()
    val lifecycleOwner = LocalLifecycleOwner.current
    LaunchedEffect(lifecycleOwner) {
        lifecycleOwner.repeatOnLifecycle(Lifecycle.State.STARTED) { vm.refreshWhileVisible() }
    }

    AcknowledgementsScreen(
        dataSources = dataSources,
        onBack = { vm.navUp() },
        onOpenUrl = { vm.openUrl(it) },
    )
}

@Composable
fun AcknowledgementsScreen(
    dataSources: DataSourcesState,
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
    // The server's own entry replaces this row; hidden while loading so it doesn't flash
    val showAirplanesLive = when (dataSources) {
        DataSourcesState.Loading -> false
        DataSourcesState.Unavailable -> true
        is DataSourcesState.Listed -> dataSources.sources.none { it.id == AIRPLANES_LIVE_ID }
    }
    Scaffold(
        contentWindowInsets = aplContentWindowInsets(),
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.settings_acknowledgements_label)) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.TwoTone.ArrowBack, contentDescription = stringResource(R.string.common_back_action))
                    }
                },
            )
        },
    ) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = padding,
        ) {
            item(key = "header:data_sources") {
                SettingsCategoryHeader(title = stringResource(R.string.acks_data_sources_label))
            }
            when (dataSources) {
                DataSourcesState.Loading -> {}
                DataSourcesState.Unavailable -> item(key = "data_sources:unavailable") {
                    Text(
                        text = stringResource(R.string.acks_data_sources_empty),
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 8.dp),
                    )
                }

                is DataSourcesState.Listed -> items(
                    items = dataSources.sources,
                    key = { "source:${it.id}" },
                ) { source ->
                    DataSourceItem(source = source, onOpenUrl = onOpenUrl)
                }
            }
            if (showAirplanesLive) {
                item(key = "ack:airplanes.live") {
                    SettingsPreferenceItem(
                        title = "airplanes.live",
                        summary = stringResource(R.string.acks_airplanes_live_desc),
                        icon = Icons.TwoTone.Public,
                        onClick = { onOpenUrl("https://airplanes.live/") },
                    )
                }
            }
            item(key = "ack:planespotters.net") {
                SettingsPreferenceItem(
                    title = "planespotters.net",
                    summary = stringResource(R.string.acks_planespotters_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://www.planespotters.net/") },
                )
            }
            item(key = "ack:openfreemap") {
                SettingsPreferenceItem(
                    title = "OpenFreeMap",
                    summary = stringResource(R.string.acks_map_tiles_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://openfreemap.org/") },
                )
            }

            item(key = "header:licenses") { SettingsCategoryHeader(title = stringResource(R.string.settings_licenses_label)) }

            item(key = "license:maplibre-native") {
                SettingsPreferenceItem(
                    title = "MapLibre Native",
                    summary = stringResource(R.string.acks_maplibre_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/maplibre/maplibre-native") },
                )
            }
            item(key = "license:tar1090") {
                SettingsPreferenceItem(
                    title = "tar1090",
                    summary = stringResource(R.string.acks_tar1090_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/wiedehopf/tar1090") },
                )
            }
            item(key = "license:mictronics") {
                SettingsPreferenceItem(
                    title = stringResource(R.string.acks_mictronics_label),
                    summary = stringResource(R.string.acks_mictronics_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/Mictronics/readsb-protobuf") },
                )
            }
            item(key = "license:tinysdf") {
                SettingsPreferenceItem(
                    title = "TinySDF",
                    summary = stringResource(R.string.acks_tinysdf_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/mapbox/tiny-sdf") },
                )
            }
            item(key = "license:material-design-icons") {
                SettingsPreferenceItem(
                    title = "Material Design Icons",
                    summary = "materialdesignicons.com (SIL Open Font License 1.1 / Attribution 4.0 International)",
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/Templarian/MaterialDesign") },
                )
            }
            item(key = "license:lottie") {
                SettingsPreferenceItem(
                    title = "Lottie",
                    summary = stringResource(R.string.acks_lottie_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/airbnb/lottie-android") },
                )
            }
            item(key = "license:kotlin") {
                SettingsPreferenceItem(
                    title = "Kotlin",
                    summary = stringResource(R.string.acks_kotlin_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/JetBrains/kotlin") },
                )
            }
            item(key = "license:dagger") {
                SettingsPreferenceItem(
                    title = "Dagger",
                    summary = stringResource(R.string.acks_dagger_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/google/dagger") },
                )
            }
            item(key = "license:android") {
                SettingsPreferenceItem(
                    title = "Android",
                    summary = "Android Open Source Project (APACHE 2.0)",
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://source.android.com/source/licenses.html") },
                )
            }
            item(key = "license:android-robot") {
                SettingsPreferenceItem(
                    title = "Android",
                    summary = stringResource(R.string.acks_android_robot_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://developer.android.com/distribute/tools/promote/brand.html") },
                )
            }
        }
    }
}

internal const val AIRPLANES_LIVE_ID = "airplanes-live"
