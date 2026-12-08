package eu.darken.apl.watch.core.server

import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent
import eu.darken.apl.watch.core.alerts.PlanespottersAlertPhotoLoader
import eu.darken.apl.watch.core.alerts.WatchAlertNotifications
import eu.darken.apl.watch.core.alerts.WatchAlertPhotoLoader

@InstallIn(SingletonComponent::class)
@Module
abstract class WatchServerModule {

    @Binds
    abstract fun serverAlerts(notifications: WatchAlertNotifications): WatchServerAlerts

    @Binds
    abstract fun alertPhotoLoader(loader: PlanespottersAlertPhotoLoader): WatchAlertPhotoLoader
}
