package local.oss.chronicle.features.player

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import java.io.IOException

class PlaybackErrorClassifierTest {
    @Test
    fun `null is not out of memory`() {
        assertThat(isOutOfMemory(null)).isFalse()
    }

    @Test
    fun `top-level OutOfMemoryError is detected`() {
        assertThat(isOutOfMemory(OutOfMemoryError("boom"))).isTrue()
    }

    @Test
    fun `OutOfMemoryError deep in the cause chain is detected`() {
        val chain = RuntimeException("outer", IOException("Unexpected OutOfMemoryError", OutOfMemoryError()))
        assertThat(isOutOfMemory(chain)).isTrue()
    }

    @Test
    fun `ordinary IO and runtime errors are not out of memory`() {
        assertThat(isOutOfMemory(IOException("net", RuntimeException("x")))).isFalse()
        assertThat(isOutOfMemory(StackOverflowError())).isFalse()
    }

    @Test
    fun `self-referencing cause chain terminates`() {
        val loop =
            object : Exception("loop") {
                override val cause: Throwable get() = this
            }
        assertThat(isOutOfMemory(loop)).isFalse()
    }
}
