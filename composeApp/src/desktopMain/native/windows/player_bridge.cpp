#ifndef WIN32_LEAN_AND_MEAN
#define WIN32_LEAN_AND_MEAN
#endif
#include <windows.h>
#include <windowsx.h>
#include <d3d11.h>
#include <dwmapi.h>
#include <shlobj.h>
#include <wrl.h>
#include <WebView2.h>
#include <jni.h>

#include <algorithm>
#include <atomic>
#include <chrono>
#include <clocale>
#include <cmath>
#include <condition_variable>
#include <cctype>
#include <cstdint>
#include <cstdio>
#include <cwctype>
#include <deque>
#include <functional>
#include <memory>
#include <mutex>
#include <sstream>
#include <stdexcept>
#include <string>
#include <thread>
#include <unordered_map>
#include <vector>

using Microsoft::WRL::Callback;
using Microsoft::WRL::ComPtr;

extern "C" {
typedef struct mpv_handle mpv_handle;
typedef struct mpv_render_context mpv_render_context;

typedef enum mpv_render_param_type {
    MPV_RENDER_PARAM_INVALID = 0,
    MPV_RENDER_PARAM_API_TYPE = 1,
    MPV_RENDER_PARAM_SW_SIZE = 17,
    MPV_RENDER_PARAM_SW_FORMAT = 18,
    MPV_RENDER_PARAM_SW_STRIDE = 19,
    MPV_RENDER_PARAM_SW_POINTER = 20,
} mpv_render_param_type;

typedef struct mpv_render_param {
    mpv_render_param_type type;
    void *data;
} mpv_render_param;

typedef void (*mpv_render_update_fn)(void *cb_ctx);

typedef enum mpv_format {
    MPV_FORMAT_NONE = 0,
    MPV_FORMAT_STRING = 1,
    MPV_FORMAT_OSD_STRING = 2,
    MPV_FORMAT_FLAG = 3,
    MPV_FORMAT_INT64 = 4,
    MPV_FORMAT_DOUBLE = 5,
} mpv_format;

typedef enum mpv_event_id {
    MPV_EVENT_NONE = 0,
    MPV_EVENT_SHUTDOWN = 1,
    MPV_EVENT_LOG_MESSAGE = 2,
    MPV_EVENT_END_FILE = 7,
    MPV_EVENT_FILE_LOADED = 8,
    MPV_EVENT_VIDEO_RECONFIG = 17,
    MPV_EVENT_PLAYBACK_RESTART = 21,
} mpv_event_id;

typedef enum mpv_end_file_reason {
    MPV_END_FILE_REASON_ERROR = 4,
} mpv_end_file_reason;

typedef struct mpv_event_end_file {
    mpv_end_file_reason reason;
    int error;
} mpv_event_end_file;

typedef struct mpv_event_log_message {
    const char *prefix;
    const char *level;
    const char *text;
    int log_level;
} mpv_event_log_message;

typedef struct mpv_event {
    mpv_event_id event_id;
    int error;
    uint64_t reply_userdata;
    void *data;
} mpv_event;
}

namespace {

HMODULE gModule = nullptr;
constexpr UINT WM_NUVIO_TASK = WM_APP + 0x4E50;
constexpr UINT_PTR NUVIO_TIMER_ID = 0x4E50;
constexpr int MPV_LOG_LEVEL_ERROR = 20;
constexpr int MPV_LOG_LEVEL_WARN = 30;

// Caps on waiting for the player's own UI thread during teardown. Exceeding these means that
// thread is wedged; shutdown gives up rather than blocking the caller forever.
constexpr UINT kUiTaskTimeoutMs = 2000;
constexpr UINT kShutdownJoinTimeoutMs = 3000;
constexpr double kMaxVolumePercent = 200.0;
// Restarts of the controls page allowed for one player, so a WebView2 that cannot run is left alone.
constexpr int kMaxControlsRestarts = 3;

const wchar_t *kMessageWindowClass = L"NuvioPlayerBridgeMessageWindow";
const wchar_t *kContainerWindowClass = L"NuvioPlayerBridgeContainerWindow";
constexpr DWORD kDwmwaUseImmersiveDarkMode = 20;
constexpr DWORD kDwmwaUseImmersiveDarkModeLegacy = 19;
constexpr DWORD kDwmwaWindowCornerPreference = 33;
constexpr DWORD kDwmwaBorderColor = 34;
constexpr DWORD kDwmwaCaptionColor = 35;
constexpr DWORD kDwmwaTextColor = 36;
constexpr DWORD kDwmwcpRound = 2;

struct BorderlessFullscreenState {
    LONG_PTR style = 0;
    LONG_PTR exStyle = 0;
    WINDOWPLACEMENT placement = {};
};

std::mutex gBorderlessFullscreenMutex;
std::unordered_map<HWND, BorderlessFullscreenState> gBorderlessFullscreenStates;

// Remembered so the dark chrome can be restored after leaving borderless fullscreen:
// re-adding WS_CAPTION otherwise flashes a default white title bar.
struct DwmChromeColors {
    bool darkMode = false;
    COLORREF caption = 0;
    COLORREF border = 0;
    COLORREF text = 0;
};

std::mutex gDwmChromeMutex;
std::unordered_map<HWND, DwmChromeColors> gDwmChromeColors;

struct DisplaySleepInhibitRequest {
    std::mutex mutex;
    std::condition_variable condition;
    bool stop = false;
};

std::mutex gDisplaySleepInhibitMutex;
std::shared_ptr<DisplaySleepInhibitRequest> gDisplaySleepInhibitRequest;
std::thread *gDisplaySleepInhibitThread = nullptr;

void displaySleepInhibitThreadMain(std::shared_ptr<DisplaySleepInhibitRequest> request) {
    SetThreadExecutionState(ES_CONTINUOUS | ES_DISPLAY_REQUIRED | ES_SYSTEM_REQUIRED);

    std::unique_lock<std::mutex> lock(request->mutex);
    request->condition.wait(lock, [request] { return request->stop; });
    lock.unlock();

    SetThreadExecutionState(ES_CONTINUOUS);
}

bool setDisplaySleepInhibited(bool inhibited) {
    if (inhibited) {
        std::lock_guard<std::mutex> stateLock(gDisplaySleepInhibitMutex);
        if (gDisplaySleepInhibitThread != nullptr) return true;

        auto request = std::make_shared<DisplaySleepInhibitRequest>();
        try {
            gDisplaySleepInhibitThread = new std::thread(displaySleepInhibitThreadMain, request);
            gDisplaySleepInhibitRequest = request;
            return true;
        } catch (...) {
            gDisplaySleepInhibitRequest.reset();
            return false;
        }
    }

    std::shared_ptr<DisplaySleepInhibitRequest> request;
    std::thread *threadToJoin = nullptr;
    {
        std::lock_guard<std::mutex> stateLock(gDisplaySleepInhibitMutex);
        if (gDisplaySleepInhibitThread == nullptr) return true;

        request = gDisplaySleepInhibitRequest;
        threadToJoin = gDisplaySleepInhibitThread;
        gDisplaySleepInhibitThread = nullptr;
        gDisplaySleepInhibitRequest.reset();
    }

    if (request) {
        {
            std::lock_guard<std::mutex> requestLock(request->mutex);
            request->stop = true;
        }
        request->condition.notify_all();
    }
    if (threadToJoin != nullptr) {
        if (threadToJoin->joinable()) {
            threadToJoin->join();
        }
        delete threadToJoin;
    }
    return true;
}

std::wstring toWide(const std::string &value) {
    if (value.empty()) return std::wstring();
    int size = MultiByteToWideChar(CP_UTF8, 0, value.data(), (int)value.size(), nullptr, 0);
    if (size <= 0) return std::wstring();
    std::wstring result((size_t)size, L'\0');
    MultiByteToWideChar(CP_UTF8, 0, value.data(), (int)value.size(), result.data(), size);
    return result;
}

std::string toUtf8(const std::wstring &value) {
    if (value.empty()) return std::string();
    int size = WideCharToMultiByte(CP_UTF8, 0, value.data(), (int)value.size(), nullptr, 0, nullptr, nullptr);
    if (size <= 0) return std::string();
    std::string result((size_t)size, '\0');
    WideCharToMultiByte(CP_UTF8, 0, value.data(), (int)value.size(), result.data(), size, nullptr, nullptr);
    return result;
}

std::string jstringToUtf8(JNIEnv *env, jstring value) {
    if (!value) return std::string();
    jsize length = env->GetStringLength(value);
    const jchar *chars = env->GetStringChars(value, nullptr);
    if (!chars) return std::string();
    std::wstring wide(reinterpret_cast<const wchar_t *>(chars), (size_t)length);
    env->ReleaseStringChars(value, chars);
    return toUtf8(wide);
}

jstring newJavaStringUtf8(JNIEnv *env, const std::string &value) {
    std::wstring wide = toWide(value);
    return env->NewString(reinterpret_cast<const jchar *>(wide.data()), (jsize)wide.size());
}

std::vector<std::string> jstringArrayToVector(JNIEnv *env, jobjectArray values) {
    std::vector<std::string> result;
    if (!values) return result;
    jsize count = env->GetArrayLength(values);
    result.reserve((size_t)count);
    for (jsize index = 0; index < count; index++) {
        jstring item = (jstring)env->GetObjectArrayElement(values, index);
        std::string value = jstringToUtf8(env, item);
        if (!value.empty()) {
            result.push_back(value);
        }
        env->DeleteLocalRef(item);
    }
    return result;
}

void throwJavaError(JNIEnv *env, const std::string &message) {
    jclass exceptionClass = env->FindClass("java/lang/IllegalStateException");
    if (exceptionClass) {
        env->ThrowNew(exceptionClass, message.c_str());
    }
}

std::string trim(const std::string &value) {
    const char *spaces = " \t\r\n";
    size_t start = value.find_first_not_of(spaces);
    if (start == std::string::npos) return std::string();
    size_t end = value.find_last_not_of(spaces);
    return value.substr(start, end - start + 1);
}

std::string lowerCopy(std::string value) {
    std::transform(value.begin(), value.end(), value.begin(), [](unsigned char ch) {
        return (char)std::tolower(ch);
    });
    return value;
}

COLORREF rgbIntToColorRef(jint rgb) {
    BYTE red = (BYTE)((rgb >> 16) & 0xFF);
    BYTE green = (BYTE)((rgb >> 8) & 0xFF);
    BYTE blue = (BYTE)(rgb & 0xFF);
    return RGB(red, green, blue);
}

void setDwmWindowAttribute(HWND hwnd, DWORD attribute, const void *value, DWORD valueSize) {
    (void)DwmSetWindowAttribute(hwnd, attribute, value, valueSize);
}

bool getMonitorRect(HWND hwnd, bool workArea, RECT &rect) {
    HMONITOR monitor = MonitorFromWindow(hwnd, MONITOR_DEFAULTTONEAREST);
    if (!monitor) return false;

    MONITORINFO monitorInfo = {};
    monitorInfo.cbSize = sizeof(MONITORINFO);
    if (!GetMonitorInfoW(monitor, &monitorInfo)) return false;

    rect = workArea ? monitorInfo.rcWork : monitorInfo.rcMonitor;
    const LONG width = rect.right - rect.left;
    const LONG height = rect.bottom - rect.top;
    if (width <= 0 || height <= 0) return false;

    return true;
}

RECT resolveBorderlessFullscreenRect(HWND hwnd, int x, int y, int width, int height) {
    RECT rect = {};
    if (getMonitorRect(hwnd, false, rect)) return rect;

    rect.left = x;
    rect.top = y;
    rect.right = x + std::max(1, width);
    rect.bottom = y + std::max(1, height);
    return rect;
}

void applyDwmWindowChrome(HWND hwnd, bool darkMode, COLORREF captionColor, COLORREF borderColor, COLORREF textColor) {
    if (!hwnd || !IsWindow(hwnd)) return;

    BOOL enabled = darkMode ? TRUE : FALSE;
    HRESULT darkModeResult = DwmSetWindowAttribute(
        hwnd,
        kDwmwaUseImmersiveDarkMode,
        &enabled,
        sizeof(enabled)
    );
    if (FAILED(darkModeResult)) {
        setDwmWindowAttribute(hwnd, kDwmwaUseImmersiveDarkModeLegacy, &enabled, sizeof(enabled));
    }

    setDwmWindowAttribute(hwnd, kDwmwaCaptionColor, &captionColor, sizeof(captionColor));
    setDwmWindowAttribute(hwnd, kDwmwaBorderColor, &borderColor, sizeof(borderColor));
    setDwmWindowAttribute(hwnd, kDwmwaTextColor, &textColor, sizeof(textColor));

    {
        std::lock_guard<std::mutex> lock(gDwmChromeMutex);
        gDwmChromeColors[hwnd] = DwmChromeColors{darkMode, captionColor, borderColor, textColor};
    }
}

// Re-apply the previously stored dark chrome for a window (used after leaving fullscreen).
void reapplyDwmWindowChrome(HWND hwnd) {
    DwmChromeColors colors;
    {
        std::lock_guard<std::mutex> lock(gDwmChromeMutex);
        auto it = gDwmChromeColors.find(hwnd);
        if (it == gDwmChromeColors.end()) return;
        colors = it->second;
    }
    applyDwmWindowChrome(hwnd, colors.darkMode, colors.caption, colors.border, colors.text);
}

void setBorderlessFullscreen(HWND hwnd, bool fullscreen, int x, int y, int width, int height) {
    if (!hwnd || !IsWindow(hwnd)) return;

    if (fullscreen) {
        {
            std::lock_guard<std::mutex> lock(gBorderlessFullscreenMutex);
            if (gBorderlessFullscreenStates.find(hwnd) == gBorderlessFullscreenStates.end()) {
                BorderlessFullscreenState state;
                state.style = GetWindowLongPtrW(hwnd, GWL_STYLE);
                state.exStyle = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
                state.placement.length = sizeof(WINDOWPLACEMENT);
                GetWindowPlacement(hwnd, &state.placement);
                gBorderlessFullscreenStates.emplace(hwnd, state);
            }
        }

        RECT fullscreenRect = resolveBorderlessFullscreenRect(hwnd, x, y, width, height);
        if (IsIconic(hwnd) || IsZoomed(hwnd)) {
            ShowWindow(hwnd, SW_RESTORE);
        }

        // Every step below (frame change, then the inset nudge) would otherwise repaint the window
        // while Compose is still laid out at the old framed size, and those intermediate frames are
        // what shows as a flash on the way into fullscreen. Suppress painting for the whole
        // transition and draw exactly once at the end.
        SendMessageW(hwnd, WM_SETREDRAW, FALSE, 0);

        LONG_PTR style = GetWindowLongPtrW(hwnd, GWL_STYLE);
        LONG_PTR exStyle = GetWindowLongPtrW(hwnd, GWL_EXSTYLE);
        style &= ~(LONG_PTR)(WS_CAPTION | WS_THICKFRAME);
        exStyle &= ~(LONG_PTR)(WS_EX_DLGMODALFRAME | WS_EX_WINDOWEDGE | WS_EX_CLIENTEDGE | WS_EX_STATICEDGE);
        SetWindowLongPtrW(hwnd, GWL_STYLE, style);
        SetWindowLongPtrW(hwnd, GWL_EXSTYLE, exStyle);

        SetWindowPos(
            hwnd,
            HWND_TOP,
            fullscreenRect.left,
            fullscreenRect.top,
            fullscreenRect.right - fullscreenRect.left,
            fullscreenRect.bottom - fullscreenRect.top,
            SWP_FRAMECHANGED | SWP_NOOWNERZORDER | SWP_NOACTIVATE | SWP_NOREDRAW
        );

        // Removing the caption/frame changes the client insets but NOT the outer window rect when
        // the window was previously maximized (both are the full monitor). AWT only recomputes a
        // top-level window's insets on an actual size change, so without one it keeps laying Compose
        // out at the old, inset (framed) client size, leaving an unpainted strip on the right and
        // bottom (the "white border"). Nudge the size by 1px to force AWT to recompute insets to
        // zero and re-lay-out its children to fill the borderless client.
        const int fsWidth = fullscreenRect.right - fullscreenRect.left;
        const int fsHeight = fullscreenRect.bottom - fullscreenRect.top;
        SetWindowPos(hwnd, nullptr, 0, 0, fsWidth, fsHeight - 1,
            SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOOWNERZORDER | SWP_FRAMECHANGED | SWP_NOREDRAW);
        SetWindowPos(hwnd, nullptr, 0, 0, fsWidth, fsHeight,
            SWP_NOMOVE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOOWNERZORDER | SWP_FRAMECHANGED | SWP_NOREDRAW);

        SendMessageW(hwnd, WM_SETREDRAW, TRUE, 0);
        reapplyDwmWindowChrome(hwnd);
        RedrawWindow(hwnd, nullptr, nullptr, RDW_FRAME | RDW_INVALIDATE | RDW_ERASE | RDW_UPDATENOW | RDW_ALLCHILDREN);
        return;
    }

    BorderlessFullscreenState state;
    bool hasState = false;
    {
        std::lock_guard<std::mutex> lock(gBorderlessFullscreenMutex);
        auto iterator = gBorderlessFullscreenStates.find(hwnd);
        if (iterator != gBorderlessFullscreenStates.end()) {
            state = iterator->second;
            gBorderlessFullscreenStates.erase(iterator);
            hasState = true;
        }
    }
    if (!hasState) return;

    SetWindowLongPtrW(hwnd, GWL_STYLE, state.style);
    SetWindowLongPtrW(hwnd, GWL_EXSTYLE, state.exStyle);
    SetWindowPos(
        hwnd,
        nullptr,
        0,
        0,
        0,
        0,
        SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOOWNERZORDER | SWP_NOACTIVATE
    );

    // Re-adding the caption re-exposes a default (white) title bar; restore the dark chrome and
    // force a non-client redraw before the placement change so it never flashes through.
    reapplyDwmWindowChrome(hwnd);
    RedrawWindow(hwnd, nullptr, nullptr, RDW_FRAME | RDW_INVALIDATE | RDW_UPDATENOW);

    state.placement.length = sizeof(WINDOWPLACEMENT);
    const bool restoreMaximized = state.placement.showCmd == SW_SHOWMAXIMIZED;
    if (restoreMaximized) {
        WINDOWPLACEMENT normalPlacement = state.placement;
        normalPlacement.showCmd = SW_SHOWNORMAL;
        SetWindowPlacement(hwnd, &normalPlacement);
        ShowWindow(hwnd, SW_MAXIMIZE);
        return;
    }

    SetWindowPlacement(hwnd, &state.placement);
}

bool containsCaseInsensitive(const std::string &haystack, const std::string &needle) {
    return lowerCopy(haystack).find(lowerCopy(needle)) != std::string::npos;
}

std::string jsonEscape(const std::string &value) {
    std::string result;
    result.reserve(value.size() + 8);
    for (unsigned char ch : value) {
        switch (ch) {
            case '\\': result += "\\\\"; break;
            case '"': result += "\\\""; break;
            case '\b': result += "\\b"; break;
            case '\f': result += "\\f"; break;
            case '\n': result += "\\n"; break;
            case '\r': result += "\\r"; break;
            case '\t': result += "\\t"; break;
            default:
                if (ch < 0x20) {
                    char buffer[8];
                    std::snprintf(buffer, sizeof(buffer), "\\u%04x", ch);
                    result += buffer;
                } else {
                    result.push_back((char)ch);
                }
        }
    }
    return result;
}

std::wstring javaScriptStringLiteral(const std::string &value) {
    std::string escaped;
    escaped.reserve(value.size() + 8);
    escaped.push_back('"');
    escaped += jsonEscape(value);
    escaped.push_back('"');
    return toWide(escaped);
}

std::wstring moduleDirectory() {
    wchar_t buffer[MAX_PATH] = {};
    DWORD length = GetModuleFileNameW(gModule, buffer, MAX_PATH);
    if (length == 0 || length >= MAX_PATH) return std::wstring();
    std::wstring path(buffer, buffer + length);
    size_t separator = path.find_last_of(L"\\/");
    if (separator == std::wstring::npos) return std::wstring();
    return path.substr(0, separator);
}

std::string hresultMessage(const char *operation, HRESULT hr) {
    std::ostringstream builder;
    builder << operation << " failed: 0x" << std::hex << (unsigned long)hr;
    return builder.str();
}

std::wstring localAppDataDirectory(const wchar_t *name) {
    PWSTR localAppData = nullptr;
    HRESULT result = SHGetKnownFolderPath(FOLDERID_LocalAppData, KF_FLAG_CREATE, nullptr, &localAppData);
    if (FAILED(result) || !localAppData) {
        if (localAppData) CoTaskMemFree(localAppData);
        throw std::runtime_error(hresultMessage("SHGetKnownFolderPath", result));
    }
    std::wstring directory(localAppData);
    CoTaskMemFree(localAppData);
    directory += L"\\Nuvio\\";
    directory += name;
    int createResult = SHCreateDirectoryExW(nullptr, directory.c_str(), nullptr);
    if (createResult != ERROR_SUCCESS && createResult != ERROR_ALREADY_EXISTS && createResult != ERROR_FILE_EXISTS) {
        throw std::runtime_error("Failed to create Nuvio local data directory");
    }
    return directory;
}

std::wstring webViewUserDataDirectory() {
    return localAppDataDirectory(L"WebView2");
}

std::string mpvShaderCacheDirectory() {
    try {
        return toUtf8(localAppDataDirectory(L"Cache\\mpv-shaders"));
    } catch (...) {
        return std::string();
    }
}

bool unifiedMemoryGpu() {
    static const bool unified = []() {
        ComPtr<ID3D11Device> device;
        if (FAILED(D3D11CreateDevice(nullptr, D3D_DRIVER_TYPE_HARDWARE, nullptr, 0, nullptr, 0, D3D11_SDK_VERSION, &device, nullptr, nullptr))) {
            return false;
        }
        D3D11_FEATURE_DATA_D3D11_OPTIONS2 options = {};
        return SUCCEEDED(device->CheckFeatureSupport(D3D11_FEATURE_D3D11_OPTIONS2, &options, sizeof(options))) &&
            options.UnifiedMemoryArchitecture;
    }();
    return unified;
}

struct MpvApi {
    using mpv_create_fn = mpv_handle *(*)();
    using mpv_initialize_fn = int (*)(mpv_handle *);
    using mpv_terminate_destroy_fn = void (*)(mpv_handle *);
    using mpv_set_option_fn = int (*)(mpv_handle *, const char *, mpv_format, void *);
    using mpv_set_option_string_fn = int (*)(mpv_handle *, const char *, const char *);
    using mpv_set_property_fn = int (*)(mpv_handle *, const char *, mpv_format, void *);
    using mpv_set_property_string_fn = int (*)(mpv_handle *, const char *, const char *);
    using mpv_get_property_fn = int (*)(mpv_handle *, const char *, mpv_format, void *);
    using mpv_command_fn = int (*)(mpv_handle *, const char **);
    using mpv_error_string_fn = const char *(*)(int);
    using mpv_free_fn = void (*)(void *);
    using mpv_wait_event_fn = mpv_event *(*)(mpv_handle *, double);
    using mpv_wakeup_fn = void (*)(mpv_handle *);
    using mpv_request_log_messages_fn = int (*)(mpv_handle *, const char *);
    using mpv_render_context_create_fn = int (*)(mpv_render_context **, mpv_handle *, mpv_render_param *);
    using mpv_render_context_set_update_callback_fn = void (*)(mpv_render_context *, mpv_render_update_fn, void *);
    using mpv_render_context_update_fn = uint64_t (*)(mpv_render_context *);
    using mpv_render_context_render_fn = int (*)(mpv_render_context *, mpv_render_param *);
    using mpv_render_context_free_fn = void (*)(mpv_render_context *);

    HMODULE library = nullptr;
    std::once_flag loadOnce;
    std::string loadFailure;

    mpv_create_fn create = nullptr;
    mpv_initialize_fn initialize = nullptr;
    mpv_terminate_destroy_fn terminateDestroy = nullptr;
    mpv_set_option_fn setOption = nullptr;
    mpv_set_option_string_fn setOptionString = nullptr;
    mpv_set_property_fn setProperty = nullptr;
    mpv_set_property_string_fn setPropertyString = nullptr;
    mpv_get_property_fn getProperty = nullptr;
    mpv_command_fn command = nullptr;
    mpv_error_string_fn errorString = nullptr;
    mpv_free_fn freeValue = nullptr;
    mpv_wait_event_fn waitEvent = nullptr;
    mpv_wakeup_fn wakeup = nullptr;
    mpv_request_log_messages_fn requestLogMessages = nullptr;
    mpv_render_context_create_fn renderContextCreate = nullptr;
    mpv_render_context_set_update_callback_fn renderContextSetUpdateCallback = nullptr;
    mpv_render_context_update_fn renderContextUpdate = nullptr;
    mpv_render_context_render_fn renderContextRender = nullptr;
    mpv_render_context_free_fn renderContextFree = nullptr;

    void ensureLoaded() {
        std::call_once(loadOnce, [this]() { load(); });
        if (!library) {
            throw std::runtime_error(loadFailure.empty() ? "Unable to load libmpv-2.dll." : loadFailure);
        }
    }

    std::string errorText(int error) {
        if (!errorString) return "unknown";
        const char *text = errorString(error);
        return text ? text : "unknown";
    }

    void load() {
        std::vector<std::wstring> candidates;

        wchar_t envPath[32768] = {};
        DWORD envCapacity = (DWORD)(sizeof(envPath) / sizeof(envPath[0]));
        DWORD envLength = GetEnvironmentVariableW(L"NUVIO_LIBMPV_PATH", envPath, envCapacity);
        if (envLength > 0 && envLength < envCapacity) {
            candidates.emplace_back(envPath, envPath + envLength);
        }

        std::wstring moduleDir = moduleDirectory();
        if (!moduleDir.empty()) {
            candidates.push_back(moduleDir + L"\\libmpv-2.dll");
        }
        candidates.push_back(L"libmpv-2.dll");
        candidates.push_back(L"C:\\Program Files (x86)\\Nuvio\\app\\native\\libmpv-2.dll");
        candidates.push_back(L"C:\\msys64\\ucrt64\\bin\\libmpv-2.dll");

        for (const std::wstring &candidate : candidates) {
            if (candidate.find(L'\\') != std::wstring::npos || candidate.find(L'/') != std::wstring::npos) {
                library = LoadLibraryExW(candidate.c_str(), nullptr, LOAD_WITH_ALTERED_SEARCH_PATH);
            } else {
                library = LoadLibraryW(candidate.c_str());
            }
            if (library) break;
        }

        if (!library) {
            loadFailure = "Unable to load libmpv-2.dll. Bundle it under native/windows or set NUVIO_LIBMPV_PATH.";
            return;
        }

        create = loadSymbol<mpv_create_fn>("mpv_create");
        initialize = loadSymbol<mpv_initialize_fn>("mpv_initialize");
        terminateDestroy = loadSymbol<mpv_terminate_destroy_fn>("mpv_terminate_destroy");
        setOption = loadSymbol<mpv_set_option_fn>("mpv_set_option");
        setOptionString = loadSymbol<mpv_set_option_string_fn>("mpv_set_option_string");
        setProperty = loadSymbol<mpv_set_property_fn>("mpv_set_property");
        setPropertyString = loadSymbol<mpv_set_property_string_fn>("mpv_set_property_string");
        getProperty = loadSymbol<mpv_get_property_fn>("mpv_get_property");
        command = loadSymbol<mpv_command_fn>("mpv_command");
        errorString = loadSymbol<mpv_error_string_fn>("mpv_error_string");
        freeValue = loadSymbol<mpv_free_fn>("mpv_free");
        waitEvent = loadSymbol<mpv_wait_event_fn>("mpv_wait_event");
        wakeup = loadSymbol<mpv_wakeup_fn>("mpv_wakeup");
        requestLogMessages = loadSymbol<mpv_request_log_messages_fn>("mpv_request_log_messages");
        renderContextCreate = loadSymbol<mpv_render_context_create_fn>("mpv_render_context_create");
        renderContextSetUpdateCallback = loadSymbol<mpv_render_context_set_update_callback_fn>("mpv_render_context_set_update_callback");
        renderContextUpdate = loadSymbol<mpv_render_context_update_fn>("mpv_render_context_update");
        renderContextRender = loadSymbol<mpv_render_context_render_fn>("mpv_render_context_render");
        renderContextFree = loadSymbol<mpv_render_context_free_fn>("mpv_render_context_free");
    }

    template <typename T>
    T loadSymbol(const char *name) {
        FARPROC symbol = GetProcAddress(library, name);
        if (!symbol) {
            loadFailure = std::string("libmpv-2.dll is missing export ") + name + ".";
            FreeLibrary(library);
            library = nullptr;
            throw std::runtime_error(loadFailure);
        }
        return reinterpret_cast<T>(symbol);
    }
};

MpvApi &mpvApi() {
    static MpvApi api;
    api.ensureLoaded();
    return api;
}

// ---- Seek-bar preview thumbnailer ---------------------------------------
// A separate headless libmpv instance renders one frame at a requested
// timestamp through the software render API. The main playback player is never
// seeked or paused for previews.

struct SeekThumbnailer {
    mpv_handle *mpv = nullptr;
    mpv_render_context *renderContext = nullptr;
    std::atomic<int> frameSequence{0};
    std::vector<unsigned char> pixels;
    bool loaded = false;
};

void seekThumbnailerUpdateCallback(void *context) {
    static_cast<SeekThumbnailer *>(context)->frameSequence.fetch_add(1, std::memory_order_relaxed);
}

double seekThumbnailerNowMs() {
    return std::chrono::duration<double, std::milli>(
        std::chrono::steady_clock::now().time_since_epoch()
    ).count();
}

void seekThumbnailerDispose(SeekThumbnailer *thumbnailer) {
    if (!thumbnailer) return;
    MpvApi &api = mpvApi();
    if (thumbnailer->renderContext) {
        api.renderContextFree(thumbnailer->renderContext);
        thumbnailer->renderContext = nullptr;
    }
    if (thumbnailer->mpv) {
        api.terminateDestroy(thumbnailer->mpv);
        thumbnailer->mpv = nullptr;
    }
    delete thumbnailer;
}

SeekThumbnailer *seekThumbnailerCreate(
    const std::string &sourceUrl,
    const std::vector<std::string> &headerLines,
    const std::string &lavfOptions
) {
    setlocale(LC_NUMERIC, "C");
    MpvApi &api = mpvApi();
    auto *thumbnailer = new SeekThumbnailer();
    thumbnailer->mpv = api.create();
    if (!thumbnailer->mpv) {
        delete thumbnailer;
        return nullptr;
    }
    mpv_handle *mpv = thumbnailer->mpv;
    api.setOptionString(mpv, "config", "no");
    api.setOptionString(mpv, "osc", "no");
    api.setOptionString(mpv, "load-scripts", "no");
    api.setOptionString(mpv, "input-default-bindings", "no");
    api.setOptionString(mpv, "input-vo-keyboard", "no");
    api.setOptionString(mpv, "terminal", "no");
    api.setOptionString(mpv, "msg-level", "all=no");
    api.setOptionString(mpv, "vo", "libmpv");
    api.setOptionString(mpv, "ao", "null");
    api.setOptionString(mpv, "audio", "no");
    api.setOptionString(mpv, "sub", "no");
    api.setOptionString(mpv, "osd-level", "0");
    api.setOptionString(mpv, "pause", "yes");
    api.setOptionString(mpv, "keep-open", "always");
    api.setOptionString(mpv, "hr-seek", "yes");
    api.setOptionString(mpv, "idle", "yes");
    api.setOptionString(mpv, "hwdec", "no");
    api.setOptionString(mpv, "vd-lavc-threads", "2");
    api.setOptionString(mpv, "vd-lavc-skiploopfilter", "all");
    api.setOptionString(mpv, "vd-lavc-software-fallback", "yes");
    api.setOptionString(mpv, "demuxer-readahead-secs", "0");
    api.setOptionString(mpv, "demuxer-max-bytes", "8MiB");
    api.setOptionString(mpv, "demuxer-max-back-bytes", "4MiB");
    api.setOptionString(mpv, "autocreate-playlist", "no");
    api.setOptionString(mpv, "autoload-files", "no");
    api.setOptionString(mpv, "ytdl", "no");
    api.setOptionString(mpv, "video-timing-offset", "0");
    api.setOptionString(
        mpv,
        "stream-lavf-o",
        "reconnect=1,reconnect_on_network_error=1,reconnect_on_http_error=%23%408,429,500,502,503,504,reconnect_delay_max=15"
    );
    if (!headerLines.empty()) {
        std::string headers;
        for (size_t index = 0; index < headerLines.size(); index++) {
            if (index > 0) headers.push_back(',');
            for (char c : headerLines[index]) {
                if (c == '\\' || c == ',') headers.push_back('\\');
                headers.push_back(c);
            }
        }
        api.setOptionString(mpv, "http-header-fields", headers.c_str());
    }
    if (!lavfOptions.empty()) {
        api.setOptionString(mpv, "demuxer-lavf-o", lavfOptions.c_str());
    }
    if (api.initialize(mpv) < 0) {
        api.terminateDestroy(mpv);
        delete thumbnailer;
        return nullptr;
    }
    char apiType[] = "sw";
    mpv_render_param createParams[] = {
        {MPV_RENDER_PARAM_API_TYPE, apiType},
        {MPV_RENDER_PARAM_INVALID, nullptr},
    };
    if (api.renderContextCreate(&thumbnailer->renderContext, mpv, createParams) < 0) {
        api.terminateDestroy(mpv);
        delete thumbnailer;
        return nullptr;
    }
    api.renderContextSetUpdateCallback(
        thumbnailer->renderContext,
        seekThumbnailerUpdateCallback,
        thumbnailer
    );
    const char *loadCommand[] = {"loadfile", sourceUrl.c_str(), "replace", nullptr};
    if (api.command(mpv, loadCommand) < 0) {
        seekThumbnailerDispose(thumbnailer);
        return nullptr;
    }
    return thumbnailer;
}

bool seekThumbnailerGrab(
    SeekThumbnailer *thumbnailer,
    long long positionMs,
    int width,
    int height,
    bool exact
) {
    if (!thumbnailer || !thumbnailer->mpv || !thumbnailer->renderContext) return false;
    if (width <= 0 || height <= 0 || width > 1024 || height > 1024) return false;
    MpvApi &api = mpvApi();
    mpv_handle *mpv = thumbnailer->mpv;
    if (!thumbnailer->loaded) {
        double deadline = seekThumbnailerNowMs() + 15000.0;
        while (seekThumbnailerNowMs() < deadline) {
            mpv_event *event = api.waitEvent(mpv, 0.02);
            if (event->event_id == MPV_EVENT_FILE_LOADED) {
                thumbnailer->loaded = true;
                break;
            }
            if (event->event_id == MPV_EVENT_END_FILE || event->event_id == MPV_EVENT_SHUTDOWN) {
                return false;
            }
        }
        if (!thumbnailer->loaded) return false;
    }
    // Drop any events queued since the previous grab so an old restart cannot be mistaken for this seek's.
    while (true) {
        mpv_event *event = api.waitEvent(mpv, 0.0);
        if (event->event_id == MPV_EVENT_NONE) break;
    }
    char position[32];
    double seconds = positionMs > 0 ? (double)positionMs / 1000.0 : 0.0;
    std::snprintf(position, sizeof(position), "%.3f", seconds);
    // Fast hovers seek to the nearest keyframe (much quicker on remote/P2P streams); once the
    // pointer rests, the worker asks for an exact seek to refine the frame.
    const char *seekCommand[] = {"seek", position, exact ? "absolute+exact" : "absolute+keyframes", nullptr};
    if (api.command(mpv, seekCommand) < 0) return false;

    bool restartSeen = false;
    int sequenceAtRestart = 0;
    bool rendered = false;
    double deadline = seekThumbnailerNowMs() + 10000.0;
    double restartFallbackAt = 0.0;
    while (seekThumbnailerNowMs() < deadline) {
        mpv_event *event = api.waitEvent(mpv, 0.005);
        if (event->event_id == MPV_EVENT_END_FILE || event->event_id == MPV_EVENT_SHUTDOWN) {
            return false;
        }
        if (event->event_id == MPV_EVENT_PLAYBACK_RESTART && !restartSeen) {
            restartSeen = true;
            sequenceAtRestart = thumbnailer->frameSequence.load(std::memory_order_relaxed);
            restartFallbackAt = seekThumbnailerNowMs() + 150.0;
        }
        if (!restartSeen) continue;
        bool frameCallbackSeen = thumbnailer->frameSequence.load(std::memory_order_relaxed) > sequenceAtRestart;
        bool renderFrame = false;
        if (frameCallbackSeen) {
            uint64_t flags = api.renderContextUpdate(thumbnailer->renderContext);
            renderFrame = (flags & 1) != 0;
        } else if (seekThumbnailerNowMs() >= restartFallbackAt) {
            // Some seeks complete with the target frame already queued and no further update
            // callback; render the current frame once the short callback grace period expires.
            api.renderContextUpdate(thumbnailer->renderContext);
            renderFrame = true;
        }
        if (!renderFrame) continue;
        size_t needed = (size_t)width * (size_t)height * 4;
        if (thumbnailer->pixels.size() != needed) {
            thumbnailer->pixels.assign(needed, 0);
        }
        size_t stride = (size_t)width * 4;
        int renderSize[2] = {width, height};
        char format[] = "bgra";
        mpv_render_param renderParams[] = {
            {MPV_RENDER_PARAM_SW_SIZE, renderSize},
            {MPV_RENDER_PARAM_SW_FORMAT, format},
            {MPV_RENDER_PARAM_SW_STRIDE, &stride},
            {MPV_RENDER_PARAM_SW_POINTER, thumbnailer->pixels.data()},
            {MPV_RENDER_PARAM_INVALID, nullptr},
        };
        if (api.renderContextRender(thumbnailer->renderContext, renderParams) < 0) {
            return false;
        }
        rendered = true;
        break;
    }
    return rendered;
}

class WindowsMpvWebPlayer;
LRESULT CALLBACK messageWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam);
LRESULT CALLBACK containerWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam);

void registerWindowClasses() {
    static std::once_flag once;
    std::call_once(once, []() {
        WNDCLASSEXW messageClass = {};
        messageClass.cbSize = sizeof(messageClass);
        messageClass.lpfnWndProc = messageWindowProc;
        messageClass.hInstance = gModule;
        messageClass.lpszClassName = kMessageWindowClass;
        RegisterClassExW(&messageClass);

        WNDCLASSEXW containerClass = {};
        containerClass.cbSize = sizeof(containerClass);
        containerClass.style = CS_DBLCLKS;
        containerClass.lpfnWndProc = containerWindowProc;
        containerClass.hInstance = gModule;
        containerClass.hbrBackground = (HBRUSH)GetStockObject(BLACK_BRUSH);
        containerClass.lpszClassName = kContainerWindowClass;
        RegisterClassExW(&containerClass);
    });
}

std::mutex gWebView2WarmupMutex;
std::condition_variable gWebView2WarmupCv;
std::thread gWebView2WarmupThread;
DWORD gWebView2WarmupThreadId = 0;
bool gWebView2WarmupStarted = false;
bool gWebView2WarmupReady = false;
bool gWebView2WarmupSucceeded = false;

void notifyWebView2WarmupReady(bool succeeded) {
    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        if (!gWebView2WarmupReady) {
            gWebView2WarmupReady = true;
            gWebView2WarmupSucceeded = succeeded;
        }
    }
    gWebView2WarmupCv.notify_all();
}

void runWebView2WarmupThread(std::string controlsUrl) {
    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        gWebView2WarmupThreadId = GetCurrentThreadId();
    }
    gWebView2WarmupCv.notify_all();

    MSG queueProbe = {};
    PeekMessageW(&queueProbe, nullptr, WM_USER, WM_USER, PM_NOREMOVE);

    bool didOleInitialize = false;
    ComPtr<ICoreWebView2Environment> environment;
    ComPtr<ICoreWebView2Controller> controller;
    ComPtr<ICoreWebView2> webView;
    EventRegistrationToken messageToken = {};
    EventRegistrationToken navigationToken = {};

    HRESULT oleResult = OleInitialize(nullptr);
    didOleInitialize = SUCCEEDED(oleResult);
    if (FAILED(oleResult)) {
        notifyWebView2WarmupReady(false);
        return;
    }

    std::wstring userDataDir = webViewUserDataDirectory();
    HRESULT envCallResult = CreateCoreWebView2EnvironmentWithOptions(
        nullptr,
        userDataDir.c_str(),
        nullptr,
        Callback<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler>(
            [&](HRESULT envResult, ICoreWebView2Environment *createdEnvironment) -> HRESULT {
                if (FAILED(envResult) || !createdEnvironment) {
                    notifyWebView2WarmupReady(false);
                    PostQuitMessage(0);
                    return S_OK;
                }

                environment = createdEnvironment;
                HRESULT controllerCallResult = createdEnvironment->CreateCoreWebView2Controller(
                    HWND_MESSAGE,
                    Callback<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler>(
                        [&](HRESULT controllerResult, ICoreWebView2Controller *createdController) -> HRESULT {
                            if (FAILED(controllerResult) || !createdController) {
                                notifyWebView2WarmupReady(false);
                                PostQuitMessage(0);
                                return S_OK;
                            }

                            controller = createdController;
                            controller->put_IsVisible(FALSE);
                            createdController->get_CoreWebView2(&webView);
                            if (!webView) {
                                notifyWebView2WarmupReady(false);
                                PostQuitMessage(0);
                                return S_OK;
                            }

                            webView->add_WebMessageReceived(
                                Callback<ICoreWebView2WebMessageReceivedEventHandler>(
                                    [&](ICoreWebView2 *, ICoreWebView2WebMessageReceivedEventArgs *args) -> HRESULT {
                                        if (!args) return S_OK;
                                        PWSTR messageJson = nullptr;
                                        if (SUCCEEDED(args->get_WebMessageAsJson(&messageJson)) && messageJson) {
                                            std::wstring message(messageJson);
                                            CoTaskMemFree(messageJson);
                                            if (message.find(L"controlsReady") != std::wstring::npos) {
                                                notifyWebView2WarmupReady(true);
                                            }
                                        }
                                        return S_OK;
                                    }
                                ).Get(),
                                &messageToken
                            );

                            webView->add_NavigationCompleted(
                                Callback<ICoreWebView2NavigationCompletedEventHandler>(
                                    [&](ICoreWebView2 *, ICoreWebView2NavigationCompletedEventArgs *args) -> HRESULT {
                                        BOOL navigationSucceeded = FALSE;
                                        if (args) {
                                            args->get_IsSuccess(&navigationSucceeded);
                                        }
                                        notifyWebView2WarmupReady(navigationSucceeded == TRUE);
                                        return S_OK;
                                    }
                                ).Get(),
                                &navigationToken
                            );

                            std::wstring url = toWide(controlsUrl);
                            HRESULT navigateResult = webView->Navigate(url.c_str());
                            if (FAILED(navigateResult)) {
                                notifyWebView2WarmupReady(false);
                                PostQuitMessage(0);
                            }
                            return S_OK;
                        }
                    ).Get()
                );
                if (FAILED(controllerCallResult)) {
                    notifyWebView2WarmupReady(false);
                    PostQuitMessage(0);
                }
                return S_OK;
            }
        ).Get()
    );
    if (FAILED(envCallResult)) {
        notifyWebView2WarmupReady(false);
    } else {
        MSG msg = {};
        while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    if (webView && messageToken.value != 0) {
        webView->remove_WebMessageReceived(messageToken);
    }
    if (webView && navigationToken.value != 0) {
        webView->remove_NavigationCompleted(navigationToken);
    }
    if (controller) {
        controller->Close();
        controller.Reset();
    }
    webView.Reset();
    environment.Reset();
    if (didOleInitialize) {
        OleUninitialize();
    }
}

bool startWebView2Warmup(const std::string &controlsUrl) {
    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        if (!gWebView2WarmupStarted) {
            gWebView2WarmupStarted = true;
            gWebView2WarmupReady = false;
            gWebView2WarmupSucceeded = false;
            gWebView2WarmupThread = std::thread(runWebView2WarmupThread, controlsUrl);
        }
    }

    std::unique_lock<std::mutex> waitLock(gWebView2WarmupMutex);
    bool completed = gWebView2WarmupCv.wait_for(
        waitLock,
        std::chrono::seconds(5),
        []() { return gWebView2WarmupReady; }
    );
    if (!completed) return false;
    return gWebView2WarmupSucceeded;
}

void stopWebView2Warmup() {
    std::thread threadToJoin;
    DWORD threadId = 0;
    {
        std::unique_lock<std::mutex> lock(gWebView2WarmupMutex);
        if (!gWebView2WarmupStarted) return;
        gWebView2WarmupCv.wait_for(
            lock,
            std::chrono::seconds(1),
            []() { return gWebView2WarmupThreadId != 0; }
        );
        threadId = gWebView2WarmupThreadId;
    }

    if (threadId != 0) {
        PostThreadMessageW(threadId, WM_QUIT, 0, 0);
    }

    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        if (gWebView2WarmupThread.joinable()) {
            threadToJoin = std::move(gWebView2WarmupThread);
        }
    }
    if (threadToJoin.joinable()) {
        threadToJoin.join();
    }

    {
        std::lock_guard<std::mutex> lock(gWebView2WarmupMutex);
        gWebView2WarmupStarted = false;
        gWebView2WarmupReady = false;
        gWebView2WarmupSucceeded = false;
        gWebView2WarmupThreadId = 0;
    }
}

class WindowsMpvWebPlayer : public std::enable_shared_from_this<WindowsMpvWebPlayer> {
    bool audioErrorSeen = false;
    struct InitializationState {
        std::mutex mutex;
        std::condition_variable cv;
        bool complete = false;
        std::string failure;
    };

public:
    // ClearKey keys for FFmpeg's DASH/MP4/HLS demuxers (see clearKeyLavfOptions), set before
    // initialize() starts the UI thread that reads it. Never logged.
    std::string lavfOptions;
    float initialProgressFraction = 0.0f;

    void initialize(
        HWND host,
        const std::string &sourceUrl,
        const std::vector<std::string> &headerLines,
        bool playWhenReady,
        long long initialPositionMs,
        const std::string &controlsUrl,
        JavaVM *vm,
        int decoderPriority,
        bool nvidiaRtxSuperResolutionEnabled,
        bool nvidiaRtxHdrEnabled,
        jobject sink,
        jmethodID method,
        jmethodID logMethodId
    ) {
        if (!host || !IsWindow(host)) {
            throw std::runtime_error("Unable to resolve the AWT host HWND for native playback.");
        }

        javaVm = vm;
        eventSink = sink;
        eventMethod = method;
        logMethod = logMethodId;
        hostHwnd = host;

        auto initState = std::make_shared<InitializationState>();
        auto self = shared_from_this();
        uiThread = std::thread(
            [self, sourceUrl, headerLines, playWhenReady, initialPositionMs, controlsUrl, decoderPriority, nvidiaRtxSuperResolutionEnabled, nvidiaRtxHdrEnabled, initState]() {
                self->runNativeUiThread(sourceUrl, headerLines, playWhenReady, initialPositionMs, controlsUrl, decoderPriority, nvidiaRtxSuperResolutionEnabled, nvidiaRtxHdrEnabled, initState);
            }
        );

        std::unique_lock<std::mutex> lock(initState->mutex);
        initState->cv.wait(lock, [&]() { return initState->complete; });
        if (!initState->failure.empty()) {
            lock.unlock();
            if (uiThread.joinable()) {
                uiThread.join();
            }
            throw std::runtime_error(initState->failure);
        }
    }

    // Waits a bounded time for a thread to finish, then gives up and detaches it. Shutdown must
    // always complete: a thread that never returns must not strand the player's windows alive.
    static void joinOrDetach(std::thread &thread) {
        if (!thread.joinable()) return;
        auto finished = std::make_shared<std::atomic_bool>(false);
        std::thread waiter([worker = std::move(thread), finished]() mutable {
            worker.join();
            finished->store(true);
        });
        const auto deadline = std::chrono::steady_clock::now() + std::chrono::milliseconds(kShutdownJoinTimeoutMs);
        while (!finished->load() && std::chrono::steady_clock::now() < deadline) {
            std::this_thread::sleep_for(std::chrono::milliseconds(10));
        }
        if (finished->load()) {
            waiter.join();
        } else {
            waiter.detach();
        }
    }

    void shutdown() {
        if (shuttingDown.exchange(true)) {
            return;
        }

        // Hide the player's window immediately, asynchronously, before anything below can block.
        // If the UI thread has stopped pumping, the steps after this can stall and the window is
        // then never destroyed, leaving a zombie child sitting over the AWT host that swallows
        // every mouse and key event while video keeps playing. SWP_ASYNCWINDOWPOS posts rather
        // than sends, so it cannot block on the stalled thread.
        if (containerHwnd && IsWindow(containerHwnd)) {
            SetWindowPos(
                containerHwnd, nullptr, 0, 0, 0, 0,
                SWP_HIDEWINDOW | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_ASYNCWINDOWPOS
            );
        }

        sendUiTask([self = shared_from_this()]() {
            self->cleanupUiResources();
            PostQuitMessage(0);
        });

        stopping.store(true);
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (mpv && mpvApi().wakeup) {
                mpvApi().wakeup(mpv);
            }
        }
        // Bounded: if a thread will not finish we detach rather than block dispose forever.
        joinOrDetach(eventThread);
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (mpv) {
                mpvApi().terminateDestroy(mpv);
                mpv = nullptr;
            }
        }
        if (GetCurrentThreadId() != uiThreadId) {
            joinOrDetach(uiThread);
        }

        if (eventSink) {
            bool didAttach = false;
            JNIEnv *env = jniEnvDidAttach(&didAttach);
            if (env) {
                env->DeleteGlobalRef(eventSink);
            }
            if (didAttach) {
                javaVm->DetachCurrentThread();
            }
            eventSink = nullptr;
        }
        eventMethod = nullptr;
        logMethod = nullptr;
        javaVm = nullptr;
    }

    void processUiTasks() {
        std::deque<std::function<void()>> tasks;
        {
            std::lock_guard<std::mutex> lock(uiTaskMutex);
            tasks.swap(uiTasks);
        }
        for (auto &task : tasks) {
            task();
        }
    }

    void onTimer() {
        if (shuttingDown.load()) return;
        if (controlsRestartPending) restartWebView();
        layoutNativeSubviews();
        syncControls();
    }

    void updateControlsJson(const std::string &controlsJson) {
        if (controlsJson.empty()) return;
        {
            std::lock_guard<std::mutex> lock(controlsMutex);
            pendingControlsJson = controlsJson;
        }
        postUiTask([self = shared_from_this()]() {
            self->flushPendingControlsJsonIfReady();
        });
    }

    void sendSeekPreviewJson(const std::string &payloadJson) {
        if (payloadJson.empty()) return;
        postUiTask([self = shared_from_this(), payloadJson]() {
            if (!self->webView || !self->controlsWebReady.load()) return;
            std::wstring script =
                L"(function(){if(window.playerSeekPreview)window.playerSeekPreview(JSON.parse(" +
                javaScriptStringLiteral(payloadJson) +
                L"));})()";
            self->webView->ExecuteScript(script.c_str(), nullptr);
        });
    }

    void requestFocus() {
        postUiTask([self = shared_from_this()]() {
            self->focusNativeControls();
        });
    }

    void beginWindowDrag() {
        if (!containerHwnd) return;
        HWND rootWindow = GetAncestor(containerHwnd, GA_ROOT);
        if (!rootWindow || !IsWindow(rootWindow)) return;
        ReleaseCapture();
        POINT pt;
        GetCursorPos(&pt);
        PostMessageW(rootWindow, WM_NCLBUTTONDOWN, HTCAPTION, MAKELPARAM(pt.x, pt.y));
    }

    void beginWindowResize(int hitTest) {
        if (!containerHwnd) return;
        HWND rootWindow = GetAncestor(containerHwnd, GA_ROOT);
        if (!rootWindow || !IsWindow(rootWindow)) return;
        ReleaseCapture();
        POINT pt;
        GetCursorPos(&pt);
        PostMessageW(rootWindow, WM_NCLBUTTONDOWN, hitTest, MAKELPARAM(pt.x, pt.y));
    }

    void notifyNativeResizeStarted() {
        postUiTask([self = shared_from_this()]() {
            if (self->shuttingDown.load() || !self->webView) return;
            self->webView->ExecuteScript(
                L"window.nuvioNativeViewportChanged ? window.nuvioNativeViewportChanged() : document.getElementById('playerRoot')?.classList.add('native-resizing');",
                nullptr
            );
        });
    }

    void notifyNativeResizeEnded() {
        postUiTask([self = shared_from_this()]() {
            if (self->shuttingDown.load() || !self->webView) return;
            self->webView->ExecuteScript(
                L"window.nuvioNativeResizeEnded ? window.nuvioNativeResizeEnded() : document.getElementById('playerRoot')?.classList.remove('native-resizing');",
                nullptr
            );
        });
    }

    void syncNativeBounds(int width, int height) {
        if (shuttingDown.load() || width <= 0 || height <= 0) return;
        if (hostHwnd && IsWindow(hostHwnd)) {
            SetWindowPos(hostHwnd, nullptr, 0, 0, width, height,
                         SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOCOPYBITS);
        }
        if (containerHwnd && IsWindow(containerHwnd)) {
            SetWindowPos(containerHwnd, nullptr, 0, 0, width, height,
                         SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOCOPYBITS);
        }
        layoutNativeSubviewsAsync();
    }

    void layoutNativeSubviewsAsync() {
        if (layoutSubviewsPending.exchange(true)) {
            return;
        }
        postUiTask([self = shared_from_this()]() {
            self->layoutSubviewsPending.store(false);
            if (self->shuttingDown.load()) return;
            self->layoutNativeSubviews();
        });
    }

    void reparentSurface(HWND newHost) {
        if (!newHost || !IsWindow(newHost)) return;
        sendUiTask([self = shared_from_this(), newHost]() {
            if (self->shuttingDown.load() || !IsWindow(newHost) || !self->containerHwnd) return;
            self->hostHwnd = newHost;
            LONG_PTR hostStyle = GetWindowLongPtrW(newHost, GWL_STYLE);
            hostStyle |= WS_CLIPCHILDREN;
            SetWindowLongPtrW(newHost, GWL_STYLE, hostStyle);
            SetParent(self->containerHwnd, newHost);
            LONG_PTR style = GetWindowLongPtrW(self->containerHwnd, GWL_STYLE);
            style |= WS_CHILD;
            style &= ~WS_POPUP;
            SetWindowLongPtrW(self->containerHwnd, GWL_STYLE, style);
            self->layoutNativeSubviews();
            ShowWindow(self->containerHwnd, SW_SHOW);
            self->focusNativeControls();
        });
    }

    void setPaused(bool paused) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        int flag = paused ? 1 : 0;
        mpvApi().setProperty(mpv, "pause", MPV_FORMAT_FLAG, &flag);
    }

    bool isPaused() {
        return flagProperty("pause", true);
    }

    void seekToMilliseconds(long long positionMs) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        std::string seconds = std::to_string((double)positionMs / 1000.0);
        const char *command[] = {"seek", seconds.c_str(), "absolute+exact", nullptr};
        mpvApi().command(mpv, command);
    }

    void seekByMilliseconds(long long offsetMs) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        std::string seconds = std::to_string((double)offsetMs / 1000.0);
        const char *command[] = {"seek", seconds.c_str(), "relative+exact", nullptr};
        mpvApi().command(mpv, command);
    }

    void setSpeed(double speed) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        double clamped = std::max(0.25, std::min(4.0, speed));
        mpvApi().setProperty(mpv, "speed", MPV_FORMAT_DOUBLE, &clamped);
    }

    double speed() {
        return doubleProperty("speed", 1.0);
    }

    void adjustVolume(double delta) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        double current = 100.0;
        mpvApi().getProperty(mpv, "volume", MPV_FORMAT_DOUBLE, &current);
        double next = std::max(0.0, std::min(kMaxVolumePercent, current + delta));
        mpvApi().setProperty(mpv, "volume", MPV_FORMAT_DOUBLE, &next);
    }

    void setVolume(double level) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        double next = std::max(0.0, std::min(kMaxVolumePercent, level * 100.0));
        mpvApi().setProperty(mpv, "volume", MPV_FORMAT_DOUBLE, &next);
    }

    double volume() {
        return std::max(0.0, std::min(kMaxVolumePercent, doubleProperty("volume", 100.0))) / 100.0;
    }

    void setResizeMode(int mode) {
        switch (mode) {
            case 1:
            case 2:
                setStringProperty("keepaspect", "yes");
                setStringProperty("panscan", "1.0");
                setStringProperty("video-unscaled", "no");
                break;
            case 3:
                setStringProperty("keepaspect", "no");
                setStringProperty("panscan", "0.0");
                setStringProperty("video-unscaled", "no");
                break;
            default:
                setStringProperty("keepaspect", "yes");
                setStringProperty("panscan", "0.0");
                setStringProperty("video-unscaled", "no");
                break;
        }
    }

    long long durationMs() {
        return (long long)std::llround(doubleProperty("duration", 0.0) * 1000.0);
    }

    long long positionMs() {
        return (long long)std::llround(doubleProperty("time-pos", 0.0) * 1000.0);
    }

    long long bufferedPositionMs() {
        double buffered = rawPositionSeconds() + cacheAheadSeconds();
        return (long long)std::llround(std::max(buffered, 0.0) * 1000.0);
    }

    bool isLoading() {
        bool paused = isPaused();
        bool eofReached = isEnded();
        bool idle = flagProperty("core-idle", true);
        bool bufferingCache = flagProperty("paused-for-cache", false);
        bool fileReady = doubleProperty("duration", 0.0) > 0.0 || int64Property("track-list/count", 0) > 0;
        return !fileReady || (idle && !paused && !eofReached) || bufferingCache;
    }

    bool isEnded() {
        return flagProperty("eof-reached", false);
    }

    std::string mpvStringProperty(const char *name) {
        return stringProperty(name, "");
    }

    std::string audioTracksJson() {
        return tracksJsonForType("audio");
    }

    std::string subtitleTracksJson() {
        return tracksJsonForType("sub");
    }

    void selectAudioTrackId(int trackId) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        if (trackId < 0) {
            mpvApi().setPropertyString(mpv, "aid", "no");
            return;
        }
        int64_t id = trackId;
        mpvApi().setProperty(mpv, "aid", MPV_FORMAT_INT64, &id);
    }

    void setAudioLanguages(const std::string &languages) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        mpvApi().setPropertyString(mpv, "alang", languages.c_str());
        mpvApi().setPropertyString(mpv, "aid", "auto");
    }

    void selectSubtitleTrackId(int trackId) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        if (trackId < 0) {
            mpvApi().setPropertyString(mpv, "sid", "no");
            return;
        }
        int64_t id = trackId;
        mpvApi().setProperty(mpv, "sid", MPV_FORMAT_INT64, &id);
    }

    void addSubtitleUrl(const std::string &url) {
        if (url.empty()) return;
        command({"sub-add", url, "select"});
    }

    void removeExternalSubtitles() {
        removeExternalSubtitleTracks();
        setStringProperty("sid", "no");
    }

    void removeExternalSubtitlesAndSelect(int trackId) {
        removeExternalSubtitleTracks();
        if (trackId >= 0) {
            selectSubtitleTrackId(trackId);
        } else {
            setStringProperty("sid", "no");
        }
    }

    void setSubtitleVisible(bool visible) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        mpvApi().setPropertyString(mpv, "sub-visibility", visible ? "yes" : "no");
    }

    void setSubtitleDelayMs(int delayMs) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        int clamped = std::max(-60000, std::min(60000, delayMs));
        double delaySeconds = (double)clamped / 1000.0;
        mpvApi().setProperty(mpv, "sub-delay", MPV_FORMAT_DOUBLE, &delaySeconds);
    }

    void applySubtitleAppearance(
        const std::string &font,
        const std::string &fontsDir,
        const std::string &shadowColor,
        double shadowOffset,
        double shadowBlur
    ) {
        if (!fontsDir.empty()) setStringProperty("sub-fonts-dir", fontsDir);
        setStringProperty("sub-font", font);
        setStringProperty("sub-shadow-color", shadowColor);
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        mpvApi().setProperty(mpv, "sub-shadow-offset", MPV_FORMAT_DOUBLE, &shadowOffset);
        mpvApi().setProperty(mpv, "sub-blur", MPV_FORMAT_DOUBLE, &shadowBlur);
    }

    void applySubtitleStyle(
        const std::string &textColor,
        const std::string &backgroundColor,
        const std::string &outlineColor,
        double outlineSize,
        bool bold,
        double fontSize,
        int subPos,
        bool useLibass,
        bool stripSdh
    ) {
        std::lock_guard<std::mutex> styleLock(subtitleStyleMutex);
        double size = std::max(18.0, std::min(120.0, fontSize));
        int64_t position = std::max(0, std::min(150, subPos));
        double outline = std::max(0.0, std::min(8.0, outlineSize));
        std::string resolvedTextColor = textColor.empty() ? "#FFFFFFFF" : textColor;
        std::string resolvedBackgroundColor = backgroundColor.empty() ? "#00000000" : backgroundColor;
        std::string resolvedOutlineColor = outlineColor.empty() ? "#FF000000" : outlineColor;

        bool firstApply = !hasAppliedSubtitleStyle;
        bool modeChanged = firstApply || appliedSubtitleUseLibass != useLibass;
        bool sizeChanged = firstApply || appliedSubtitleFontSize != size;
        bool boldChanged = firstApply || appliedSubtitleBold != bold;
        bool textColorChanged = firstApply || appliedSubtitleTextColor != resolvedTextColor;
        bool backgroundColorChanged = firstApply || appliedSubtitleBackgroundColor != resolvedBackgroundColor;
        bool outlineColorChanged = firstApply || appliedSubtitleOutlineColor != resolvedOutlineColor;
        bool outlineSizeChanged = firstApply || appliedSubtitleOutlineSize != outline;
        bool stripSdhChanged = firstApply || appliedSubtitleStripSdh != stripSdh;

        appliedSubtitleUseLibass = useLibass;
        appliedSubtitleBold = bold;
        appliedSubtitleFontSize = size;
        appliedSubtitleRawPosition = position;
        hasAppliedSubtitleStyle = true;

        bool assModeChanged = syncSubtitleTrackOverrideLocked(firstApply);

        if (firstApply || sizeChanged || assModeChanged) {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return;
            mpvApi().setProperty(mpv, "sub-font-size", MPV_FORMAT_DOUBLE, &size);
        }

        {
            if (modeChanged || assModeChanged || textColorChanged) {
                setStringProperty("sub-color", resolvedTextColor);
            }
            if (modeChanged || assModeChanged || backgroundColorChanged) {
                setStringProperty("sub-back-color", resolvedBackgroundColor);
                setStringProperty(
                    "sub-border-style",
                    resolvedBackgroundColor.rfind("#00", 0) == 0 ? "outline-and-shadow" : "background-box"
                );
            }
            if (modeChanged || assModeChanged || outlineColorChanged) {
                setStringProperty("sub-outline-color", resolvedOutlineColor);
            }
            if (modeChanged || assModeChanged || boldChanged) {
                setStringProperty("sub-bold", bold ? "yes" : "no");
            }
            if (modeChanged || assModeChanged || outlineSizeChanged) {
                std::lock_guard<std::mutex> lock(mpvMutex);
                if (!mpv) return;
                mpvApi().setProperty(mpv, "sub-outline-size", MPV_FORMAT_DOUBLE, &outline);
            }
        }
        if (stripSdhChanged) {
            setStringProperty("sub-filter-sdh", stripSdh ? "yes" : "no");
            setStringProperty("sub-filter-sdh-harder", stripSdh ? "yes" : "no");
        }

        appliedSubtitleTextColor = resolvedTextColor;
        appliedSubtitleBackgroundColor = resolvedBackgroundColor;
        appliedSubtitleOutlineColor = resolvedOutlineColor;
        appliedSubtitleOutlineSize = outline;
        appliedSubtitleStripSdh = stripSdh;
    }

    void syncSubtitleTrackOverride() {
        std::lock_guard<std::mutex> styleLock(subtitleStyleMutex);
        if (!hasAppliedSubtitleStyle) return;
        syncSubtitleTrackOverrideLocked(false);
    }

private:
    bool syncSubtitleTrackOverrideLocked(bool force) {
        std::string subCodec = lowerCopy(trim(stringProperty("current-tracks/sub/codec", "")));
        bool isAss = subCodec == "ass" || subCodec == "ssa";
        double assScale = appliedSubtitleFontSize / 54.0;
        std::string assOverride = !isAss
            ? "no"
            : (!appliedSubtitleUseLibass ? "force" : (std::abs(assScale - 1.0) <= 0.001 ? "no" : "scale"));
        double effectiveScale = assOverride == "scale" ? assScale : 1.0;
        int64_t effectivePosition = assOverride == "scale" ? 100 : appliedSubtitleRawPosition;
        std::string styleOverride = assOverride == "force"
            ? (appliedSubtitleBold ? "Bold=1" : "Bold=0")
            : "";

        bool overrideChanged = force || appliedSubtitleAssOverride != assOverride;
        bool styleOverrideChanged = force || overrideChanged || appliedSubtitleAssStyleOverride != styleOverride;
        bool scaleChanged = force || appliedSubtitleScale != effectiveScale;
        bool positionChanged = force || appliedSubtitlePosition != effectivePosition;

        if (overrideChanged) {
            setStringProperty("sub-ass-override", assOverride);
        }
        if (styleOverrideChanged) {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return overrideChanged;
            const char *styleOverridesCommand[] = {
                "change-list",
                "sub-ass-style-overrides",
                styleOverride.empty() ? "clr" : "set",
                styleOverride.empty() ? "" : styleOverride.c_str(),
                nullptr
            };
            mpvApi().command(mpv, styleOverridesCommand);
        }
        if (scaleChanged || positionChanged) {
            std::lock_guard<std::mutex> lock(mpvMutex);
            if (!mpv) return overrideChanged;
            if (scaleChanged) {
                mpvApi().setProperty(mpv, "sub-scale", MPV_FORMAT_DOUBLE, &effectiveScale);
            }
            if (positionChanged) {
                mpvApi().setProperty(mpv, "sub-pos", MPV_FORMAT_INT64, &effectivePosition);
            }
        }

        appliedSubtitleTrackCodec = subCodec;
        appliedSubtitleAssOverride = assOverride;
        appliedSubtitleAssStyleOverride = styleOverride;
        appliedSubtitleScale = effectiveScale;
        appliedSubtitlePosition = effectivePosition;
        return overrideChanged;
    }
    HWND hostHwnd = nullptr;
    HWND containerHwnd = nullptr;
    HWND messageHwnd = nullptr;
    DWORD uiThreadId = 0;
    bool didOleInitialize = false;
    std::thread uiThread;

    ComPtr<ICoreWebView2Environment> environment;
    ComPtr<ICoreWebView2Controller> controller;
    ComPtr<ICoreWebView2> webView;
    EventRegistrationToken messageToken = {};
    EventRegistrationToken acceleratorToken = {};
    EventRegistrationToken processFailedToken = {};
    // Used on the native UI thread only, where WebView2 also delivers its callbacks.
    std::string controlsPageUrl;
    bool controlsRestartPending = false;
    int controlsRestarts = 0;

    std::mutex uiTaskMutex;
    std::deque<std::function<void()>> uiTasks;

    std::mutex mpvMutex;
    mpv_handle *mpv = nullptr;
    std::thread eventThread;
    std::atomic_bool stopping = false;
    bool rtxSuperResolution = false;
    bool rtxHdr = false;
    std::string appliedVideoFilter;
    std::atomic_bool shuttingDown = false;
    std::atomic_bool hwdecLogged = false;  // one-shot log for hwdec-current

    std::mutex subtitleStyleMutex;
    bool hasAppliedSubtitleStyle = false;
    bool appliedSubtitleUseLibass = false;
    std::string appliedSubtitleTextColor;
    std::string appliedSubtitleBackgroundColor;
    std::string appliedSubtitleOutlineColor;
    double appliedSubtitleOutlineSize = 0.0;
    bool appliedSubtitleBold = false;
    double appliedSubtitleFontSize = 0.0;
    int64_t appliedSubtitleRawPosition = 90;
    int64_t appliedSubtitlePosition = 0;
    double appliedSubtitleScale = 1.0;
    std::string appliedSubtitleTrackCodec;
    std::string appliedSubtitleAssOverride;
    std::string appliedSubtitleAssStyleOverride;
    bool appliedSubtitleStripSdh = false;

    JavaVM *javaVm = nullptr;
    jobject eventSink = nullptr;
    jmethodID eventMethod = nullptr;
    jmethodID logMethod = nullptr;

    std::atomic_bool controlsWebReady = false;
    std::atomic_bool layoutSubviewsPending = false;
    std::mutex controlsMutex;
    std::string pendingControlsJson;
    std::string deliveredControlsJson;
    double initialStartSeconds = 0.0;

    friend LRESULT CALLBACK messageWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam);
    friend LRESULT CALLBACK containerWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam);

    void runNativeUiThread(
        std::string sourceUrl,
        std::vector<std::string> headerLines,
        bool playWhenReady,
        long long initialPositionMs,
        std::string controlsUrl,
        int decoderPriority,
        bool nvidiaRtxSuperResolutionEnabled,
        bool nvidiaRtxHdrEnabled,
        std::shared_ptr<InitializationState> initState
    ) {
        std::string failure;
        try {
            initializeOnNativeUiThread(sourceUrl, headerLines, playWhenReady, initialPositionMs, controlsUrl, decoderPriority, nvidiaRtxSuperResolutionEnabled, nvidiaRtxHdrEnabled);
        } catch (const std::exception &error) {
            failure = error.what();
            cleanupUiResources();
        }

        {
            std::lock_guard<std::mutex> lock(initState->mutex);
            initState->failure = failure;
            initState->complete = true;
        }
        initState->cv.notify_one();

        if (!failure.empty()) {
            return;
        }

        MSG msg = {};
        while (GetMessageW(&msg, nullptr, 0, 0) > 0) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }

    void initializeOnNativeUiThread(
        const std::string &sourceUrl,
        const std::vector<std::string> &headerLines,
        bool playWhenReady,
        long long initialPositionMs,
        const std::string &controlsUrl,
        int decoderPriority,
        bool nvidiaRtxSuperResolutionEnabled,
        bool nvidiaRtxHdrEnabled
    ) {
        registerWindowClasses();
        uiThreadId = GetCurrentThreadId();
        HRESULT oleResult = OleInitialize(nullptr);
        didOleInitialize = SUCCEEDED(oleResult);
        if (FAILED(oleResult)) {
            throw std::runtime_error(hresultMessage("OleInitialize", oleResult));
        }

        messageHwnd = CreateWindowExW(
            0,
            kMessageWindowClass,
            L"",
            0,
            0,
            0,
            0,
            0,
            HWND_MESSAGE,
            nullptr,
            gModule,
            this
        );
        if (!messageHwnd) {
            throw std::runtime_error("Unable to create Windows player message window.");
        }

        RECT bounds = {};
        GetClientRect(hostHwnd, &bounds);
        LONG width = std::max<LONG>(1, bounds.right - bounds.left);
        LONG height = std::max<LONG>(1, bounds.bottom - bounds.top);

        containerHwnd = CreateWindowExW(
            0,
            kContainerWindowClass,
            L"",
            WS_CHILD | WS_VISIBLE | WS_CLIPSIBLINGS,
            0,
            0,
            width,
            height,
            hostHwnd,
            nullptr,
            gModule,
            this
        );
        if (!containerHwnd) {
            throw std::runtime_error("Unable to create native player container window.");
        }

        controlsPageUrl = controlsUrl;
        startWebView(controlsUrl);
        startMpv(sourceUrl, headerLines, playWhenReady, initialPositionMs, decoderPriority, nvidiaRtxSuperResolutionEnabled, nvidiaRtxHdrEnabled);
        layoutNativeSubviews();
        if (!SetTimer(messageHwnd, NUVIO_TIMER_ID, 500, nullptr)) {
            throw std::runtime_error("Unable to start native player timer.");
        }
    }

    void cleanupUiResources() {
        if (messageHwnd) {
            KillTimer(messageHwnd, NUVIO_TIMER_ID);
        }
        closeWebView();
        if (containerHwnd) {
            DestroyWindow(containerHwnd);
            containerHwnd = nullptr;
        }
        if (messageHwnd) {
            HWND hwnd = messageHwnd;
            messageHwnd = nullptr;
            DestroyWindow(hwnd);
        }
        if (didOleInitialize) {
            OleUninitialize();
            didOleInitialize = false;
        }
    }

    void closeWebView() {
        if (webView && messageToken.value != 0) {
            webView->remove_WebMessageReceived(messageToken);
            messageToken.value = 0;
        }
        if (webView && processFailedToken.value != 0) {
            webView->remove_ProcessFailed(processFailedToken);
            processFailedToken.value = 0;
        }
        if (controller && acceleratorToken.value != 0) {
            controller->remove_AcceleratorKeyPressed(acceleratorToken);
            acceleratorToken.value = 0;
        }
        if (controller) {
            controller->Close();
            controller.Reset();
        }
        webView.Reset();
        environment.Reset();
    }

    // The controls live in WebView2 processes that can fail to start or die while mpv keeps playing.
    // The restart waits for the next timer tick: WebView2 objects cannot be closed from their own
    // callback, and a browser process that is still exiting needs a moment.
    void onControlsLost(const std::string &reason) {
        // One crash can end several processes.
        if (controlsRestartPending) return;
        controlsWebReady.store(false);
        const bool retry = controlsRestarts < kMaxControlsRestarts;
        sendPlayerLog("controls", MPV_LOG_LEVEL_WARN, (reason + (retry ? ", restarting" : ", giving up")).c_str());
        if (!retry) return;
        controlsRestarts++;
        controlsRestartPending = true;
    }

    void restartWebView() {
        controlsRestartPending = false;
        closeWebView();
        {
            std::lock_guard<std::mutex> lock(controlsMutex);
            if (pendingControlsJson.empty()) pendingControlsJson = deliveredControlsJson;
        }
        try {
            startWebView(controlsPageUrl);
        } catch (const std::exception &error) {
            onControlsLost(error.what());
        }
    }

    void postUiTask(std::function<void()> task) {
        if (shuttingDown.load()) return;
        {
            std::lock_guard<std::mutex> lock(uiTaskMutex);
            uiTasks.push_back(std::move(task));
        }
        HWND target = messageHwnd;
        if (target) {
            PostMessageW(target, WM_NUVIO_TASK, 0, 0);
        }
    }

    void sendUiTask(std::function<void()> task) {
        if (GetCurrentThreadId() == uiThreadId || !messageHwnd) {
            task();
            return;
        }

        auto done = std::make_shared<bool>(false);
        auto doneMutex = std::make_shared<std::mutex>();
        auto doneCv = std::make_shared<std::condition_variable>();
        {
            std::lock_guard<std::mutex> lock(uiTaskMutex);
            uiTasks.push_back([task = std::move(task), done, doneMutex, doneCv]() mutable {
                task();
                {
                    std::lock_guard<std::mutex> doneLock(*doneMutex);
                    *done = true;
                }
                doneCv->notify_one();
            });
        }
        // Both of these were unbounded, so a UI thread that had stopped pumping (already quit, or
        // stuck inside WebView2 teardown) blocked the caller forever. During shutdown that left the
        // player's windows alive on top of the AWT host, swallowing all input while video kept
        // playing. Bound both: a stalled UI thread now costs a short delay, not a permanent hang.
        DWORD_PTR sendResult = 0;
        SendMessageTimeoutW(
            messageHwnd, WM_NUVIO_TASK, 0, 0,
            SMTO_ABORTIFHUNG | SMTO_NORMAL, kUiTaskTimeoutMs, &sendResult
        );

        std::unique_lock<std::mutex> waitLock(*doneMutex);
        doneCv->wait_for(waitLock, std::chrono::milliseconds(kUiTaskTimeoutMs), [&]() { return *done; });
    }

    void startWebView(const std::string &controlsUrl) {
        std::wstring userDataDir = webViewUserDataDirectory();
        auto weakSelf = weak_from_this();
        HRESULT result = CreateCoreWebView2EnvironmentWithOptions(
            nullptr,
            userDataDir.c_str(),
            nullptr,
            Callback<ICoreWebView2CreateCoreWebView2EnvironmentCompletedHandler>(
                [weakSelf, controlsUrl](HRESULT envResult, ICoreWebView2Environment *createdEnvironment) -> HRESULT {
                    auto self = weakSelf.lock();
                    if (!self || self->shuttingDown.load()) return S_OK;
                    if (FAILED(envResult) || !createdEnvironment) {
                        self->onControlsLost(hresultMessage("WebView2 environment", envResult));
                        return S_OK;
                    }
                    self->environment = createdEnvironment;
                    auto controllerWeakSelf = weakSelf;
                    HRESULT controllerResult = createdEnvironment->CreateCoreWebView2Controller(
                        self->containerHwnd,
                        Callback<ICoreWebView2CreateCoreWebView2ControllerCompletedHandler>(
                            [controllerWeakSelf, controlsUrl](HRESULT controllerResult, ICoreWebView2Controller *createdController) -> HRESULT {
                                auto controllerSelf = controllerWeakSelf.lock();
                                if (!controllerSelf || controllerSelf->shuttingDown.load()) return S_OK;
                                if (FAILED(controllerResult) || !createdController) {
                                    controllerSelf->onControlsLost(hresultMessage("WebView2 controller", controllerResult));
                                    return S_OK;
                                }
                                controllerSelf->controller = createdController;
                                createdController->get_CoreWebView2(&controllerSelf->webView);

                                ComPtr<ICoreWebView2Controller2> controller2;
                                if (SUCCEEDED(createdController->QueryInterface(IID_PPV_ARGS(&controller2))) && controller2) {
                                    COREWEBVIEW2_COLOR transparent = {0, 0, 0, 0};
                                    controller2->put_DefaultBackgroundColor(transparent);
                                }

                                ComPtr<ICoreWebView2Settings> settings;
                                if (controllerSelf->webView && SUCCEEDED(controllerSelf->webView->get_Settings(&settings)) && settings) {
                                    settings->put_AreDefaultContextMenusEnabled(FALSE);
                                    settings->put_IsStatusBarEnabled(FALSE);
                                }

                                if (controllerSelf->webView) {
                                    auto acceleratorWeakSelf = controllerWeakSelf;
                                    controllerSelf->controller->add_AcceleratorKeyPressed(
                                        Callback<ICoreWebView2AcceleratorKeyPressedEventHandler>(
                                            [acceleratorWeakSelf](ICoreWebView2Controller *, ICoreWebView2AcceleratorKeyPressedEventArgs *args) -> HRESULT {
                                                auto acceleratorSelf = acceleratorWeakSelf.lock();
                                                if (!acceleratorSelf || acceleratorSelf->shuttingDown.load() || !args) return S_OK;

                                                COREWEBVIEW2_KEY_EVENT_KIND keyEventKind = COREWEBVIEW2_KEY_EVENT_KIND_KEY_DOWN;
                                                UINT virtualKey = 0;
                                                args->get_KeyEventKind(&keyEventKind);
                                                args->get_VirtualKey(&virtualKey);
                                                if (
                                                    virtualKey == VK_F11 &&
                                                    (
                                                        keyEventKind == COREWEBVIEW2_KEY_EVENT_KIND_KEY_DOWN ||
                                                        keyEventKind == COREWEBVIEW2_KEY_EVENT_KIND_SYSTEM_KEY_DOWN
                                                    )
                                                ) {
                                                    args->put_Handled(TRUE);
                                                    acceleratorSelf->sendPlayerEvent("toggleFullscreen", 0.0);
                                                }
                                                return S_OK;
                                            }
                                        ).Get(),
                                        &controllerSelf->acceleratorToken
                                    );

                                    auto messageWeakSelf = controllerWeakSelf;
                                    controllerSelf->webView->add_WebMessageReceived(
                                        Callback<ICoreWebView2WebMessageReceivedEventHandler>(
                                            [messageWeakSelf](ICoreWebView2 *, ICoreWebView2WebMessageReceivedEventArgs *args) -> HRESULT {
                                                auto messageSelf = messageWeakSelf.lock();
                                                if (!messageSelf || messageSelf->shuttingDown.load() || !args) return S_OK;
                                                PWSTR messageJson = nullptr;
                                                if (SUCCEEDED(args->get_WebMessageAsJson(&messageJson)) && messageJson) {
                                                    messageSelf->handleWebMessage(std::wstring(messageJson));
                                                    CoTaskMemFree(messageJson);
                                                }
                                                return S_OK;
                                            }
                                        ).Get(),
                                        &controllerSelf->messageToken
                                    );

                                    auto failureWeakSelf = controllerWeakSelf;
                                    controllerSelf->webView->add_ProcessFailed(
                                        Callback<ICoreWebView2ProcessFailedEventHandler>(
                                            [failureWeakSelf](ICoreWebView2 *, ICoreWebView2ProcessFailedEventArgs *args) -> HRESULT {
                                                auto failureSelf = failureWeakSelf.lock();
                                                if (!failureSelf || failureSelf->shuttingDown.load() || !args) return S_OK;
                                                COREWEBVIEW2_PROCESS_FAILED_KIND kind = COREWEBVIEW2_PROCESS_FAILED_KIND_UNKNOWN_PROCESS_EXITED;
                                                args->get_ProcessFailedKind(&kind);
                                                // WebView2 replaces its other processes by itself.
                                                if (kind == COREWEBVIEW2_PROCESS_FAILED_KIND_BROWSER_PROCESS_EXITED) {
                                                    failureSelf->onControlsLost("WebView2 browser process exited");
                                                } else if (kind == COREWEBVIEW2_PROCESS_FAILED_KIND_RENDER_PROCESS_EXITED) {
                                                    failureSelf->onControlsLost("WebView2 page process exited");
                                                }
                                                return S_OK;
                                            }
                                        ).Get(),
                                        &controllerSelf->processFailedToken
                                    );
                                    controllerSelf->layoutNativeSubviews();
                                    std::wstring url = toWide(controlsUrl);
                                    controllerSelf->webView->Navigate(url.c_str());
                                    createdController->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
                                }
                                return S_OK;
                            }
                        ).Get()
                    );
                    if (FAILED(controllerResult)) {
                        self->onControlsLost(hresultMessage("CreateCoreWebView2Controller", controllerResult));
                    }
                    return S_OK;
                }
            ).Get()
        );
        if (FAILED(result)) {
            throw std::runtime_error(hresultMessage("CreateCoreWebView2EnvironmentWithOptions", result));
        }
    }

    void startMpv(
        const std::string &sourceUrl,
        const std::vector<std::string> &headerLines,
        bool playWhenReady,
        long long initialPositionMs,
        int decoderPriority,
        bool nvidiaRtxSuperResolutionEnabled,
        bool nvidiaRtxHdrEnabled
    ) {
        MpvApi &api = mpvApi();
        bool rtxVideoEnabled = nvidiaRtxSuperResolutionEnabled || nvidiaRtxHdrEnabled;
        bool fastProfile = !rtxVideoEnabled && unifiedMemoryGpu();
        {
            std::lock_guard<std::mutex> lock(mpvMutex);
            // libmpv requires LC_NUMERIC=C: non-"C" locales that use comma
            // decimals make mpv_create fail. The JVM formats numbers through
            // java.util.Locale, so this C-level change does not affect Java.
            if (setlocale(LC_NUMERIC, "C") == nullptr) {
                throw std::runtime_error("setlocale(LC_NUMERIC, \"C\") failed.");
            }
            mpv = api.create();
            if (!mpv) {
                throw std::runtime_error("mpv_create failed.");
            }
            initialStartSeconds = initialPositionMs > 0 ? (double)initialPositionMs / 1000.0 : 0.0;

            (void)api.requestLogMessages(mpv, "info");
            setMpvOptionStringLocked("config", "no");
            setMpvOptionStringLocked("osc", "no");
            setMpvOptionStringLocked("input-default-bindings", "yes");
            setMpvOptionStringLocked("input-vo-keyboard", "no");
            setMpvOptionStringLocked("keep-open", "yes");
            setMpvOptionStringLocked("sub-ass-override", "no");
            setMpvOptionStringLocked("stop-playback-on-init-failure", "no");
            setMpvOptionStringLocked("volume-max", "200");
            setMpvOptionStringLocked("vo", "gpu-next,gpu,");
            if (rtxVideoEnabled) {
                setMpvOptionStringLocked("gpu-api", "d3d11");
                setMpvOptionStringLocked("hwdec", "d3d11va");
                setMpvOptionStringLocked("d3d11-adapter", "NVIDIA");
            } else {
                setMpvOptionStringLocked("gpu-api", "auto");
                setMpvOptionStringLocked("hwdec", "auto");
            }
            setMpvOptionStringLocked("hwdec-codecs", "all");

            rtxSuperResolution = nvidiaRtxSuperResolutionEnabled;
            rtxHdr = nvidiaRtxHdrEnabled;
            appliedVideoFilter = rtxVideoFilter(false);
            if (!appliedVideoFilter.empty()) {
                setMpvOptionStringLocked("vf", appliedVideoFilter.c_str());
            }
            setMpvOptionStringLocked("target-colorspace-hint", "yes");
            if (decoderPriority == 0) {
                setMpvOptionStringLocked("vd-lavc-software-fallback", "no");
            } else if (decoderPriority == 2) {
                setMpvOptionStringLocked("hwdec", "no");
                setMpvOptionStringLocked("vd-lavc-software-fallback", "yes");
            } else {
                setMpvOptionStringLocked("vd-lavc-software-fallback", "yes");
            }
            setMpvOptionStringLocked("vd-lavc-threads", "0");
            setMpvOptionStringLocked("tone-mapping", "bt.2390");
            setMpvOptionStringLocked("dither-depth", "auto");
            if (fastProfile) {
                setMpvOptionStringLocked("profile", "fast");
            } else {
                setMpvOptionStringLocked("deband", "yes");
                setMpvOptionStringLocked("scale", "spline36");
                setMpvOptionStringLocked("cscale", "spline36");
            }
            setMpvOptionStringLocked("demuxer-max-bytes", "150MiB");
            setMpvOptionStringLocked("demuxer-max-back-bytes", "50MiB");
            setMpvOptionStringLocked("demuxer-seekable-cache", "yes");
            setMpvOptionStringLocked(
                "stream-lavf-o",
                "reconnect=1,reconnect_on_network_error=1,reconnect_on_http_error=%23%408,429,500,502,503,504,reconnect_delay_max=15"
            );
            std::string shaderCacheDirectory = mpvShaderCacheDirectory();
            if (!shaderCacheDirectory.empty()) {
                setMpvOptionStringLocked("gpu-shader-cache-dir", shaderCacheDirectory.c_str());
            }

            int64_t wid = (int64_t)(intptr_t)containerHwnd;
            int widResult = api.setOption(mpv, "wid", MPV_FORMAT_INT64, &wid);
            if (widResult < 0) {
                throw std::runtime_error(std::string("mpv wid option failed: ") + api.errorText(widResult));
            }

            if (!headerLines.empty()) {
                std::string headers;
                for (size_t index = 0; index < headerLines.size(); index++) {
                    if (index > 0) headers.push_back(',');
                    // Escape backslashes and commas in header values
                    for (char c : headerLines[index]) {
                        if (c == '\\' || c == ',') headers.push_back('\\');
                        headers.push_back(c);
                    }
                }
                setMpvOptionStringLocked("http-header-fields", headers.c_str());
            }
            if (!lavfOptions.empty()) {
                setMpvOptionStringLocked("demuxer-lavf-o", lavfOptions.c_str());
            }

            int initResult = api.initialize(mpv);
            if (initResult < 0) {
                throw std::runtime_error(std::string("mpv_initialize failed: ") + api.errorText(initResult));
            }

            audioErrorSeen = false;
            std::vector<const char *> loadCommand = {"loadfile", sourceUrl.c_str()};
            std::string loadOptions;
            if (initialPositionMs > 0 || initialProgressFraction > 0) {
                char startBuffer[64];
                if (initialPositionMs > 0) {
                    std::snprintf(startBuffer, sizeof(startBuffer), "start=%.3f", (double)initialPositionMs / 1000.0);
                } else {
                    std::snprintf(startBuffer, sizeof(startBuffer), "start=%.4f%%", initialProgressFraction * 100.0);
                }
                loadOptions = startBuffer;
                loadCommand.push_back("replace");
                loadCommand.push_back("-1");
                loadCommand.push_back(loadOptions.c_str());
            }
            loadCommand.push_back(nullptr);

            int commandResult = api.command(mpv, loadCommand.data());
            if (commandResult < 0) {
                throw std::runtime_error(std::string("mpv loadfile failed: ") + api.errorText(commandResult));
            }
        }

        setPaused(!playWhenReady);
        auto self = shared_from_this();
        eventThread = std::thread([self]() { self->drainMpvEvents(); });
    }

    void layoutNativeSubviews() {
        if (!hostHwnd || !IsWindow(hostHwnd)) {
            return;
        }
        RECT bounds = {};
        HWND rootWindow = GetAncestor(hostHwnd, GA_ROOT);
        if (rootWindow && IsWindow(rootWindow) && GetPropW(rootWindow, L"NuvioPipOldProc")) {
            GetClientRect(rootWindow, &bounds);
            LONG rw = std::max<LONG>(1, bounds.right - bounds.left);
            LONG rh = std::max<LONG>(1, bounds.bottom - bounds.top);
            SetWindowPos(hostHwnd, nullptr, 0, 0, rw, rh, SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOCOPYBITS);
        } else {
            GetClientRect(hostHwnd, &bounds);
        }
        LONG width = std::max<LONG>(1, bounds.right - bounds.left);
        LONG height = std::max<LONG>(1, bounds.bottom - bounds.top);
        if (containerHwnd) {
            SetWindowPos(containerHwnd, HWND_TOP, 0, 0, width, height, SWP_SHOWWINDOW | SWP_NOACTIVATE | SWP_NOCOPYBITS);
        }
        if (controller) {
            RECT webBounds = {0, 0, width, height};
            controller->put_Bounds(webBounds);
            controller->put_IsVisible(TRUE);
        }
    }

    void focusNativeControls() {
        if (containerHwnd && IsWindow(containerHwnd)) {
            SetFocus(containerHwnd);
        }
        if (controller) {
            controller->MoveFocus(COREWEBVIEW2_MOVE_FOCUS_REASON_PROGRAMMATIC);
        }
        if (webView && controlsWebReady.load()) {
            webView->ExecuteScript(
                L"(function(){var root=document.getElementById('playerRoot');"
                L"if(root){root.focus({preventScroll:true});}})()",
                nullptr
            );
        }
    }

    void flushPendingControlsJsonIfReady() {
        if (!webView || !controlsWebReady.load()) {
            return;
        }
        std::string controlsJson;
        {
            std::lock_guard<std::mutex> lock(controlsMutex);
            if (pendingControlsJson.empty()) return;
            controlsJson = std::move(pendingControlsJson);
            pendingControlsJson.clear();
            deliveredControlsJson = controlsJson;
        }
        std::wstring script =
            L"(function(){if(!window.playerControls)return 'missing';window.playerControls(JSON.parse(" +
            javaScriptStringLiteral(controlsJson) +
            L"));return 'applied';})()";
        webView->ExecuteScript(script.c_str(), nullptr);
    }

    void syncControls() {
        if (!webView) return;
        double duration = doubleProperty("duration", 0.0);
        double position = doubleProperty("time-pos", 0.0);
        double bufferedPosition = (double)(bufferedPositionMs() / 1000.0);
        double volumeLevel = volume();
        bool paused = isPaused();
        bool loading = isLoading();
        syncSubtitleTrackOverride();
        std::string audioTracks = audioTracksJson();
        std::string subtitleTracks = subtitleTracksJson();

        std::ostringstream script;
        script << "window.playerUpdate({duration:" << duration
               << ",position:" << position
               << ",bufferedPosition:" << bufferedPosition
               << ",volumeLevel:" << volumeLevel
               << ",paused:" << (paused ? "true" : "false")
               << ",loading:" << (loading ? "true" : "false")
               << ",audioTracks:" << audioTracks
               << ",subtitleTracks:" << subtitleTracks
               << "})";
        std::wstring wideScript = toWide(script.str());
        webView->ExecuteScript(wideScript.c_str(), nullptr);
    }

    void handleWebMessage(const std::wstring &messageJson) {
        std::string type = extractJsonString(messageJson, L"type");
        if (type.empty()) return;
        double value = extractJsonNumber(messageJson, L"value", 0.0);

        if (type == "controlsReady") {
            controlsWebReady.store(true);
            flushPendingControlsJsonIfReady();
            syncControls();
            return;
        }
        if (type == "selectSubtitleTrack") {
            selectSubtitleTrackId((int)std::llround(value));
            syncControls();
            return;
        }
        if (type == "setPlaybackState" || type == "setPlaybackStateQuiet") {
            bool shouldPlay = value >= 0.5;
            if (shouldPlay && isEnded()) {
                seekToMilliseconds(0);
            }
            setPaused(!shouldPlay);
            sendPlayerEvent(type, value);
            return;
        }
        if (type == "dragWindow") {
            beginWindowDrag();
            return;
        }
        if (type == "resizeWindow") {
            int hitTest = (int)std::llround(value);
            if (hitTest >= 10 && hitTest <= 17) {
                beginWindowResize(hitTest);
            }
            return;
        }
        sendPlayerEvent(type, value);
    }

    static std::string extractJsonString(const std::wstring &json, const std::wstring &field) {
        std::wstring key = L"\"" + field + L"\"";
        size_t keyIndex = json.find(key);
        if (keyIndex == std::wstring::npos) return std::string();
        size_t colon = json.find(L':', keyIndex + key.size());
        if (colon == std::wstring::npos) return std::string();
        size_t quote = json.find(L'"', colon + 1);
        if (quote == std::wstring::npos) return std::string();

        std::wstring result;
        bool escaping = false;
        for (size_t index = quote + 1; index < json.size(); index++) {
            wchar_t ch = json[index];
            if (escaping) {
                switch (ch) {
                    case L'"': result.push_back(L'"'); break;
                    case L'\\': result.push_back(L'\\'); break;
                    case L'/': result.push_back(L'/'); break;
                    case L'b': result.push_back(L'\b'); break;
                    case L'f': result.push_back(L'\f'); break;
                    case L'n': result.push_back(L'\n'); break;
                    case L'r': result.push_back(L'\r'); break;
                    case L't': result.push_back(L'\t'); break;
                    default: result.push_back(ch); break;
                }
                escaping = false;
                continue;
            }
            if (ch == L'\\') {
                escaping = true;
                continue;
            }
            if (ch == L'"') break;
            result.push_back(ch);
        }
        return toUtf8(result);
    }

    static double extractJsonNumber(const std::wstring &json, const std::wstring &field, double fallback) {
        std::wstring key = L"\"" + field + L"\"";
        size_t keyIndex = json.find(key);
        if (keyIndex == std::wstring::npos) return fallback;
        size_t colon = json.find(L':', keyIndex + key.size());
        if (colon == std::wstring::npos) return fallback;
        size_t start = json.find_first_not_of(L" \t\r\n", colon + 1);
        if (start == std::wstring::npos) return fallback;
        size_t end = start;
        while (end < json.size()) {
            wchar_t ch = json[end];
            if (!(std::iswdigit(ch) || ch == L'-' || ch == L'+' || ch == L'.' || ch == L'e' || ch == L'E')) {
                break;
            }
            end++;
        }
        if (end <= start) return fallback;
        try {
            return std::stod(json.substr(start, end - start));
        } catch (...) {
            return fallback;
        }
    }

    std::string rtxVideoFilter(bool sourceIsSdr) const {
        const bool hdr = rtxHdr && sourceIsSdr;
        if (rtxSuperResolution && hdr) {
            return "d3d11vpp=scale=2:scaling-mode=nvidia:format=x2bgr10:nvidia-true-hdr,format=x2bgr10:transfer=pq:primaries=bt.2020";
        }
        if (rtxSuperResolution) {
            return "d3d11vpp=scale=2:scaling-mode=nvidia";
        }
        if (hdr) {
            return "d3d11vpp=format=x2bgr10:nvidia-true-hdr,format=x2bgr10:transfer=pq:primaries=bt.2020";
        }
        return "";
    }

    void updateRtxVideoFilter() {
        if (!rtxHdr) return;
        std::string gamma = stringProperty("video-params/gamma", "");
        if (gamma.empty()) return;
        const bool sourceIsSdr = gamma != "pq" && gamma != "hlg";
        std::string wanted = rtxVideoFilter(sourceIsSdr);
        if (wanted == appliedVideoFilter) return;
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        mpvApi().setPropertyString(mpv, "vf", wanted.c_str());
        appliedVideoFilter = wanted;
    }

    void drainMpvEvents() {
        while (!stopping.load()) {
            mpv_handle *current = nullptr;
            {
                std::lock_guard<std::mutex> lock(mpvMutex);
                current = mpv;
            }
            if (!current) {
                return;
            }

            mpv_event *event = mpvApi().waitEvent(current, 0.5);
            if (!event) continue;
            if (event->event_id == MPV_EVENT_SHUTDOWN) {
                return;
            }
            if (event->event_id == MPV_EVENT_LOG_MESSAGE) {
                const auto *message = static_cast<const mpv_event_log_message *>(event->data);
                if (message) {
                    if (message->log_level <= MPV_LOG_LEVEL_ERROR && message->text) {
                        std::string prefix = message->prefix ? message->prefix : "";
                        std::string text = message->text;
                        std::transform(text.begin(), text.end(), text.begin(), [](unsigned char c) { return static_cast<char>(std::tolower(c)); });
                        if (prefix.rfind("ad", 0) == 0 || prefix.rfind("ao", 0) == 0 ||
                            text.find("audio decoder") != std::string::npos ||
                            text.find("audio output") != std::string::npos) {
                            audioErrorSeen = true;
                        }
                    }
                    sendPlayerLog(message->prefix, message->log_level, message->text);
                }
            }
            if (event->event_id == MPV_EVENT_VIDEO_RECONFIG) {
                updateRtxVideoFilter();
            }
            if (event->event_id == MPV_EVENT_END_FILE) {
                const auto *end = static_cast<const mpv_event_end_file *>(event->data);
                if (end && end->reason == MPV_END_FILE_REASON_ERROR) {
                    sendPlayerEvent(audioErrorSeen ? "mpvEndFileAudioError" : "mpvEndFileError", end->error);
                }
            }
        }
    }

    JNIEnv *jniEnvDidAttach(bool *didAttach) {
        if (didAttach) *didAttach = false;
        if (!javaVm) return nullptr;
        JNIEnv *env = nullptr;
        jint status = javaVm->GetEnv((void **)&env, JNI_VERSION_1_6);
        if (status == JNI_OK) return env;
        if (status != JNI_EDETACHED) return nullptr;
        if (javaVm->AttachCurrentThread((void **)&env, nullptr) != JNI_OK) {
            return nullptr;
        }
        if (didAttach) *didAttach = true;
        return env;
    }

    void sendPlayerEvent(const std::string &type, double value) {
        if (!eventSink || !eventMethod) return;
        bool didAttach = false;
        JNIEnv *env = jniEnvDidAttach(&didAttach);
        if (!env) return;

        jstring eventType = newJavaStringUtf8(env, type);
        env->CallVoidMethod(eventSink, eventMethod, eventType, (jdouble)value);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        if (eventType) {
            env->DeleteLocalRef(eventType);
        }
        if (didAttach) {
            javaVm->DetachCurrentThread();
        }
    }

    void sendPlayerLog(const char *prefix, int level, const char *text) {
        if (!eventSink || !logMethod || !text) return;
        bool didAttach = false;
        JNIEnv *env = jniEnvDidAttach(&didAttach);
        if (!env) return;

        jstring prefixText = newJavaStringUtf8(env, prefix ? prefix : "");
        jstring messageText = newJavaStringUtf8(env, text);
        env->CallVoidMethod(eventSink, logMethod, prefixText, (jint)level, messageText);
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
        }
        if (prefixText) env->DeleteLocalRef(prefixText);
        if (messageText) env->DeleteLocalRef(messageText);
        if (didAttach) {
            javaVm->DetachCurrentThread();
        }
    }

    void setMpvOptionStringLocked(const char *name, const char *value) {
        (void)mpvApi().setOptionString(mpv, name, value);
    }

    double doubleProperty(const char *name, double fallback) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return fallback;
        double value = fallback;
        int result = mpvApi().getProperty(mpv, name, MPV_FORMAT_DOUBLE, &value);
        if (result < 0) {
            return fallback;
        }
        return value;
    }

    long long int64Property(const char *name, long long fallback) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return fallback;
        int64_t value = fallback;
        int result = mpvApi().getProperty(mpv, name, MPV_FORMAT_INT64, &value);
        if (result < 0) {
            return fallback;
        }
        return value;
    }

    bool flagProperty(const char *name, bool fallback) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return fallback;
        int flag = fallback ? 1 : 0;
        int result = mpvApi().getProperty(mpv, name, MPV_FORMAT_FLAG, &flag);
        if (result < 0) {
            return fallback;
        }
        return flag != 0;
    }

    std::string stringProperty(const char *name, const std::string &fallback) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return fallback;
        char *value = nullptr;
        int propertyResult = mpvApi().getProperty(mpv, name, MPV_FORMAT_STRING, &value);
        if (propertyResult < 0 || !value) {
            return fallback;
        }
        std::string result(value);
        mpvApi().freeValue(value);
        return result;
    }

    void setStringProperty(const char *name, const std::string &value) {
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        mpvApi().setPropertyString(mpv, name, value.c_str());
    }

    void command(const std::vector<std::string> &args) {
        if (args.empty()) return;
        std::lock_guard<std::mutex> lock(mpvMutex);
        if (!mpv) return;
        std::vector<const char *> cargs;
        cargs.reserve(args.size() + 1);
        for (const std::string &arg : args) {
            cargs.push_back(arg.c_str());
        }
        cargs.push_back(nullptr);
        mpvApi().command(mpv, cargs.data());
    }

    double rawPositionSeconds() {
        double position = doubleProperty("time-pos", 0.0);
        return std::isfinite(position) ? std::max(position, 0.0) : 0.0;
    }

    double effectiveCachePositionSeconds() {
        double position = rawPositionSeconds();
        if (initialStartSeconds > 0.0 && position + 5.0 < initialStartSeconds) {
            return initialStartSeconds;
        }
        return position;
    }

    double cacheAheadSeconds() {
        double effectivePosition = effectiveCachePositionSeconds();
        double cacheTime = doubleProperty("demuxer-cache-time", 0.0);
        if (std::isfinite(cacheTime) && cacheTime > 0.0) {
            if (cacheTime >= effectivePosition - 5.0) {
                return std::max(cacheTime - effectivePosition, 0.0);
            }
            double rawPosition = rawPositionSeconds();
            return std::max(cacheTime - rawPosition, 0.0);
        }

        double cacheDuration = doubleProperty("demuxer-cache-duration", 0.0);
        if (std::isfinite(cacheDuration) && cacheDuration > 0.0) {
            return cacheDuration;
        }
        return 0.0;
    }

    void removeExternalSubtitleTracks() {
        long long count = int64Property("track-list/count", 0);
        if (count <= 0) return;
        for (long long index = count - 1; index >= 0; index--) {
            std::string prefix = "track-list/" + std::to_string(index);
            std::string type = stringProperty((prefix + "/type").c_str(), "");
            bool external = flagProperty((prefix + "/external").c_str(), false);
            if (type == "sub" && external) {
                long long trackId = int64Property((prefix + "/id").c_str(), -1);
                if (trackId >= 0) {
                    command({"sub-remove", std::to_string(trackId)});
                }
            }
        }
    }

    std::string tracksJsonForType(const std::string &wantedType) {
        long long count = int64Property("track-list/count", 0);
        std::ostringstream json;
        json << "[";
        int logicalIndex = 0;
        bool first = true;
        for (long long index = 0; index < count; index++) {
            std::string prefix = "track-list/" + std::to_string(index);
            std::string type = stringProperty((prefix + "/type").c_str(), "");
            if (type != wantedType) continue;

            long long trackId = int64Property((prefix + "/id").c_str(), logicalIndex + 1);
            std::string title = trackStringAtIndex(index, "title");
            std::string language = trackStringAtIndex(index, "lang");
            std::string codec = trackStringAtIndex(index, "codec");
            std::string decoderDescription = trackStringAtIndex(index, "decoder-desc");
            std::string channels = trackStringAtIndex(index, "demux-channels");
            long long channelCount = int64Property((prefix + "/demux-channel-count").c_str(), 0);
            bool selected = flagProperty((prefix + "/selected").c_str(), false);
            bool forced = flagProperty((prefix + "/forced").c_str(), false);
            std::string label = formatTrackTitle(type, logicalIndex, title, language, codec, decoderDescription, channels, (int)channelCount);

            if (!first) json << ",";
            first = false;
            json << "{"
                 << "\"index\":" << logicalIndex << ","
                 << "\"id\":\"" << jsonEscape(std::to_string(trackId)) << "\","
                 << "\"label\":\"" << jsonEscape(label) << "\","
                 << "\"language\":\"" << jsonEscape(language) << "\","
                 << "\"codec\":\"" << jsonEscape(codec) << "\","
                 << "\"selected\":" << (selected ? "true" : "false") << ","
                 << "\"forced\":" << (forced ? "true" : "false")
                 << "}";
            logicalIndex++;
        }
        json << "]";
        return json.str();
    }

    std::string trackStringAtIndex(long long index, const std::string &field) {
        return trim(stringProperty(("track-list/" + std::to_string(index) + "/" + field).c_str(), ""));
    }

    std::string formatTrackTitle(
        const std::string &type,
        int index,
        const std::string &title,
        const std::string &language,
        const std::string &codec,
        const std::string &decoderDescription,
        const std::string &channels,
        int channelCount
    ) {
        std::string base = !trim(title).empty()
            ? trim(title)
            : (!trim(language).empty()
                ? trim(language)
                : (type == "sub" ? "Subtitle " + std::to_string(index + 1) : "Track " + std::to_string(index + 1)));
        std::string codecName = type == "sub" ? "" : codecDisplayName(codec);
        if (type != "sub" && codecName.empty()) codecName = codecDisplayName(decoderDescription);
        std::string channelName = type == "audio" ? channelLayoutName(channels, channelCount) : "";

        std::vector<std::string> details;
        for (const std::string &detail : {channelName, codecName}) {
            if (!detail.empty() && !containsCaseInsensitive(base, detail)) {
                details.push_back(detail);
            }
        }
        if (details.empty()) return base;
        std::string suffix;
        for (size_t detailIndex = 0; detailIndex < details.size(); detailIndex++) {
            if (detailIndex > 0) suffix += ", ";
            suffix += details[detailIndex];
        }
        return base + " (" + suffix + ")";
    }

    std::string channelLayoutName(const std::string &channels, int channelCount) {
        std::string normalized = trim(channels);
        if (!normalized.empty() && lowerCopy(normalized).rfind("unknown", 0) != 0) {
            std::string lower = lowerCopy(normalized);
            if (lower == "mono") return "Mono";
            if (lower == "stereo") return "Stereo";
            return normalized;
        }
        switch (channelCount) {
            case 1: return "Mono";
            case 2: return "Stereo";
            case 6: return "5.1";
            case 8: return "7.1";
            default: return channelCount > 0 ? std::to_string(channelCount) + "ch" : "";
        }
    }

    std::string codecDisplayName(const std::string &value) {
        std::string raw = trim(value);
        if (raw.empty()) return "";
        std::string codec = lowerCopy(raw);
        if (codec.find("eac3") != std::string::npos || codec.find("e-ac-3") != std::string::npos || codec.find("e ac-3") != std::string::npos) {
            return codec.find("joc") != std::string::npos || codec.find("atmos") != std::string::npos ? "E-AC-3-JOC" : "E-AC-3";
        }
        if (codec.find("truehd") != std::string::npos || codec.find("true hd") != std::string::npos) return "TrueHD";
        if (codec.find("ac3") != std::string::npos || codec.find("ac-3") != std::string::npos) return "AC-3";
        if (codec.find("dts-hd") != std::string::npos || codec.find("dtshd") != std::string::npos || codec.find("dts hd") != std::string::npos) return "DTS-HD";
        if (codec.find("dts") != std::string::npos || codec == "dca") return "DTS";
        if (codec.find("aac") != std::string::npos) return "AAC";
        if (codec.find("mp3") != std::string::npos || codec.find("mpeg audio") != std::string::npos) return "MP3";
        if (codec.find("mp2") != std::string::npos) return "MP2";
        if (codec.find("opus") != std::string::npos) return "Opus";
        if (codec.find("vorbis") != std::string::npos) return "Vorbis";
        if (codec.find("flac") != std::string::npos) return "FLAC";
        if (codec.find("alac") != std::string::npos) return "ALAC";
        if (codec.find("pcm") != std::string::npos || codec.find("wav") != std::string::npos) return "WAV";
        if (codec.find("pgs") != std::string::npos || codec.find("hdmv") != std::string::npos) return "PGS";
        if (codec.find("subrip") != std::string::npos || codec == "srt") return "SRT";
        if (codec.find("ass") != std::string::npos || codec.find("ssa") != std::string::npos) return "SSA";
        if (codec.find("webvtt") != std::string::npos || codec == "vtt") return "VTT";
        if (codec.find("ttml") != std::string::npos) return "TTML";
        if (codec.find("mov_text") != std::string::npos || codec.find("tx3g") != std::string::npos) return "TX3G";
        if (codec.find("dvb") != std::string::npos) return "DVB";
        return raw;
    }
};

LRESULT CALLBACK messageWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam) {
    if (message == WM_NCCREATE) {
        auto *create = reinterpret_cast<CREATESTRUCTW *>(lParam);
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(create->lpCreateParams));
        return TRUE;
    }
    auto *player = reinterpret_cast<WindowsMpvWebPlayer *>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    switch (message) {
        case WM_NUVIO_TASK:
            if (player) player->processUiTasks();
            return 0;
        case WM_TIMER:
            if (player && wParam == NUVIO_TIMER_ID) player->onTimer();
            return 0;
        case WM_NCDESTROY:
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
            return 0;
        default:
            return DefWindowProcW(hwnd, message, wParam, lParam);
    }
}

LRESULT CALLBACK containerWindowProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam) {
    if (message == WM_NCCREATE) {
        auto *create = reinterpret_cast<CREATESTRUCTW *>(lParam);
        SetWindowLongPtrW(hwnd, GWLP_USERDATA, reinterpret_cast<LONG_PTR>(create->lpCreateParams));
        return TRUE;
    }
    auto *player = reinterpret_cast<WindowsMpvWebPlayer *>(GetWindowLongPtrW(hwnd, GWLP_USERDATA));
    switch (message) {
        case WM_KEYDOWN:
        case WM_SYSKEYDOWN:
            if (wParam == VK_F11) {
                if (player) player->sendPlayerEvent("toggleFullscreen", 0.0);
                return 0;
            }
            return DefWindowProcW(hwnd, message, wParam, lParam);
        case WM_LBUTTONDBLCLK:
            if (player) player->sendPlayerEvent("toggleFullscreen", 0.0);
            return 0;
        case WM_SIZE: {
            LONG w = LOWORD(lParam);
            LONG h = HIWORD(lParam);
            if (player && player->controller && w > 0 && h > 0) {
                RECT webBounds = {0, 0, w, h};
                player->controller->put_Bounds(webBounds);
            }
            return 0;
        }
        case WM_ERASEBKGND: {
            RECT rect = {};
            GetClientRect(hwnd, &rect);
            FillRect((HDC)wParam, &rect, (HBRUSH)GetStockObject(BLACK_BRUSH));
            return 1;
        }
        case WM_NCDESTROY:
            SetWindowLongPtrW(hwnd, GWLP_USERDATA, 0);
            return 0;
        default:
            return DefWindowProcW(hwnd, message, wParam, lParam);
    }
}

std::mutex gPlayerMutex;
std::unordered_map<jlong, std::shared_ptr<WindowsMpvWebPlayer>> gPlayers;
jlong gNextPlayerHandle = 1;

jlong registerPlayer(const std::shared_ptr<WindowsMpvWebPlayer> &player) {
    std::lock_guard<std::mutex> lock(gPlayerMutex);
    const jlong handle = gNextPlayerHandle++;
    gPlayers.emplace(handle, player);
    return handle;
}

std::shared_ptr<WindowsMpvWebPlayer> playerFromHandle(jlong handle) {
    std::lock_guard<std::mutex> lock(gPlayerMutex);
    auto it = gPlayers.find(handle);
    return it == gPlayers.end() ? nullptr : it->second;
}

} // namespace

BOOL APIENTRY DllMain(HMODULE module, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        gModule = module;
        DisableThreadLibraryCalls(module);
    }
    return TRUE;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_create(
    JNIEnv *env,
    jobject,
    jlong hostViewPtr,
    jstring sourceUrl,
    jobjectArray headerLines,
    jstring lavfOptions,
    jboolean playWhenReady,
    jlong initialPositionMs,
    jfloat initialProgressFraction,
    jstring controlsPageUrl,
    jint decoderPriority,
    jboolean nvidiaRtxSuperResolutionEnabled,
    jboolean nvidiaRtxHdrEnabled,
    jobject eventSink
) {
    HWND hostHwnd = (HWND)(intptr_t)hostViewPtr;
    std::string sourceUrlText = jstringToUtf8(env, sourceUrl);
    std::vector<std::string> headerLineValues = jstringArrayToVector(env, headerLines);
    std::string controlsPageUrlText = jstringToUtf8(env, controlsPageUrl);
    JavaVM *javaVm = nullptr;
    env->GetJavaVM(&javaVm);

    jobject eventSinkRef = nullptr;
    jmethodID eventMethod = nullptr;
    jmethodID logMethod = nullptr;
    if (eventSink) {
        eventSinkRef = env->NewGlobalRef(eventSink);
        jclass eventSinkClass = env->GetObjectClass(eventSink);
        eventMethod = env->GetMethodID(eventSinkClass, "onPlayerEvent", "(Ljava/lang/String;D)V");
        logMethod = env->GetMethodID(eventSinkClass, "onPlayerLog", "(Ljava/lang/String;ILjava/lang/String;)V");
        if (env->ExceptionCheck()) {
            env->ExceptionClear();
            logMethod = nullptr;
        }
        env->DeleteLocalRef(eventSinkClass);
        if (!eventMethod) {
            if (eventSinkRef) env->DeleteGlobalRef(eventSinkRef);
            throwJavaError(env, "Native player event sink is missing onPlayerEvent(String, Double).");
            return 0;
        }
    }

    auto player = std::make_shared<WindowsMpvWebPlayer>();
    player->lavfOptions = jstringToUtf8(env, lavfOptions);
    player->initialProgressFraction = initialProgressFraction;
    try {
        player->initialize(
            hostHwnd,
            sourceUrlText,
            headerLineValues,
            playWhenReady == JNI_TRUE,
            initialPositionMs,
            controlsPageUrlText,
            javaVm,
            decoderPriority,
            nvidiaRtxSuperResolutionEnabled == JNI_TRUE,
            nvidiaRtxHdrEnabled == JNI_TRUE,
            eventSinkRef,
            eventMethod,
            logMethod
        );
    } catch (const std::exception &error) {
        player->shutdown();
        throwJavaError(env, error.what());
        return 0;
    }

    return registerPlayer(player);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_warmupWebView2(JNIEnv *env, jobject, jstring controlsPageUrl) {
    std::string controlsPageUrlText = jstringToUtf8(env, controlsPageUrl);
    return startWebView2Warmup(controlsPageUrlText) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_shutdownWebView2Warmup(JNIEnv *, jobject) {
    stopWebView2Warmup();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowsDisplaySleepInhibited(JNIEnv *, jobject, jboolean inhibited) {
    return setDisplaySleepInhibited(inhibited == JNI_TRUE) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_dispose(JNIEnv *, jobject, jlong handle) {
    std::shared_ptr<WindowsMpvWebPlayer> player;
    {
        std::lock_guard<std::mutex> lock(gPlayerMutex);
        auto entry = gPlayers.extract(handle);
        if (entry.empty()) return;
        player = std::move(entry.mapped());
    }
    player->shutdown();
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_updateControls(JNIEnv *env, jobject, jlong handle, jstring controlsJson) {
    auto player = playerFromHandle(handle);
    std::string controlsJsonText = jstringToUtf8(env, controlsJson);
    if (player) player->updateControlsJson(controlsJsonText);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_createThumbnailer(
    JNIEnv *env, jobject, jstring sourceUrl, jobjectArray headerLines, jstring lavfOptions, jint
) {
    std::string source = jstringToUtf8(env, sourceUrl);
    if (source.empty()) return 0;
    std::string lavf = jstringToUtf8(env, lavfOptions);
    std::vector<std::string> headers = jstringArrayToVector(env, headerLines);
    try {
        SeekThumbnailer *thumbnailer = seekThumbnailerCreate(source, headers, lavf);
        return reinterpret_cast<jlong>(thumbnailer);
    } catch (...) {
        return 0;
    }
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_grabThumbnail(
    JNIEnv *env, jobject, jlong handle, jlong positionMs, jint width, jint height, jboolean exact
) {
    if (handle == 0) return nullptr;
    auto *thumbnailer = reinterpret_cast<SeekThumbnailer *>(handle);
    try {
        if (!seekThumbnailerGrab(thumbnailer, positionMs, width, height, exact == JNI_TRUE)) return nullptr;
    } catch (...) {
        return nullptr;
    }
    jsize size = (jsize)thumbnailer->pixels.size();
    jbyteArray result = env->NewByteArray(size);
    if (result && size > 0) {
        env->SetByteArrayRegion(result, 0, size, reinterpret_cast<const jbyte *>(thumbnailer->pixels.data()));
    }
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_disposeThumbnailer(JNIEnv *, jobject, jlong handle) {
    if (handle == 0) return;
    auto *thumbnailer = reinterpret_cast<SeekThumbnailer *>(handle);
    try {
        seekThumbnailerDispose(thumbnailer);
    } catch (...) {
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_sendSeekPreview(JNIEnv *env, jobject, jlong handle, jstring payloadJson) {
    auto player = playerFromHandle(handle);
    if (!player) return;
    std::string payload = jstringToUtf8(env, payloadJson);
    if (payload.empty()) return;
    player->sendSeekPreviewJson(payload);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_requestFocus(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    if (player) player->requestFocus();
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_beginWindowDrag(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    if (player) player->beginWindowDrag();
}

static LRESULT CALLBACK pipWindowSubclassProc(HWND hwnd, UINT message, WPARAM wParam, LPARAM lParam) {
    WNDPROC oldProc = reinterpret_cast<WNDPROC>(GetPropW(hwnd, L"NuvioPipOldProc"));

    if (message == WM_NCCALCSIZE) {
        return 0;
    }

    if (message == WM_NCHITTEST) {
        POINT pt = { GET_X_LPARAM(lParam), GET_Y_LPARAM(lParam) };
        RECT rc = {};
        GetWindowRect(hwnd, &rc);
        const int border = 8;
        bool left = (pt.x >= rc.left && pt.x < rc.left + border);
        bool right = (pt.x < rc.right && pt.x >= rc.right - border);
        bool top = (pt.y >= rc.top && pt.y < rc.top + border);
        bool bottom = (pt.y < rc.bottom && pt.y >= rc.bottom - border);

        if (top && left) return HTTOPLEFT;
        if (top && right) return HTTOPRIGHT;
        if (bottom && left) return HTBOTTOMLEFT;
        if (bottom && right) return HTBOTTOMRIGHT;
        if (left) return HTLEFT;
        if (right) return HTRIGHT;
        if (top) return HTTOP;
        if (bottom) return HTBOTTOM;
        return HTCLIENT;
    }

    if (message == WM_SIZING) {
        PRECT rc = reinterpret_cast<PRECT>(lParam);
        float ratio = 16.0f / 9.0f;
        HANDLE prop = GetPropW(hwnd, L"NuvioPipRatio");
        if (prop) {
            float r = static_cast<float>(reinterpret_cast<uintptr_t>(prop)) / 10000.0f;
            if (r > 0.05f) ratio = r;
        }

        int minWinW = 320;
        int minWinH = std::max<int>(180, static_cast<int>(std::round(minWinW / ratio)));

        int currentW = std::max<int>(1, rc->right - rc->left);
        int currentH = std::max<int>(1, rc->bottom - rc->top);

        switch (wParam) {
            case WMSZ_LEFT: {
                int winW = std::max<int>(minWinW, currentW);
                int winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                rc->left = rc->right - winW;
                rc->top = rc->bottom - winH;
                return TRUE;
            }
            case WMSZ_RIGHT: {
                int winW = std::max<int>(minWinW, currentW);
                int winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                rc->right = rc->left + winW;
                rc->bottom = rc->top + winH;
                return TRUE;
            }
            case WMSZ_TOP: {
                int winH = std::max<int>(minWinH, currentH);
                int winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                rc->top = rc->bottom - winH;
                rc->right = rc->left + winW;
                return TRUE;
            }
            case WMSZ_BOTTOM: {
                int winH = std::max<int>(minWinH, currentH);
                int winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                rc->bottom = rc->top + winH;
                rc->right = rc->left + winW;
                return TRUE;
            }
            case WMSZ_BOTTOMRIGHT: {
                int winW, winH;
                if ((float)currentW / (float)currentH > ratio) {
                    winW = std::max<int>(minWinW, currentW);
                    winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                } else {
                    winH = std::max<int>(minWinH, currentH);
                    winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                }
                rc->right = rc->left + winW;
                rc->bottom = rc->top + winH;
                return TRUE;
            }
            case WMSZ_BOTTOMLEFT: {
                int winW, winH;
                if ((float)currentW / (float)currentH > ratio) {
                    winW = std::max<int>(minWinW, currentW);
                    winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                } else {
                    winH = std::max<int>(minWinH, currentH);
                    winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                }
                rc->left = rc->right - winW;
                rc->bottom = rc->top + winH;
                return TRUE;
            }
            case WMSZ_TOPRIGHT: {
                int winW, winH;
                if ((float)currentW / (float)currentH > ratio) {
                    winW = std::max<int>(minWinW, currentW);
                    winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                } else {
                    winH = std::max<int>(minWinH, currentH);
                    winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                }
                rc->right = rc->left + winW;
                rc->top = rc->bottom - winH;
                return TRUE;
            }
            case WMSZ_TOPLEFT: {
                int winW, winH;
                if ((float)currentW / (float)currentH > ratio) {
                    winW = std::max<int>(minWinW, currentW);
                    winH = std::max<int>(minWinH, static_cast<int>(std::round(winW / ratio)));
                } else {
                    winH = std::max<int>(minWinH, currentH);
                    winW = std::max<int>(minWinW, static_cast<int>(std::round(winH * ratio)));
                }
                rc->left = rc->right - winW;
                rc->top = rc->bottom - winH;
                return TRUE;
            }
            default:
                break;
        }
    }

    if (message == WM_GETMINMAXINFO) {
        LPMINMAXINFO mmi = reinterpret_cast<LPMINMAXINFO>(lParam);
        mmi->ptMinTrackSize.x = 320;
        mmi->ptMinTrackSize.y = 180;
        return 0;
    }

    if (message == WM_ERASEBKGND) {
        HDC hdc = reinterpret_cast<HDC>(wParam);
        RECT rc = {};
        GetClientRect(hwnd, &rc);
        FillRect(hdc, &rc, static_cast<HBRUSH>(GetStockObject(BLACK_BRUSH)));
        return 1;
    }

    if (message == WM_ENTERSIZEMOVE) {
        HANDLE playerProp = GetPropW(hwnd, L"NuvioPipPlayer");
        if (playerProp) {
            jlong playerHandle = static_cast<jlong>(reinterpret_cast<intptr_t>(playerProp));
            auto player = playerFromHandle(playerHandle);
            if (player) {
                player->notifyNativeResizeStarted();
            }
        }
    }

    if (message == WM_WINDOWPOSCHANGED) {
        LRESULT res = oldProc ? CallWindowProcW(oldProc, hwnd, message, wParam, lParam)
                              : DefWindowProcW(hwnd, message, wParam, lParam);
        WINDOWPOS* wp = reinterpret_cast<WINDOWPOS*>(lParam);
        if (!(wp->flags & SWP_NOSIZE) && wp->cx > 0 && wp->cy > 0) {
            RECT clientRect = {};
            GetClientRect(hwnd, &clientRect);
            int w = clientRect.right - clientRect.left;
            int h = clientRect.bottom - clientRect.top;
            if (w > 0 && h > 0) {
                HANDLE playerProp = GetPropW(hwnd, L"NuvioPipPlayer");
                if (playerProp) {
                    jlong playerHandle = static_cast<jlong>(reinterpret_cast<intptr_t>(playerProp));
                    auto player = playerFromHandle(playerHandle);
                    if (player) {
                        player->syncNativeBounds(w, h);
                    }
                }
            }
        }
        return res;
    }

    if (message == WM_EXITSIZEMOVE) {
        LRESULT res = oldProc ? CallWindowProcW(oldProc, hwnd, message, wParam, lParam)
                              : DefWindowProcW(hwnd, message, wParam, lParam);
        HANDLE playerProp = GetPropW(hwnd, L"NuvioPipPlayer");
        if (playerProp) {
            jlong playerHandle = static_cast<jlong>(reinterpret_cast<intptr_t>(playerProp));
            auto player = playerFromHandle(playerHandle);
            if (player) {
                RECT clientRect = {};
                GetClientRect(hwnd, &clientRect);
                int w = clientRect.right - clientRect.left;
                int h = clientRect.bottom - clientRect.top;
                if (w > 0 && h > 0) {
                    player->syncNativeBounds(w, h);
                }
                player->notifyNativeResizeEnded();
                player->requestFocus();
            }
        }
        return res;
    }

    if (message == WM_NCDESTROY) {
        RemovePropW(hwnd, L"NuvioPipRatio");
        RemovePropW(hwnd, L"NuvioPipPlayer");
        RemovePropW(hwnd, L"NuvioPipOldProc");
        if (oldProc) {
            SetWindowLongPtrW(hwnd, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(oldProc));
            return CallWindowProcW(oldProc, hwnd, message, wParam, lParam);
        }
        return DefWindowProcW(hwnd, message, wParam, lParam);
    }

    if (oldProc) {
        return CallWindowProcW(oldProc, hwnd, message, wParam, lParam);
    }
    return DefWindowProcW(hwnd, message, wParam, lParam);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowResizable(
    JNIEnv *, jobject, jlong windowHwnd, jboolean enabled
) {
    HWND window = (HWND)(intptr_t)windowHwnd;
    if (!window || !IsWindow(window)) return;
    LONG_PTR style = GetWindowLongPtrW(window, GWL_STYLE);
    if (enabled == JNI_TRUE) {
        style |= (WS_THICKFRAME | WS_CLIPCHILDREN);
        style &= ~(WS_CAPTION | WS_SYSMENU | WS_MAXIMIZEBOX | WS_MINIMIZEBOX);
        if (!GetPropW(window, L"NuvioPipOldProc")) {
            WNDPROC oldProc = reinterpret_cast<WNDPROC>(
                SetWindowLongPtrW(window, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(pipWindowSubclassProc))
            );
            if (oldProc) {
                SetPropW(window, L"NuvioPipOldProc", reinterpret_cast<HANDLE>(oldProc));
            }
        }
        MARGINS margins = { 1, 1, 1, 1 };
        DwmExtendFrameIntoClientArea(window, &margins);
        DWORD cornerPreference = kDwmwcpRound;
        setDwmWindowAttribute(window, kDwmwaWindowCornerPreference, &cornerPreference, sizeof(cornerPreference));
        COLORREF borderColor = RGB(65, 65, 65);
        setDwmWindowAttribute(window, kDwmwaBorderColor, &borderColor, sizeof(borderColor));
        COLORREF captionColor = RGB(0, 0, 0);
        setDwmWindowAttribute(window, kDwmwaCaptionColor, &captionColor, sizeof(captionColor));
    } else {
        style &= ~(WS_THICKFRAME | WS_MAXIMIZEBOX | WS_MINIMIZEBOX);
        WNDPROC oldProc = reinterpret_cast<WNDPROC>(GetPropW(window, L"NuvioPipOldProc"));
        if (oldProc) {
            SetWindowLongPtrW(window, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(oldProc));
            RemovePropW(window, L"NuvioPipOldProc");
        }
        RemovePropW(window, L"NuvioPipPlayer");
        RemovePropW(window, L"NuvioPipRatio");
    }
    SetWindowLongPtrW(window, GWL_STYLE, style);
    SetWindowPos(window, nullptr, 0, 0, 0, 0,
        SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE | SWP_FRAMECHANGED);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowAspectRatio(
    JNIEnv *, jobject, jlong windowHwnd, jfloat ratio
) {
    HWND window = (HWND)(intptr_t)windowHwnd;
    if (!window || !IsWindow(window)) return;
    if (ratio <= 0.05f) return;
    uintptr_t ratioInt = static_cast<uintptr_t>(std::round(ratio * 10000.0f));
    SetPropW(window, L"NuvioPipRatio", reinterpret_cast<HANDLE>(ratioInt));
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_layoutNativeSubviews(
    JNIEnv *, jobject, jlong handle
) {
    auto player = playerFromHandle(handle);
    if (player) {
        player->layoutNativeSubviewsAsync();
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_reparentSurfaceNative(JNIEnv *, jobject, jlong handle, jlong hostViewPtr) {
    auto player = playerFromHandle(handle);
    if (player) {
        HWND host = (HWND)(intptr_t)hostViewPtr;
        if (host && IsWindow(host)) {
            HWND rootWindow = GetAncestor(host, GA_ROOT);
            if (rootWindow && IsWindow(rootWindow) && GetPropW(rootWindow, L"NuvioPipOldProc")) {
                SetPropW(rootWindow, L"NuvioPipPlayer", reinterpret_cast<HANDLE>(static_cast<intptr_t>(handle)));
            }
        }
        player->reparentSurface(host);
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setPaused(JNIEnv *, jobject, jlong handle, jboolean paused) {
    auto player = playerFromHandle(handle);
    if (player) player->setPaused(paused == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_seekTo(JNIEnv *, jobject, jlong handle, jlong positionMs) {
    auto player = playerFromHandle(handle);
    if (player) player->seekToMilliseconds(positionMs);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_seekBy(JNIEnv *, jobject, jlong handle, jlong offsetMs) {
    auto player = playerFromHandle(handle);
    if (player) player->seekByMilliseconds(offsetMs);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSpeed(JNIEnv *, jobject, jlong handle, jfloat speed) {
    auto player = playerFromHandle(handle);
    if (player) player->setSpeed(speed);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_adjustVolume(JNIEnv *, jobject, jlong handle, jfloat delta) {
    auto player = playerFromHandle(handle);
    if (player) player->adjustVolume(delta);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setVolume(JNIEnv *, jobject, jlong handle, jfloat level) {
    auto player = playerFromHandle(handle);
    if (player) player->setVolume(level);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_durationMs(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? player->durationMs() : 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_positionMs(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? player->positionMs() : 0;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_bufferedPositionMs(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? player->bufferedPositionMs() : 0;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isLoading(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player && player->isLoading() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isEnded(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player && player->isEnded() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_isPaused(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return !player || player->isPaused() ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_speed(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? (jfloat)player->speed() : 1.0f;
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_volume(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return player ? (jfloat)player->volume() : 1.0f;
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setResizeMode(JNIEnv *, jobject, jlong handle, jint mode) {
    auto player = playerFromHandle(handle);
    if (player) player->setResizeMode(mode);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_audioTracksJson(JNIEnv *env, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return newJavaStringUtf8(env, player ? player->audioTracksJson() : "[]");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_stringProperty(JNIEnv *env, jobject, jlong handle, jstring name) {
    auto player = playerFromHandle(handle);
    return newJavaStringUtf8(env, player ? player->mpvStringProperty(jstringToUtf8(env, name).c_str()) : "");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_subtitleTracksJson(JNIEnv *env, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    return newJavaStringUtf8(env, player ? player->subtitleTracksJson() : "[]");
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_selectAudioTrack(JNIEnv *, jobject, jlong handle, jint trackId) {
    auto player = playerFromHandle(handle);
    if (player) player->selectAudioTrackId(trackId);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setAudioLanguages(JNIEnv *env, jobject, jlong handle, jstring languages) {
    auto player = playerFromHandle(handle);
    if (player) player->setAudioLanguages(jstringToUtf8(env, languages));
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_selectSubtitleTrack(JNIEnv *, jobject, jlong handle, jint trackId) {
    auto player = playerFromHandle(handle);
    if (player) player->selectSubtitleTrackId(trackId);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_addSubtitleUrl(JNIEnv *env, jobject, jlong handle, jstring url) {
    auto player = playerFromHandle(handle);
    if (player) player->addSubtitleUrl(jstringToUtf8(env, url));
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_clearExternalSubtitles(JNIEnv *, jobject, jlong handle) {
    auto player = playerFromHandle(handle);
    if (player) player->removeExternalSubtitles();
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_clearExternalSubtitlesAndSelect(JNIEnv *, jobject, jlong handle, jint trackId) {
    auto player = playerFromHandle(handle);
    if (player) player->removeExternalSubtitlesAndSelect(trackId);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_applyWindowChrome(
    JNIEnv *,
    jobject,
    jlong windowHwnd,
    jboolean darkMode,
    jint captionColorRgb,
    jint borderColorRgb,
    jint textColorRgb
) {
    HWND hwnd = (HWND)(intptr_t)windowHwnd;
    applyDwmWindowChrome(
        hwnd,
        darkMode == JNI_TRUE,
        rgbIntToColorRef(captionColorRgb),
        rgbIntToColorRef(borderColorRgb),
        rgbIntToColorRef(textColorRgb)
    );

    // The window's default class brush is white, so any region Windows erases before Skia
    // repaints it flashes white. Erase to black instead; against the near-black UI it is
    // invisible even if a repaint lags.
    if (hwnd && IsWindow(hwnd)) {
        SetClassLongPtrW(hwnd, GCLP_HBRBACKGROUND, (LONG_PTR)GetStockObject(BLACK_BRUSH));
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setWindowBorderlessFullscreen(
    JNIEnv *,
    jobject,
    jlong windowHwnd,
    jboolean fullscreen,
    jint x,
    jint y,
    jint width,
    jint height
) {
    setBorderlessFullscreen(
        (HWND)(intptr_t)windowHwnd,
        fullscreen == JNI_TRUE,
        x,
        y,
        width,
        height
    );
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleVisible(JNIEnv *, jobject, jlong handle, jboolean visible) {
    auto player = playerFromHandle(handle);
    if (player) player->setSubtitleVisible(visible == JNI_TRUE);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleDelayMs(JNIEnv *, jobject, jlong handle, jint delayMs) {
    auto player = playerFromHandle(handle);
    if (player) player->setSubtitleDelayMs(delayMs);
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_applySubtitleStyle(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring textColor,
    jstring backgroundColor,
    jstring outlineColor,
    jfloat outlineSize,
    jboolean bold,
    jfloat fontSize,
    jint subPos,
    jboolean useLibass,
    jboolean stripSdh
) {
    auto player = playerFromHandle(handle);
    if (!player) return;
    player->applySubtitleStyle(
        jstringToUtf8(env, textColor),
        jstringToUtf8(env, backgroundColor),
        jstringToUtf8(env, outlineColor),
        outlineSize,
        bold == JNI_TRUE,
        fontSize,
        subPos,
        useLibass == JNI_TRUE,
        stripSdh == JNI_TRUE
    );
}

extern "C" JNIEXPORT void JNICALL
Java_com_nuvio_app_features_player_desktop_NativePlayerBridge_setSubtitleAppearance(
    JNIEnv *env,
    jobject,
    jlong handle,
    jstring font,
    jstring fontsDir,
    jstring shadowColor,
    jfloat shadowOffset,
    jfloat shadowBlur
) {
    auto player = playerFromHandle(handle);
    if (!player) return;
    player->applySubtitleAppearance(
        jstringToUtf8(env, font),
        jstringToUtf8(env, fontsDir),
        jstringToUtf8(env, shadowColor),
        shadowOffset,
        shadowBlur
    );
}
