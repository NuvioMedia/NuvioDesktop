#include <windows.h>
#include <msiquery.h>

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
