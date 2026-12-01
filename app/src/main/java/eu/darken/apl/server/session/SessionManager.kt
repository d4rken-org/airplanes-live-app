package eu.darken.apl.server.session

import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.coroutine.AppScope
import eu.darken.apl.common.debug.logging.Logging.Priority.INFO
import eu.darken.apl.common.debug.logging.Logging.Priority.VERBOSE
import eu.darken.apl.common.debug.logging.Logging.Priority.WARN
import eu.darken.apl.common.debug.logging.log
import eu.darken.apl.common.debug.logging.logTag
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.api.EnrollRequest
import eu.darken.apl.server.api.RefreshRequest
import eu.darken.apl.server.api.ServerApiException
import eu.darken.apl.server.api.ServerCodes
import eu.darken.apl.server.api.ServerEndpoint
import eu.darken.apl.server.api.ServerVariant
import eu.darken.apl.server.api.TokenResponse
import eu.darken.apl.server.deletion.ServerRequestGate
import eu.darken.apl.server.identity.DeviceKey
import eu.darken.apl.server.identity.DeviceKeyStore
import eu.darken.apl.server.identity.enrollmentMessage
import eu.darken.apl.server.identity.newOperationId
import eu.darken.apl.server.identity.refreshProof
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.util.Base64
import javax.inject.Inject
import javax.inject.Singleton

@Singleton
class SessionManager @Inject constructor(
    @param:AppScope private val appScope: CoroutineScope,
    private val store: SessionStore,
    private val endpoint: ServerEndpoint,
    private val deviceKeyStore: DeviceKeyStore,
    private val serverClock: ServerClock,
    private val requestGate: ServerRequestGate? = null,
) {

    private val lock = Mutex()
    private val _state = MutableStateFlow<SessionState>(SessionState.Unknown)
    val state: StateFlow<SessionState> = _state.asStateFlow()

    /**
     * The stored access token as is, for callers that can't suspend. It may have expired: a request
     * with it gets `401`, recovered through [invalidateAccessToken] and [accessToken].
     */
    val currentAccessToken: StateFlow<String?> = store.session
        .map { session -> session.credentials?.accessToken?.takeIf { !session.revoked } }
        .stateIn(appScope, SharingStarted.Eagerly, null)

    private var deviceKeyChecked = false

    // Server-wide delays on the token routes, so the hold is shared by refresh and enrollment and survives resetIdentity()
    private var tokenCallHold: TokenCallHold? = null
    private var lastTokenCallError: TokenCallError? = null

    init {
        appScope.launch { publishStoredState() }
    }

    private suspend fun publishStoredState() {
        val session = store.current()
        _state.value = when {
            session.revoked -> SessionState.Revoked
            session.credentials != null -> SessionState.Active(session.credentials.installationId)
            else -> SessionState.NoSession
        }
    }

    suspend fun ensureSession() {
        requestGate?.awaitOpen()
        lock.withLock {
            val session = requireNotRevoked()
            if (session.credentials == null) {
                enrollLocked()
            } else {
                _state.value = SessionState.Active(session.credentials.installationId)
            }
        }
    }

    suspend fun accessToken(): String = credentials().accessToken

    suspend fun invalidateAccessToken(token: String) = lock.withLock {
        store.expireAccessToken(token)
    }

    /** Refreshes even while the access token is still valid, enrolls when there are no credentials. */
    suspend fun refreshNow() {
        lock.withLock {
            store.current().credentials?.let { store.expireAccessToken(it.accessToken) }
            credentialsLocked()
        }
    }

    /** Read without asking the server, a refresh that finds the installation revoked drops it. */
    suspend fun storedInstallationId(): String? = store.current().credentials?.installationId

    /**
     * Runs [block] with a valid access token and covers the two outcomes the caller cannot handle:
     * a token that expired mid flight is refreshed once, a revoked installation ends the session.
     */
    suspend fun <T> authed(block: suspend (token: String) -> T): T = authedAs { _, token -> block(token) }

    /**
     * Like [authed], with the installation the token belongs to. Both come from the same credentials,
     * so a response can be attributed to the installation that asked for it.
     */
    suspend fun <T> authedAs(block: suspend (installationId: String, token: String) -> T): T {
        val credentials = credentials()
        return try {
            block(credentials.installationId, credentials.accessToken)
        } catch (e: ServerApiException) {
            when (e.code) {
                ServerCodes.EXPIRED, ServerCodes.INVALID_TOKEN -> {
                    invalidateAccessToken(credentials.accessToken)
                    runCatchingRevocation(block)
                }

                ServerCodes.INSTALLATION_REVOKED -> throw markRevoked()
                else -> throw e
            }
        }
    }

    /** For a refusal that reached the app outside [authed], such as a map tile request. */
    suspend fun noteRevokedByServer() {
        markRevoked()
    }

    /** Wipes the installation identity, the app enrolls from scratch on the next request. */
    suspend fun resetIdentity() = lock.withLock {
        log(TAG, INFO) { "resetIdentity()" }
        deviceKeyStore.reset()
        store.clearAll()
        deviceKeyChecked = false
        _state.value = SessionState.NoSession
    }

    private suspend fun <T> runCatchingRevocation(block: suspend (installationId: String, token: String) -> T): T {
        val credentials = credentials()
        return try {
            block(credentials.installationId, credentials.accessToken)
        } catch (e: ServerApiException) {
            if (e.code == ServerCodes.INSTALLATION_REVOKED) throw markRevoked() else throw e
        }
    }

    /** Waits at the gate before taking the lock, holding the lock there would block the deletion's refresh. */
    private suspend fun credentials(): SessionStore.Credentials {
        requestGate?.awaitOpen()
        return lock.withLock { credentialsLocked() }
    }

    private suspend fun credentialsLocked(): SessionStore.Credentials {
        val session = checkDeviceKeyLocked(requireNotRevoked())
        val credentials = session.credentials ?: return enrollLocked()
        val remaining = credentials.accessExpiresAt.toEpochMilli() - serverClock.now().toEpochMilli()
        if (remaining > ACCESS_TOKEN_MIN_VALIDITY_MS) {
            _state.value = SessionState.Active(credentials.installationId)
            return credentials
        }
        return refreshLocked(session)
    }

    private suspend fun requireNotRevoked(): SessionStore.Session = store.current().also {
        if (it.revoked) {
            _state.value = SessionState.Revoked
            throw SessionRevokedException()
        }
    }

    private suspend fun checkDeviceKeyLocked(session: SessionStore.Session): SessionStore.Session {
        if (deviceKeyChecked) return session
        deviceKeyChecked = true

        val storedThumbprint = session.keyThumbprint
        if (session.credentials == null || storedThumbprint == null) return session

        val currentThumbprint = if (deviceKeyStore.exists()) deviceKeyStore.getOrCreate().thumbprint else null
        if (currentThumbprint == storedThumbprint) return session

        log(TAG, WARN) { "Device key does not match the stored session, enrolling as a new identity" }
        store.clearCredentials()
        _state.value = SessionState.KeyLost
        return store.current()
    }

    private suspend fun refreshLocked(session: SessionStore.Session): SessionStore.Credentials {
        throwIfTokenCallsHeldLocked()
        return armingHoldOnEscape { sendRefreshLocked(session) }
    }

    private suspend fun sendRefreshLocked(session: SessionStore.Session): SessionStore.Credentials {
        val credentials = session.credentials!!
        val deviceKey = deviceKeyStore.getOrCreate()

        // Reusing the operation id makes a retried refresh idempotent instead of a second rotation
        val pending = session.pendingRefresh?.takeIf { it.refreshToken == credentials.refreshToken }
            ?: SessionStore.PendingRefresh(
                operationId = newOperationId(),
                refreshToken = credentials.refreshToken,
                startedAt = serverClock.now(),
            ).also { store.setPendingRefresh(it) }

        var proofRetried = false
        while (true) {
            val timestamp = serverClock.nowSeconds()
            val request = RefreshRequest(
                refreshToken = pending.refreshToken,
                operationId = pending.operationId,
                timestamp = timestamp,
                signature = deviceKey.signBase64(refreshProof(pending.refreshToken, pending.operationId, timestamp)),
            )
            val response = try {
                tokenCall { endpoint.refresh(request) }
            } catch (e: ServerApiException) {
                when (e.code) {
                    ServerCodes.STALE_PROOF, ServerCodes.BAD_PROOF -> {
                        if (proofRetried) throw e
                        proofRetried = true
                        continue
                    }

                    ServerCodes.RECOVERY_SUPERSEDED -> {
                        store.clearPendingRefresh()
                        val stored = store.current().credentials
                        val remaining = stored?.accessExpiresAt?.toEpochMilli()?.minus(serverClock.now().toEpochMilli())
                        return if (stored != null && remaining!! > ACCESS_TOKEN_MIN_VALIDITY_MS) {
                            _state.value = SessionState.Active(stored.installationId)
                            stored
                        } else {
                            enrollLocked()
                        }
                    }

                    ServerCodes.INVALID_TOKEN,
                    ServerCodes.EXPIRED,
                    ServerCodes.REVOKED,
                    ServerCodes.REUSE_DETECTED,
                    ServerCodes.RECOVERY_EXPIRED,
                    ServerCodes.RECOVERY_UNAVAILABLE -> {
                        store.clearPendingRefresh()
                        return enrollLocked()
                    }

                    ServerCodes.INSTALLATION_REVOKED -> throw markRevoked()

                    else -> throw e
                }
            }
            return response.persist(deviceKey.thumbprint)
        }
    }

    private suspend fun enrollLocked(): SessionStore.Credentials {
        throwIfTokenCallsHeldLocked()
        return armingHoldOnEscape { sendEnrollmentLocked() }
    }

    private suspend fun sendEnrollmentLocked(): SessionStore.Credentials {
        val deviceKey = deviceKeyStore.getOrCreate()
        var challengeRetried = false
        while (true) {
            val challenge = tokenCall { endpoint.challenge() }.challenge
            val request = EnrollRequest(
                challenge = challenge,
                publicKey = deviceKey.publicKeySpkiBase64,
                signature = deviceKey.signBase64(enrollmentMessage(challenge)),
                variant = ServerVariant.CURRENT,
                appVersion = BuildConfigWrap.VERSION_CODE.toInt(),
            )
            val response = try {
                tokenCall { endpoint.enroll(request) }
            } catch (e: ServerApiException) {
                when (e.code) {
                    ServerCodes.CHALLENGE_USED,
                    ServerCodes.EXPIRED_CHALLENGE,
                    ServerCodes.INVALID_CHALLENGE -> {
                        if (challengeRetried) throw e
                        challengeRetried = true
                        continue
                    }

                    ServerCodes.INSTALLATION_REVOKED -> throw markRevoked()

                    else -> throw e
                }
            }
            return response.persist(deviceKey.thumbprint)
        }
    }

    /** Remembers a token call's error answer: only that exact answer escaping [armingHoldOnEscape] arms the hold. */
    private inline fun <T> tokenCall(call: () -> T): T = try {
        call()
    } catch (e: ServerApiException) {
        lastTokenCallError = TokenCallError(e, answeredAt = serverClock.elapsed())
        throw e
    }

    private inline fun <T> armingHoldOnEscape(block: () -> T): T = try {
        block()
    } catch (e: ServerApiException) {
        armHoldIfAnswered(e)
        throw e
    }

    private fun armHoldIfAnswered(e: ServerApiException) {
        val answer = lastTokenCallError?.takeIf { it.error === e } ?: return
        // Consumed, so an enrollment error escaping the refresh that started it doesn't arm a second time
        lastTokenCallError = null
        val seconds = e.retryAfterSeconds?.takeIf { it > 0 } ?: return
        tokenCallHold = TokenCallHold(e, endsAt = answer.answeredAt + seconds * 1000)
        log(TAG, INFO) { "Holding session token calls for ${seconds}s after ${e.code}" }
    }

    private fun throwIfTokenCallsHeldLocked() {
        val hold = tokenCallHold ?: return
        val remainingMs = hold.endsAt - serverClock.elapsed()
        if (remainingMs <= 0) {
            tokenCallHold = null
            return
        }
        val seconds = (remainingMs + 999) / 1000
        log(TAG, VERBOSE) { "Session token call held for ${seconds}s after ${hold.error.code}" }
        // A new instance that never passes tokenCall: a caller retrying out of phase must not push the end of the hold forward
        throw ServerApiException(
            code = hold.error.code,
            status = hold.error.status,
            retryAfterSeconds = seconds,
            detail = hold.error.detail,
            until = hold.error.until,
        )
    }

    private class TokenCallError(val error: ServerApiException, val answeredAt: Long)

    private class TokenCallHold(val error: ServerApiException, val endsAt: Long)

    private suspend fun TokenResponse.persist(keyThumbprint: String): SessionStore.Credentials {
        val credentials = SessionStore.Credentials(
            installationId = installationId,
            accessToken = accessToken,
            accessExpiresAt = Instant.ofEpochMilli(accessExpiresAt),
            refreshToken = refreshToken,
            refreshExpiresAt = Instant.ofEpochMilli(refreshExpiresAt),
        )
        store.setCredentials(credentials, keyThumbprint)
        _state.value = SessionState.Active(installationId)
        return credentials
    }

    private suspend fun markRevoked(): SessionRevokedException {
        log(TAG, WARN) { "Installation was revoked" }
        store.setRevoked()
        _state.value = SessionState.Revoked
        return SessionRevokedException()
    }

    private fun DeviceKey.signBase64(message: ByteArray): String =
        Base64.getEncoder().encodeToString(sign(message))

    companion object {
        private const val ACCESS_TOKEN_MIN_VALIDITY_MS = 30_000L
        private val TAG = logTag("Server", "SessionManager")
    }
}
