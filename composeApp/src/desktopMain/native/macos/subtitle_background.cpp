// macOS libmpv 0.38 delegates text subtitles to libass. Its BorderStyle 4
// background is a packed, fully covered alpha plane followed by the text.
// Keep the original renderer and its cached images read-only.
#include <algorithm>
#include <cmath>
#include <cstdint>
#include <cstring>
#include <dlfcn.h>
#include <map>
#include <mutex>
#include <vector>
#include "ass/ass_types.h"

namespace {
// Public ASS_Image layout of the bundled libass.9. The renderer stays opaque
// and mpv's track is only read. Only our copies of the images are modified.
struct Image {
    int w, h, stride;
    uint8_t *bitmap;
    uint32_t color;
    int x, y;
    Image *next;
    int type;
};

struct Background {
    uint32_t color;
    int radius;
};

struct Frame {
    std::vector<Image> images;
    std::vector<std::vector<uint8_t>> masks;
    int width = 0, height = 0;
    unsigned revision = 0;
    // Measured from a capital H in the active style: its height and the space
    // the font itself leaves above the capital and below the baseline.
    int cap = 0, above = 0, below = 0;
};

std::mutex stateLock;
std::map<void *, Frame> frames;
std::map<void *, Background> backgrounds;
unsigned revision = 0;

void *original(const char *symbol) {
    static void *lib = dlopen("@loader_path/libass.9.dylib", RTLD_NOW | RTLD_LOCAL);
    return lib ? dlsym(lib, symbol) : nullptr;
}

const Background *backgroundFor(const Image &image) {
    if (!image.next || !image.bitmap || image.stride != image.w ||
        image.w < 3 || image.h < 3 || image.bitmap[0] != 255) return nullptr;
    for (const auto &entry : backgrounds) {
        if (entry.second.color != image.color) continue;
        size_t count = size_t(image.w) * image.h;
        if (memcmp(image.bitmap, image.bitmap + 1, count - 1) == 0)
            return &entry.second;
    }
    return nullptr;
}

// Draw an H with the style of the visible event and measure its box.
// This invalidates the renderer's previous image list, so render again after it.
bool measureFont(void *renderer, ASS_Track *track, long long now, Frame &frame) {
    using Render = Image *(*)(void *, void *, long long, int *);
    static auto render = reinterpret_cast<Render>(original("ass_render_frame"));
    static auto newTrack = reinterpret_cast<ASS_Track *(*)(void *)>(original("ass_new_track"));
    static auto freeTrack = reinterpret_cast<void (*)(ASS_Track *)>(original("ass_free_track"));
    static auto allocStyle = reinterpret_cast<int (*)(ASS_Track *)>(original("ass_alloc_style"));
    static auto allocEvent = reinterpret_cast<int (*)(ASS_Track *)>(original("ass_alloc_event"));
    frame.cap = frame.above = frame.below = 0;
    if (!render || !newTrack || !freeTrack || !allocStyle || !allocEvent) return false;
    const ASS_Event *event = nullptr;
    for (int i = 0; i < track->n_events && !event; ++i) {
        const auto &e = track->events[i];
        if (e.Start <= now && now < e.Start + e.Duration) event = &e;
    }
    if (!event || event->Style < 0 || event->Style >= track->n_styles) return false;
    auto probe = newTrack(track->library);
    if (!probe) return false;
    probe->track_type = track->track_type;
    probe->PlayResX = track->PlayResX;
    probe->PlayResY = track->PlayResY;
    probe->LayoutResX = track->LayoutResX;
    probe->LayoutResY = track->LayoutResY;
    probe->WrapStyle = track->WrapStyle;
    probe->ScaledBorderAndShadow = track->ScaledBorderAndShadow;
    probe->Kerning = track->Kerning;
    probe->YCbCrMatrix = track->YCbCrMatrix;
    const int style = allocStyle(probe), line = allocEvent(probe);
    if (style >= 0 && line >= 0) {
        const auto &source = track->styles[event->Style];
        auto &copy = probe->styles[style];
        copy = source;
        copy.Name = strdup(source.Name ? source.Name : "");
        copy.FontName = strdup(source.FontName ? source.FontName : "");
        auto &e = probe->events[line];
        e.Start = now;
        e.Duration = 1000;
        e.Style = style;
        e.Text = strdup("H");
        const Image *box = nullptr;
        int top = frame.height, bottom = 0;
        for (auto p = render(renderer, probe, now, nullptr); p; p = p->next) {
            if (!box && backgroundFor(*p)) { box = p; continue; }
            if (p->type != 0 || !p->bitmap) continue; // Only the glyph, not its outline.
            for (int y = 0; y < p->h; ++y) {
                auto row = p->bitmap + size_t(y) * p->stride;
                if (std::any_of(row, row + p->w, [](uint8_t v) { return v >= 128; })) {
                    top = std::min(top, p->y + y);
                    bottom = std::max(bottom, p->y + y + 1);
                }
            }
        }
        if (box && bottom > top) {
            frame.cap = bottom - top;
            frame.above = top - box->y;
            frame.below = box->y + box->h - bottom;
        }
    }
    freeTrack(probe);
    return frame.cap > 0;
}

// Padding relative to the capital height, so it follows the font and its size.
// Vertically it runs from the box edge to the capital top and to the baseline.
constexpr double kPadding = 0.55;

int layoutBox(Image &image, const Frame &frame, int radius) {
    const double scale = 3.0 * frame.height / 720.0;
    // Fixed fallback when the font could not be measured.
    int dx = int(std::lround(12.0 * frame.height / 1080.0));
    int top = int(std::lround(5.0 * frame.height / 1080.0)), bottom = top;
    if (frame.cap) {
        // Discount the font's own spacing, which may be larger than the padding.
        dx = int(std::lround(kPadding * frame.cap));
        top = dx - frame.above;
        bottom = dx - frame.below;
    }
    dx = std::max(0, std::min({dx, image.x, frame.width - image.x - image.w}));
    top = std::min(top, std::max(0, image.y));
    bottom = std::min(bottom, std::max(0, frame.height - image.y - image.h));
    image.x -= dx;
    image.y -= top;
    image.w += 2 * dx;
    image.h = std::max(3, image.h + top + bottom);
    image.stride = image.w;
    // Spread the first six steps over at most half the shorter side.
    // Taller boxes can continue rounding above 12.
    const int limit = std::min(image.w, image.h) / 2;
    const double unit = std::min(scale / 2.0, limit / 12.0);
    return std::min(limit, int(std::lround(radius * unit)));
}

void roundCorners(Image &image, int r, std::vector<uint8_t> &mask) {
    mask.assign(size_t(image.w) * image.h, 255);
    image.bitmap = mask.data();
    for (int y = 0; y < r; ++y) {
        for (int x = 0; x < r; ++x) {
            double coverage = r + 0.5 - std::hypot(r - x - 0.5, r - y - 0.5);
            auto alpha = uint8_t(std::lround(255 * std::clamp(coverage, 0.0, 1.0)));
            for (int row : {y, image.h - y - 1}) {
                mask[size_t(row) * image.w + x] = alpha;
                mask[size_t(row) * image.w + image.w - x - 1] = alpha;
            }
        }
    }
}
} // namespace

extern "C" void nuvioSubtitleBackground(void *player, uint32_t argb, int radius) {
    std::lock_guard<std::mutex> guard(stateLock);
    // mpv uses AARRGGBB, libass uses RRGGBB followed by transparency.
    uint32_t color = (argb << 8) | (255 - (argb >> 24));
    if (!(argb >> 24)) {
        if (!backgrounds.erase(player)) return;
    } else {
        auto &bg = backgrounds[player];
        if (bg.color == color && bg.radius == radius) return;
        bg = {color, radius};
    }
    ++revision;
}

extern "C" void ass_set_frame_size(void *renderer, int width, int height) {
    static auto setSize = reinterpret_cast<decltype(&ass_set_frame_size)>(original("ass_set_frame_size"));
    if (!setSize) return;
    setSize(renderer, width, height);
    std::lock_guard<std::mutex> guard(stateLock);
    auto &frame = frames[renderer];
    frame.width = width;
    frame.height = height;
}

extern "C" Image *ass_render_frame(void *renderer, void *track, long long now, int *changed) {
    static auto render = reinterpret_cast<decltype(&ass_render_frame)>(original("ass_render_frame"));
    if (!render) return nullptr;
    int update = 0;
    auto head = render(renderer, track, now, &update);
    std::lock_guard<std::mutex> guard(stateLock);
    auto &frame = frames[renderer];
    if (changed) *changed = update;
    if (track && frame.height > 0 && (update || frame.revision != revision)) {
        bool boxed = false;
        for (auto p = head; p && !boxed; p = p->next) boxed = backgroundFor(*p);
        if (boxed) {
            measureFont(renderer, static_cast<ASS_Track *>(track), now, frame);
            head = render(renderer, track, now, nullptr);
            if (changed) *changed = 2;
        }
    }
    if (frame.revision != revision) {
        frame.revision = revision;
        if (changed) *changed = 2;
    }
    frame.images.clear();
    // Even when pixels are unchanged, libass may recycle the previous list.
    if (!head || backgrounds.empty() || frame.width <= 0 || frame.height <= 0) {
        frame.masks.clear();
        return head;
    }
    size_t boxes = 0;
    for (auto p = head; p; p = p->next) {
        frame.images.push_back(*p);
        const auto *bg = backgroundFor(*p);
        if (!bg) continue;
        int r = layoutBox(frame.images.back(), frame, bg->radius);
        if (boxes == frame.masks.size()) frame.masks.emplace_back();
        roundCorners(frame.images.back(), r, frame.masks[boxes++]);
    }
    if (!boxes) {
        frame.images.clear();
        return head;
    }
    for (size_t i = 1; i < frame.images.size(); ++i)
        frame.images[i - 1].next = &frame.images[i];
    return frame.images.data();
}

extern "C" void ass_renderer_done(void *renderer) {
    static auto done = reinterpret_cast<decltype(&ass_renderer_done)>(original("ass_renderer_done"));
    {
        std::lock_guard<std::mutex> guard(stateLock);
        frames.erase(renderer);
    }
    if (done) done(renderer);
}
