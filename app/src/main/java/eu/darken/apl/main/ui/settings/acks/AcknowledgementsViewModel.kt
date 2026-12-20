package eu.darken.apl.main.ui.settings.acks

import androidx.lifecycle.SavedStateHandle
import dagger.hilt.android.lifecycle.HiltViewModel
import eu.darken.apl.common.WebpageTool
import eu.darken.apl.common.coroutine.DispatcherProvider
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.common.isWebLink
import eu.darken.apl.common.uix.ViewModel4
import eu.darken.apl.server.access.AccessRepo
import eu.darken.apl.server.api.DataSourceDto
import eu.darken.apl.server.datasource.DataSourcesRepo
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.withContext
import javax.inject.Inject

@HiltViewModel
class AcknowledgementsViewModel @Inject constructor(
    @Suppress("unused") private val handle: SavedStateHandle,
    private val dispatcherProvider: DispatcherProvider,
    private val webpageTool: WebpageTool,
    private val dataSourcesRepo: DataSourcesRepo,
    private val accessRepo: AccessRepo,
) : ViewModel4(
    dispatcherProvider = dispatcherProvider,
    tag = logTag("Settings", "Acknowledgements", "VM"),
) {

    val dataSources: StateFlow<DataSourcesState> = dataSourcesRepo.sources
        .map { sources -> if (sources == null) DataSourcesState.Unavailable else DataSourcesState.Listed(sources) }
        .stateIn(vmScope, SharingStarted.WhileSubscribed(5000), DataSourcesState.Loading)

    /** Waits until the data sources are offered, then refreshes them once. Cancelling the caller stops both. */
    suspend fun refreshWhileVisible() {
        withContext(dispatcherProvider.Default) {
            accessRepo.state.first { it?.offersDataSources == true }
            val result = dataSourcesRepo.refresh()
            log(tag) { "refreshWhileVisible(): $result" }
        }
    }

    fun openUrl(url: String) {
        if (!url.isWebLink()) {
            log(tag, WARN) { "openUrl(): not a web link: $url" }
            return
        }
        webpageTool.open(url)
    }
}

sealed interface DataSourcesState {
    data object Loading : DataSourcesState
    data object Unavailable : DataSourcesState
    data class Listed(val sources: List<DataSourceDto>) : DataSourcesState
}
