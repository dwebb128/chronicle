package local.oss.chronicle.data.sources.plex

import com.google.common.truth.Truth.assertThat
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import local.oss.chronicle.data.model.ServerConnection
import org.junit.Assert.assertThrows
import org.junit.Test
import java.io.IOException
import java.net.SocketTimeoutException

class ConnectionRetryTest {
    private val lan = ServerConnection("https://192-168-2-31.example.plex.direct:32400", "t")
    private val remote = ServerConnection("https://93-107-35-239.example.plex.direct:39693", "t")
    private val resolver = mockk<ServerConnectionResolver>()

    @Test
    fun `unreachable server is re-probed and the request retried on the new address`() =
        runBlocking {
            coEvery { resolver.resolve("lib") } returns lan
            coEvery { resolver.reResolve("lib") } returns remote
            val used = mutableListOf<String?>()

            val result =
                resolver.withConnection("lib") { c ->
                    used += c.serverUrl
                    if (c == lan) throw IOException("wrapped", SocketTimeoutException("connect timed out"))
                    "ok"
                }

            assertThat(result).isEqualTo("ok")
            assertThat(used).containsExactly(lan.serverUrl, remote.serverUrl).inOrder()
        }

    @Test
    fun `no retry when re-probing finds the same address`() {
        coEvery { resolver.resolve("lib") } returns lan
        coEvery { resolver.reResolve("lib") } returns lan
        var calls = 0

        assertThrows(SocketTimeoutException::class.java) {
            runBlocking {
                resolver.withConnection("lib") {
                    calls++
                    throw SocketTimeoutException("connect timed out")
                }
            }
        }
        assertThat(calls).isEqualTo(1)
    }

    @Test
    fun `other failures are not retried and don't re-probe`() {
        coEvery { resolver.resolve("lib") } returns remote

        assertThrows(IllegalStateException::class.java) {
            runBlocking { resolver.withConnection("lib") { throw IllegalStateException("HTTP 401") } }
        }
        coVerify(exactly = 0) { resolver.reResolve(any()) }
    }

    @Test
    fun `unreachable classification follows the cause chain`() {
        assertThat(isServerUnreachable(IOException("x", java.net.ConnectException("refused")))).isTrue()
        assertThat(isServerUnreachable(IOException("unexpected end of stream"))).isFalse()
    }
}
