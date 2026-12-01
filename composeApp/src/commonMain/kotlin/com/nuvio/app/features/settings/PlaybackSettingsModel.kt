package com.nuvio.app.features.settings

import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.core.build.TrailerPlaybackMode
import com.nuvio.app.isDesktop
import com.nuvio.app.features.player.AndroidPlaybackEngine
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource

internal enum class PlaybackSection(
    val page: SettingsPage,
    val descriptionRes: StringResource,
) {
    Player(SettingsPage.PlaybackPlayer, Res.string.settings_playback_page_player_description),
    StreamSelection(SettingsPage.PlaybackStreamSelection, Res.string.settings_playback_page_stream_selection_description),
    UpNext(SettingsPage.PlaybackUpNext, Res.string.settings_playback_page_up_next_description),
    Trailers(SettingsPage.PlaybackTrailers, Res.string.settings_playback_page_trailers_description),
    SkipSegments(SettingsPage.PlaybackSkipSegments, Res.string.settings_playback_page_skip_description),
    Interface(SettingsPage.PlaybackInterface, Res.string.settings_playback_page_interface_description),
    Audio(SettingsPage.PlaybackAudio, Res.string.settings_playback_page_audio_description),
    Subtitles(SettingsPage.PlaybackSubtitles, Res.string.settings_playback_page_subtitles_description),
    Video(SettingsPage.PlaybackVideo, Res.string.settings_playback_page_video_description),
    Buffer(SettingsPage.PlaybackBuffer, Res.string.settings_playback_page_buffer_description),
    P2p(SettingsPage.PlaybackP2p, Res.string.settings_playback_page_p2p_description),
}

/**
 * Whether this build plays trailers in the app somewhere they can start on their own:
 * on desktop cards and the Home banner, or behind a detail page.
 */
internal val trailerAutoplaySettingsAvailable: Boolean
    get() = AppFeaturePolicy.trailerPlaybackMode == TrailerPlaybackMode.IN_APP &&
        (isDesktop || AppFeaturePolicy.heroTrailerPlaybackSupported)

internal fun visiblePlaybackSections(
    ios: Boolean,
    engine: AndroidPlaybackEngine,
    p2pVisible: Boolean,
    trailersVisible: Boolean = trailerAutoplaySettingsAvailable,
): List<PlaybackSection> = PlaybackSection.entries.filter { section ->
    when (section) {
        PlaybackSection.Buffer -> !ios && !isDesktop && engine != AndroidPlaybackEngine.Libmpv
        PlaybackSection.P2p -> p2pVisible
        PlaybackSection.Trailers -> trailersVisible
        else -> true
    }
}
