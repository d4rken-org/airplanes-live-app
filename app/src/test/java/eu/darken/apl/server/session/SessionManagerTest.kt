package eu.darken.apl.server.session

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.Preferences
import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.http.HttpModule
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.ServerModule
import eu.darken.apl.server.api.EnrollRequest
import eu.darken.apl.server.api.RefreshRequest
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.deletion.DeletionState
import eu.darken.apl.server.deletion.ServerRequestGate
import eu.darken.apl.server.identity.DeviceKey
import eu.darken.apl.server.identity.DeviceKeyStore
import eu.darken.apl.server.identity.JcaDeviceKey
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.shouldBe
import io.kotest.matchers.shouldNotBe
import io.kotest.matchers.types.shouldBeInstanceOf
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okhttp3.mockwebserver.SocketPolicy
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.TestCompatibilityStore
import testhelper.coroutine.TestDispatcherProvider
import java.io.File
import java.io.IOException
import java.security.KeyPairGenerator
import java.security.Signature
import java.security.spec.ECGenParameterSpec
import java.time.Instant
import java.util.Base64

class SessionManagerTest : BaseTest() {

    private val json = ServerModule.serverJson()

    private lateinit var server: MockWebServer
    private lateinit var storeScope: CoroutineScope
    private lateinit var dataStore: DataStore<Preferences>
    private lateinit var store: SessionStore
    private lateinit var endpoint: ServerEndpoint
    private lateinit var serverClock: ServerClock
    private lateinit var storeFile: File
    private val compatStore = TestCompatibilityStore()

    private val keyPair = KeyPairGenerator.getInstance("EC").apply {
        initialize(ECGenParameterSpec("secp256r1"))
    }.generateKeyPair()
    private val deviceKey = JcaDeviceKey(keyPair)
    private val keyStore = FakeDeviceKeyStore(deviceKey)

    private val monotonicClock = object : MonotonicClock {
        var elapsedMillis = 0L
        override fun elapsed(): Long = elapsedMillis
    }

    @BeforeEach
    fun setup() {
        server = MockWebServer()
        server.start()

        storeFile = File(IO_TEST_BASEDIR, "session-${storeCounter++}.preferences_pb")
        storeFile.parentFile?.mkdirs()
        storeFile.delete()
        storeScope = CoroutineScope(Dispatchers.IO + SupervisorJob())
        dataStore = PreferenceDataStoreFactory.create(scope = storeScope, produceFile = { storeFile })
        store = SessionStore(dataStore)

        serverClock = ServerClock(monotonicClock).apply { noteServerTime(NOW_MILLIS) }

        endpoint = createEndpoint()
    }

    private fun createEndpoint(requestGate: ServerRequestGate? = null) = ServerEndpoint(
        baseClient = HttpModule().baseHttpClient(),
        json = json,
        dispatcherProvider = TestDispatcherProvider(),
        serverClock = serverClock,
        compatibility = compatStore.holder(),
        requestGate = requestGate,
    ).apply {
        baseUrl = server.url("/").toString()
    }

    @AfterEach
    fun teardown() {
        server.shutdown()
        storeScope.cancel()
        storeFile.delete()
        compatStore.close()
    }

    private fun createManager(requestGate: ServerRequestGate? = null) = SessionManager(
        appScope = CoroutineScope(Dispatchers.Unconfined),
        store = store,
        endpoint = if (requestGate != null) createEndpoint(requestGate) else endpoint,
        deviceKeyStore = keyStore,
        serverClock = serverClock,
        requestGate = requestGate,
    )

    private suspend fun seedCredentials(
        accessToken: String = "expired-access",
        refreshToken: String = "stored-refresh",
        accessExpiresAt: Instant = Instant.ofEpochMilli(NOW_MILLIS - 1000),
    ) = store.setCredentials(
        credentials = SessionStore.Credentials(
            installationId = INSTALLATION_ID,
            accessToken = accessToken,
            accessExpiresAt = accessExpiresAt,
            refreshToken = refreshToken,
            refreshExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 30 * 24 * 3600 * 1000L),
        ),
        keyThumbprint = deviceKey.thumbprint,
    )

    @Test
    fun `enrollment signs the challenge and reports the build variant`() = runBlocking<Unit> {
        server.enqueue(challengeResponse("CHALLENGE-1"))
        server.enqueue(tokenResponse(accessToken = "access-1"))

        createManager().accessToken() shouldBe "access-1"

        server.takeRequest().path shouldBe "/api/v1/enrollment/challenge"
        val enrollment = server.takeRequest()
        enrollment.path shouldBe "/api/v1/installations"

        val request = json.decodeFromString<EnrollRequest>(enrollment.body.readUtf8())
        request.challenge shouldBe "CHALLENGE-1"
        request.variant shouldBe when (BuildConfigWrap.FLAVOR) {
            BuildConfigWrap.Flavor.GPLAY -> "play"
            else -> "foss"
        }
        request.appVersion shouldBe BuildConfigWrap.VERSION_CODE.toInt()
        request.publicKey shouldBe deviceKey.publicKeySpkiBase64

        val verifier = Signature.getInstance("SHA256withECDSA")
        verifier.initVerify(keyPair.public)
        verifier.update("CHALLENGE-1".toByteArray(Charsets.UTF_8))
        verifier.verify(Base64.getDecoder().decode(request.signature)) shouldBe true
    }

    @Test
    fun `the pending refresh operation is stored before the request is sent`() = runBlocking<Unit> {
        seedCredentials()

        var pendingWhenReceived: SessionStore.PendingRefresh? = null
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                pendingWhenReceived = runBlocking { store.current().pendingRefresh }
                return tokenResponse(accessToken = "access-2")
            }
        }

        createManager().accessToken() shouldBe "access-2"

        pendingWhenReceived shouldNotBe null
        pendingWhenReceived!!.refreshToken shouldBe "stored-refresh"
        // The receipt is retired once the credentials it produced are stored
        store.current().pendingRefresh shouldBe null
    }

    @Test
    fun `a retry after a network failure reuses the operation id with a newer timestamp`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(MockResponse().setSocketPolicy(SocketPolicy.DISCONNECT_AFTER_REQUEST))
        server.enqueue(tokenResponse(accessToken = "access-2"))

        val manager = createManager()
        shouldThrow<IOException> { manager.accessToken() }

        monotonicClock.elapsedMillis += 5_000
        manager.accessToken() shouldBe "access-2"

        val first = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        val second = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        second.operationId shouldBe first.operationId
        (second.timestamp > first.timestamp) shouldBe true
    }

    @Test
    fun `a replayed refresh stores the original expiries`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(
            tokenResponse(
                accessToken = "access-2",
                accessExpiresAt = REPLAY_ACCESS_EXPIRES_AT,
                refreshExpiresAt = REPLAY_REFRESH_EXPIRES_AT,
            )
        )

        createManager().accessToken() shouldBe "access-2"

        store.current().credentials!!.apply {
            accessExpiresAt shouldBe Instant.ofEpochMilli(REPLAY_ACCESS_EXPIRES_AT)
            refreshExpiresAt shouldBe Instant.ofEpochMilli(REPLAY_REFRESH_EXPIRES_AT)
        }
    }

    @Test
    fun `concurrent token requests trigger a single refresh`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(tokenResponse(accessToken = "access-2"))

        val manager = createManager()
        val tokens = (1..6)
            .map { async(Dispatchers.IO) { manager.accessToken() } }
            .awaitAll()

        tokens.toSet() shouldBe setOf("access-2")
        server.requestCount shouldBe 1
    }

    @Test
    fun `an expired recovery window enrolls again`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(problemResponse(409, "recovery_expired"))
        server.enqueue(challengeResponse("CHALLENGE-2"))
        server.enqueue(tokenResponse(accessToken = "access-3"))

        createManager().accessToken() shouldBe "access-3"

        server.takeRequest().path shouldBe "/api/v1/sessions/refresh"
        server.takeRequest().path shouldBe "/api/v1/enrollment/challenge"
        server.takeRequest().path shouldBe "/api/v1/installations"
    }

    @Test
    fun `a superseded recovery reuses the credentials the winning refresh stored`() = runBlocking<Unit> {
        seedCredentials()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                // A refresh that won the race stored its credentials while this one was in flight
                runBlocking {
                    store.setCredentials(
                        credentials = SessionStore.Credentials(
                            installationId = INSTALLATION_ID,
                            accessToken = "access-fresh",
                            accessExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 600_000),
                            refreshToken = "rotated-refresh",
                            refreshExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 30L * 24 * 3600 * 1000),
                        ),
                        keyThumbprint = deviceKey.thumbprint,
                    )
                }
                return problemResponse(409, "recovery_superseded")
            }
        }

        val manager = createManager()
        manager.accessToken() shouldBe "access-fresh"

        manager.state.value shouldBe SessionState.Active(INSTALLATION_ID)
        store.current().pendingRefresh shouldBe null
        // No enrollment, the stored credentials are still good
        server.requestCount shouldBe 1
        server.takeRequest().path shouldBe "/api/v1/sessions/refresh"
    }

    @Test
    fun `a lost device key clears the credentials and enrolls again`() = runBlocking<Unit> {
        store.setCredentials(
            credentials = SessionStore.Credentials(
                installationId = INSTALLATION_ID,
                accessToken = "access-of-a-lost-key",
                accessExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 600_000),
                refreshToken = "stored-refresh",
                refreshExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 30L * 24 * 3600 * 1000),
            ),
            keyThumbprint = "thumbprint-of-a-key-that-is-gone",
        )
        server.enqueue(challengeResponse("CHALLENGE-1"))
        server.enqueue(tokenResponse(accessToken = "access-new"))

        val manager = createManager()
        // The stored access token is still valid, only the key mismatch can explain a new enrollment
        manager.accessToken() shouldBe "access-new"

        manager.state.value shouldBe SessionState.Active(INSTALLATION_ID)
        store.current().credentials!!.accessToken shouldBe "access-new"
        server.takeRequest().path shouldBe "/api/v1/enrollment/challenge"
        server.takeRequest().path shouldBe "/api/v1/installations"
    }

    @Test
    fun `authedAs yields the installation of the credentials the token comes from`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(tokenResponse(accessToken = "access-2"))

        createManager().authedAs { installationId, token -> installationId to token } shouldBe (INSTALLATION_ID to "access-2")
    }

    @Test
    fun `authedAs yields the new installation after a lost device key enrolled again`() = runBlocking<Unit> {
        store.setCredentials(
            credentials = SessionStore.Credentials(
                installationId = INSTALLATION_ID,
                accessToken = "access-of-a-lost-key",
                accessExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 600_000),
                refreshToken = "stored-refresh",
                refreshExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 30L * 24 * 3600 * 1000),
            ),
            keyThumbprint = "thumbprint-of-a-key-that-is-gone",
        )
        server.enqueue(challengeResponse("CHALLENGE-1"))
        server.enqueue(tokenResponse(accessToken = "access-new", installationId = OTHER_INSTALLATION_ID))

        val manager = createManager()
        manager.authedAs { installationId, token -> installationId to token } shouldBe (OTHER_INSTALLATION_ID to "access-new")
        manager.state.value shouldBe SessionState.Active(OTHER_INSTALLATION_ID)
    }

    @Test
    fun `authedAs retries an expired token with refreshed credentials`() = runBlocking<Unit> {
        seedCredentials(accessToken = "access-1", accessExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 600_000))
        server.enqueue(tokenResponse(accessToken = "access-2"))

        val seen = mutableListOf<Pair<String, String>>()
        val result = createManager().authedAs { installationId, token ->
            seen.add(installationId to token)
            if (token == "access-1") throw ServerApiException(code = "expired", status = 401)
            "done"
        }

        result shouldBe "done"
        seen shouldBe listOf(INSTALLATION_ID to "access-1", INSTALLATION_ID to "access-2")
        server.takeRequest().path shouldBe "/api/v1/sessions/refresh"
    }

    @Test
    fun `refreshNow refreshes a still valid access token`() = runBlocking<Unit> {
        seedCredentials(accessToken = "access-1", accessExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 600_000))
        server.enqueue(tokenResponse(accessToken = "access-2"))

        val manager = createManager()
        manager.refreshNow()

        server.requestCount shouldBe 1
        val refresh = server.takeRequest()
        refresh.path shouldBe "/api/v1/sessions/refresh"
        json.decodeFromString<RefreshRequest>(refresh.body.readUtf8()).refreshToken shouldBe "stored-refresh"
        store.current().credentials!!.accessToken shouldBe "access-2"
        manager.accessToken() shouldBe "access-2"
        server.requestCount shouldBe 1
    }

    @Test
    fun `refreshNow enrolls without stored credentials`() = runBlocking<Unit> {
        server.enqueue(challengeResponse("CHALLENGE-1"))
        server.enqueue(tokenResponse(accessToken = "access-1"))

        createManager().refreshNow()

        server.takeRequest().path shouldBe "/api/v1/enrollment/challenge"
        server.takeRequest().path shouldBe "/api/v1/installations"
        store.current().credentials!!.accessToken shouldBe "access-1"
    }

    @Test
    fun `a token request during a deletion waits without holding the lock the deletion needs`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(tokenResponse(accessToken = "access-of-the-deletion"))

        val gate = ServerRequestGate(MutableStateFlow(DeletionState.NONE))
        val manager = createManager(gate)

        withTimeout(10_000) {
            val operationStarted = CompletableDeferred<Unit>()
            val backgroundStarted = CompletableDeferred<Unit>()
            val operation = async(Dispatchers.IO) {
                gate.deletionOperation {
                    operationStarted.complete(Unit)
                    backgroundStarted.await()
                    // Gives the background request time to take the lock, if it could
                    delay(200)
                    manager.refreshNow()
                }
            }
            operationStarted.await()

            val background = async(Dispatchers.IO) {
                backgroundStarted.complete(Unit)
                manager.accessToken()
            }

            operation.await()
            server.requestCount shouldBe 1
            server.takeRequest().path shouldBe "/api/v1/sessions/refresh"

            // The deletion's refresh stored a valid token, the background request needs no refresh of its own
            background.await() shouldBe "access-of-the-deletion"
            server.requestCount shouldBe 1
        }
    }

    @Test
    fun `storedInstallationId reads the stored credentials without a request`() = runBlocking<Unit> {
        val manager = createManager()
        manager.storedInstallationId() shouldBe null

        seedCredentials()
        manager.storedInstallationId() shouldBe INSTALLATION_ID

        server.requestCount shouldBe 0
    }

    @Test
    fun `a used challenge is replaced once`() = runBlocking<Unit> {
        server.enqueue(challengeResponse("CHALLENGE-1"))
        server.enqueue(problemResponse(409, "challenge_used"))
        server.enqueue(challengeResponse("CHALLENGE-2"))
        server.enqueue(tokenResponse(accessToken = "access-1"))

        createManager().accessToken() shouldBe "access-1"

        server.requestCount shouldBe 4
    }

    @Test
    fun `a stale proof is signed again once`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(problemResponse(401, "stale_proof"))
        server.enqueue(tokenResponse(accessToken = "access-2"))

        createManager().accessToken() shouldBe "access-2"

        val first = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        val second = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        second.operationId shouldBe first.operationId
        server.requestCount shouldBe 2
    }

    @Test
    fun `a revoked installation is terminal`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(problemResponse(403, "installation_revoked"))

        val manager = createManager()
        shouldThrow<SessionRevokedException> { manager.accessToken() }
        manager.state.value shouldBe SessionState.Revoked

        shouldThrow<SessionRevokedException> { manager.accessToken() }
        server.requestCount shouldBe 1
    }

    @Test
    fun `a revoked session performs no requests after a restart`() = runBlocking<Unit> {
        store.setRevoked()

        val manager = createManager()
        shouldThrow<SessionRevokedException> { manager.ensureSession() }
        shouldThrow<SessionRevokedException> { manager.accessToken() }

        server.requestCount shouldBe 0
    }

    @Test
    fun `an outdated app refused while using the access token keeps the session`() = runBlocking<Unit> {
        seedCredentials(accessToken = "access-1", accessExpiresAt = Instant.ofEpochMilli(NOW_MILLIS + 600_000))
        server.enqueue(problemResponse(403, ServerCodes.APP_UPDATE_REQUIRED))

        val manager = createManager()
        val error = shouldThrow<ServerApiException> { manager.authed { endpoint.access(it) } }

        error.code shouldBe ServerCodes.APP_UPDATE_REQUIRED
        manager.state.value shouldBe SessionState.Active(INSTALLATION_ID)
        store.current().apply {
            revoked shouldBe false
            credentials!!.accessToken shouldBe "access-1"
            credentials.refreshToken shouldBe "stored-refresh"
        }
    }

    @Test
    fun `an outdated app refused a refresh keeps the pending operation`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(problemResponse(403, ServerCodes.APP_UPDATE_REQUIRED))

        val manager = createManager()
        val error = shouldThrow<ServerApiException> { manager.accessToken() }

        error.code shouldBe ServerCodes.APP_UPDATE_REQUIRED
        manager.state.value shouldBe SessionState.Active(INSTALLATION_ID)
        val sent = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        store.current().apply {
            revoked shouldBe false
            credentials!!.refreshToken shouldBe "stored-refresh"
            pendingRefresh!!.operationId shouldBe sent.operationId
            pendingRefresh.refreshToken shouldBe "stored-refresh"
        }
    }

    @Test
    fun `maintenance during a refresh keeps the credentials and the pending operation`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(problemResponse(503, ServerCodes.SERVER_MAINTENANCE))

        val manager = createManager()
        val error = shouldThrow<ServerApiException> { manager.accessToken() }

        error.code shouldBe ServerCodes.SERVER_MAINTENANCE
        val sent = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        // No enrollment as a fallback
        server.requestCount shouldBe 1
        store.current().apply {
            revoked shouldBe false
            credentials!!.installationId shouldBe INSTALLATION_ID
            credentials.refreshToken shouldBe "stored-refresh"
            pendingRefresh!!.operationId shouldBe sent.operationId
            pendingRefresh.refreshToken shouldBe "stored-refresh"
        }
    }

    @Test
    fun `maintenance on the enrollment challenge propagates without storing anything`() = runBlocking<Unit> {
        server.enqueue(problemResponse(503, ServerCodes.SERVER_MAINTENANCE))

        val manager = createManager()
        val error = shouldThrow<ServerApiException> { manager.accessToken() }

        error.code shouldBe ServerCodes.SERVER_MAINTENANCE
        server.requestCount shouldBe 1
        server.takeRequest().path shouldBe "/api/v1/enrollment/challenge"
        store.current().apply {
            revoked shouldBe false
            credentials shouldBe null
        }
        keyStore.exists() shouldBe true
        keyStore.getOrCreate() shouldBe deviceKey
    }

    @Test
    fun `maintenance on the enrollment propagates without storing anything`() = runBlocking<Unit> {
        server.enqueue(challengeResponse("CHALLENGE-1"))
        server.enqueue(problemResponse(503, ServerCodes.SERVER_MAINTENANCE))

        val manager = createManager()
        val error = shouldThrow<ServerApiException> { manager.accessToken() }

        error.code shouldBe ServerCodes.SERVER_MAINTENANCE
        server.requestCount shouldBe 2
        server.takeRequest().path shouldBe "/api/v1/enrollment/challenge"
        server.takeRequest().path shouldBe "/api/v1/installations"
        store.current().apply {
            revoked shouldBe false
            credentials shouldBe null
        }
        keyStore.exists() shouldBe true
        keyStore.getOrCreate() shouldBe deviceKey
    }

    @Test
    fun `concurrent refreshes during a held refresh send one request`() = runBlocking<Unit> {
        seedCredentials()
        answerEveryRequest {
            problemResponse(503, ServerCodes.SERVER_MAINTENANCE, retryAfterSeconds = 30, retryAfterHeader = 30)
        }

        val manager = createManager()
        val results = (1..6)
            .map { async(Dispatchers.IO) { runCatching { manager.accessToken() } } }
            .awaitAll()

        results.forEach { result ->
            result.exceptionOrNull().shouldBeInstanceOf<ServerApiException>().apply {
                code shouldBe ServerCodes.SERVER_MAINTENANCE
                status shouldBe 503
                (retryAfterSeconds!! in 1L..30L) shouldBe true
            }
        }
        server.requestCount shouldBe 1
    }

    @Test
    fun `a held refresh counts down on the monotonic clock and then reuses the pending operation`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(problemResponse(503, ServerCodes.SERVER_MAINTENANCE, retryAfterSeconds = 30, retryAfterHeader = 30))
        server.enqueue(tokenResponse(accessToken = "access-2"))

        val manager = createManager()
        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe ServerCodes.SERVER_MAINTENANCE

        monotonicClock.elapsedMillis = 10_500
        shouldThrow<ServerApiException> { manager.accessToken() }.retryAfterSeconds shouldBe 20L
        server.requestCount shouldBe 1

        // A new server time reading must not move the end of the hold
        serverClock.noteServerTime(NOW_MILLIS + 120_000)

        monotonicClock.elapsedMillis = 29_999
        shouldThrow<ServerApiException> { manager.accessToken() }.retryAfterSeconds shouldBe 1L
        server.requestCount shouldBe 1

        monotonicClock.elapsedMillis = 30_000
        manager.accessToken() shouldBe "access-2"
        server.requestCount shouldBe 2

        val first = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        val second = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        second.operationId shouldBe first.operationId
        (second.timestamp > first.timestamp) shouldBe true
    }

    @Test
    fun `concurrent enrollments during a held challenge send one request`() = runBlocking<Unit> {
        answerEveryRequest {
            problemResponse(503, ServerCodes.SERVER_MAINTENANCE, retryAfterSeconds = 30, retryAfterHeader = 30)
        }

        val manager = createManager()
        val results = (1..6)
            .map { async(Dispatchers.IO) { runCatching { manager.accessToken() } } }
            .awaitAll()

        results.forEach { result ->
            result.exceptionOrNull().shouldBeInstanceOf<ServerApiException>().code shouldBe ServerCodes.SERVER_MAINTENANCE
        }
        server.requestCount shouldBe 1
        server.takeRequest().path shouldBe "/api/v1/enrollment/challenge"
    }

    @Test
    fun `a held enrollment sends no further challenge`() = runBlocking<Unit> {
        answerEveryRequest { path ->
            when (path) {
                "/api/v1/enrollment/challenge" -> challengeResponse("CHALLENGE-1")
                else -> problemResponse(503, ServerCodes.SERVER_MAINTENANCE, retryAfterSeconds = 30, retryAfterHeader = 30)
            }
        }

        val manager = createManager()
        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe ServerCodes.SERVER_MAINTENANCE
        server.requestCount shouldBe 2

        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe ServerCodes.SERVER_MAINTENANCE
        server.requestCount shouldBe 2
    }

    @Test
    fun `a hold from the enrollment after a recovery also holds refreshes`() = runBlocking<Unit> {
        seedCredentials()
        answerEveryRequest { path ->
            when (path) {
                "/api/v1/sessions/refresh" -> problemResponse(409, ServerCodes.RECOVERY_EXPIRED)
                else -> problemResponse(503, ServerCodes.SERVER_MAINTENANCE, retryAfterSeconds = 30, retryAfterHeader = 30)
            }
        }

        val manager = createManager()
        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe ServerCodes.SERVER_MAINTENANCE
        server.requestCount shouldBe 2
        server.takeRequest().path shouldBe "/api/v1/sessions/refresh"
        server.takeRequest().path shouldBe "/api/v1/enrollment/challenge"

        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe ServerCodes.SERVER_MAINTENANCE
        shouldThrow<ServerApiException> { manager.refreshNow() }.code shouldBe ServerCodes.SERVER_MAINTENANCE
        server.requestCount shouldBe 2
    }

    @Test
    fun `a Retry-After header without a problem body holds token calls`() = runBlocking<Unit> {
        seedCredentials()
        answerEveryRequest { plainRetryAfterResponse(503, retryAfterHeader = 30) }

        val manager = createManager()
        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe "http_503"

        shouldThrow<ServerApiException> { manager.accessToken() }.apply {
            code shouldBe "http_503"
            status shouldBe 503
        }
        server.requestCount shouldBe 1
    }

    @Test
    fun `a retry delay in the problem body alone holds token calls`() = runBlocking<Unit> {
        seedCredentials()
        answerEveryRequest { problemResponse(429, ServerCodes.INSTALLATION_RATE_EXCEEDED, retryAfterSeconds = 30) }

        val manager = createManager()
        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe ServerCodes.INSTALLATION_RATE_EXCEEDED

        shouldThrow<ServerApiException> { manager.accessToken() }.apply {
            code shouldBe ServerCodes.INSTALLATION_RATE_EXCEEDED
            status shouldBe 429
        }
        server.requestCount shouldBe 1
    }

    @Test
    fun `an error without a retry delay does not hold token calls`() = runBlocking<Unit> {
        seedCredentials()
        answerEveryRequest { problemResponse(503, ServerCodes.SERVER_MAINTENANCE) }

        val manager = createManager()
        shouldThrow<ServerApiException> { manager.accessToken() }
        shouldThrow<ServerApiException> { manager.accessToken() }

        server.requestCount shouldBe 2
    }

    @Test
    fun `a retry delay of zero does not hold token calls`() = runBlocking<Unit> {
        seedCredentials()
        answerEveryRequest { problemResponse(503, ServerCodes.SERVER_MAINTENANCE, retryAfterSeconds = 0) }

        val manager = createManager()
        shouldThrow<ServerApiException> { manager.accessToken() }
        shouldThrow<ServerApiException> { manager.accessToken() }

        server.requestCount shouldBe 2
    }

    @Test
    fun `a stale proof with a retry delay is still signed again at once`() = runBlocking<Unit> {
        seedCredentials()
        server.enqueue(problemResponse(401, ServerCodes.STALE_PROOF, retryAfterSeconds = 30))
        server.enqueue(tokenResponse(accessToken = "access-2"))

        createManager().accessToken() shouldBe "access-2"

        server.requestCount shouldBe 2
        val first = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        val second = json.decodeFromString<RefreshRequest>(server.takeRequest().body.readUtf8())
        second.operationId shouldBe first.operationId
    }

    @Test
    fun `a used challenge with a retry delay holds token calls once the replacement is used too`() = runBlocking<Unit> {
        server.enqueue(challengeResponse("C1"))
        server.enqueue(problemResponse(409, ServerCodes.CHALLENGE_USED, retryAfterSeconds = 30, retryAfterHeader = 30))
        server.enqueue(challengeResponse("C2"))
        server.enqueue(problemResponse(409, ServerCodes.CHALLENGE_USED, retryAfterSeconds = 30, retryAfterHeader = 30))
        // Answers an enrollment the hold should have prevented, so it fails the test instead of waiting for a response
        server.enqueue(challengeResponse("C3"))
        server.enqueue(tokenResponse(accessToken = "access-1"))

        val manager = createManager()
        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe ServerCodes.CHALLENGE_USED
        server.requestCount shouldBe 4

        shouldThrow<ServerApiException> { manager.accessToken() }.code shouldBe ServerCodes.CHALLENGE_USED
        server.requestCount shouldBe 4
    }

    private fun challengeResponse(challenge: String) = MockResponse()
        .setBody("""{"challenge":"$challenge","expiresInSeconds":120}""")

    private fun tokenResponse(
        accessToken: String,
        accessExpiresAt: Long = NOW_MILLIS + 600_000,
        refreshExpiresAt: Long = NOW_MILLIS + 30L * 24 * 3600 * 1000,
        installationId: String = INSTALLATION_ID,
    ) = MockResponse().setBody(
        """
        {
          "installationId": "$installationId",
          "refreshToken": "rotated-refresh",
          "accessToken": "$accessToken",
          "accessExpiresAt": $accessExpiresAt,
          "refreshExpiresAt": $refreshExpiresAt
        }
        """.trimIndent()
    )

    private fun problemResponse(
        status: Int,
        code: String,
        retryAfterSeconds: Long? = null,
        retryAfterHeader: Long? = null,
    ): MockResponse {
        val retryAfterField = retryAfterSeconds?.let { ""","retryAfterSeconds":$it""" } ?: ""
        return MockResponse()
            .setResponseCode(status)
            .setHeader("Content-Type", "application/problem+json")
            .setBody("""{"type":"about:blank","title":"error","status":$status,"detail":"nope","code":"$code"$retryAfterField}""")
            .apply { retryAfterHeader?.let { setHeader("Retry-After", it) } }
    }

    private fun plainRetryAfterResponse(status: Int, retryAfterHeader: Long) = MockResponse()
        .setResponseCode(status)
        .setHeader("Retry-After", retryAfterHeader)

    private fun answerEveryRequest(respond: (path: String?) -> MockResponse) {
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = respond(request.path)
        }
    }

    private class FakeDeviceKeyStore(private var key: DeviceKey?) : DeviceKeyStore {
        override suspend fun getOrCreate(): DeviceKey = key!!
        override fun exists(): Boolean = key != null
        override suspend fun reset() {
            key = null
        }
    }

    companion object {
        private const val NOW_MILLIS = 1_710_000_000_000L
        private const val REPLAY_ACCESS_EXPIRES_AT = 1_710_000_123_000L
        private const val REPLAY_REFRESH_EXPIRES_AT = 1_712_592_000_000L
        private const val INSTALLATION_ID = "5a5c6b2e-3b0a-4a2e-9a0f-000000000002"
        private const val OTHER_INSTALLATION_ID = "5a5c6b2e-3b0a-4a2e-9a0f-000000000003"
        private var storeCounter = 0
    }
}
