package eu.darken.apl.main.ui.settings.acks

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.twotone.ArrowBack
import androidx.compose.material.icons.automirrored.twotone.Article
import androidx.compose.material.icons.twotone.Public
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.hilt.navigation.compose.hiltViewModel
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

    AcknowledgementsScreen(
        onBack = { vm.navUp() },
        onOpenUrl = { vm.openUrl(it) },
    )
}

@Composable
fun AcknowledgementsScreen(
    onBack: () -> Unit,
    onOpenUrl: (String) -> Unit,
) {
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
            item {
                SettingsPreferenceItem(
                    title = "airplanes.live",
                    summary = stringResource(R.string.acks_airplanes_live_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://airplanes.live/") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "planespotters.net",
                    summary = stringResource(R.string.acks_planespotters_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://www.planespotters.net/") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "adsbdb.com",
                    summary = stringResource(R.string.acks_adsbdb_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://www.adsbdb.com/") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "hexdb.io",
                    summary = stringResource(R.string.acks_route_data_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://hexdb.io/") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "OpenFlights",
                    summary = stringResource(R.string.acks_openflights_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://openflights.org/data.php") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = stringResource(R.string.acks_vrs_label),
                    summary = stringResource(R.string.acks_vrs_routes_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://github.com/vradarserver/standing-data") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "OurAirports",
                    summary = stringResource(R.string.acks_ourairports_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://ourairports.com/data/") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "GeoNames",
                    summary = stringResource(R.string.acks_geonames_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://www.geonames.org/") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = stringResource(R.string.acks_register_faa_label),
                    summary = stringResource(R.string.acks_register_faa_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = {
                        onOpenUrl("https://www.faa.gov/licenses_certificates/aircraft_certification/aircraft_registry/releasable_aircraft_download")
                    },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = stringResource(R.string.acks_register_canada_label),
                    summary = stringResource(R.string.acks_register_canada_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://wwwapps.tc.gc.ca/Saf-Sec-Sur/2/CCARCS-RIACC/DDZip.aspx?lang=eng") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = stringResource(R.string.acks_register_nl_label),
                    summary = stringResource(R.string.acks_register_nl_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://data.overheid.nl/dataset/luchtvaartuigregister") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = stringResource(R.string.acks_register_au_label),
                    summary = stringResource(R.string.acks_register_au_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://www.casa.gov.au/aircraft/aircraft-registration/data-files-registered-aircraft") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = stringResource(R.string.acks_register_br_label),
                    summary = stringResource(R.string.acks_register_br_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = {
                        onOpenUrl("https://dados.gov.br/dados/conjuntos-dados/aeronaves-registradas-no-registro-aeronautico-brasileiro-rab")
                    },
                )
            }

            item {
                SettingsPreferenceItem(
                    title = "OpenFreeMap",
                    summary = stringResource(R.string.acks_map_tiles_desc),
                    icon = Icons.TwoTone.Public,
                    onClick = { onOpenUrl("https://openfreemap.org/") },
                )
            }

            item { SettingsCategoryHeader(title = stringResource(R.string.settings_licenses_label)) }

            item {
                SettingsPreferenceItem(
                    title = "MapLibre Native",
                    summary = stringResource(R.string.acks_maplibre_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/maplibre/maplibre-native") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "tar1090",
                    summary = stringResource(R.string.acks_tar1090_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/wiedehopf/tar1090") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = stringResource(R.string.acks_mictronics_label),
                    summary = stringResource(R.string.acks_mictronics_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/Mictronics/readsb-protobuf") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "TinySDF",
                    summary = stringResource(R.string.acks_tinysdf_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/mapbox/tiny-sdf") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "Material Design Icons",
                    summary = "materialdesignicons.com (SIL Open Font License 1.1 / Attribution 4.0 International)",
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/Templarian/MaterialDesign") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "Lottie",
                    summary = stringResource(R.string.acks_lottie_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/airbnb/lottie-android") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "Kotlin",
                    summary = stringResource(R.string.acks_kotlin_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/JetBrains/kotlin") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "Dagger",
                    summary = stringResource(R.string.acks_dagger_desc),
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://github.com/google/dagger") },
                )
            }
            item {
                SettingsPreferenceItem(
                    title = "Android",
                    summary = "Android Open Source Project (APACHE 2.0)",
                    icon = Icons.AutoMirrored.TwoTone.Article,
                    onClick = { onOpenUrl("https://source.android.com/source/licenses.html") },
                )
            }
            item {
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
