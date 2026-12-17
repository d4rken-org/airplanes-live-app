package eu.darken.apl.legs.ui

import androidx.navigation3.runtime.EntryProviderScope
import androidx.navigation3.runtime.NavKey
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import dagger.multibindings.IntoSet
import eu.darken.apl.common.navigation.NavigationEntry
import javax.inject.Inject

class LegsNavigation @Inject constructor() : NavigationEntry {
    override fun EntryProviderScope<NavKey>.setup() {
        entry<DestinationAircraftFlights> { dest ->
            AircraftFlightsScreenHost(hex = dest.hex, label = dest.label)
        }
    }
}

@Module
@InstallIn(SingletonComponent::class)
abstract class LegsNavigationModule {
    @Binds
    @IntoSet
    abstract fun navigation(nav: LegsNavigation): NavigationEntry
}
