package eu.darken.apl.watch.core.server

import eu.darken.apl.watch.core.db.server.WatchServerStateEntity
import eu.darken.apl.watch.core.db.types.WatchEntity
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.LIST_PATH
import eu.darken.apl.watch.core.server.FakeWatchListServer.Companion.WATCHES_PATH
import io.kotest.assertions.withClue
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import testhelper.watch.OPAQUE_FILTER
import testhelper.watch.filterWatchRow

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
internal class WatchListSyncMixedShapesTest : SyncTestHarness() {

    @Test
    fun `one list of every shape edits only the changed shape, leaves opaque copies and deletes exactly the orphans`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            val legacy = created { db.createAircraft("3C65A3", "") }
            val legacyEquivalent = created { db.createSquawk("7700", "") }
            val filterOnly = filterWatchOf(SQUAWKS)
            val edited = filterWatchOf(EDITED_SQUAWKS)
            // Opaque by an unknown key, without a server state
            val opaqueKey = created { db.importing { insert(filterWatchRow(filter = UNKNOWN_KEY_FILTER)) } }
            // Opaque by its format, as the upgrade keeps a watch it could not convert
            val opaqueFormat = created {
                db.importing {
                    insert(filterWatchRow(filter = OPAQUE_FILTER, filterFormat = WatchEntity.FORMAT_UNCONVERTED))
                }
            }

            fake.seed(legacy.id, "3C65A3", presence = "absent")
            fake.seedFilter(legacyEquivalent.id, obj("""{"squawk":["7700"]}"""))
            fake.seedFilter(filterOnly.id, obj(SQUAWKS))
            val seededEdited = fake.seed(edited.id, "3C65A4", presence = "absent")
            // As a squawk watch the server holds at its third revision
            replaceRemote(edited.id) { it.copy(type = "squawk", value = "7700", revision = 3) }
            val remoteOpaqueKey = fake.seedFilter(opaqueKey.id, obj(UNKNOWN_KEY_FILTER))
            val remoteOpaqueFormat = fake.seedFilter(opaqueFormat.id, obj(UNKNOWN_KEY_FILTER), presence = "present")
            db.server.upsertState(
                WatchServerStateEntity(
                    watchId = opaqueFormat.id,
                    installationId = INSTALLATION_A,
                    serverWatchId = remoteOpaqueFormat.watchId,
                    serverRevision = 1,
                    uploadState = WatchServerStateEntity.UPLOAD_SYNCED,
                    sentGeneration = 0,
                    ackedDefinitionRevision = 0,
                    updatedAt = NOW,
                )
            )
            fake.seed(ORPHAN_LEGACY, "3C65FF", presence = "absent")
            fake.seedFilter(ORPHAN_FILTER, obj(SQUAWKS))
            fake.seedFilter(ORPHAN_OPAQUE, obj("""{"newerField":["X"]}"""))
            val locals = setOf(legacy.id, legacyEquivalent.id, filterOnly.id, edited.id, opaqueKey.id, opaqueFormat.id)

            sync.run("mixed") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts() shouldBe listOf(edited.id to """{"filter":$EDITED_SQUAWKS,"expectedWatchRevision":3}""")
            val deleted = fake.calls.filter { it.method == "DELETE" }.map { it.path.removePrefix(WATCHES_PATH) }
            withClue("deleted: $deleted") {
                deleted.size shouldBe 3
                deleted.toSet() shouldBe setOf(ORPHAN_LEGACY, ORPHAN_FILTER, ORPHAN_OPAQUE)
            }
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.watches.map { it.localId }.toSet() shouldBe locals
            remoteOf(opaqueKey.id) shouldBe remoteOpaqueKey
            remoteOf(opaqueFormat.id) shouldBe remoteOpaqueFormat
            listOf(legacy, legacyEquivalent, filterOnly).forEach { watch ->
                db.server.getState(watch.id)!!.apply {
                    withClue("${watch.id}: $this") {
                        uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                        ackedDefinitionRevision shouldBe 0L
                        serverWatchId shouldBe remoteOf(watch.id).watchId
                    }
                }
            }
            remoteOf(edited.id).apply {
                watchId shouldBe seededEdited.watchId
                type shouldBe "filter"
                value shouldBe null
                filter shouldBe obj(EDITED_SQUAWKS)
                revision shouldBe 4
            }
            db.server.getState(edited.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverWatchId shouldBe seededEdited.watchId
                serverRevision shouldBe 4L
                ackedDefinitionRevision shouldBe 0L
            }
            db.server.getState(opaqueKey.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_NOT_COMPARABLE
                serverWatchId shouldBe remoteOpaqueKey.watchId
                ackedDefinitionRevision shouldBe null
            }
            db.server.getState(opaqueFormat.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverWatchId shouldBe remoteOpaqueFormat.watchId
                ackedDefinitionRevision shouldBe 0L
                presence shouldBe "present"
            }

            sync.requestReread()
            val second = fake.calls.size
            sync.run("reread") shouldBe WatchListSync.Result.Done(moreWork = false)

            requests(second) shouldBe listOf("GET" to LIST_PATH)
            db.server.getTombstones(INSTALLATION_A).shouldBeEmpty()
            fake.watches.map { it.localId }.toSet() shouldBe locals
        }

    @Test
    fun `a filter without a legacy form whose server copy is legacy-shaped is edited once in the filter shape`() =
        runBlocking<Unit> {
            accessState.value = access(filters = true)
            fake.filtersOn = true
            val watch = filterWatchOf(SQUAWKS)
            val seeded = fake.seed(watch.id, "3C65A3", presence = "absent")
            // As a squawk watch the server holds at its third revision
            replaceRemote(watch.id) { it.copy(type = "squawk", value = "7700", revision = 3) }

            sync.run("edit") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts() shouldBe listOf(watch.id to """{"filter":$SQUAWKS,"expectedWatchRevision":3}""")
            remoteOf(watch.id).apply {
                watchId shouldBe seeded.watchId
                type shouldBe "filter"
                value shouldBe null
                filter shouldBe obj(SQUAWKS)
                revision shouldBe 4
            }
            db.server.getState(watch.id)!!.apply {
                uploadState shouldBe WatchServerStateEntity.UPLOAD_SYNCED
                serverWatchId shouldBe seeded.watchId
                serverRevision shouldBe 4L
                ackedDefinitionRevision shouldBe 0L
            }
            fake.calls.none { it.method == "DELETE" } shouldBe true

            sync.requestReread()
            sync.run("again") shouldBe WatchListSync.Result.Done(moreWork = false)

            rawUpserts().size shouldBe 1
        }

    companion object {
        /** Decodes as JSON, but this build knows no `newerField`. */
        private const val UNKNOWN_KEY_FILTER = """{"squawk":["7700"],"newerField":["X"]}"""

        /** No legacy form, unlike the squawk watch the server holds for it. */
        private const val EDITED_SQUAWKS = """{"squawk":["7500","7700"]}"""

        private const val ORPHAN_LEGACY = "orphan-legacy"
        private const val ORPHAN_FILTER = "orphan-filter"
        private const val ORPHAN_OPAQUE = "orphan-opaque"
    }
}
