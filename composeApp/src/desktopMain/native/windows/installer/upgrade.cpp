#include <windows.h>
#include <msiquery.h>
#include <shlobj.h>
#include <wrl/client.h>
#include <string>
#include <vector>

using Microsoft::WRL::ComPtr;

namespace {
constexpr wchar_t productKey[] = L"SOFTWARE\\Nuvio Media\\Nuvio";
constexpr wchar_t cleanupValue[] = L"RM_RF48431AECBD69377EA800D62616352F20";

LSTATUS disableCleanup(HKEY product, const wchar_t* version) {
    HKEY key;
    auto result = RegOpenKeyExW(product, version, 0, KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_WOW64_64KEY, &key);
    if (result != ERROR_SUCCESS) return result;

    result = RegDeleteValueW(key, cleanupValue);
    if (result == ERROR_SUCCESS || result == ERROR_FILE_NOT_FOUND) {
        const auto check = RegQueryValueExW(key, cleanupValue, nullptr, nullptr, nullptr, nullptr);
        result = check == ERROR_FILE_NOT_FOUND ? ERROR_SUCCESS : ERROR_ACCESS_DENIED;
    }
    RegCloseKey(key);
    return result;
}

LSTATUS disableLegacyCleanup() {
    HKEY product;
    auto result = RegOpenKeyExW(HKEY_LOCAL_MACHINE, productKey, 0, KEY_ENUMERATE_SUB_KEYS | KEY_WOW64_64KEY, &product);
    if (result == ERROR_FILE_NOT_FOUND) return ERROR_SUCCESS;
    if (result != ERROR_SUCCESS) return result;

    for (DWORD index = 0; ; ++index) {
        wchar_t version[256];
        DWORD size = ARRAYSIZE(version);
        result = RegEnumKeyExW(product, index, version, &size, nullptr, nullptr, nullptr, nullptr);
        if (result == ERROR_NO_MORE_ITEMS) {
            result = ERROR_SUCCESS;
            break;
        }
        if (result != ERROR_SUCCESS) break;
        result = disableCleanup(product, version);
        if (result != ERROR_SUCCESS) break;
    }
    RegCloseKey(product);
    return result;
}

struct ComScope {
    HRESULT result = CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);
    ~ComScope() { if (SUCCEEDED(result)) CoUninitialize(); }
};

std::vector<std::wstring> sharedShortcuts() {
    std::vector<std::wstring> paths;
    const auto add = [&](REFKNOWNFOLDERID folder, const wchar_t* name) {
        PWSTR root = nullptr;
        if (SUCCEEDED(SHGetKnownFolderPath(folder, 0, nullptr, &root))) {
            const auto path = std::wstring(root) + name;
            if (GetFileAttributesW(path.c_str()) != INVALID_FILE_ATTRIBUTES) paths.push_back(path);
        }
        CoTaskMemFree(root);
    };
    add(FOLDERID_PublicDesktop, L"\\Nuvio.lnk");
    add(FOLDERID_CommonPrograms, L"\\Nuvio\\Nuvio.lnk");
    return paths;
}

ComPtr<IShellLinkW> openShortcut(const std::wstring& path, DWORD mode) {
    ComPtr<IShellLinkW> link;
    ComPtr<IPersistFile> file;
    if (FAILED(CoCreateInstance(CLSID_ShellLink, nullptr, CLSCTX_INPROC_SERVER, IID_PPV_ARGS(&link))) ||
        FAILED(link.As(&file)) || FAILED(file->Load(path.c_str(), mode))) return nullptr;
    return link;
}

std::wstring shortcutIcon() {
    for (const auto& path : sharedShortcuts()) {
        const auto link = openShortcut(path, STGM_READ);
        wchar_t icon[MAX_PATH] = {};
        int index = 0;
        if (link && link->GetIconLocation(icon, ARRAYSIZE(icon), &index) == S_OK && icon[0] &&
            GetFileAttributesW(icon) != INVALID_FILE_ATTRIBUTES) return icon;
    }
    return {};
}

void setShortcutIcon(const std::wstring& icon) {
    for (const auto& path : sharedShortcuts()) {
        const auto link = openShortcut(path, STGM_READWRITE);
        ComPtr<IPersistFile> file;
        if (link && SUCCEEDED(link->SetIconLocation(icon.c_str(), 0)) && SUCCEEDED(link.As(&file))) {
            file->Save(path.c_str(), TRUE);
        }
    }
}

std::wstring property(MSIHANDLE install, const wchar_t* name) {
    wchar_t empty[1] = {};
    DWORD size = 0;
    if (MsiGetPropertyW(install, name, empty, &size) != ERROR_MORE_DATA) return {};
    std::wstring value(++size, L'\0');
    if (MsiGetPropertyW(install, name, &value[0], &size) != ERROR_SUCCESS) return {};
    value.resize(size);
    return value;
}
}

extern "C" __declspec(dllexport) UINT __stdcall DisableLegacyCleanup(MSIHANDLE install) {
    const auto result = disableLegacyCleanup();
    if (result == ERROR_SUCCESS) return ERROR_SUCCESS;

    PMSIHANDLE message = MsiCreateRecord(1);
    MsiRecordSetStringW(message, 0, L"Setup stopped to protect your files. The previous installation could not be updated safely (Windows error [1]). Please contact support before uninstalling.");
    MsiRecordSetInteger(message, 1, result);
    MsiProcessMessage(install, INSTALLMESSAGE_ERROR, message);
    return ERROR_INSTALL_FAILURE;
}

extern "C" __declspec(dllexport) UINT __stdcall SaveShortcutIcon(MSIHANDLE install) {
    ComScope com;
    const auto icon = shortcutIcon();
    if (!icon.empty()) MsiSetPropertyW(install, L"RestoreShortcutIcon", icon.c_str());
    return ERROR_SUCCESS;
}

extern "C" __declspec(dllexport) UINT __stdcall RestoreShortcutIcon(MSIHANDLE install) {
    ComScope com;
    const auto icon = property(install, L"CustomActionData");
    if (!icon.empty()) setShortcutIcon(icon);
    return ERROR_SUCCESS;
}
