package eu.darken.apl.server.api

import eu.darken.apl.common.BuildConfigWrap
import eu.darken.apl.common.MonotonicClock
import eu.darken.apl.common.http.HttpModule
import eu.darken.apl.server.ServerClock
import eu.darken.apl.server.ServerModule
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldBeEmpty
import io.kotest.matchers.nulls.shouldBeNull
import io.kotest.matchers.shouldBe
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.SerializationException
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.jupiter.api.AfterEach
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import testhelper.BaseTest
import testhelper.TestCompatibilityStore
import testhelper.coroutine.TestDispatcherProvider

class DataSourcesEndpointTest : BaseTest() {

    private lateinit var mockWebServer: MockWebServer
    private lateinit var endpoint: ServerEndpoint
    private val compatStore = TestCompatibilityStore()

    private val fakeMonotonicClock = object : MonotonicClock {
        override fun elapsed(): Long = 1_000L
    }

    @BeforeEach
    fun setup() {
        mockWebServer = MockWebServer()
        mockWebServer.start()

        endpoint = ServerEndpoint(
            baseClient = HttpModule().baseHttpClient(),
            json = ServerModule.serverJson(),
            dispatcherProvider = TestDispatcherProvider(),
            serverClock = ServerClock(fakeMonotonicClock),
            compatibility = compatStore.holder(),
        ).apply {
            baseUrl = mockWebServer.url("/").toString()
        }
    }

    @AfterEach
    fun teardown() {
        mockWebServer.shutdown()
        compatStore.close()
    }

    @Test
    fun `the list is read with the token and a full entry decodes`() = runTest {
        mockWebServer.enqueue(
            MockResponse().setBody(
                """
                {
                  "sources": [
                    {
                      "id": "openaip",
                      "name": "openAIP",
                      "url": "https://www.openaip.net",
                      "licence": { "name": "CC BY-NC 4.0", "url": "https://creativecommons.org/licenses/by-nc/4.0/" },
                      "notice": "Contains data from openAIP.",
                      "supplies": "Airspace overlay"
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        val response = endpoint.dataSources("token-value")

        val request = mockWebServer.takeRequest()
        request.method shouldBe "GET"
        request.path shouldBe "/api/v1/data-sources"
        request.getHeader("Authorization") shouldBe "Bearer token-value"
        request.getHeader("X-App-Version") shouldBe BuildConfigWrap.VERSION_CODE.toString()
        request.getHeader("X-App-Variant") shouldBe ServerVariant.CURRENT

        val source = response.sources.single()
        source.id shouldBe "openaip"
        source.name shouldBe "openAIP"
        source.url shouldBe "https://www.openaip.net"
        source.licence shouldBe LicenceDto(
            name = "CC BY-NC 4.0",
            url = "https://creativecommons.org/licenses/by-nc/4.0/",
        )
        source.notice shouldBe "Contains data from openAIP."
        source.supplies shouldBe "Airspace overlay"
    }

    @Test
    fun `omitted optional fields decode to null`() = runTest {
        mockWebServer.enqueue(
            MockResponse().setBody(
                """
                {
                  "sources": [
                    { "id": "a", "name": "Source A", "url": "https://a.example", "supplies": "Aircraft positions" },
                    {
                      "id": "b", "name": "Source B", "url": "https://b.example",
                      "licence": { "name": "Public domain" },
                      "supplies": "Airport names"
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        val (a, b) = endpoint.dataSources("token").sources

        a.licence.shouldBeNull()
        a.notice.shouldBeNull()
        a.supplies shouldBe "Aircraft positions"
        b.licence shouldBe LicenceDto(name = "Public domain", url = null)
        b.notice.shouldBeNull()
    }

    @Test
    fun `unknown fields are ignored at every level`() = runTest {
        mockWebServer.enqueue(
            MockResponse().setBody(
                """
                {
                  "generatedAt": 1794225640000,
                  "futureField": { "nested": true },
                  "sources": [
                    {
                      "id": "a", "name": "Source A", "url": "https://a.example",
                      "licence": { "name": "ODbL", "url": "https://opendatacommons.org/licenses/odbl/", "spdx": "ODbL-1.0" },
                      "notice": "Attribution required.",
                      "supplies": "Map tiles",
                      "category": "maps",
                      "logo": { "url": "https://a.example/logo.png" }
                    }
                  ]
                }
                """.trimIndent()
            )
        )

        endpoint.dataSources("token") shouldBe DataSourcesResponse(
            sources = listOf(
                DataSourceDto(
                    id = "a",
                    name = "Source A",
                    url = "https://a.example",
                    licence = LicenceDto(name = "ODbL", url = "https://opendatacommons.org/licenses/odbl/"),
                    notice = "Attribution required.",
                    supplies = "Map tiles",
                ),
            ),
        )
    }

    @Test
    fun `an empty list decodes`() = runTest {
        mockWebServer.enqueue(MockResponse().setBody("""{"sources":[]}"""))

        endpoint.dataSources("token").sources.shouldBeEmpty()
    }

    @Test
    fun `the server order is kept`() = runTest {
        mockWebServer.enqueue(
            MockResponse().setBody(
                """
                {
                  "sources": [
                    { "id": "zulu", "name": "Zulu", "url": "https://z.example", "supplies": "Z" },
                    { "id": "alpha", "name": "Alpha", "url": "https://a.example", "supplies": "A" },
                    { "id": "mike", "name": "Mike", "url": "https://m.example", "supplies": "M" },
                    { "id": "bravo", "name": "Bravo", "url": "https://b.example", "supplies": "B" }
                  ]
                }
                """.trimIndent()
            )
        )

        endpoint.dataSources("token").sources.map { it.id } shouldBe listOf("zulu", "alpha", "mike", "bravo")
    }

    @Test
    fun `a throttled read surfaces its code and the body's retry delay`() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(429)
                .setHeader("Content-Type", "application/problem+json")
                .setBody(
                    """{"type": "about:blank", "title": "Too Many Requests", "status": 429, "code": "installation_rate_exceeded", "retryAfterSeconds": 7}"""
                )
        )

        val error = shouldThrow<ServerApiException> { endpoint.dataSources("token") }

        error.status shouldBe 429
        error.code shouldBe ServerCodes.INSTALLATION_RATE_EXCEEDED
        error.retryAfterSeconds shouldBe 7L
    }

    @Test
    fun `an unavailable server's retry delay comes from the Retry-After header`() = runTest {
        mockWebServer.enqueue(
            MockResponse()
                .setResponseCode(503)
                .setHeader("Content-Type", "application/problem+json")
                .setHeader("Retry-After", "30")
                .setBody(
                    """{"type": "about:blank", "title": "Service Unavailable", "status": 503, "code": "server_unavailable"}"""
                )
        )

        val error = shouldThrow<ServerApiException> { endpoint.dataSources("token") }

        error.status shouldBe 503
        error.code shouldBe ServerCodes.SERVER_UNAVAILABLE
        error.retryAfterSeconds shouldBe 30L
    }

    @Test
    fun `an entry without supplies fails decoding`() = runTest {
        mockWebServer.enqueue(
            MockResponse().setBody(
                """
                {
                  "sources": [
                    { "id": "a", "name": "Source A", "url": "https://a.example" }
                  ]
                }
                """.trimIndent()
            )
        )

        shouldThrow<SerializationException> { endpoint.dataSources("token") }
    }
}
