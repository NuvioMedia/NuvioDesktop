#pragma once

// Observe the decoded cue, including changes caused by seeks and subtitle delay.
// mpv keeps sub-text up to date while sub-visibility is off.
constexpr uint64_t kSubtitleTextChanged = 40;
constexpr uint64_t kSubtitleTrackChanged = 41;

template<typename Observe>
inline void observeSubtitleText(mpv_handle *mpv, Observe observe) {
    observe(mpv, kSubtitleTextChanged, "sub-text", MPV_FORMAT_STRING);
    observe(mpv, kSubtitleTrackChanged, "sid", MPV_FORMAT_STRING);
}

// Only hide the original if mpv accepted its replacement. Overlay IDs are per client.
template<typename Command, typename SetProperty>
inline void setRtlSubtitle(mpv_handle *mpv, Command command, SetProperty setProperty,
                           const char *text, bool visible) {
    if (!mpv) return;
    const char *show[] = {"osd-overlay", "40", "ass-events", text, "0", "720", nullptr};
    const char *clear[] = {"osd-overlay", "40", "none", "", nullptr};
    const bool replaced = visible && text && *text && command(mpv, show) >= 0;
    if (!replaced) command(mpv, clear);
    setProperty(mpv, "sub-visibility", visible && !replaced ? "yes" : "no");
}
