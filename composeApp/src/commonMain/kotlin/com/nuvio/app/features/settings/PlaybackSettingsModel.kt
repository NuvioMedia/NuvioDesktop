package com.nuvio.app.features.settings

import androidx.compose.runtime.Composable
import androidx.compose.runtime.staticCompositionLocalOf
import com.nuvio.app.core.build.AppFeaturePolicy
import com.nuvio.app.isDesktop
import com.nuvio.app.features.player.AndroidPlaybackEngine
import nuvio.composeapp.generated.resources.*
import org.jetbrains.compose.resources.StringResource

// Only the Windows desktop launcher installs its native mpv buffer controls.
internal val LocalWindowsPlaybackBufferPage =
    staticCompositionLocalOf<(@Composable (isTablet: Boolean) -> Unit)?> { null }

// Only hosts with a playback network implementation install this page.
internal class DesktopNetworkPage(
    val searchLabels: Map<String, StringResource>,
    val content: @Composable (isTablet: Boolean, externalPlayerEnabled: Boolean) -> Unit,
)

internal val LocalDesktopNetworkPage = staticCompositionLocalOf<DesktopNetworkPage?> { null }

internal enum class PlaybackSection(
    val page: SettingsPage,
    val descriptionRes: StringResource,
) {
    Player(SettingsPage.PlaybackPlayer, Res.string.settings_playback_page_player_description),
    StreamSelection(SettingsPage.PlaybackStreamSelection, Res.string.settings_playback_page_stream_selection_description),
    UpNext(SettingsPage.PlaybackUpNext, Res.string.settings_playback_page_up_next_description),
    SkipSegments(SettingsPage.PlaybackSkipSegments, Res.string.settings_playback_page_skip_description),
    Interface(SettingsPage.PlaybackInterface, Res.string.settings_playback_page_interface_description),
    Audio(SettingsPage.PlaybackAudio, Res.string.settings_playback_page_audio_description),
    Subtitles(SettingsPage.PlaybackSubtitles, Res.string.settings_playback_page_subtitles_description),
    Video(SettingsPage.PlaybackVideo, Res.string.settings_playback_page_video_description),
    Buffer(SettingsPage.PlaybackBuffer, Res.string.settings_playback_page_buffer_description),
    Network(SettingsPage.PlaybackNetwork, Res.string.settings_playback_page_network_description),
    P2p(SettingsPage.PlaybackP2p, Res.string.settings_playback_page_p2p_description),
}

internal val playerSelectionAvailable: Boolean
    get() = !isDesktop || AppFeaturePolicy.externalPlayerSupported

internal fun visiblePlaybackSections(
    ios: Boolean,
    engine: AndroidPlaybackEngine,
    p2pVisible: Boolean,
    desktopNetworkVisible: Boolean = false,
): List<PlaybackSection> = PlaybackSection.entries.filter { section ->
    when (section) {
        PlaybackSection.Player -> playerSelectionAvailable
        PlaybackSection.Buffer -> !ios && !isDesktop && engine != AndroidPlaybackEngine.Libmpv
        PlaybackSection.Network -> isDesktop && !ios && desktopNetworkVisible
        PlaybackSection.P2p -> p2pVisible
        else -> true
    }
}

internal fun List<PlaybackSection>.withWindowsPlaybackBuffers(installed: Boolean): List<PlaybackSection> =
    if (installed && isDesktop && PlaybackSection.Buffer !in this) {
        (this + PlaybackSection.Buffer).sortedBy(PlaybackSection::ordinal)
    } else {
        this
    }

internal fun PlaybackSection.descriptionFor(windowsBuffersAvailable: Boolean): StringResource =
    if (this == PlaybackSection.Buffer && windowsBuffersAvailable) {
        Res.string.settings_desktop_buffers_page_description
    } else {
        descriptionRes
    }
