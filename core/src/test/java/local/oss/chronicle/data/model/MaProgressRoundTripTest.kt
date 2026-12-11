package local.oss.chronicle.data.model

import com.google.common.truth.Truth.assertThat
import org.junit.Test

/**
 * Chronicle's resume selection after Music Assistant (MA) wrote progress via `/:/timeline`.
 * MA's write bumps the track's server viewOffset and lastViewedAt (unix seconds).
 */
class MaProgressRoundTripTest {
    private val t0 = 1_700_000_000_000L // Chronicle's last local report (ms)

    private fun book() =
        listOf(
            MediaItemTrack(id = "plex:1", parentKey = "plex:100", index = 1, duration = 600_000L, progress = 600_000L, lastViewedAt = t0 - 60_000L),
            MediaItemTrack(id = "plex:2", parentKey = "plex:100", index = 2, duration = 600_000L, progress = 120_000L, lastViewedAt = t0),
            MediaItemTrack(id = "plex:3", parentKey = "plex:100", index = 3, duration = 600_000L),
        )

    private fun serverCopy(
        local: MediaItemTrack,
        viewOffset: Long,
        lastViewedAtMs: Long,
    ) = local.copy(progress = viewOffset, lastViewedAt = lastViewedAtMs / 1000L)

    @Test
    fun `MA moves forward to a later track and Chronicle resumes there`() {
        val local = book()
        // MA writes track 3 at 45s, 10 minutes after Chronicle's last report
        val merged =
            local.map {
                if (it.id == "plex:3") {
                    MediaItemTrack.merge(serverCopy(it, 45_000L, t0 + 600_000L), it)
                } else {
                    MediaItemTrack.merge(serverCopy(it, it.progress, it.lastViewedAt), it)
                }
            }
        assertThat(merged.getActiveTrack().id).isEqualTo("plex:3")
        assertThat(merged.getProgress()).isEqualTo(1_200_000L + 45_000L)
    }

    @Test
    fun `MA moves back within the same track and Chronicle adopts the earlier offset`() {
        val local = book()
        val merged =
            local.map {
                if (it.id == "plex:2") {
                    // MA rewound track 2 to 30s, 5 minutes after Chronicle's last report
                    MediaItemTrack.merge(serverCopy(it, 30_000L, t0 + 300_000L), it)
                } else {
                    it
                }
            }
        assertThat(merged.getActiveTrack().id).isEqualTo("plex:2")
        assertThat(merged.getProgress()).isEqualTo(600_000L + 30_000L)
    }

    @Test
    fun `MA write inside the echo margin is not adopted`() {
        // Documents the guard: a server copy less than SERVER_ADOPTION_MARGIN_MS newer is treated
        // as Chronicle's own echo and does not override local progress
        val track = book()[1]
        val merged = MediaItemTrack.merge(serverCopy(track, 30_000L, t0 + 10_000L), track)
        assertThat(merged.progress).isEqualTo(120_000L)
    }
}
