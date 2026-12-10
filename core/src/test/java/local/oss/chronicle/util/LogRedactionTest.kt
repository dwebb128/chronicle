package local.oss.chronicle.util

import com.google.common.truth.Truth.assertThat
import local.oss.chronicle.data.model.Account
import local.oss.chronicle.data.model.Library
import local.oss.chronicle.data.model.ProviderType
import local.oss.chronicle.data.model.ServerModel
import local.oss.chronicle.data.sources.plex.model.PlexUser
import okhttp3.Interceptor
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.logging.HttpLoggingInterceptor
import org.junit.Test

class LogRedactionTest {
    private val secretA = "SECRETaaaa1111bbbb"
    private val secretB = "SECRETcccc2222dddd"

    @Test
    fun `redacts token in query string`() {
        val out = redactPlexTokens("width=234&height=234&url=&X-Plex-Token=$secretA")
        assertThat(out).isEqualTo("width=234&height=234&url=&X-Plex-Token=<redacted>")
    }

    @Test
    fun `redacts token followed by more params`() {
        val out = redactPlexTokens("https://h/p?X-Plex-Token=$secretA&download=1")
        assertThat(out).isEqualTo("https://h/p?X-Plex-Token=<redacted>&download=1")
    }

    @Test
    fun `redacts header line case-insensitively`() {
        assertThat(redactPlexTokens("X-Plex-Token: $secretA")).isEqualTo("X-Plex-Token: <redacted>")
        assertThat(redactPlexTokens("x-plex-token: $secretA")).isEqualTo("x-plex-token: <redacted>")
        assertThat(redactPlexTokens("x-plex-token=$secretA")).isEqualTo("x-plex-token=<redacted>")
    }

    @Test
    fun `redacts several tokens in one string`() {
        val out = redactPlexTokens("a?X-Plex-Token=$secretA b X-Plex-Token: $secretB\nc?x-plex-token=$secretA")
        assertThat(out).doesNotContain(secretA)
        assertThat(out).doesNotContain(secretB)
        assertThat(out.split(REDACTED)).hasSize(4)
    }

    @Test
    fun `redacts url-encoded token parameter`() {
        val encoded = "url=%2Flibrary%2Fmetadata%2F1%3FX-Plex-Token%3D$secretA%26x%3D1"
        val out = redactPlexTokens(encoded)
        assertThat(out).doesNotContain(secretA)
        assertThat(out).contains("X-Plex-Token%3D$REDACTED")
    }

    @Test
    fun `redacts token at end of string`() {
        assertThat(redactPlexTokens("...&X-Plex-Token=$secretA")).endsWith("X-Plex-Token=$REDACTED")
    }

    @Test
    fun `redacts json token fields`() {
        val out = redactPlexTokens("""{"id":1,"authToken":"$secretA","accessToken": "$secretB","name":"x"}""")
        assertThat(out).doesNotContain(secretA)
        assertThat(out).doesNotContain(secretB)
        assertThat(out).contains("\"name\":\"x\"")
    }

    @Test
    fun `keeps null token values visible`() {
        // A polled PIN without a token yet must stay distinguishable from one that has a token.
        val json = """{"id":1,"authToken":null,"newRegistration":null}"""
        assertThat(redactPlexTokens(json)).isEqualTo(json)
        assertThat(redactPlexTokens("X-Plex-Token=null&a=1")).isEqualTo("X-Plex-Token=null&a=1")
    }

    @Test
    fun `redacts a token that merely starts with null`() {
        val out = redactPlexTokens("""{"authToken":"null-$secretA"}""")
        assertThat(out).doesNotContain(secretA)
        assertThat(out).doesNotContain("null-")
    }

    @Test
    fun `leaves unrelated text untouched`() {
        val text = "GET https://host/library/sections?X-Plex-Client-Identifier=abc&width=1"
        assertThat(redactPlexTokens(text)).isEqualTo(text)
        assertThat(redactPlexTokens("")).isEmpty()
    }

    @Test
    fun `tokenState reveals only presence`() {
        assertThat(tokenState(secretA)).isEqualTo("SET")
        assertThat(tokenState("")).isEqualTo("UNSET")
        assertThat(tokenState(null)).isEqualTo("UNSET")
    }

    @Test
    fun `logging interceptor never emits token at body level`() {
        val lines = mutableListOf<String>()
        val logging = createRedactingLoggingInterceptor(HttpLoggingInterceptor.Level.BODY) { lines += it }
        val fakeNetwork =
            Interceptor { chain ->
                val builder = Response.Builder()
                builder.request(chain.request())
                builder.protocol(Protocol.HTTP_1_1)
                builder.code(200)
                builder.message("OK")
                builder.header("X-Plex-Token", secretB)
                builder.body("""{"authToken":"$secretB"}""".toResponseBody())
                builder.build()
            }
        val clientBuilder = OkHttpClient.Builder()
        clientBuilder.addInterceptor(logging)
        clientBuilder.addInterceptor(fakeNetwork)
        val client = clientBuilder.build()

        val requestBuilder = Request.Builder()
        requestBuilder.url("https://plex.example/photo/:/transcode?width=234&X-Plex-Token=$secretA")
        requestBuilder.header("X-Plex-Token", secretA)
        requestBuilder.header("Authorization", "Bearer $secretA")
        client.newCall(requestBuilder.build()).execute().use { it.body?.string() }

        val all = lines.joinToString("\n")
        assertThat(all).contains("width=234")
        assertThat(all).doesNotContain(secretA)
        assertThat(all).doesNotContain(secretB)
    }

    @Test
    fun `model toStrings do not include tokens`() {
        val user = PlexUser(id = 1, uuid = "u", title = "t", authToken = secretA)
        val server = ServerModel(name = "s", connections = emptyList(), serverId = "id", accessToken = secretA)
        val library =
            Library(
                id = "l",
                accountId = "a",
                serverId = "s",
                serverName = "n",
                name = "L",
                type = "artist",
                lastSyncedAt = null,
                itemCount = 0,
                isActive = true,
                authToken = secretA,
            )
        val account =
            Account(
                id = "a",
                providerType = ProviderType.PLEX,
                displayName = "d",
                avatarUrl = null,
                credentials = secretA,
                createdAt = 0,
                lastUsedAt = 0,
            )
        listOf(user, server, library, account).forEach {
            assertThat(it.toString()).doesNotContain(secretA)
            assertThat(it.toString()).contains("SET")
        }
    }
}
