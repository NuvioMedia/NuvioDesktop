#pragma once

#include <algorithm>
#include <cstdint>
#include <string>

struct WindowsBufferMemoryBudget {
    static constexpr std::uint64_t MB = 1000000;
    static constexpr std::uint64_t MiB = 1048576;
    static constexpr std::uint64_t step = 25 * MB;
    static constexpr std::uint64_t ceiling = 64000 * MB;
    // Keep headroom outside the mpv packet cache for the OS, app, video
    // decoders and the separate (up-to-64-MiB) parallel range relay.
    static constexpr std::uint64_t reserve = 1000 * MB + 64 * MiB;
    std::uint64_t total = 0;
    std::uint64_t available = 0;

    constexpr bool known() const { return total > 0 && available <= total; }

    constexpr std::uint64_t recommended(std::uint64_t back) const {
        if (!known() || available <= reserve + back) return 0;
        const auto limit = std::min({(available - reserve - back) / 3, total / 8, ceiling});
        return limit - limit % step;
    }

    constexpr std::uint64_t pressureFallback() const {
        return std::clamp(available / 16, MB, 16 * MB);
    }
};

struct WindowsMpvBufferLimits {
    static constexpr int defaultForwardMiB = 150;
    static constexpr int defaultBackMiB = 50;
    static constexpr int maxAheadLimitSeconds = 1200;
    static constexpr int rebufferLimitSeconds = 1200;
    static constexpr std::uint64_t bytesPerMiB = WindowsBufferMemoryBudget::MiB;
    static constexpr std::uint64_t defaultForward = defaultForwardMiB * bytesPerMiB;
    static constexpr std::uint64_t defaultBack = defaultBackMiB * bytesPerMiB;

    std::uint64_t requestedForward = defaultForward;
    std::uint64_t requestedBack = defaultBack;
    int maxAheadSeconds = 0;
    int minAheadSeconds = 0;
    bool autoForward = false;

    static constexpr WindowsMpvBufferLimits fromBytes(std::int64_t forward, std::int64_t back,
        int maxAhead, int minAhead, bool automatic) {
        const int maxTime = maxAhead >= 1 && maxAhead <= maxAheadLimitSeconds ? maxAhead : 0;
        const int rebufferCap = maxTime > 0 ? maxTime : rebufferLimitSeconds;
        return {
            forward >= static_cast<std::int64_t>(WindowsBufferMemoryBudget::step)
                && forward <= static_cast<std::int64_t>(WindowsBufferMemoryBudget::ceiling)
                ? static_cast<std::uint64_t>(forward) : defaultForward,
            back >= 0 && back <= 256 * static_cast<std::int64_t>(bytesPerMiB)
                ? static_cast<std::uint64_t>(back) : defaultBack,
            maxTime,
            std::clamp(minAhead, 0, rebufferCap),
            automatic
        };
    }

    // Preserve the ABI and byte-exact options for prior launches.
    static constexpr WindowsMpvBufferLimits bounded(int forward, int back,
        int maxAhead = 0, int minAhead = 0, bool automatic = false) {
        return fromBytes(
            (forward >= 50 && forward <= 1024 ? forward : defaultForwardMiB) * static_cast<std::int64_t>(bytesPerMiB),
            (back >= 0 && back <= 256 ? back : defaultBackMiB) * static_cast<std::int64_t>(bytesPerMiB),
            maxAhead, minAhead, automatic);
    }

    constexpr std::uint64_t resolvedForwardBytes(WindowsBufferMemoryBudget memory) const {
        if (!memory.known()) return std::min(requestedForward, defaultForward);
        const auto safe = memory.recommended(requestedBack);
        const auto cap = safe == 0 ? memory.pressureFallback() : safe;
        return autoForward ? cap : std::min(requestedForward, cap);
    }

    // Use the pre-feature mpv options verbatim without probing available memory.
    template <typename SetOption>
    static void applyStock(SetOption setOption) {
        setOption("demuxer-max-bytes", "150MiB");
        setOption("demuxer-max-back-bytes", "50MiB");
    }

    template <typename SetOption>
    bool apply(SetOption setOption, WindowsBufferMemoryBudget memory = {}) const {
        const auto options = fromBytes(requestedForward, requestedBack, maxAheadSeconds, minAheadSeconds, autoForward);
        bool applied = true;
        const auto set = [&](const char *name, const std::string &value) {
            if (setOption(name, value.c_str()) < 0) applied = false;
        };
        set("demuxer-max-bytes", std::to_string(options.resolvedForwardBytes(memory)));
        set("demuxer-max-back-bytes", std::to_string(options.requestedBack));
        if (options.maxAheadSeconds > 0) {
            set("cache-secs", std::to_string(options.maxAheadSeconds));
            set("demuxer-readahead-secs", "1");
        }
        if (options.minAheadSeconds > 0) {
            set("cache-pause", "yes");
            set("cache-pause-initial", "no");
            set("cache-pause-wait", std::to_string(options.minAheadSeconds));
        }
        return applied;
    }
};

// Only used during a real pause reported by mpv. Target is temporarily relaxed
// to stock behavior if cache growth stops or the total pause budget expires.
// This cannot manufacture frames during a dead connection.
struct WindowsRebufferGuard {
    static constexpr std::uint64_t noGrowthMs = 10000;
    static constexpr std::uint64_t maxCustomPauseMs = 30000;
    static constexpr double usefulProgress = 0.25;
    std::uint64_t from = 0, lastGrowth = 0;
    double checkpoint = 0.0, resumedAt = -1.0;
    bool tracking = false, relaxed = false;

    // -1: leave the live option alone, 1: relax, N: restore target.
    int update(std::uint64_t now, bool cachePaused, bool userPaused, bool atEof,
        double position, double buffered, int desired) {
        if (desired <= 1) return -1;
        if (userPaused || atEof) {
            tracking = false;
            resumedAt = -1.0;
            return -1;
        }
        if (relaxed) {
            if (cachePaused || position < 0.0) resumedAt = -1.0;
            else if (resumedAt < 0.0) resumedAt = position;
            else if (position >= resumedAt + usefulProgress) return desired;
            else if (position < resumedAt) resumedAt = position;
            return -1;
        }
        if (!cachePaused) {
            tracking = false;
            return -1;
        }
        if (!tracking) {
            from = lastGrowth = now;
            checkpoint = buffered;
            tracking = true;
        } else if (buffered >= checkpoint + usefulProgress) {
            lastGrowth = now;
            checkpoint = buffered;
        }
        return (now - from >= maxCustomPauseMs || now - lastGrowth >= noGrowthMs) ? 1 : -1;
    }

    void applied(int value) {
        relaxed = value == 1;
        tracking = false;
        resumedAt = -1.0;
    }
};
