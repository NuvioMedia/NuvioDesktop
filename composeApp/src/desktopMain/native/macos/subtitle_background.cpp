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

namespace {
// Public ASS_Image layout of the bundled libass.9. The renderer and track
// remain opaque. Only the bitmap pointer and links in our own copies change.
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
    unsigned revision = 0;
};

std::mutex stateLock;
std::map<void *, Frame> frames;
std::map<void *, Background> backgrounds;
unsigned revision = 0;

void *original(const char *symbol) {
    static void *lib = dlopen("@loader_path/libass.9.dylib", RTLD_NOW | RTLD_LOCAL);
    return lib ? dlsym(lib, symbol) : nullptr;
}

int radiusFor(const Image &image) {
    if (!image.next || !image.bitmap || image.stride != image.w ||
        image.w < 3 || image.h < 3 || image.bitmap[0] != 255) return 0;
    for (const auto &entry : backgrounds) {
        if (entry.second.color != image.color) continue;
        size_t count = size_t(image.w) * image.h;
        if (memcmp(image.bitmap, image.bitmap + 1, count - 1) == 0)
            return std::min({entry.second.radius, image.w / 2, image.h / 2});
    }
    return 0;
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
    if (radius <= 0 || !(argb >> 24)) {
        if (!backgrounds.erase(player)) return;
    } else {
        auto &bg = backgrounds[player];
        if (bg.color == color && bg.radius == radius) return;
        bg = {color, radius};
    }
    ++revision;
}

extern "C" Image *ass_render_frame(void *renderer, void *track, long long now, int *changed) {
    static auto render = reinterpret_cast<decltype(&ass_render_frame)>(original("ass_render_frame"));
    if (!render) return nullptr;
    auto head = render(renderer, track, now, changed);
    std::lock_guard<std::mutex> guard(stateLock);
    auto &frame = frames[renderer];
    if (frame.revision != revision) {
        frame.revision = revision;
        if (changed) *changed = 2;
    }
    frame.images.clear();
    // Even when pixels are unchanged, libass may recycle the previous list.
    if (!head || backgrounds.empty()) {
        frame.masks.clear();
        return head;
    }
    size_t boxes = 0;
    for (auto p = head; p; p = p->next) {
        frame.images.push_back(*p);
        int r = radiusFor(*p);
        if (!r) continue;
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
