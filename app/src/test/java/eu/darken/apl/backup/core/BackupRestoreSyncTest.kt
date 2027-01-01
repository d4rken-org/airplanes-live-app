package eu.darken.apl.backup.core

import android.net.Uri
import eu.darken.apl.common.serialization.SerializationModule
import eu.darken.apl.watch.core.server.SyncTestHarness
import eu.darken.apl.watch.core.server.WatchServerMode
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class BackupRestoreSyncTest : SyncTestHarness() {

    private fun backupRepo() = BackupRepo(
        context = context,
        watchDatabase = db,
        feederSettings = mockk(relaxed = true),
        json = SerializationModule().json(),
        dispatcherProvider = TestDispatcherProvider(),
        serverMode = WatchServerMode(accessRepo, db),
        syncScheduler = mockk(relaxed = true),
    )

    private suspend fun restore(text: String): BackupRepo.RestoreResult {
        val zip = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { out ->
                out.putNextEntry(ZipEntry("backup.json"))
                out.write(text.toByteArray())
                out.closeEntry()
            }
        }.toByteArray()
        val uri = Uri.parse("content://eu.darken.apl.test/backup.zip")
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(zip))
        val repo = backupRepo()
        repo.readBackup(uri)
        return repo.restoreBackup(BackupRepo.RestoreOptions(includeWatches = true, includeFeeders = false))
    }

    private fun sentSettings(from: Int = 0) = selections(from).map { selection ->
        selection.watches.mapNotNull { entry -> entry.alertSettings?.let { entry.localId to it.toString() } }.toMap()
    }

    @Test
    fun `restored alert settings wait for aircraft events, then go in one selection`() = runBlocking<Unit> {
        restore(
            """{"version":3,"createdAt":"2026-10-18T11:00:00Z","appVersion":"test","appVersionCode":1,""" +
                """"watches":{"items":[{"type":"aircraft","createdAt":"2026-10-18T11:00:00Z","notificationEnabled":true,""" +
                """"hexCode":"3C65A3","alertSettings":$MATCHED_SETTINGS}]}}"""
        ).watchesImported shouldBe 1
        val watch = db.snapshot().single()
        watch.alertSettings shouldBe MATCHED_SETTINGS
        watch.settingsGeneration shouldBe 1L

        sync.run("without aircraft events")

        selections().shouldBeEmpty()
        db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe null

        fake.event("matched", remoteOf(watch.id))
        sync.run("match")

        coVerify(exactly = 1) { alerts.postAlert(match { it.id == watch.id }, any(), any(), any(), any(), any(), any()) }
        selections().shouldBeEmpty()
        db.server.getState(watch.id)!!.ackedSettingsGeneration shouldBe null

        aircraftEventsOn(fetchedAt = NOW.plusSeconds(60))
        sync.run("with aircraft events")

        sentSettings() shouldBe listOf(mapOf(watch.id to MATCHED_SETTINGS))
        db.server.getState(watch.id)!!.apply {
            serverAlertSettings shouldBe MATCHED_SETTINGS
            ackedSettingsGeneration shouldBe 1L
        }

        val before = fake.calls.size
        sync.run("next")

        selections(before).shouldBeEmpty()
    }
}
