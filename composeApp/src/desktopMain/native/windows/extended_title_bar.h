#pragma once

#include <windows.h>
#include <windowsx.h>
#include <commctrl.h>

namespace nuvio {
constexpr wchar_t originalProcKey[] = L"Nuvio.ExtendedTitleBar.OriginalProc";

constexpr wchar_t dragSizeKey[] = L"Nuvio.ExtendedTitleBar.DragSize";

constexpr wchar_t searchStartKey[] = L"Nuvio.ExtendedTitleBar.SearchStart";
constexpr wchar_t searchEndKey[] = L"Nuvio.ExtendedTitleBar.SearchEnd";

inline const UINT updateDragSurface = RegisterWindowMessageW(L"Nuvio.UpdateDragSurface");

inline LRESULT captionHit(HWND hwnd, POINT point) {
    ScreenToClient(hwnd, &point);
    if (!IsZoomed(hwnd)) {
        RECT client;
        GetClientRect(hwnd, &client);
        const int grip = MulDiv(5, GetDpiForWindow(hwnd), 96);
        if (point.y < grip) {
            if (point.x < grip) return HTTOPLEFT;
            if (point.x >= client.right - grip) return HTTOPRIGHT;
            return HTTOP;
        }
    }
    const auto start = reinterpret_cast<ULONG_PTR>(GetPropW(hwnd, searchStartKey));
    const auto end = reinterpret_cast<ULONG_PTR>(GetPropW(hwnd, searchEndKey));
    const RECT search{LOWORD(start), HIWORD(start), LOWORD(end), HIWORD(end)};
    if (PtInRect(&search, point)) return HTCLIENT;
    const auto size = reinterpret_cast<ULONG_PTR>(GetPropW(hwnd, dragSizeKey));
    return point.x >= 0 && point.y >= 0 && point.x < LOWORD(size) && point.y < HIWORD(size) ? HTCAPTION : HTCLIENT;
}

// The heavyweight AWT canvas is hit before the frame. Pass only the caption
// through to its parent so Windows can start its normal move/restore loop.
inline LRESULT CALLBACK surfaceProc(HWND child, UINT msg, WPARAM wp, LPARAM lp,
                                    UINT_PTR id, DWORD_PTR data) {
    const auto frame = reinterpret_cast<HWND>(data);
    if (msg == WM_NCHITTEST && (GetWindowLongPtrW(frame, GWL_STYLE) & WS_CAPTION) == WS_CAPTION &&
        captionHit(frame, {GET_X_LPARAM(lp), GET_Y_LPARAM(lp)}) != HTCLIENT) {
        return HTTRANSPARENT;
    }
    if (msg == WM_NCDESTROY) RemoveWindowSubclass(child, surfaceProc, id);
    return DefSubclassProc(child, msg, wp, lp);
}

inline BOOL CALLBACK installSurfaceProc(HWND child, LPARAM frame) {
    if (GetWindowThreadProcessId(child, nullptr) == GetCurrentThreadId()) {
        SetWindowSubclass(child, surfaceProc, 1, static_cast<DWORD_PTR>(frame));
    }
    return TRUE;
}

inline LRESULT CALLBACK titleBarProc(HWND hwnd, UINT msg, WPARAM wp, LPARAM lp) {
    auto original = reinterpret_cast<WNDPROC>(GetPropW(hwnd, originalProcKey));
    if (msg == updateDragSurface) {
        // SetWindowSubclass must run on the owning AWT thread.
        EnumChildWindows(hwnd, installSurfaceProc, reinterpret_cast<LPARAM>(hwnd));
        return 0;
    }
    // Borderless fullscreen removes WS_CAPTION. Let AWT handle that frame unchanged.
    if ((GetWindowLongPtrW(hwnd, GWL_STYLE) & WS_CAPTION) == WS_CAPTION) {
        if (msg == WM_NCCALCSIZE) {
            // Both forms of lParam start with the proposed window rectangle.
            auto rect = reinterpret_cast<RECT*>(lp);
            const RECT outer = *rect;
            CallWindowProcW(original, hwnd, msg, wp, lp);
            // Only a maximized frame extends beyond the monitor work area.
            rect->top = outer.top + (IsZoomed(hwnd) ? rect->left - outer.left : 0);
            return 0;
        }
        if (msg == WM_NCHITTEST) {
            POINT point{GET_X_LPARAM(lp), GET_Y_LPARAM(lp)};
            RECT client;
            GetClientRect(hwnd, &client);
            MapWindowPoints(hwnd, nullptr, reinterpret_cast<POINT*>(&client), 2);
            if (PtInRect(&client, point)) return captionHit(hwnd, point);
        }
    }
    if (msg == WM_NCDESTROY) {
        SetWindowLongPtrW(hwnd, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(original));
        RemovePropW(hwnd, searchStartKey);
        RemovePropW(hwnd, searchEndKey);
        RemovePropW(hwnd, dragSizeKey);
        RemovePropW(hwnd, originalProcKey);
    }
    return CallWindowProcW(original, hwnd, msg, wp, lp);
}

inline bool extendContentIntoTitleBar(HWND hwnd) {
    if (!IsWindow(hwnd)) return false;
    if (GetPropW(hwnd, originalProcKey)) return true;
    auto original = GetWindowLongPtrW(hwnd, GWLP_WNDPROC);
    if (!original || !SetPropW(hwnd, originalProcKey, reinterpret_cast<HANDLE>(original))) return false;
    if (!SetWindowLongPtrW(hwnd, GWLP_WNDPROC, reinterpret_cast<LONG_PTR>(titleBarProc))) {
        RemovePropW(hwnd, originalProcKey);
        return false;
    }
    if (SetWindowPos(hwnd, nullptr, 0, 0, 0, 0,
            SWP_FRAMECHANGED | SWP_NOMOVE | SWP_NOSIZE | SWP_NOZORDER | SWP_NOACTIVATE)) {
        return true;
    }
    SetWindowLongPtrW(hwnd, GWLP_WNDPROC, original);
    RemovePropW(hwnd, originalProcKey);
    return false;
}
} // namespace nuvio
