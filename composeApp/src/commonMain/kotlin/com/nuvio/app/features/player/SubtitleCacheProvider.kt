package com.nuvio.app.features.player

import com.nuvio.app.features.addons.httpGetTextWithHeaders
import com.nuvio.app.features.autosync.AutomaticSubtitleSync
import com.nuvio.app.isDesktop

// Use the same byte-level charset detection as mpv playback before parsing or saving the text.
internal suspend fun downloadPlayerSubtitle(url: String, headers: Map<String, String>, language: String?): String =
    if (isDesktop && (url.startsWith("http://", true) || url.startsWith("https://", true))) {
        AutomaticSubtitleSync.downloadSubtitleBody(url, headers, language)
    } else {
        httpGetTextWithHeaders(url, headers)
    }

/**
 * Platform-specific subtitle caching for external players.
 *
 * On Android, downloads subtitle files from remote URLs to local cache and returns
 * content:// URIs so external players can access them (via intent extras + ClipData).
 *
 * On iOS, returns subtitles unchanged — players like Infuse accept remote URLs
 * directly via their URL scheme parameters.
 */
expect object SubtitleCacheProvider {
    /**
     * Caches subtitle files locally and returns updated [SubtitleInput] list
     * with local URIs instead of remote HTTP URLs.
     *
     * Returns null if caching fails or no subtitles could be downloaded.
     * On platforms where caching is not needed, returns the input list unchanged.
     */
    suspend fun cacheForExternalPlayer(subtitles: List<SubtitleInput>): List<SubtitleInput>?
}
