package com.nuvio.app.features.details

import kotlin.test.Test
import kotlin.test.assertEquals

class SeriesSeasonSupportTest {

    @Test
    fun `normalize season number maps zero and null to specials`() {
        assertEquals(SPECIALS_SEASON_NUMBER, normalizeSeasonNumber(0))
        assertEquals(SPECIALS_SEASON_NUMBER, normalizeSeasonNumber(null))
        assertEquals(2, normalizeSeasonNumber(2))
    }

    @Test
    fun `sorted playable episodes place specials after numbered seasons`() {
        val meta = MetaDetails(
            id = "show",
            type = "series",
            name = "Show",
            videos = listOf(
                MetaVideo(id = "special-1", title = "Special 1", season = 0, episode = 1),
                MetaVideo(id = "season-2", title = "Episode 1", season = 2, episode = 1),
                MetaVideo(id = "season-1", title = "Episode 1", season = 1, episode = 1),
                MetaVideo(id = "special-2", title = "Special 2", season = 0, episode = 2),
            ),
        )

        assertEquals(
            listOf("season-1", "season-2", "special-1", "special-2"),
            meta.sortedPlayableEpisodes().map(MetaVideo::id),
        )
    }

    @Test
    fun `preferred episode only applies to its season`() {
        assertEquals(
            5,
            preferredEpisodeNumberForSeason(
                displayedSeasonNumber = 1,
                preferredSeasonNumber = 1,
                preferredEpisodeNumber = 5,
            ),
        )
        assertEquals(
            null,
            preferredEpisodeNumberForSeason(
                displayedSeasonNumber = 2,
                preferredSeasonNumber = 1,
                preferredEpisodeNumber = 5,
            ),
        )
    }

    @Test
    fun `grouped episodes preserve a large absolute-numbered catalog`() {
        val episodeCount = 1_500
        val meta = MetaDetails(
            id = "long-running-show",
            type = "series",
            name = "Long Running Show",
            videos = (episodeCount downTo 1).map { episodeNumber ->
                MetaVideo(
                    id = "episode-$episodeNumber",
                    title = "Episode $episodeNumber",
                    season = 1,
                    episode = episodeNumber,
                )
            },
        )

        val groupedEpisodes = meta.groupedEpisodesForDisplay()

        assertEquals(listOf(1), groupedEpisodes.keys.toList())
        assertEquals((1..episodeCount).toList(), groupedEpisodes.getValue(1).map(MetaVideo::episode))
    }

    @Test
    fun `episodes sent out of order are listed in viewing order with their original index`() {
        // The order one addon sends How I Met Your Mother season 9 in, plus a special.
        val sentOrder = listOf(1, 2, 4, 3, 5, 7, 6, 8, 10, 13, 12, 14, 16, 18, 20, 9, 11, 15, 17, 19, 21, 22, 23, 24)
        val videos = listOf(MetaVideo(id = "special", title = "Special", season = 0, episode = 1)) +
            sentOrder.map { episode -> MetaVideo(id = "s9e$episode", title = "Episode $episode", season = 9, episode = episode) } +
            MetaVideo(id = "trailer", title = "Trailer")

        val ordered = videos.numberedEpisodesInViewingOrder()

        assertEquals((1..24).map { "s9e$it" } + "special", ordered.map { it.value.id })
        ordered.forEach { (index, video) -> assertEquals(video, videos[index]) }
    }
}
