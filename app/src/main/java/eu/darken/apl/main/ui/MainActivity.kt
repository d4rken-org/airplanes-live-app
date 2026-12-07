package eu.darken.apl.main.ui

import android.content.Intent
import android.content.res.Resources
import android.os.Bundle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.core.net.toUri
import androidx.core.splashscreen.SplashScreen.Companion.installSplashScreen
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.navigation3.runtime.entryProvider
import androidx.navigationevent.compose.LocalNavigationEventDispatcherOwner
import dagger.hilt.android.AndroidEntryPoint
import eu.darken.apl.R
import eu.darken.apl.common.compose.BottomNavSceneStrategy
import eu.darken.apl.common.github.GithubApi
import eu.darken.apl.common.debug.logging.Logging.Priority.ERROR
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.debug.recorder.core.RecorderModule
import eu.darken.apl.common.error.ErrorEventHandler
import eu.darken.apl.common.navigation.OverlaySceneStrategy
import eu.darken.apl.common.navigation.LocalNavigationController
import eu.darken.apl.common.navigation.NavigationController
import eu.darken.apl.common.navigation.NavigationDisplay
import eu.darken.apl.common.navigation.NavigationEntry
import eu.darken.apl.common.navigation.NavigationEventHandler
import eu.darken.apl.common.navigation.TabSetup
import eu.darken.apl.common.navigation.rememberNavigationState
import eu.darken.apl.common.network.NetworkStateProvider
import eu.darken.apl.common.theming.AplTheme
import eu.darken.apl.common.units.LocalUnitFormatter
import eu.darken.apl.common.units.UnitFormatter
import eu.darken.apl.main.core.ThemeState
import eu.darken.apl.main.ui.navigation.BottomNavBar
import eu.darken.apl.main.ui.navigation.LocalIsFeederTabVisible
import eu.darken.apl.main.ui.navigation.LocalIsInternetAvailable
import eu.darken.apl.main.ui.navigation.LocalStatusSlotActions
import eu.darken.apl.main.ui.navigation.LocalStatusSlotState
import eu.darken.apl.main.ui.navigation.StatusSlotActions
import eu.darken.apl.common.uix.Activity2
import eu.darken.apl.server.ServerClock
import eu.darken.apl.feeder.core.monitor.FeederMonitorNotifications
import eu.darken.apl.feeder.ui.add.NewFeederQR
import eu.darken.apl.upgrade.subscription.SubscriptionBilling
import eu.darken.apl.upgrade.subscription.showInAppMessagesWhileOwned
import eu.darken.apl.watch.core.alerts.WatchAlertNotifications
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import javax.inject.Inject

@AndroidEntryPoint
class MainActivity : Activity2("MainActivity") {

    private val vm: MainActivityVM by viewModels()

    @Inject lateinit var recorderModule: RecorderModule
    @Inject lateinit var navController: NavigationController
    @Inject lateinit var tabSetup: TabSetup
    @Inject lateinit var navigationEntries: Set<@JvmSuppressWildcards NavigationEntry>
    @Inject lateinit var networkStateProvider: NetworkStateProvider
    @Inject lateinit var subscriptionBilling: SubscriptionBilling
    @Inject lateinit var serverClock: ServerClock

    private var showSplashScreen = true
    private var isFeederTabVisibilityApplied = false
    private var pendingIntent: Intent? = null
    private var isInitialIntentHandled = false

    override fun onCreate(savedInstanceState: Bundle?) {
        val splashScreen = installSplashScreen()
        enableEdgeToEdge()
        super.onCreate(savedInstanceState)

        splashScreen.setKeepOnScreenCondition {
            (showSplashScreen || !isFeederTabVisibilityApplied) && savedInstanceState == null
        }

        // A recreated activity still carries the intent it was started with, it was handled back then
        if (savedInstanceState == null) pendingIntent = intent
        vm.onGo()

        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.RESUMED) {
                subscriptionBilling.showInAppMessagesWhileOwned(this@MainActivity)
            }
        }

        setContent {
            // Prime WindowInsets before first layout to prevent 0-inset first composition
            val primedInsets = WindowInsets.safeDrawing
            LaunchedEffect(Unit) {
                log(TAG) { "WindowInsets primed: $primedInsets" }
            }

            val themeState by vm.themeState.collectAsState(initial = ThemeState())
            val unitSettings by vm.unitSettings.collectAsState()
            val configuration = LocalConfiguration.current
            val unitFormatter = remember(unitSettings, configuration) {
                val (aircraftUnits, distanceSetting) = unitSettings
                // The system's region, the app's own locale says which language, not which roads
                val region = Resources.getSystem().configuration.locales[0].country
                UnitFormatter(aircraftUnits, distanceSetting.resolve(region), configuration.locales[0])
            }

            CompositionLocalProvider(
                LocalNavigationEventDispatcherOwner provides this@MainActivity,
                LocalUnitFormatter provides unitFormatter,
            ) {
                AplTheme(state = themeState) {
                    val navState = rememberNavigationState(tabSetup)
                    remember(navState) { navController.setup(navState) }
                    val isInternetAvailable by networkStateProvider.networkState
                        .map { it.isInternetAvailable }
                        .collectAsState(initial = true)
                    val isFeederTabVisible by vm.isFeederTabVisible.collectAsState()
                    val statusSlot by vm.statusSlot.collectAsStateWithLifecycle()
                    val statusSlotActions = remember {
                        StatusSlotActions(
                            now = { serverClock.now() },
                            onDismiss = { vm.dismissPlannedMaintenance(it) },
                        )
                    }
                    // The VM value can arrive before this composition has used it, so release the splash from here
                    SideEffect { if (isFeederTabVisible != null) isFeederTabVisibilityApplied = true }

                    LaunchedEffect(Unit) {
                        showSplashScreen = false
                        pendingIntent?.let {
                            pendingIntent = null
                            handleIntent(it)
                        }
                        isInitialIntentHandled = true
                    }

                    CompositionLocalProvider(
                        LocalNavigationController provides navController,
                        LocalIsInternetAvailable provides isInternetAvailable,
                        LocalIsFeederTabVisible provides (isFeederTabVisible ?: true),
                        LocalStatusSlotState provides statusSlot,
                        LocalStatusSlotActions provides statusSlotActions,
                    ) {
                        NavigationEventHandler(vm)
                        ErrorEventHandler(vm)

                        LaunchedEffect(navState.inTabs) {
                            if (navState.inTabs) vm.onTabsShown()
                        }

                        val updateRelease by vm.updateRelease.collectAsState()
                        val release = updateRelease
                        if (release != null) {
                            UpdateDialog(
                                release = release,
                                onDismiss = { vm.snoozeUpdate(release) },
                            )
                        }

                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background),
                        ) {
                            NavigationDisplay(
                                state = navState,
                                sceneStrategy = remember {
                                    OverlaySceneStrategy()
                                        .then(BottomNavSceneStrategy { tab -> BottomNavBar(selectedTab = tab) })
                                        .then(androidx.navigation3.scene.SinglePaneSceneStrategy())
                                },
                                entryProvider = remember {
                                    entryProvider {
                                        navigationEntries.forEach { navEntry ->
                                            with(navEntry) { setup() }
                                        }
                                    }
                                },
                                onBack = { navController.up() },
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        // After process death the recreated activity can get this before its first composition set up navigation
        if (!isInitialIntentHandled) {
            log(TAG) { "Navigation not ready, keeping intent for first composition: $intent" }
            pendingIntent = intent
            return
        }
        handleIntent(intent)
    }

    private fun handleIntent(intent: Intent) {
        if (!navController.isReady) {
            log(TAG, WARN) { "navController not ready, dropping intent: $intent" }
            return
        }
        log(TAG) { "Handling intent $intent" }
        when (intent.action) {
            Intent.ACTION_MAIN -> {
                // NOOP
            }

            Intent.ACTION_VIEW -> {
                val data = intent.data
                if (data != null && NewFeederQR.isValid(data.toString())) {
                    log(TAG) { "Received feeder QR code: $data" }
                    navController.goTo(
                        eu.darken.apl.feeder.ui.DestinationAddFeeder(qrData = data.toString())
                    )
                } else {
                    log(TAG, WARN) { "Invalid or unsupported VIEW intent data: $data" }
                }
            }

            WatchAlertNotifications.ALERT_SHOW_ACTION -> {
                val watchId = intent.getStringExtra(WatchAlertNotifications.ARG_WATCHID)
                if (watchId == null) {
                    log(TAG, ERROR) { "watchId was null" }
                } else {
                    vm.showWatchAlert(
                        watchId = watchId,
                        hex = intent.getStringExtra(WatchAlertNotifications.ARG_AIRCRAFT_HEX),
                        observedAt = intent
                            .takeIf { it.hasExtra(WatchAlertNotifications.ARG_OBSERVED_AT) }
                            ?.getLongExtra(WatchAlertNotifications.ARG_OBSERVED_AT, 0L),
                    )
                }
            }

            WatchAlertNotifications.WATCH_LIST_SHOW_ACTION -> vm.showWatchList()

            FeederMonitorNotifications.FEEDER_SHOW_ACTION -> {
                val feederId = intent.getStringExtra(FeederMonitorNotifications.ARG_FEEDER_ID)
                if (feederId == null) {
                    log(TAG, ERROR) { "feederId was null" }
                } else {
                    vm.showFeeder(feederId)
                }
            }

            else -> log(TAG, WARN) { "Unknown intent type: ${intent.action}" }
        }
    }

    companion object {
        private val TAG = logTag("Main", "Activity")
    }
}

@Composable
private fun UpdateDialog(
    release: GithubApi.ReleaseInfo,
    onDismiss: () -> Unit,
) {
    val context = androidx.compose.ui.platform.LocalContext.current
    var dismissed by remember { mutableStateOf(false) }

    if (dismissed) {
        LaunchedEffect(Unit) { onDismiss() }
        return
    }

    AlertDialog(
        onDismissRequest = { dismissed = true },
        title = { Text(stringResource(R.string.update_available_dialog_title)) },
        text = { Text(stringResource(R.string.update_available_dialog_message)) },
        confirmButton = {
            val apkAsset = release.assets.find { it.name.endsWith(".apk", ignoreCase = true) }
            if (apkAsset != null) {
                TextButton(onClick = {
                    val intent = Intent(Intent.ACTION_VIEW).apply { data = apkAsset.downloadUrl.toUri() }
                    context.startActivity(intent)
                }) {
                    Text(stringResource(R.string.update_available_download_action))
                }
            }
            TextButton(onClick = {
                val intent = Intent(Intent.ACTION_VIEW).apply { data = release.htmlUrl.toUri() }
                context.startActivity(intent)
            }) {
                Text(stringResource(R.string.update_available_show_action))
            }
        },
        dismissButton = {
            TextButton(onClick = { dismissed = true }) {
                Text(stringResource(R.string.common_dismiss_action))
            }
        },
    )
}
