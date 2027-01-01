package eu.darken.apl.backup.core

import android.content.ContentResolver
import android.content.Context
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import eu.darken.apl.R
import eu.darken.apl.common.serialization.SerializationModule
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import io.kotest.matchers.types.shouldBeInstanceOf
import io.kotest.matchers.types.shouldBeSameInstanceAs
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.Contextual
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.SerializationException
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import testhelper.coroutine.TestDispatcherProvider
import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.EOFException
import java.io.FileNotFoundException
import java.time.Instant
import java.time.format.DateTimeParseException
import java.util.zip.ZipEntry
import java.util.zip.ZipException
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(application = android.app.Application::class)
class BackupReadErrorTest {

    private val context = ApplicationProvider.getApplicationContext<Context>()
    private val uri = Uri.parse("content://eu.darken.apl.test/backup.zip")

    private fun repo(context: Context = this.context) = BackupRepo(
        context = context,
        watchDatabase = mockk(relaxed = true),
        feederSettings = mockk(relaxed = true),
        json = SerializationModule().json(),
        dispatcherProvider = TestDispatcherProvider(),
        serverMode = mockk(relaxed = true),
        syncScheduler = mockk(relaxed = true),
    )

    private fun repoWith(resolver: ContentResolver) = repo(mockk<Context> { every { contentResolver } returns resolver })

    private fun zipOf(vararg entries: Pair<String, ByteArray>): ByteArray = ByteArrayOutputStream().also { bytes ->
        ZipOutputStream(bytes).use { out ->
            entries.forEach { (name, content) ->
                out.putNextEntry(ZipEntry(name))
                out.write(content)
                out.closeEntry()
            }
        }
    }.toByteArray()

    private fun readArchive(archive: ByteArray) = runBlocking {
        shadowOf(context.contentResolver).registerInputStream(uri, ByteArrayInputStream(archive))
        repo().readBackup(uri)
    }

    private fun read(entryName: String, content: String) = readArchive(zipOf(entryName to content.toByteArray()))

    /** Where the first entry's compressed data starts, after its local header, name and extra field. */
    private fun ByteArray.firstEntryDataOffset(): Int {
        fun u16(at: Int) = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)
        return 30 + u16(26) + u16(28)
    }

    private fun BackupException.localizedDescription() = getLocalizedError(context).description.get(context)

    @Test
    fun `a backup entry that does not decode is not a valid backup`() {
        shouldThrow<BackupException.Invalid> { read("backup.json", "{ not json") }
    }

    @Test
    fun `an archive without the backup entry is not a valid backup`() {
        shouldThrow<BackupException.Invalid> { read("photo.jpg", "{}") }
    }

    @Test
    fun `a backup from a newer format version asks for an app update`() {
        val content = """{"version":999,"createdAt":"2024-01-01T00:00:00Z","appVersion":"9.9","appVersionCode":999}"""
        shouldThrow<BackupException.NewerVersion> { read("backup.json", content) }.version shouldBe 999
    }

    @Test
    fun `a file that cannot be opened for reading`() {
        val missing = mockk<ContentResolver> { every { openInputStream(uri) } returns null }
        shouldThrow<BackupException.CannotOpen> { runBlocking { repoWith(missing).readBackup(uri) } }.apply {
            cause.shouldBeNull()
            localizedDescription() shouldBe context.getString(R.string.backup_error_cannot_open)
        }

        val gone = FileNotFoundException("gone")
        val failing = mockk<ContentResolver> { every { openInputStream(uri) } throws gone }
        shouldThrow<BackupException.CannotOpen> { runBlocking { repoWith(failing).readBackup(uri) } }.apply {
            cause shouldBeSameInstanceAs gone
            localizedDescription() shouldBe context.getString(R.string.backup_error_cannot_open)
        }
    }

    @Test
    fun `a file that cannot be opened for writing`() {
        val options = BackupRepo.BackupOptions(includeWatches = false, includeFeeders = false)

        val missing = mockk<ContentResolver> { every { openOutputStream(uri) } returns null }
        shouldThrow<BackupException.CannotOpen> { runBlocking { repoWith(missing).createBackup(uri, options) } }.apply {
            cause.shouldBeNull()
            localizedDescription() shouldBe context.getString(R.string.backup_error_cannot_open)
        }

        val gone = FileNotFoundException("gone")
        val failing = mockk<ContentResolver> { every { openOutputStream(uri) } throws gone }
        shouldThrow<BackupException.CannotOpen> { runBlocking { repoWith(failing).createBackup(uri, options) } }.apply {
            cause shouldBeSameInstanceAs gone
            localizedDescription() shouldBe context.getString(R.string.backup_error_cannot_open)
        }
    }

    @Test
    fun `a backup entry above the size limit is refused`() {
        val archive = ByteArrayOutputStream().also { bytes ->
            ZipOutputStream(bytes).use { out ->
                out.putNextEntry(ZipEntry("backup.json"))
                val chunk = ByteArray(1024 * 1024)
                repeat(50) { out.write(chunk) }
                out.write(0)
                out.closeEntry()
            }
        }.toByteArray()

        shouldThrow<BackupException.TooLarge> { readArchive(archive) }.apply {
            maxSizeMb shouldBe 50L
            localizedDescription() shouldBe context.getString(R.string.backup_error_file_too_large_x, 50L)
        }
    }

    @Test
    fun `a corrupt archive is not a valid backup`() {
        val archive = zipOf("backup.json" to VALID_JSON.toByteArray())
        // A deflate block header of all ones names the reserved block type
        archive[archive.firstEntryDataOffset()] = 0xFF.toByte()

        shouldThrow<BackupException.Invalid> { readArchive(archive) }.apply {
            cause.shouldBeInstanceOf<ZipException>()
            localizedDescription() shouldBe context.getString(R.string.backup_error_invalid)
        }
    }

    @Test
    fun `an archive cut off inside the entry is not a valid backup`() {
        val archive = zipOf("backup.json" to VALID_JSON.toByteArray())
        val truncated = archive.copyOf(archive.firstEntryDataOffset() + 2)

        shouldThrow<BackupException.Invalid> { readArchive(truncated) }.apply {
            cause.shouldBeInstanceOf<EOFException>()
            localizedDescription() shouldBe context.getString(R.string.backup_error_invalid)
        }
    }

    @Test
    fun `an archive with more than the backup entry is not a valid backup`() {
        val archive = zipOf("backup.json" to VALID_JSON.toByteArray(), "extra.txt" to "x".toByteArray())

        shouldThrow<BackupException.Invalid> { readArchive(archive) }
            .localizedDescription() shouldBe context.getString(R.string.backup_error_invalid)
    }

    @Test
    fun `an empty archive is not a valid backup`() {
        shouldThrow<BackupException.Invalid> { readArchive(zipOf()) }
            .localizedDescription() shouldBe context.getString(R.string.backup_error_invalid)
    }

    @Test
    fun `a backup with a broken timestamp is not a valid backup`() {
        val content = VALID_JSON.replace("2024-01-01T00:00:00Z", "yesterday")

        shouldThrow<BackupException.Invalid> { read("backup.json", content) }.apply {
            cause.shouldBeInstanceOf<DateTimeParseException>()
            localizedDescription() shouldBe context.getString(R.string.backup_error_invalid)
        }
    }

    @Test
    fun `the valid archive used above reads`() {
        readArchive(zipOf("backup.json" to VALID_JSON.toByteArray())).appVersion shouldBe "1.0"
    }

    @Test
    fun `a backup in the altitude band format version reads`() {
        val content = """{"version":2,"createdAt":"2024-01-01T00:00:00Z","appVersion":"1.0","appVersionCode":1}"""
        read("backup.json", content).appVersion shouldBe "1.0"
    }

    @Test
    fun `a backup in the filter format version reads, the next one asks for an update`() {
        read("backup.json", V3_JSON).watchCount shouldBe 3

        val next = """{"version":4,"createdAt":"2024-01-01T00:00:00Z","appVersion":"9.9","appVersionCode":999}"""
        shouldThrow<BackupException.NewerVersion> { read("backup.json", next) }.version shouldBe 4
    }

    @Test
    fun `an app that reads only version 2 asks for an update on a version 3 backup, it does not call it invalid`() {
        shouldThrow<BackupException.NewerVersion> { readAsVersion2App(V3_JSON) }.version shouldBe 3
    }

    /** How released apps up to format version 2 read a backup: decode everything, then check the version. */
    private fun readAsVersion2App(text: String): ReleasedBackupData {
        val data = try {
            SerializationModule().json().decodeFromString(ReleasedBackupData.serializer(), text)
        } catch (e: SerializationException) {
            throw BackupException.Invalid("Backup JSON does not decode", e)
        }
        if (data.version > 2) throw BackupException.NewerVersion(data.version)
        return data
    }

    @Serializable
    private data class ReleasedBackupData(
        @SerialName("version") val version: Int,
        @Contextual @SerialName("createdAt") val createdAt: Instant,
        @SerialName("appVersion") val appVersion: String,
        @SerialName("appVersionCode") val appVersionCode: Long,
        @SerialName("watches") val watches: ReleasedWatchBackup? = null,
        @SerialName("feeders") val feeders: FeederBackup? = null,
        @SerialName("apiKey") val apiKey: String? = null,
        @SerialName("aircraftCache") val aircraftCache: LegacyAircraftCache? = null,
    )

    @Serializable
    private data class ReleasedWatchBackup(
        @SerialName("items") val items: List<ReleasedWatchItemBackup>,
        @SerialName("checks") val checks: List<WatchCheckBackup> = emptyList(),
    )

    @Serializable
    private data class ReleasedWatchItemBackup(
        @SerialName("type") val type: String,
        @Contextual @SerialName("createdAt") val createdAt: Instant,
        @SerialName("notificationEnabled") val notificationEnabled: Boolean = false,
        @SerialName("userNote") val userNote: String = "",
        @SerialName("hexCode") val hexCode: String? = null,
        @SerialName("lastRegistration") val lastRegistration: String? = null,
        @SerialName("callsign") val callsign: String? = null,
        @SerialName("squawkCode") val squawkCode: String? = null,
        @SerialName("locationLabel") val locationLabel: String? = null,
        @SerialName("latitude") val latitude: Double? = null,
        @SerialName("longitude") val longitude: Double? = null,
        @SerialName("radiusInMeters") val radiusInMeters: Float? = null,
        @SerialName("minAltitudeFt") val minAltitudeFt: Int? = null,
        @SerialName("maxAltitudeFt") val maxAltitudeFt: Int? = null,
    )

    companion object {
        private const val VALID_JSON = """{"version":1,"createdAt":"2024-01-01T00:00:00Z","appVersion":"1.0","appVersionCode":1}"""

        private const val V3_JSON = """{"version":3,"createdAt":"2024-01-01T00:00:00Z","appVersion":"1.2","appVersionCode":2,""" +
            """"watches":{"items":[""" +
            """{"type":"aircraft","createdAt":"2024-01-01T00:00:00Z","notificationEnabled":false,"userNote":"",""" +
            """"hexCode":"3C65A3","name":"Lufthansa","alertSettings":{"aircraftEvents":["matched"]}},""" +
            """{"type":"filter","createdAt":"2024-01-01T00:00:01Z","notificationEnabled":true,"userNote":"",""" +
            """"filter":{"squawk":["7700"],"military":true}},""" +
            """{"type":"filter","createdAt":"2024-01-01T00:00:02Z","notificationEnabled":false,"userNote":"",""" +
            """"filter":{"hex":"3C65A3"}}""" +
            """],"checks":[]}}"""
    }
}
