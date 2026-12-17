// iso226_setup.cpp - single-file installer + controller for the ISO 226 loudness APO.
// The driver DLL (iso226_apo.dll) is embedded as resource 101. Needs admin (see manifest).
//
//   * Sliders write HKLM\SOFTWARE\ISO226APO (the APO live-reloads them)
//   * "Attach" extracts + registers the DLL, backs up and then sets the per-endpoint
//     effect keys under MMDevices\Audio\Render\{id}\FxProperties, restarts Windows Audio
//   * "Uninstall" restores the backed-up values and unregisters the DLL
//
#define UNICODE
#define _UNICODE
#define NOMINMAX
#include <windows.h>
#include <windowsx.h>
#include <commctrl.h>
#include <aclapi.h>
#include <shellapi.h>
#include <sddl.h>
#include <mmdeviceapi.h>
#include <endpointvolume.h>

#include <algorithm>
#include <string>
#include <vector>

#include "iso226_dsp.h"
#include "vinyl_dsp.h"

#define IDR_APO_DLL 101

static const wchar_t* CLSID_STR   = L"{48A686E6-241A-428D-B4B5-677587FBA0A1}";
static const wchar_t* RENDER      = L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\MMDevices\\Audio\\Render";
static const wchar_t* SETTINGS    = L"SOFTWARE\\ISO226APO";
static const wchar_t* BACKUP      = L"SOFTWARE\\ISO226APO\\Backup";
static const wchar_t* CLSID_INPROC = L"SOFTWARE\\Classes\\CLSID\\{48A686E6-241A-428D-B4B5-677587FBA0A1}\\InprocServer32";
static const wchar_t* PK_STREAM   = L"{d04e05a6-594b-4fb6-a80d-01af5eed7d1d},5";  // PKEY_FX_StreamEffectClsid
static const wchar_t* PK_SFXMODES = L"{d3993a3f-99c2-4402-b5ec-a92a0367664b},5";  // PKEY_SFX_ProcessingModes_Supported_For_Streaming
static const wchar_t* PK_PREMIX   = L"{d04e05a6-594b-4fb6-a80d-01af5eed7d1d},1";  // PKEY_FX_PreMixEffectClsid (legacy)
static const wchar_t* PK_NAME     = L"{a45c254e-df1c-4efd-8020-67d146a850e0},14"; // friendly name
static const wchar_t* PK_DESC     = L"{a45c254e-df1c-4efd-8020-67d146a850e0},2";  // device description
static const wchar_t* MODE_DEFAULT = L"{C18E2F7E-933D-4965-B7D1-1EEF228D2AF3}";   // AUDIO_SIGNALPROCESSINGMODE_DEFAULT
static const wchar_t* SLOT_NAMES[3] = {PK_STREAM, PK_SFXMODES, PK_PREMIX};

static const REGSAM W64 = KEY_WOW64_64KEY;

// ------------------------------------------------------------------ registry helpers
static std::wstring GetStr(const std::wstring& sub, const wchar_t* name) {
    HKEY k;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, sub.c_str(), 0, KEY_READ | W64, &k) != ERROR_SUCCESS) return L"";
    wchar_t buf[512];
    DWORD sz = sizeof(buf) - sizeof(wchar_t), type = 0;
    std::wstring out;
    if (RegQueryValueExW(k, name, nullptr, &type, (LPBYTE)buf, &sz) == ERROR_SUCCESS &&
        (type == REG_SZ || type == REG_EXPAND_SZ)) {
        buf[sz / sizeof(wchar_t)] = 0;
        out = buf;
    }
    RegCloseKey(k);
    return out;
}
static DWORD GetDw(const wchar_t* sub, const wchar_t* name, DWORD def) {
    HKEY k;
    DWORD v = def, sz = sizeof(v), type = 0;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, sub, 0, KEY_READ | W64, &k) == ERROR_SUCCESS) {
        if (RegQueryValueExW(k, name, nullptr, &type, (LPBYTE)&v, &sz) != ERROR_SUCCESS || type != REG_DWORD) v = def;
        RegCloseKey(k);
    }
    return v;
}
static bool SetDwAll(const int* vals) {
    static const wchar_t* names[18] = {L"ListenDb", L"RefDb", L"StrengthPct", L"LimitDb", L"Enabled", L"Extrapolate", L"KeepLevel",
                                       L"VinylEnabled", L"VinylAmountPct", L"VinylMonoHz", L"VinylWarmthPct", L"HoldTreble",
                                       L"FollowVolume", L"VinylNoisePct", L"VinylWowPct", L"PreGainCutDb", L"VocalEnabled", L"VocalAmountPct"};
    HKEY k;
    // open asking for set-value only (all a standard user is granted); create it only if it's missing
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, SETTINGS, 0, KEY_SET_VALUE | W64, &k) != ERROR_SUCCESS &&
        RegCreateKeyExW(HKEY_LOCAL_MACHINE, SETTINGS, 0, nullptr, 0, KEY_SET_VALUE | W64, nullptr, &k, nullptr) != ERROR_SUCCESS)
        return false;
    for (int i = 0; i < 18; ++i) {
        DWORD v = (DWORD)vals[i];
        RegSetValueExW(k, names[i], 0, REG_DWORD, (const BYTE*)&v, sizeof(v));
    }
    RegCloseKey(k);
    return true;
}

// ------------------------------------------------------------------ running without administrator rights
// The program runs as the user (asInvoker since v15: it used to require administrator, so Windows
// asked every time it was opened). Moving a slider only writes the settings key, which every user may
// write (granted below by anything that runs elevated: the installer, Attach, Uninstall). Attaching,
// detaching and the driver itself need administrator rights: for those the program starts a copy of
// itself elevated (one UAC prompt), with the work as command-line arguments, and waits for it.
static bool IsElevated() {
    HANDLE t = nullptr;
    TOKEN_ELEVATION e = {};
    DWORD n = 0;
    bool r = false;
    if (OpenProcessToken(GetCurrentProcess(), TOKEN_QUERY, &t)) {
        if (GetTokenInformation(t, TokenElevation, &e, sizeof(e), &n)) r = e.TokenIsElevated != 0;
        CloseHandle(t);
    }
    return r;
}

// Lets every user set (only) the slider values: an ACE for BUILTIN\Users on HKLM\SOFTWARE\ISO226APO
// itself, not inherited, so the Backup key below it (what Uninstall writes back into Windows' device
// settings) stays administrators-only. The driver clamps every value it reads. Needs elevation.
static bool GrantSettingsAccess() {
    HKEY k;
    if (RegCreateKeyExW(HKEY_LOCAL_MACHINE, SETTINGS, 0, nullptr, 0, READ_CONTROL | WRITE_DAC | W64, nullptr, &k, nullptr) != ERROR_SUCCESS)
        return false;
    bool ok = false;
    PACL old = nullptr, nacl = nullptr;
    PSECURITY_DESCRIPTOR sd = nullptr;
    if (GetSecurityInfo(k, SE_REGISTRY_KEY, DACL_SECURITY_INFORMATION, nullptr, nullptr, &old, nullptr, &sd) == ERROR_SUCCESS) {
        BYTE sidb[SECURITY_MAX_SID_SIZE];
        DWORD sl = sizeof(sidb);
        if (CreateWellKnownSid(WinBuiltinUsersSid, nullptr, sidb, &sl)) {
            EXPLICIT_ACCESSW ea = {};
            ea.grfAccessPermissions = KEY_QUERY_VALUE | KEY_SET_VALUE | KEY_NOTIFY | READ_CONTROL;
            ea.grfAccessMode = GRANT_ACCESS;
            ea.grfInheritance = NO_INHERITANCE;
            ea.Trustee.TrusteeForm = TRUSTEE_IS_SID;
            ea.Trustee.TrusteeType = TRUSTEE_IS_WELL_KNOWN_GROUP;
            ea.Trustee.ptstrName = (LPWSTR)sidb;
            if (SetEntriesInAclW(1, &ea, old, &nacl) == ERROR_SUCCESS)
                ok = SetSecurityInfo(k, SE_REGISTRY_KEY, DACL_SECURITY_INFORMATION, nullptr, nullptr, nacl, nullptr) == ERROR_SUCCESS;
        }
    }
    if (nacl) LocalFree(nacl);
    if (sd) LocalFree(sd);
    RegCloseKey(k);
    return ok;
}

// Runs this exe elevated with `args` and waits; -1 if the user said no at the UAC prompt (or it failed).
static int RunElevated(HWND owner, const std::wstring& args) {
    wchar_t exe[MAX_PATH];
    GetModuleFileNameW(nullptr, exe, MAX_PATH);
    SHELLEXECUTEINFOW si = {sizeof(si)};
    si.fMask = SEE_MASK_NOCLOSEPROCESS | SEE_MASK_NOASYNC;
    si.hwnd = owner;
    si.lpVerb = L"runas";
    si.lpFile = exe;
    si.lpParameters = args.c_str();
    si.nShow = SW_HIDE;
    if (!ShellExecuteExW(&si) || !si.hProcess) return -1;
    // keep the window painting while the elevated copy works (it restarts Windows Audio: seconds)
    bool quit = false;
    int quitCode = 0;
    for (;;) {
        DWORD r = MsgWaitForMultipleObjects(1, &si.hProcess, FALSE, INFINITE, QS_ALLINPUT);
        if (r == WAIT_OBJECT_0) break;
        MSG m;
        while (PeekMessageW(&m, nullptr, 0, 0, PM_REMOVE)) {
            if (m.message == WM_QUIT) { quit = true; quitCode = (int)m.wParam; continue; }
            TranslateMessage(&m);
            DispatchMessageW(&m);
        }
    }
    if (quit) PostQuitMessage(quitCode);
    DWORD code = (DWORD)-1;
    GetExitCodeProcess(si.hProcess, &code);
    CloseHandle(si.hProcess);
    return (int)code;
}

// A temp file the elevated copy writes its report to (it runs as the same user, so it can).
static std::wstring ReportPath() {
    wchar_t t[MAX_PATH];
    GetTempPathW(MAX_PATH, t);
    return std::wstring(t) + L"iso226_report.txt";
}
static void WriteText(const std::wstring& path, const std::wstring& text) {
    HANDLE f = CreateFileW(path.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f == INVALID_HANDLE_VALUE) return;
    DWORD w;
    WriteFile(f, text.data(), (DWORD)(text.size() * sizeof(wchar_t)), &w, nullptr);
    CloseHandle(f);
}
static std::wstring ReadText(const std::wstring& path) {
    HANDLE f = CreateFileW(path.c_str(), GENERIC_READ, FILE_SHARE_READ, nullptr, OPEN_EXISTING, 0, nullptr);
    if (f == INVALID_HANDLE_VALUE) return L"";
    DWORD sz = GetFileSize(f, nullptr), r = 0;
    std::wstring s(sz / sizeof(wchar_t), L'\0');
    if (sz) ReadFile(f, &s[0], sz, &r, nullptr);
    CloseHandle(f);
    DeleteFileW(path.c_str());
    return s;
}
static bool KeyExists(const std::wstring& sub) {
    HKEY k;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, sub.c_str(), 0, KEY_READ | W64, &k) != ERROR_SUCCESS) return false;
    RegCloseKey(k);
    return true;
}
static bool ApoRegistered() { return KeyExists(CLSID_INPROC); }

// ------------------------------------------------------------------ ownership (protected MMDevices keys)
static void EnablePriv(const wchar_t* name) {
    HANDLE tok;
    if (!OpenProcessToken(GetCurrentProcess(), TOKEN_ADJUST_PRIVILEGES | TOKEN_QUERY, &tok)) return;
    TOKEN_PRIVILEGES tp = {};
    tp.PrivilegeCount = 1;
    tp.Privileges[0].Attributes = SE_PRIVILEGE_ENABLED;
    if (LookupPrivilegeValueW(nullptr, name, &tp.Privileges[0].Luid))
        AdjustTokenPrivileges(tok, FALSE, &tp, 0, nullptr, nullptr);
    CloseHandle(tok);
}

// Make BUILTIN\Administrators owner of HKLM\<sub> and give it full control.
static bool TakeOwnership(const std::wstring& sub) {
    std::wstring p = L"MACHINE\\" + sub;
    PSID admins = nullptr;
    if (!ConvertStringSidToSidW(L"BA", &admins)) return false;
    bool ok = SetNamedSecurityInfoW((LPWSTR)p.c_str(), SE_REGISTRY_KEY, OWNER_SECURITY_INFORMATION,
                                    admins, nullptr, nullptr, nullptr) == ERROR_SUCCESS;
    if (ok) {
        PACL oldDacl = nullptr;
        PSECURITY_DESCRIPTOR sd = nullptr;
        if (GetNamedSecurityInfoW((LPWSTR)p.c_str(), SE_REGISTRY_KEY, DACL_SECURITY_INFORMATION, nullptr,
                                  nullptr, &oldDacl, nullptr, &sd) == ERROR_SUCCESS) {
            EXPLICIT_ACCESSW ea = {};
            ea.grfAccessPermissions = KEY_ALL_ACCESS;
            ea.grfAccessMode = GRANT_ACCESS;
            ea.grfInheritance = SUB_CONTAINERS_AND_OBJECTS_INHERIT;
            ea.Trustee.TrusteeForm = TRUSTEE_IS_SID;
            ea.Trustee.TrusteeType = TRUSTEE_IS_GROUP;
            ea.Trustee.ptstrName = (LPWSTR)admins;
            PACL newDacl = nullptr;
            if (SetEntriesInAclW(1, &ea, oldDacl, &newDacl) == ERROR_SUCCESS) {
                ok = SetNamedSecurityInfoW((LPWSTR)p.c_str(), SE_REGISTRY_KEY, DACL_SECURITY_INFORMATION,
                                           nullptr, nullptr, newDacl, nullptr) == ERROR_SUCCESS;
                LocalFree(newDacl);
            } else ok = false;
            LocalFree(sd);
        } else ok = false;
    }
    LocalFree(admins);
    return ok;
}

// ------------------------------------------------------------------ endpoints
struct Endpoint {
    std::wstring id, name;
    bool attached = false;
};

static std::vector<Endpoint> ListEndpoints() {
    std::vector<Endpoint> out;
    HKEY root;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, RENDER, 0, KEY_READ | W64, &root) != ERROR_SUCCESS) return out;
    wchar_t id[256];
    for (DWORD i = 0;; ++i) {
        DWORD n = 256;
        if (RegEnumKeyExW(root, i, id, &n, nullptr, nullptr, nullptr, nullptr) != ERROR_SUCCESS) break;
        std::wstring sub = std::wstring(RENDER) + L"\\" + id;
        if (GetDw(sub.c_str(), L"DeviceState", 0) != 1) continue;  // 1 = active
        Endpoint e;
        e.id = id;
        std::wstring props = sub + L"\\Properties";
        e.name = GetStr(props, PK_NAME);
        if (e.name.empty()) e.name = GetStr(props, PK_DESC);
        if (e.name.empty()) e.name = id;
        std::wstring fx = sub + L"\\FxProperties";
        e.attached = (GetStr(fx, PK_STREAM) == CLSID_STR) || (GetStr(fx, PK_PREMIX) == CLSID_STR);
        out.push_back(e);
    }
    RegCloseKey(root);
    return out;
}

static void DeleteSlotValues(HKEY fx) {
    for (const wchar_t* n : SLOT_NAMES) RegDeleteValueW(fx, n);
}

static void BackupEndpoint(HKEY fx, const std::wstring& id) {
    std::wstring bsub = std::wstring(BACKUP) + L"\\" + id;
    if (KeyExists(bsub)) return;  // keep the very first (original) backup
    HKEY bk;
    if (RegCreateKeyExW(HKEY_LOCAL_MACHINE, bsub.c_str(), 0, nullptr, 0, KEY_WRITE | W64, nullptr, &bk, nullptr) != ERROR_SUCCESS)
        return;
    std::wstring absent;
    for (const wchar_t* n : SLOT_NAMES) {
        DWORD type = 0, sz = 0;
        if (RegQueryValueExW(fx, n, nullptr, &type, nullptr, &sz) == ERROR_SUCCESS) {
            std::vector<BYTE> d(sz ? sz : 1);
            if (RegQueryValueExW(fx, n, nullptr, &type, d.data(), &sz) == ERROR_SUCCESS)
                RegSetValueExW(bk, n, 0, type, d.data(), sz);
        } else {
            absent += n;
            absent.push_back(L'\0');
        }
    }
    absent.push_back(L'\0');
    RegSetValueExW(bk, L"_absent", 0, REG_MULTI_SZ, (const BYTE*)absent.c_str(), (DWORD)(absent.size() * sizeof(wchar_t)));
    RegCloseKey(bk);
}

static bool AttachEndpoint(const Endpoint& ep, bool legacy, std::wstring& err) {
    std::wstring epSub = std::wstring(RENDER) + L"\\" + ep.id;
    std::wstring fxSub = epSub + L"\\FxProperties";
    TakeOwnership(epSub);
    if (!KeyExists(fxSub)) {
        HKEY epk, fxk;
        if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, epSub.c_str(), 0, KEY_WRITE | W64, &epk) != ERROR_SUCCESS) {
            err = L"cannot open endpoint key";
            return false;
        }
        LONG r = RegCreateKeyExW(epk, L"FxProperties", 0, nullptr, 0, KEY_ALL_ACCESS | W64, nullptr, &fxk, nullptr);
        RegCloseKey(epk);
        if (r != ERROR_SUCCESS) {
            err = L"cannot create FxProperties";
            return false;
        }
        RegCloseKey(fxk);
    }
    TakeOwnership(fxSub);
    HKEY fx;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, fxSub.c_str(), 0, KEY_ALL_ACCESS | W64, &fx) != ERROR_SUCCESS) {
        err = L"access denied on FxProperties";
        return false;
    }
    BackupEndpoint(fx, ep.id);
    DeleteSlotValues(fx);
    LONG r1 = ERROR_SUCCESS, r2 = ERROR_SUCCESS;
    const DWORD clsidBytes = (DWORD)((wcslen(CLSID_STR) + 1) * sizeof(wchar_t));
    if (!legacy) {
        r1 = RegSetValueExW(fx, PK_STREAM, 0, REG_SZ, (const BYTE*)CLSID_STR, clsidBytes);
        std::wstring modes = MODE_DEFAULT;
        modes.push_back(L'\0');
        r2 = RegSetValueExW(fx, PK_SFXMODES, 0, REG_MULTI_SZ, (const BYTE*)modes.c_str(),
                            (DWORD)((modes.size() + 1) * sizeof(wchar_t)));
    } else {
        r1 = RegSetValueExW(fx, PK_PREMIX, 0, REG_SZ, (const BYTE*)CLSID_STR, clsidBytes);
    }
    RegCloseKey(fx);
    if (r1 != ERROR_SUCCESS || r2 != ERROR_SUCCESS) {
        err = L"could not write effect values";
        return false;
    }
    return true;
}

static int RestoreAll() {
    int restored = 0;
    HKEY bk;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, BACKUP, 0, KEY_READ | W64, &bk) != ERROR_SUCCESS) return 0;
    std::vector<std::wstring> ids;
    wchar_t id[256];
    for (DWORD i = 0;; ++i) {
        DWORD n = 256;
        if (RegEnumKeyExW(bk, i, id, &n, nullptr, nullptr, nullptr, nullptr) != ERROR_SUCCESS) break;
        ids.push_back(id);
    }
    RegCloseKey(bk);
    for (auto& eid : ids) {
        std::wstring epSub = std::wstring(RENDER) + L"\\" + eid;
        std::wstring fxSub = epSub + L"\\FxProperties";
        if (!KeyExists(epSub)) continue;
        TakeOwnership(epSub);
        if (KeyExists(fxSub)) TakeOwnership(fxSub);
        HKEY fx, b;
        if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, fxSub.c_str(), 0, KEY_ALL_ACCESS | W64, &fx) != ERROR_SUCCESS) continue;
        std::wstring bsub = std::wstring(BACKUP) + L"\\" + eid;
        if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, bsub.c_str(), 0, KEY_READ | W64, &b) == ERROR_SUCCESS) {
            DeleteSlotValues(fx);
            for (DWORD i = 0;; ++i) {
                wchar_t nm[512];
                DWORD nn = 512, type = 0, sz = 0;
                if (RegEnumValueW(b, i, nm, &nn, nullptr, &type, nullptr, &sz) != ERROR_SUCCESS) break;
                if (wcscmp(nm, L"_absent") == 0) continue;
                std::vector<BYTE> d(sz ? sz : 1);
                DWORD nn2 = 512, sz2 = sz;
                if (RegEnumValueW(b, i, nm, &nn2, nullptr, &type, d.data(), &sz2) == ERROR_SUCCESS)
                    RegSetValueExW(fx, nm, 0, type, d.data(), sz2);
            }
            RegCloseKey(b);
            ++restored;
        }
        RegCloseKey(fx);
    }
    HKEY s;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, SETTINGS, 0, DELETE | KEY_ENUMERATE_SUB_KEYS | KEY_QUERY_VALUE | KEY_SET_VALUE | W64, &s) == ERROR_SUCCESS) {
        RegDeleteTreeW(s, L"Backup");
        RegCloseKey(s);
    }
    return restored;
}

// ------------------------------------------------------------------ protected audio process
// audiodg.exe only loads Microsoft-signed APOs unless DisableProtectedAudioDG=1
// (the same switch Equalizer APO's installer sets). Without it, an unsigned APO makes
// every stream on the attached device fail.
static const wchar_t* AUDIO_KEY = L"SOFTWARE\\Microsoft\\Windows\\CurrentVersion\\Audio";
static const DWORD ABSENT = 0xFFFFFFFF, NOBACKUP = 0xFFFFFFFE;

static void DisableProtectedAudioDG() {
    if (GetDw(BACKUP, L"PrevDisableProtectedAudioDG", NOBACKUP) == NOBACKUP) {
        DWORD prev = GetDw(AUDIO_KEY, L"DisableProtectedAudioDG", ABSENT);
        HKEY b;
        if (RegCreateKeyExW(HKEY_LOCAL_MACHINE, BACKUP, 0, nullptr, 0, KEY_SET_VALUE | W64, nullptr, &b, nullptr) == ERROR_SUCCESS) {
            RegSetValueExW(b, L"PrevDisableProtectedAudioDG", 0, REG_DWORD, (const BYTE*)&prev, sizeof(prev));
            RegCloseKey(b);
        }
    }
    HKEY k;
    if (RegCreateKeyExW(HKEY_LOCAL_MACHINE, AUDIO_KEY, 0, nullptr, 0, KEY_SET_VALUE | W64, nullptr, &k, nullptr) == ERROR_SUCCESS) {
        DWORD one = 1;
        RegSetValueExW(k, L"DisableProtectedAudioDG", 0, REG_DWORD, (const BYTE*)&one, sizeof(one));
        RegCloseKey(k);
    }
}

static void RestoreProtectedAudioDG() {
    DWORD prev = GetDw(BACKUP, L"PrevDisableProtectedAudioDG", NOBACKUP);
    if (prev == NOBACKUP) return;
    HKEY k;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, AUDIO_KEY, 0, KEY_SET_VALUE | W64, &k) == ERROR_SUCCESS) {
        if (prev == ABSENT) RegDeleteValueW(k, L"DisableProtectedAudioDG");
        else RegSetValueExW(k, L"DisableProtectedAudioDG", 0, REG_DWORD, (const BYTE*)&prev, sizeof(prev));
        RegCloseKey(k);
    }
}

// ------------------------------------------------------------------ DLL install / audio restart
static std::wstring InstallDir() {
    wchar_t pf[MAX_PATH] = L"C:\\Program Files";
    GetEnvironmentVariableW(L"ProgramFiles", pf, MAX_PATH);
    return std::wstring(pf) + L"\\ISO226APO";
}

static bool CallExport(const std::wstring& dll, const char* fn) {
    HMODULE m = LoadLibraryW(dll.c_str());
    if (!m) return false;
    typedef HRESULT(WINAPI * Fn)();
    Fn f = (Fn)GetProcAddress(m, fn);
    bool ok = f && SUCCEEDED(f());
    FreeLibrary(m);
    return ok;
}

static void PrepLogDir() {
    wchar_t pd[MAX_PATH] = L"C:\\ProgramData";
    GetEnvironmentVariableW(L"ProgramData", pd, MAX_PATH);
    std::wstring d = std::wstring(pd) + L"\\ISO226APO";
    CreateDirectoryW(d.c_str(), nullptr);
    PSECURITY_DESCRIPTOR sd = nullptr;
    if (ConvertStringSecurityDescriptorToSecurityDescriptorW(L"D:(A;OICI;GA;;;WD)", SDDL_REVISION_1, &sd, nullptr)) {
        BOOL present = FALSE, def = FALSE;
        PACL dacl = nullptr;
        if (GetSecurityDescriptorDacl(sd, &present, &dacl, &def) && present)
            SetNamedSecurityInfoW((LPWSTR)d.c_str(), SE_FILE_OBJECT, DACL_SECURITY_INFORMATION | UNPROTECTED_DACL_SECURITY_INFORMATION,
                                  nullptr, nullptr, dacl, nullptr);
        LocalFree(sd);
    }
    DeleteFileW((d + L"\\apo.log").c_str());
}

// Writes C:\ProgramData\ISO226APO\status.txt describing how Windows has the playback devices configured.
static std::wstring RegValueText(HKEY k, const wchar_t* name) {
    DWORD type = 0, sz = 0;
    if (RegQueryValueExW(k, name, nullptr, &type, nullptr, &sz) != ERROR_SUCCESS) return L"?";
    std::vector<BYTE> d(sz + 4, 0);
    if (RegQueryValueExW(k, name, nullptr, &type, d.data(), &sz) != ERROR_SUCCESS) return L"?";
    wchar_t buf[64];
    if (type == REG_DWORD && sz >= 4) { wsprintfW(buf, L"dword %lu", *(DWORD*)d.data()); return buf; }
    if (type == REG_SZ || type == REG_EXPAND_SZ) return L"sz " + std::wstring((wchar_t*)d.data());
    if (type == REG_MULTI_SZ) {
        std::wstring o = L"multi ";
        for (const wchar_t* p = (const wchar_t*)d.data(); *p; p += wcslen(p) + 1) o += std::wstring(p) + L" | ";
        return o;
    }
    wsprintfW(buf, L"type %lu, %lu bytes", type, sz);
    return buf;
}

static void WriteStatus() {
    std::wstring o;
    auto add = [&](const std::wstring& t) { o += t; o += L"\r\n"; };
    SYSTEMTIME t;
    GetLocalTime(&t);
    wchar_t tb[64];
    wsprintfW(tb, L"%02d:%02d:%02d", t.wHour, t.wMinute, t.wSecond);
    add(std::wstring(L"ISO226 status at ") + tb);
    DWORD dg = GetDw(AUDIO_KEY, L"DisableProtectedAudioDG", 0xFFFFFFFF);
    add(L"DisableProtectedAudioDG = " + (dg == 0xFFFFFFFF ? std::wstring(L"(not set)") : std::to_wstring(dg)));
    {
        std::wstring dp = GetStr(CLSID_INPROC, nullptr);
        add(L"Registered driver path = " + dp);
        WIN32_FILE_ATTRIBUTE_DATA fa;
        if (GetFileAttributesExW(dp.c_str(), GetFileExInfoStandard, &fa)) {
            add(L"Driver file: EXISTS, " + std::to_wstring(fa.nFileSizeLow) + L" bytes");
            HMODULE m = LoadLibraryW(dp.c_str());
            if (!m) {
                add(L"Driver load test: FAILED, error " + std::to_wstring(GetLastError()));
            } else {
                typedef HRESULT(STDAPICALLTYPE * GCO)(REFCLSID, REFIID, void**);
                GCO g = (GCO)GetProcAddress(m, "DllGetClassObject");
                void* p = nullptr;
                CLSID c;
                CLSIDFromString(CLSID_STR, &c);
                HRESULT hr = g ? g(c, IID_IClassFactory, &p) : E_POINTER;
                wchar_t hb[64];
                wsprintfW(hb, L"0x%08lX", (unsigned long)hr);
                add(std::wstring(L"Driver load test: loaded, DllGetClassObject = ") + hb);
                if (p) ((IUnknown*)p)->Release();
                FreeLibrary(m);
            }
        } else {
            add(L"Driver file: MISSING (error " + std::to_wstring(GetLastError()) + L") - probably removed by antivirus");
        }
        SC_HANDLE scm = OpenSCManagerW(nullptr, nullptr, SC_MANAGER_CONNECT);
        if (scm) {
            SC_HANDLE sv = OpenServiceW(scm, L"audiosrv", SERVICE_QUERY_STATUS);
            if (sv) {
                SERVICE_STATUS st;
                if (QueryServiceStatus(sv, &st)) add(L"Windows Audio service state = " + std::to_wstring(st.dwCurrentState) + L" (4=running)");
                CloseServiceHandle(sv);
            }
            CloseServiceHandle(scm);
        }
    }
    wchar_t sb[200];
    wsprintfW(sb, L"Settings: Listen=%lu Ref=%lu Strength=%lu Limit=%lu Enabled=%lu Extrap=%lu KeepLevel=%lu",
              GetDw(SETTINGS, L"ListenDb", 999), GetDw(SETTINGS, L"RefDb", 999), GetDw(SETTINGS, L"StrengthPct", 999),
              GetDw(SETTINGS, L"LimitDb", 999), GetDw(SETTINGS, L"Enabled", 999), GetDw(SETTINGS, L"Extrapolate", 999),
              GetDw(SETTINGS, L"KeepLevel", 999));
    add(sb);
    wsprintfW(sb, L"HoldTreble=%lu", GetDw(SETTINGS, L"HoldTreble", 999));
    add(sb);
    wsprintfW(sb, L"Vinyl: Enabled=%lu Amount=%lu MonoHz=%lu Warmth=%lu Noise=%lu Wow=%lu",
              GetDw(SETTINGS, L"VinylEnabled", 999), GetDw(SETTINGS, L"VinylAmountPct", 999),
              GetDw(SETTINGS, L"VinylMonoHz", 999), GetDw(SETTINGS, L"VinylWarmthPct", 999),
              GetDw(SETTINGS, L"VinylNoisePct", 999), GetDw(SETTINGS, L"VinylWowPct", 999));
    add(sb);
    add(L"Our CLSID: " + std::wstring(CLSID_STR));
    for (auto& e : ListEndpoints()) {
        add(L"");
        add(L"Endpoint " + e.id + L"  name=\"" + e.name + L"\"  attached=" + (e.attached ? L"yes" : L"no"));
        const std::wstring fx = std::wstring(RENDER) + L"\\" + e.id + L"\\FxProperties";
        HKEY k;
        if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, fx.c_str(), 0, KEY_READ | W64, &k) != ERROR_SUCCESS) {
            add(L"  (no FxProperties key)");
            continue;
        }
        for (DWORD i = 0;; ++i) {
            wchar_t nm[512];
            DWORD n = 512;
            if (RegEnumValueW(k, i, nm, &n, nullptr, nullptr, nullptr, nullptr) != ERROR_SUCCESS) break;
            add(L"  " + std::wstring(nm) + L" = " + RegValueText(k, nm));
        }
        RegCloseKey(k);
    }
    std::wstring dir = L"C:\\ProgramData\\ISO226APO";
    CreateDirectoryW(dir.c_str(), nullptr);
    int n = WideCharToMultiByte(CP_UTF8, 0, o.c_str(), (int)o.size(), nullptr, 0, nullptr, nullptr);
    std::string u(n, 0);
    WideCharToMultiByte(CP_UTF8, 0, o.c_str(), (int)o.size(), &u[0], n, nullptr, nullptr);
    HANDLE f = CreateFileW((dir + L"\\status.txt").c_str(), GENERIC_WRITE, FILE_SHARE_READ, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f != INVALID_HANDLE_VALUE) {
        DWORD w;
        WriteFile(f, u.data(), (DWORD)u.size(), &w, nullptr);
        CloseHandle(f);
    }
}

static bool InstallDll(std::wstring& err) {
    PrepLogDir();
    std::wstring dir = InstallDir(), path = dir + L"\\iso226_apo.dll";
    CreateDirectoryW(dir.c_str(), nullptr);
    HRSRC r = FindResourceW(nullptr, MAKEINTRESOURCEW(IDR_APO_DLL), RT_RCDATA);
    if (!r) { err = L"driver DLL resource missing from this exe"; return false; }
    HGLOBAL g = LoadResource(nullptr, r);
    const void* data = g ? LockResource(g) : nullptr;
    DWORD size = SizeofResource(nullptr, r);
    if (!data || !size) { err = L"cannot read DLL resource"; return false; }

    HANDLE f = CreateFileW(path.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f == INVALID_HANDLE_VALUE) {  // probably loaded by the audio engine: move it aside
        std::wstring old = path + L".old" + std::to_wstring(GetTickCount());
        if (MoveFileExW(path.c_str(), old.c_str(), 0))
            f = CreateFileW(path.c_str(), GENERIC_WRITE, 0, nullptr, CREATE_ALWAYS, FILE_ATTRIBUTE_NORMAL, nullptr);
    }
    if (f == INVALID_HANDLE_VALUE) { err = L"cannot write " + path; return false; }
    DWORD w = 0;
    BOOL ok = WriteFile(f, data, size, &w, nullptr);
    CloseHandle(f);
    if (!ok || w != size) { err = L"short write for " + path; return false; }
    if (!CallExport(path, "DllRegisterServer")) { err = L"DllRegisterServer failed"; return false; }
    return true;
}

static void RestartAudio() {
    wchar_t cmd[] = L"cmd.exe /c net stop audiosrv /y & net start audiosrv";
    STARTUPINFOW si = {};
    si.cb = sizeof(si);
    PROCESS_INFORMATION pi = {};
    if (CreateProcessW(nullptr, cmd, nullptr, nullptr, FALSE, CREATE_NO_WINDOW, nullptr, nullptr, &si, &pi)) {
        WaitForSingleObject(pi.hProcess, 40000);
        CloseHandle(pi.hProcess);
        CloseHandle(pi.hThread);
    }
}

// ------------------------------------------------------------------ GUI
enum {
    ID_LISTEN = 201, ID_REF, ID_STRENGTH, ID_LIMIT, ID_VAMOUNT, ID_VMONO, ID_VWARMTH, ID_VNOISE, ID_VWOW,
    ID_ENABLED = 210, ID_EXTRAP, ID_LEGACY, ID_KEEP, ID_VINYL, ID_HOLD, ID_FOLLOW,
    ID_LIST = 220, ID_ATTACH = 230, ID_REFRESH, ID_UNINSTALL, ID_LOG, ID_STATUS = 240,
    ID_TAB = 250, ID_ABOUT, ID_MANUAL,
    ID_PREGAIN = 260, ID_VOCAL, ID_VOCAMT,
    ID_LBL = 300
};
// sliders 0-3: loudness, 4-6: vinyl (amount, mono bass, warmth); checkboxes 0-3: loudness, 4: vinyl,
// 5: hold treble above 12.5 kHz (loudness), 6: follow Windows volume
constexpr int NTB = 11, NCHK = 8;   // sliders: 0-3 the curve, 4-8 Vinyl, 9 the pre-gain (v28), 10 vocal amount (v30)
static HWND g_main, g_tb[NTB], g_lbl[NTB], g_chk[NCHK], g_list, g_status;
static RECT GRAPH = {10, 10, 690, 215};
static double g_s = 1.0;
static HFONT g_font;
static HWND g_btn[4];
static bool g_ready = false;

// ------------------------------------------------------------------ About tab: name and version
#define APP_VERSION L"30"
static HWND g_tab, g_about, g_manual;

// The user manual: the copy the installer puts beside the program, else the one on GitHub.
static void OpenManual(HWND h) {
    wchar_t exe[MAX_PATH];
    GetModuleFileNameW(nullptr, exe, MAX_PATH);
    std::wstring pdf = exe;
    pdf = pdf.substr(0, pdf.find_last_of(L'\\') + 1) + L"ISO226_Loudness_User_Manual.pdf";
    if (GetFileAttributesW(pdf.c_str()) != INVALID_FILE_ATTRIBUTES &&
        (INT_PTR)ShellExecuteW(h, L"open", pdf.c_str(), nullptr, nullptr, SW_SHOWNORMAL) > 32)
        return;
    ShellExecuteW(h, L"open", L"https://github.com/willpaulsmith-maker/iso226-loudness-eq/blob/main/docs/ISO226_Loudness_User_Manual.pdf",
                  nullptr, nullptr, SW_SHOWNORMAL);
}
static int g_page = 0;   // 0 = Settings, 1 = About
static const wchar_t* ABOUT_TEXT = L"ISO 226 Loudness Compensation\r\n\r\nVersion " APP_VERSION;

static void Layout(HWND h);
static int g_sy = 0;
static void ShowPage(int page) {
    g_page = page;
    const int sw = page == 0 ? SW_SHOW : SW_HIDE;
    for (HWND w : g_tb) ShowWindow(w, sw);
    for (HWND w : g_lbl) ShowWindow(w, sw);
    for (HWND w : g_chk) ShowWindow(w, sw);
    for (HWND w : g_btn) ShowWindow(w, sw);
    ShowWindow(g_list, sw);
    ShowWindow(g_status, sw);
    ShowWindow(g_about, page == 1 ? SW_SHOW : SW_HIDE);
    ShowWindow(g_manual, page == 1 ? SW_SHOW : SW_HIDE);
    g_sy = 0;
    Layout(g_main);
    InvalidateRect(g_main, nullptr, TRUE);
}
static const wchar_t* LABELS[NTB] = {L"Listening level (dB SPL)", L"Reference level (dB SPL)", L"Strength (%)", L"Max boost / cut (dB)",
                                     L"Vinyl amount (%)", L"Mono bass below (Hz)", L"Warmth (%)", L"Surface noise (%)",
                                     L"Wow & flutter (%)", L"Pre-gain (headroom)", L"Vocal amount (%)"};
static std::vector<Endpoint> g_eps;

// Follow Windows volume: the default output's master volume in dB (0 = full; nothing if unknown).
// The driver reads its own device's volume itself; this is for the label and the graph only.
static bool g_volOk = false;
static float g_volDb = 0;
static bool ReadDefaultVolume() {
    IMMDeviceEnumerator* e = nullptr;
    IMMDevice* d = nullptr;
    IAudioEndpointVolume* v = nullptr;
    float db = 0;
    bool ok = SUCCEEDED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator), (void**)&e)) &&
              SUCCEEDED(e->GetDefaultAudioEndpoint(eRender, eConsole, &d)) &&
              SUCCEEDED(d->Activate(__uuidof(IAudioEndpointVolume), CLSCTX_ALL, nullptr, (void**)&v)) &&
              SUCCEEDED(v->GetMasterVolumeLevel(&db));
    if (v) v->Release();
    if (d) d->Release();
    if (e) e->Release();
    db = std::min(0.0f, std::max(-96.0f, db));
    const bool changed = ok != g_volOk || (ok && std::fabs(db - g_volDb) >= 0.1f);
    g_volOk = ok;
    g_volDb = ok ? db : 0;
    return changed;
}
static bool Following() { return g_chk[6] && SendMessageW(g_chk[6], BM_GETCHECK, 0, 0) == BST_CHECKED; }

static iso226::Params CurrentParams() {
    iso226::Params p;
    p.listen = (int)SendMessageW(g_tb[0], TBM_GETPOS, 0, 0);
    p.ref = (int)SendMessageW(g_tb[1], TBM_GETPOS, 0, 0);
    p.strength = (int)SendMessageW(g_tb[2], TBM_GETPOS, 0, 0);
    p.limit = (int)SendMessageW(g_tb[3], TBM_GETPOS, 0, 0);
    p.enabled = SendMessageW(g_chk[0], BM_GETCHECK, 0, 0) == BST_CHECKED;
    p.extrapolate = SendMessageW(g_chk[1], BM_GETCHECK, 0, 0) == BST_CHECKED;
    p.keepLevel = SendMessageW(g_chk[3], BM_GETCHECK, 0, 0) == BST_CHECKED;
    p.holdTreble = std::max(0, (int)SendMessageW(g_chk[5], CB_GETCURSEL, 0, 0));   // 0 fade, 1 hold, 2 slope
    return p;
}

static vinyl::Params CurrentVinyl() {
    vinyl::Params v;
    v.enabled = SendMessageW(g_chk[4], BM_GETCHECK, 0, 0) == BST_CHECKED;
    v.amount = (int)SendMessageW(g_tb[4], TBM_GETPOS, 0, 0);
    v.monoHz = (int)SendMessageW(g_tb[5], TBM_GETPOS, 0, 0);
    v.warmth = (int)SendMessageW(g_tb[6], TBM_GETPOS, 0, 0);
    v.noise = (int)SendMessageW(g_tb[7], TBM_GETPOS, 0, 0);
    v.wow = (int)SendMessageW(g_tb[8], TBM_GETPOS, 0, 0);
    return v;
}

static void SetStatus(const std::wstring& s) { SetWindowTextW(g_status, s.c_str()); }

// Shows the slider values and redraws the graph; with save, also writes them for the driver.
static void PushSettings(bool save = true) {
    iso226::Params p = CurrentParams();
    vinyl::Params v = CurrentVinyl();
    const bool vocal = SendMessageW(g_chk[7], BM_GETCHECK, 0, 0) == BST_CHECKED;
    for (int i = 0; i < NTB; ++i) {
        wchar_t t[96];
        const int pos = (int)SendMessageW(g_tb[i], TBM_GETPOS, 0, 0);
        if (i == 9) wsprintfW(t, pos == 0 ? L"%s: 0 dB (off)" : L"%s: %d dB", LABELS[i], pos);
        else if (i == 10) wsprintfW(t, pos == 0 ? L"%s: 0 (does nothing)" : L"%s: %d", LABELS[i], pos);
        else if ((i == 5 && pos < 40) || (i >= 7 && pos == 0)) wsprintfW(t, L"%s: off", LABELS[i]);
        else if (i == 0 && Following() && g_volOk) {
            const int now = std::max(0, (int)std::lround(pos + g_volDb));
            wsprintfW(t, L"Listening level at full volume: %d (now %d)", pos, now);
        } else wsprintfW(t, L"%s: %d", LABELS[i], pos);
        SetWindowTextW(g_lbl[i], t);
        const bool en = i < 4 || i == 9 || (i == 10 ? vocal : v.enabled);
        EnableWindow(g_tb[i], en);
        EnableWindow(g_lbl[i], en);
    }
    const int cut = -(int)SendMessageW(g_tb[9], TBM_GETPOS, 0, 0);   // the slider runs -12..0
    int vals[18] = {p.listen, p.ref, p.strength, p.limit, p.enabled, p.extrapolate, p.keepLevel,
                    v.enabled, v.amount, v.monoHz, v.warmth, p.holdTreble, Following() ? 1 : 0, v.noise, v.wow,
                    std::min(12, std::max(0, cut)), vocal ? 1 : 0, (int)SendMessageW(g_tb[10], TBM_GETPOS, 0, 0)};
    if (save && !SetDwAll(vals)) {
        // settings key not yet open to users (portable exe, or a version before the installer did it):
        // one UAC prompt, once, then never again
        static bool asked = false;
        if (!IsElevated() && !asked) {
            asked = true;
            SetStatus(L"Windows will ask once to let ISO 226 save its settings...");
            if (RunElevated(g_main, L"--grant-settings") == 0 && SetDwAll(vals)) SetStatus(L"Settings saved.");
            else SetStatus(L"Settings could not be saved. Allow the prompt (press Attach, or reinstall) to fix this.");
        } else if (!IsElevated()) {
            SetStatus(L"Settings could not be saved. Allow the prompt (press Attach, or reinstall) to fix this.");
        } else {
            SetStatus(L"Could not write settings.");
        }
    }
    InvalidateRect(g_main, &GRAPH, FALSE);
}

static void RefreshList() {
    // keep whatever the user has ticked across a refresh; nothing is ticked by default
    std::vector<std::wstring> keep;
    for (size_t i = 0; i < g_eps.size(); ++i)
        if (ListView_GetItemCount(g_list) > (int)i && ListView_GetCheckState(g_list, (int)i)) keep.push_back(g_eps[i].id);
    g_eps = ListEndpoints();
    ListView_DeleteAllItems(g_list);
    for (size_t i = 0; i < g_eps.size(); ++i) {
        LVITEMW it = {};
        it.mask = LVIF_TEXT;
        it.iItem = (int)i;
        it.pszText = (LPWSTR)g_eps[i].name.c_str();
        ListView_InsertItem(g_list, &it);
        ListView_SetItemText(g_list, (int)i, 1, (LPWSTR)(g_eps[i].attached ? L"filter attached" : L""));
        ListView_SetCheckState(g_list, (int)i, std::find(keep.begin(), keep.end(), g_eps[i].id) != keep.end());
    }
    SetStatus(ApoRegistered() ? L"Driver registered." : L"Driver not installed yet - tick a device and press Attach.");
    WriteStatus();
}

static void DrawGraph(HDC dc) {
    const int W = GRAPH.right - GRAPH.left, H = GRAPH.bottom - GRAPH.top;
    HDC m = CreateCompatibleDC(dc);
    HBITMAP bmp = CreateCompatibleBitmap(dc, W, H);
    HGDIOBJ oldBmp = SelectObject(m, bmp);
    RECT all = {0, 0, W, H};
    FillRect(m, &all, (HBRUSH)GetStockObject(WHITE_BRUSH));
    SelectObject(m, g_font ? g_font : GetStockObject(DEFAULT_GUI_FONT));
    SetBkMode(m, TRANSPARENT);

    iso226::Params p = CurrentParams();
    if (Following() && g_volOk) p.listen = std::max(0, (int)std::lround(p.listen + g_volDb));   // what the driver uses now
    double t[iso226::NB];
    iso226::targetGains(p, t);
    double lo = 0, hi = 0;
    for (double v : t) { lo = std::min(lo, v); hi = std::max(hi, v); }
    // the loudness filter as designed (48 kHz), 20 Hz - 20 kHz: above 12.5 kHz, where ISO 226 has no
    // data, it fades to flat or (Hold treble) keeps the 12.5 kHz gain
    iso226::Coeffs ic;
    iso226::design(p, 48000.0, ic);
    const int NR = 160;
    double rf[NR], rr[NR];
    for (int i = 0; i < NR; ++i) {
        rf[i] = 20.0 * std::pow(1000.0, i / (NR - 1.0));
        rr[i] = p.enabled ? iso226::responseDb(ic, 48000.0, rf[i]) : 0.0;
        lo = std::min(lo, rr[i]); hi = std::max(hi, rr[i]);
    }
    // the vinyl stage's response (what mono content hears: rumble filter + tone), when it is on
    vinyl::Coeffs vc;
    vinyl::design(CurrentVinyl(), 48000.0, vc);
    const int NV = 120;
    double vf[NV], vr[NV];
    for (int i = 0; i < NV; ++i) {
        vf[i] = 20.0 * std::pow(1000.0, i / (NV - 1.0));
        vr[i] = vinyl::responseDb(vc, 48000.0, vf[i]);
        if (vc.on && vf[i] >= 25) { lo = std::min(lo, vr[i]); hi = std::max(hi, vr[i]); }
    }
    const double ymax = std::max(5.0, hi) + 2, ymin = std::min(-5.0, lo) - 2;
    TEXTMETRICW tm = {};
    GetTextMetricsW(m, &tm);
    SIZE zs = {};
    GetTextExtentPoint32W(m, L"-40", 3, &zs);
    const int L = zs.cx + 14, B = tm.tmHeight + 8, T = tm.tmHeight / 2 + 4, R = zs.cx + 4;
    auto X = [&](double f) { return L + (int)((std::log10(f) - std::log10(20.0)) / 3.0 * (W - L - R)); };
    auto Y = [&](double d) { return T + (int)((ymax - d) / (ymax - ymin) * (H - T - B)); };

    HPEN grid = CreatePen(PS_SOLID, 1, RGB(221, 221, 221)), zero = CreatePen(PS_SOLID, 1, RGB(120, 120, 120));
    HPEN curve = CreatePen(PS_SOLID, 2, p.enabled ? RGB(192, 57, 43) : RGB(160, 160, 160));
    SelectObject(m, grid);
    const double fs[] = {20, 50, 100, 200, 500, 1000, 2000, 5000, 10000, 20000};
    for (double f : fs) {
        MoveToEx(m, X(f), T, nullptr); LineTo(m, X(f), H - B);
        wchar_t s[16];
        if (f >= 1000) wsprintfW(s, L"%dk", (int)(f / 1000)); else wsprintfW(s, L"%d", (int)f);
        SIZE sz = {};
        GetTextExtentPoint32W(m, s, lstrlenW(s), &sz);
        TextOutW(m, X(f) - sz.cx / 2, H - B + 3, s, lstrlenW(s));
    }
    const int step = (ymax - ymin) < 40 ? 5 : 10;
    for (int d = (int)std::ceil(ymin / step) * step; d <= ymax; d += step) {
        SelectObject(m, d == 0 ? zero : grid);
        MoveToEx(m, L, Y(d), nullptr); LineTo(m, W - R, Y(d));
        wchar_t s[16]; wsprintfW(s, L"%d", d);
        SIZE sz = {};
        GetTextExtentPoint32W(m, s, lstrlenW(s), &sz);
        TextOutW(m, L - 6 - sz.cx, Y(d) - sz.cy / 2, s, lstrlenW(s));
    }
    SelectObject(m, curve);
    for (int i = 0; i < NR; ++i) {
        if (i == 0) MoveToEx(m, X(rf[i]), Y(rr[i]), nullptr); else LineTo(m, X(rf[i]), Y(rr[i]));
    }
    HPEN vpen = CreatePen(PS_SOLID, 2, RGB(41, 98, 168));
    if (vc.on) {
        SelectObject(m, vpen);
        for (int i = 0; i < NV; ++i) {
            const double g = std::max(vr[i], ymin);
            if (i == 0) MoveToEx(m, X(vf[i]), Y(g), nullptr); else LineTo(m, X(vf[i]), Y(g));
        }
    }
    // legend
    {
        int lx = L + 8, ly = T + 2;
        SelectObject(m, curve);
        MoveToEx(m, lx, ly + tm.tmHeight / 2, nullptr); LineTo(m, lx + 18, ly + tm.tmHeight / 2);
        TextOutW(m, lx + 24, ly, L"Loudness filter", lstrlenW(L"Loudness filter"));
        if (vc.on) {
            ly += tm.tmHeight + 2;
            SelectObject(m, vpen);
            MoveToEx(m, lx, ly + tm.tmHeight / 2, nullptr); LineTo(m, lx + 18, ly + tm.tmHeight / 2);
            TextOutW(m, lx + 24, ly, L"Vinyl (mono bass, crosstalk and warmth not shown)", lstrlenW(L"Vinyl (mono bass, crosstalk and warmth not shown)"));
        }
    }
    BitBlt(dc, GRAPH.left, GRAPH.top, W, H, m, 0, 0, SRCCOPY);
    SelectObject(m, oldBmp);
    DeleteObject(bmp); DeleteObject(grid); DeleteObject(zero); DeleteObject(curve); DeleteObject(vpen); DeleteDC(m);
}

// Install the driver, attach it to `sel`, restart Windows Audio (needs elevation). Returns the number
// attached; `report` gets one line per failure ("INSTALL FAILED:why" if the driver didn't install).
static int AttachWork(const std::vector<Endpoint>& sel, bool legacy, std::wstring& report) {
    std::wstring err;
    if (!InstallDll(err)) { report = L"INSTALL FAILED:" + err; return 0; }
    GrantSettingsAccess();
    int ok = 0;
    for (auto& e : sel) {
        std::wstring ee;
        if (AttachEndpoint(e, legacy, ee)) ++ok; else report += e.name + L": " + ee + L"\n";
    }
    if (ok) DisableProtectedAudioDG();
    RestartAudio();
    return ok;
}

static void DoAttach() {
    std::vector<Endpoint> sel;
    for (size_t i = 0; i < g_eps.size(); ++i)
        if (ListView_GetCheckState(g_list, (int)i)) sel.push_back(g_eps[i]);
    if (sel.empty()) { MessageBoxW(g_main, L"Tick at least one playback device.", L"ISO 226", MB_ICONINFORMATION); return; }
    const bool legacy = SendMessageW(g_chk[2], BM_GETCHECK, 0, 0) == BST_CHECKED;
    if (MessageBoxW(g_main, L"This installs the filter driver, attaches it to the ticked devices and "
                    L"briefly restarts Windows Audio (sound will drop for a few seconds).\n\n"
                    L"It replaces any vendor effect in that slot on those devices, and it turns off Windows' protected "
                    L"audio process (DisableProtectedAudioDG, the same setting Equalizer APO uses) so the unsigned "
                    L"driver can load. Uninstall restores both. Continue?",
                    L"ISO 226", MB_YESNO | MB_ICONQUESTION) != IDYES) return;
    SetStatus(L"Installing...");
    UpdateWindow(g_main);
    std::wstring report;
    int ok;
    if (IsElevated()) {
        ok = AttachWork(sel, legacy, report);
    } else {
        std::wstring args = L"--attach";
        if (legacy) args += L" --legacy";
        const std::wstring rp = ReportPath();
        args += L" --report \"" + rp + L"\"";
        for (auto& e : sel) args += L" \"" + e.id + L"\"";
        ok = RunElevated(g_main, args);
        report = ReadText(rp);
        if (ok < 0) { SetStatus(L"Not attached: administrator permission is needed."); RefreshList(); return; }
    }
    RefreshList();
    PushSettings();   // the elevated work opened the settings to users: save what the sliders show
    if (ok == 0 && report.rfind(L"INSTALL FAILED:", 0) == 0) {
        SetStatus(L"Failed.");
        MessageBoxW(g_main, report.substr(15).c_str(), L"Install failed", MB_ICONERROR);
        return;
    }
    std::wstring msg = std::to_wstring(ok) + L" of " + std::to_wstring(sel.size()) + L" device(s) attached.\n" + report +
                       L"\nPlay something and move the sliders. If a device is silent or unchanged, use Uninstall"
                       L" (or retry with 'Legacy slot' ticked).";
    MessageBoxW(g_main, msg.c_str(), L"ISO 226", ok ? MB_ICONINFORMATION : MB_ICONWARNING);
}

// Detach from every device, restore their settings, unregister and delete the driver (needs elevation).
// Returns the number of devices restored.
static int UninstallWork() {
    RestoreProtectedAudioDG();
    const int n = RestoreAll();
    const std::wstring dll = InstallDir() + L"\\iso226_apo.dll";
    CallExport(dll, "DllUnregisterServer");
    RestartAudio();
    if (!DeleteFileW(dll.c_str())) MoveFileExW(dll.c_str(), nullptr, MOVEFILE_DELAY_UNTIL_REBOOT);
    return n;
}

static void DoUninstall() {
    if (MessageBoxW(g_main, L"Remove the filter from all devices, restore the original settings and "
                    L"unregister the driver?", L"Uninstall", MB_YESNO | MB_ICONQUESTION) != IDYES) return;
    SetStatus(L"Uninstalling...");
    UpdateWindow(g_main);
    int n;
    if (IsElevated()) n = UninstallWork();
    else {
        n = RunElevated(g_main, L"--detach-all");
        if (n < 0) { SetStatus(L"Not uninstalled: administrator permission is needed."); return; }
    }
    RefreshList();
    std::wstring msg = L"Restored " + std::to_wstring(n) + L" device(s) and unregistered the driver.";
    MessageBoxW(g_main, msg.c_str(), L"Uninstall", MB_ICONINFORMATION);
}

// ------------------------------------------------------------------ scrolling
// The window can be made as small as you like; below the size the controls need, it scrolls.
static int g_sx = 0;   // (g_sy is declared above ShowPage) scroll position of the page, in pixels
static int MinContentW() { return (int)(680 * g_s); }
static int MinContentH() { return g_page == 1 ? (int)(200 * g_s) : (int)(820 * g_s); }
static void Layout(HWND h);
static bool CanScroll(int bar) {
    SCROLLINFO si = {sizeof si, SIF_RANGE | SIF_PAGE};
    return GetScrollInfo(g_main, bar, &si) && (int)si.nPage <= si.nMax;
}
static void ScrollTo(HWND h, int bar, int pos) {
    int& v = bar == SB_VERT ? g_sy : g_sx;
    if (pos == v) return;
    v = pos;
    Layout(h);   // clamps it and moves the controls
}
static void OnScroll(HWND h, int bar, int code) {
    SCROLLINFO si = {sizeof si, SIF_ALL};
    GetScrollInfo(h, bar, &si);
    const int line = (int)(40 * g_s);
    int pos = si.nPos;
    switch (code) {
    case SB_LINEUP: pos -= line; break;
    case SB_LINEDOWN: pos += line; break;
    case SB_PAGEUP: pos -= (int)si.nPage; break;
    case SB_PAGEDOWN: pos += (int)si.nPage; break;
    case SB_THUMBTRACK: case SB_THUMBPOSITION: pos = si.nTrackPos; break;
    case SB_TOP: pos = 0; break;
    case SB_BOTTOM: pos = si.nMax; break;
    default: return;
    }
    ScrollTo(h, bar, pos);
}

static void Layout(HWND h) {
    if (!g_ready) return;
    // The controls are laid out on a page at least MinContentW x MinContentH; a smaller window
    // shows scroll bars and the page moves under it (g_sx, g_sy).
    static bool busy = false;
    if (busy) return;   // showing or hiding a scroll bar resizes the client area: ignore that WM_SIZE
    busy = true;
    const int minW = MinContentW(), minH = MinContentH();
    RECT c;
    for (int pass = 0; pass < 3; ++pass) {   // a scroll bar appearing can make the other one needed
        GetClientRect(h, &c);
        SCROLLINFO si = {sizeof si, SIF_RANGE | SIF_PAGE | SIF_POS};
        si.nMin = 0; si.nMax = minH - 1; si.nPage = (UINT)std::max<LONG>(c.bottom, 1);
        g_sy = std::max(0, std::min(g_sy, minH - (int)c.bottom)); si.nPos = g_sy;
        SetScrollInfo(h, SB_VERT, &si, TRUE);
        si.nMax = minW - 1; si.nPage = (UINT)std::max<LONG>(c.right, 1);
        g_sx = std::max(0, std::min(g_sx, minW - (int)c.right)); si.nPos = g_sx;
        SetScrollInfo(h, SB_HORZ, &si, TRUE);
    }
    GetClientRect(h, &c);
    busy = false;
    const int W = std::max((int)c.right, minW), H = std::max((int)c.bottom, minH);
    const int ox = -g_sx, oy = -g_sy;
    // v29: all moves in one batch, without copying the controls' old pixels (SWP_NOCOPYBITS), then one repaint of the
    // window and every control. Copying the bits left squashed, half-drawn lines when scrolling back over controls
    // that had been partly off-screen.
    HDWP dw = BeginDeferWindowPos(48);
    auto P = [&](HWND w, int x, int y, int cx, int cy) {
        const UINT f = SWP_NOZORDER | SWP_NOACTIVATE | SWP_NOCOPYBITS;
        if (dw) dw = DeferWindowPos(dw, w, nullptr, x + ox, y + oy, cx, cy, f);
        if (!dw) SetWindowPos(w, nullptr, x + ox, y + oy, cx, cy, f);   // (a failed batch: move one by one)
    };
    const int m = (int)(10 * g_s), rowH = (int)(32 * g_s), chkH = (int)(22 * g_s), btnH = (int)(28 * g_s), stH = (int)(22 * g_s);
    const int lblH = (int)(20 * g_s);
    // the tab strip across the top; both pages sit below it
    const int tabH = (int)(26 * g_s);
    P(g_tab, 0, 0, W, tabH);
    P(g_about, 2 * m, tabH + 2 * m, W - 4 * m, (int)(80 * g_s));
    P(g_manual, 2 * m, tabH + 2 * m + (int)(80 * g_s) + m, (int)(180 * g_s), btnH);
    int avail = H - tabH - (NTB * rowH + 6 * chkH + btnH + stH) - 9 * m;
    int graphH = std::max(avail * 42 / 100, (int)(90 * g_s));
    int listH = std::max(avail - graphH, (int)(70 * g_s));
    int y = tabH + m;
    GRAPH = {m + ox, y + oy, W - m + ox, y + graphH + oy};
    y += graphH + m;
    const int lw = (int)(240 * g_s);
    for (int i : {0, 1, 2, 3, 9, -1, 10}) {   // the curve, the pre-gain (v28), then the vocal enhancement (v30)
        if (i < 0) { P(g_chk[7], m, y + m / 4, std::max(W - 2 * m, 100), chkH); y += chkH + m / 4; continue; }
        P(g_lbl[i], m, y + (rowH - lblH) / 2, lw, lblH);
        P(g_tb[i], m + lw, y, std::max(W - 2 * m - lw, 50), rowH);
        y += rowH;
    }
    y += m / 2;
    const int x1 = m, w1 = (int)(90 * g_s), x2 = x1 + w1, w2 = (int)(340 * g_s), x3 = x2 + w2;
    P(g_chk[0], x1, y, w1, chkH);
    P(g_chk[1], x2, y, w2, chkH);
    P(g_chk[2], x3, y, std::max(W - x3 - m, (int)(200 * g_s)), chkH);
    P(g_chk[3], x1, y + chkH + m / 4, std::max(W - 2 * m, 100), chkH);
    // (a drop-down list: the height given here is that of the open list)
    P(g_chk[5], x1, y + 2 * chkH + m / 4, std::min(std::max(W - 2 * m, 100), (int)(560 * g_s)), 6 * chkH);
    P(g_chk[6], x1, y + 3 * chkH + m / 4, std::max(W - 2 * m, 100), chkH);
    y += 4 * chkH + m / 4 + m;
    P(g_chk[4], x1, y, std::max(W - 2 * m, 100), chkH);
    y += chkH;
    for (int i = 4; i < 9; ++i) {
        P(g_lbl[i], m, y + (rowH - lblH) / 2, lw, lblH);
        P(g_tb[i], m + lw, y, std::max(W - 2 * m - lw, 50), rowH);
        y += rowH;
    }
    y += m;
    P(g_list, m, y, W - 2 * m, listH);
    ListView_SetColumnWidth(g_list, 0, (W - 2 * m) * 62 / 100);
    ListView_SetColumnWidth(g_list, 1, (W - 2 * m) * 34 / 100);
    y += listH + m;
    const int bw[4] = {(int)(200 * g_s), (int)(120 * g_s), (int)(120 * g_s), (int)(150 * g_s)};
    int x = m;
    for (int i = 0; i < 4; ++i) {
        P(g_btn[i], x, y, bw[i], btnH);
        x += bw[i] + m;
    }
    y += btnH + m;
    P(g_status, m, y, W - 2 * m, stH);
    if (dw) EndDeferWindowPos(dw);
    RedrawWindow(h, nullptr, nullptr, RDW_INVALIDATE | RDW_ERASE | RDW_ALLCHILDREN | RDW_UPDATENOW);
}

static LRESULT CALLBACK WndProc(HWND h, UINT m, WPARAM w, LPARAM l) {
    switch (m) {
    case WM_CREATE: {
        g_main = h;
        {
            HDC sd = GetDC(nullptr);
            g_s = GetDeviceCaps(sd, LOGPIXELSX) / 96.0;
            ReleaseDC(nullptr, sd);
            NONCLIENTMETRICSW ncm = {};
            ncm.cbSize = sizeof(ncm);
            if (SystemParametersInfoW(SPI_GETNONCLIENTMETRICS, sizeof(ncm), &ncm, 0)) g_font = CreateFontIndirectW(&ncm.lfMessageFont);
        }
        HFONT font = g_font ? g_font : (HFONT)GetStockObject(DEFAULT_GUI_FONT);
        const int vals[NTB] = {(int)GetDw(SETTINGS, L"ListenDb", 60), (int)GetDw(SETTINGS, L"RefDb", 83),
                               (int)GetDw(SETTINGS, L"StrengthPct", 100), (int)GetDw(SETTINGS, L"LimitDb", 15),
                               (int)GetDw(SETTINGS, L"VinylAmountPct", 100), (int)GetDw(SETTINGS, L"VinylMonoHz", 150),
                               (int)GetDw(SETTINGS, L"VinylWarmthPct", 30), (int)GetDw(SETTINGS, L"VinylNoisePct", 0),
                               (int)GetDw(SETTINGS, L"VinylWowPct", 0), -(int)GetDw(SETTINGS, L"PreGainCutDb", 0),
                               (int)GetDw(SETTINGS, L"VocalAmountPct", 50)};
        // v23: Vinyl amount and Warmth go to 300 % (100 % is the v16 sound); noise and wow are new, off by default
        const int lo[NTB] = {10, 10, 0, 3, 0, 0, 0, 0, 0, -12, 0}, hi[NTB] = {120, 120, 100, 30, 300, 300, 300, 100, 100, 0, 100};
        const int tic[NTB] = {10, 10, 10, 3, 25, 50, 25, 10, 10, 3, 10};
        for (int i = 0; i < NTB; ++i) {
            const int y = 225 + i * 34;
            g_lbl[i] = CreateWindowExW(0, L"STATIC", L"", WS_CHILD | WS_VISIBLE, 10, y + 4, 230, 20, h, (HMENU)(INT_PTR)(ID_LBL + i), nullptr, nullptr);
            g_tb[i] = CreateWindowExW(0, TRACKBAR_CLASSW, L"", WS_CHILD | WS_VISIBLE | WS_TABSTOP | TBS_AUTOTICKS, 245, y, 445, 30, h, (HMENU)(INT_PTR)(i == 9 ? ID_PREGAIN : i == 10 ? ID_VOCAMT : ID_LISTEN + i), nullptr, nullptr);
            SendMessageW(g_tb[i], TBM_SETRANGEMIN, FALSE, lo[i]);   // (not TBM_SETRANGE: its MAKELONG can't hold -12)
            SendMessageW(g_tb[i], TBM_SETRANGEMAX, TRUE, hi[i]);
            SendMessageW(g_tb[i], TBM_SETTICFREQ, tic[i], 0);
            SendMessageW(g_tb[i], TBM_SETPOS, TRUE, std::min(hi[i], std::max(lo[i], vals[i])));
            SendMessageW(g_lbl[i], WM_SETFONT, (WPARAM)font, TRUE);
        }
        g_chk[0] = CreateWindowExW(0, L"BUTTON", L"Enabled", WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_AUTOCHECKBOX, 10, 362, 80, 20, h, (HMENU)ID_ENABLED, nullptr, nullptr);
        g_chk[1] = CreateWindowExW(0, L"BUTTON", L"Extrapolate beyond ISO 226 range (20-90 phon)", WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_AUTOCHECKBOX, 100, 362, 330, 20, h, (HMENU)ID_EXTRAP, nullptr, nullptr);
        g_chk[2] = CreateWindowExW(0, L"BUTTON", L"Legacy slot (try if no effect)", WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_AUTOCHECKBOX, 440, 362, 250, 20, h, (HMENU)ID_LEGACY, nullptr, nullptr);
        g_chk[3] = CreateWindowExW(0, L"BUTTON", L"Keep overall level (no headroom cut; peaks are limited)", WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_AUTOCHECKBOX, 10, 384, 500, 20, h, (HMENU)ID_KEEP, nullptr, nullptr);
        SendMessageW(g_chk[3], BM_SETCHECK, GetDw(SETTINGS, L"KeepLevel", 1) ? BST_CHECKED : BST_UNCHECKED, 0);
        SendMessageW(g_chk[0], BM_SETCHECK, GetDw(SETTINGS, L"Enabled", 1) ? BST_CHECKED : BST_UNCHECKED, 0);
        SendMessageW(g_chk[1], BM_SETCHECK, GetDw(SETTINGS, L"Extrapolate", 1) ? BST_CHECKED : BST_UNCHECKED, 0);
        g_chk[4] = CreateWindowExW(0, L"BUTTON", L"Vinyl feel (mono bass, rumble filter, softer top, narrower stereo, warmth; surface noise, wow)",
                                   WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_AUTOCHECKBOX, 10, 406, 600, 20, h, (HMENU)ID_VINYL, nullptr, nullptr);
        SendMessageW(g_chk[4], BM_SETCHECK, GetDw(SETTINGS, L"VinylEnabled", 0) ? BST_CHECKED : BST_UNCHECKED, 0);
        // above 12.5 kHz, where ISO 226 has no data (registry HoldTreble: 0, 1, 2)
        g_chk[5] = CreateWindowExW(0, WC_COMBOBOXW, L"", WS_CHILD | WS_VISIBLE | WS_TABSTOP | WS_VSCROLL | CBS_DROPDOWNLIST,
                                   10, 428, 560, 140, h, (HMENU)ID_HOLD, nullptr, nullptr);
        SendMessageW(g_chk[5], CB_ADDSTRING, 0, (LPARAM)L"Above 12.5 kHz: fade the treble boost to flat (ISO 226 has no data there)");
        SendMessageW(g_chk[5], CB_ADDSTRING, 0, (LPARAM)L"Above 12.5 kHz: hold the 12.5 kHz boost up to 20 kHz");
        SendMessageW(g_chk[5], CB_ADDSTRING, 0, (LPARAM)L"Above 12.5 kHz: continue the slope, up to the bass boost");
        SendMessageW(g_chk[5], CB_SETCURSEL, std::min<DWORD>(GetDw(SETTINGS, L"HoldTreble", 0), 2), 0);
        g_chk[6] = CreateWindowExW(0, L"BUTTON", L"Follow Windows volume (set Listening level for full volume; turning Windows down adds more loudness)",
                                   WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_AUTOCHECKBOX, 10, 450, 600, 20, h, (HMENU)ID_FOLLOW, nullptr, nullptr);
        SendMessageW(g_chk[6], BM_SETCHECK, GetDw(SETTINGS, L"FollowVolume", 0) ? BST_CHECKED : BST_UNCHECKED, 0);
        g_chk[7] = CreateWindowExW(0, L"BUTTON", L"Vocal enhancement (voices lifted, the rest turned down under them while someone speaks or sings)",
                                   WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_AUTOCHECKBOX, 10, 472, 600, 20, h, (HMENU)ID_VOCAL, nullptr, nullptr);
        SendMessageW(g_chk[7], BM_SETCHECK, GetDw(SETTINGS, L"VocalEnabled", 0) ? BST_CHECKED : BST_UNCHECKED, 0);
        ReadDefaultVolume();
        SetTimer(h, 1, 300, nullptr);   // follows the volume in the label and the graph
        for (int i = 0; i < NCHK; ++i) SendMessageW(g_chk[i], WM_SETFONT, (WPARAM)font, TRUE);

        g_list = CreateWindowExW(WS_EX_CLIENTEDGE, WC_LISTVIEWW, L"", WS_CHILD | WS_VISIBLE | WS_TABSTOP | LVS_REPORT | LVS_SINGLESEL | LVS_SHOWSELALWAYS, 10, 390, 680, 100, h, (HMENU)ID_LIST, nullptr, nullptr);
        ListView_SetExtendedListViewStyle(g_list, LVS_EX_CHECKBOXES | LVS_EX_FULLROWSELECT);
        LVCOLUMNW c = {};
        c.mask = LVCF_TEXT | LVCF_WIDTH;
        c.pszText = (LPWSTR)L"Playback device"; c.cx = 470; ListView_InsertColumn(g_list, 0, &c);
        c.pszText = (LPWSTR)L"State"; c.cx = 190; ListView_InsertColumn(g_list, 1, &c);
        SendMessageW(g_list, WM_SETFONT, (WPARAM)font, TRUE);

        const struct { int id; const wchar_t* t; int x, w; } B[4] = {
            {ID_ATTACH, L"Attach to ticked devices", 10, 190}, {ID_REFRESH, L"Refresh list", 210, 110}, {ID_UNINSTALL, L"Uninstall", 330, 110},
            {ID_LOG, L"Show driver log", 450, 140}};
        for (auto& b : B) {
            HWND hb = CreateWindowExW(0, L"BUTTON", b.t, WS_CHILD | WS_VISIBLE | WS_TABSTOP | BS_PUSHBUTTON, b.x, 498, b.w, 26, h, (HMENU)(INT_PTR)b.id, nullptr, nullptr);
            SendMessageW(hb, WM_SETFONT, (WPARAM)font, TRUE);
            g_btn[&b - B] = hb;
            // the UAC shield on the buttons that ask for administrator rights
            if (!IsElevated() && (b.id == ID_ATTACH || b.id == ID_UNINSTALL)) SendMessageW(hb, BCM_SETSHIELD, 0, TRUE);
        }
        g_status = CreateWindowExW(0, L"STATIC", L"", WS_CHILD | WS_VISIBLE, 10, 532, 680, 20, h, (HMENU)ID_STATUS, nullptr, nullptr);
        SendMessageW(g_status, WM_SETFONT, (WPARAM)font, TRUE);
        g_tab = CreateWindowExW(0, WC_TABCONTROLW, L"", WS_CHILD | WS_VISIBLE | WS_CLIPSIBLINGS | WS_TABSTOP, 0, 0, 700, 26, h, (HMENU)ID_TAB, nullptr, nullptr);
        SendMessageW(g_tab, WM_SETFONT, (WPARAM)font, TRUE);
        {
            TCITEMW ti = {};
            ti.mask = TCIF_TEXT;
            ti.pszText = (LPWSTR)L"Settings";
            TabCtrl_InsertItem(g_tab, 0, &ti);
            ti.pszText = (LPWSTR)L"About";
            TabCtrl_InsertItem(g_tab, 1, &ti);
        }
        g_about = CreateWindowExW(0, L"STATIC", ABOUT_TEXT, WS_CHILD, 20, 50, 660, 80, h, (HMENU)ID_ABOUT, nullptr, nullptr);
        SendMessageW(g_about, WM_SETFONT, (WPARAM)font, TRUE);
        g_manual = CreateWindowExW(0, L"BUTTON", L"Open the user manual", WS_CHILD | WS_TABSTOP | BS_PUSHBUTTON,
                                   20, 140, 180, 28, h, (HMENU)ID_MANUAL, nullptr, nullptr);
        SendMessageW(g_manual, WM_SETFONT, (WPARAM)font, TRUE);
        g_ready = true;
        Layout(h);
        RefreshList();
        PushSettings(false);   // just shows what's saved: opening the window never asks for anything
        return 0;
    }
    case WM_SIZE:
        if (w != SIZE_MINIMIZED) Layout(h);
        return 0;
    case WM_TIMER:
        if (w == 1 && Following() && ReadDefaultVolume()) PushSettings(false);   // redraw only; the driver follows by itself
        return 0;
    case WM_GETMINMAXINFO: {
        MINMAXINFO* mi = (MINMAXINFO*)l;
        RECT r = {0, 0, (int)(320 * g_s), (int)(200 * g_s)};   // smaller than the controls: it scrolls
        AdjustWindowRect(&r, WS_OVERLAPPEDWINDOW, FALSE);
        mi->ptMinTrackSize.x = r.right - r.left;
        mi->ptMinTrackSize.y = r.bottom - r.top;
        return 0;
    }
    case WM_HSCROLL:
        if (l == 0) OnScroll(h, SB_HORZ, LOWORD(w));   // the window's own scroll bar
        else PushSettings();                          // a slider
        return 0;
    case WM_VSCROLL:
        if (l == 0) OnScroll(h, SB_VERT, LOWORD(w));
        return 0;
    case WM_MOUSEWHEEL: {
        const int d = GET_WHEEL_DELTA_WPARAM(w);
        const bool horiz = (GET_KEYSTATE_WPARAM(w) & MK_SHIFT) || !CanScroll(SB_VERT);
        const int bar = horiz ? SB_HORZ : SB_VERT;
        if (CanScroll(bar)) ScrollTo(h, bar, (bar == SB_VERT ? g_sy : g_sx) - MulDiv(d, (int)(120 * g_s), WHEEL_DELTA));
        return 0;
    }
    case WM_MOUSEHWHEEL:
        if (CanScroll(SB_HORZ)) ScrollTo(h, SB_HORZ, g_sx + MulDiv(GET_WHEEL_DELTA_WPARAM(w), (int)(120 * g_s), WHEEL_DELTA));
        return 0;
    case WM_COMMAND:
        switch (LOWORD(w)) {
        case ID_ENABLED: case ID_EXTRAP: case ID_KEEP: case ID_VINYL: case ID_FOLLOW: case ID_VOCAL: PushSettings(); break;
        case ID_HOLD: if (HIWORD(w) == CBN_SELCHANGE) PushSettings(); break;
        case ID_MANUAL: OpenManual(h); break;
        case ID_ATTACH: DoAttach(); break;
        case ID_REFRESH: RefreshList(); break;
        case ID_UNINSTALL: DoUninstall(); break;
        case ID_LOG: {
            std::wstring lp = L"C:\\ProgramData\\ISO226APO\\apo.log";
            if (GetFileAttributesW(lp.c_str()) == INVALID_FILE_ATTRIBUTES)
                MessageBoxW(h, L"No log yet. It is written when an app plays audio on an attached device.", L"ISO 226", MB_ICONINFORMATION);
            else
                ShellExecuteW(h, L"open", L"notepad.exe", lp.c_str(), nullptr, SW_SHOW);
            break;
        }
        }
        return 0;
    case WM_NOTIFY: {
        const NMHDR* nh = (const NMHDR*)l;
        if (nh->hwndFrom == g_tab && nh->code == TCN_SELCHANGE) ShowPage(TabCtrl_GetCurSel(g_tab));
        return 0;
    }
    case WM_PAINT: {
        PAINTSTRUCT ps;
        HDC dc = BeginPaint(h, &ps);
        if (g_page == 0) DrawGraph(dc);
        EndPaint(h, &ps);
        return 0;
    }
    case WM_DESTROY:
        PostQuitMessage(0);
        return 0;
    }
    return DefWindowProcW(h, m, w, l);
}

// ------------------------------------------------------------------ silent modes (the installer)
// --uninstall: what the Uninstall button does, without asking (run by the uninstaller, so removing
//   the program never leaves the driver attached to a device).
// --update-driver: if the driver is installed, replace it with the one in this exe and restart
//   Windows Audio (run after an upgrade, so the new version is what plays; nothing happens on a
//   fresh install: the user attaches devices in the window).
static int SilentUninstall() {
    const std::wstring dir = InstallDir(), dll = dir + L"\\iso226_apo.dll";
    const bool had = GetFileAttributesW(dll.c_str()) != INVALID_FILE_ATTRIBUTES;
    RestoreProtectedAudioDG();
    const int n = RestoreAll();
    if (had) CallExport(dll, "DllUnregisterServer");
    if (had || n) RestartAudio();
    if (had && !DeleteFileW(dll.c_str())) MoveFileExW(dll.c_str(), nullptr, MOVEFILE_DELAY_UNTIL_REBOOT);
    RemoveDirectoryW(dir.c_str());   // only goes if empty (a .old copy still loaded waits for a reboot)
    return 0;
}

static int SilentUpdateDriver() {
    GrantSettingsAccess();   // the installer runs this: from then on the sliders need no prompt
    const std::wstring dll = InstallDir() + L"\\iso226_apo.dll";
    if (GetFileAttributesW(dll.c_str()) == INVALID_FILE_ATTRIBUTES) return 0;   // not installed
    std::wstring err;
    if (!InstallDll(err)) return 1;
    RestartAudio();
    return 0;
}

int WINAPI wWinMain(HINSTANCE hi, HINSTANCE, PWSTR, int show) {
    EnablePriv(SE_TAKE_OWNERSHIP_NAME);
    EnablePriv(SE_RESTORE_NAME);
    {
        int argc = 0;
        LPWSTR* argv = CommandLineToArgvW(GetCommandLineW(), &argc);
        int rc = -1;
        for (int i = 1; argv && i < argc && rc < 0; ++i) {
            if (lstrcmpiW(argv[i], L"--uninstall") == 0) rc = SilentUninstall();
            else if (lstrcmpiW(argv[i], L"--update-driver") == 0) rc = SilentUpdateDriver();
            else if (lstrcmpiW(argv[i], L"--grant-settings") == 0) rc = GrantSettingsAccess() ? 0 : 1;
            else if (lstrcmpiW(argv[i], L"--detach-all") == 0) rc = UninstallWork();   // the Uninstall button, elevated
            else if (lstrcmpiW(argv[i], L"--attach") == 0) {   // the Attach button, elevated: [--legacy] [--report F] ids...
                bool legacy = false;
                std::wstring rp;
                std::vector<Endpoint> sel;
                const std::vector<Endpoint> all = ListEndpoints();
                for (int j = i + 1; j < argc; ++j) {
                    if (lstrcmpiW(argv[j], L"--legacy") == 0) legacy = true;
                    else if (lstrcmpiW(argv[j], L"--report") == 0 && j + 1 < argc) rp = argv[++j];
                    else for (auto& e : all) if (e.id == argv[j]) sel.push_back(e);
                }
                std::wstring report;
                rc = AttachWork(sel, legacy, report);
                if (!rp.empty()) WriteText(rp, report);
            }
        }
        if (argv) LocalFree(argv);
        if (rc >= 0) return rc;
    }
    INITCOMMONCONTROLSEX ic = {sizeof(ic), ICC_BAR_CLASSES | ICC_LISTVIEW_CLASSES | ICC_TAB_CLASSES};
    InitCommonControlsEx(&ic);
    CoInitializeEx(nullptr, COINIT_APARTMENTTHREADED);   // reading the Windows volume (Follow Windows volume)
    WNDCLASSEXW wc = {};
    wc.cbSize = sizeof(wc);
    wc.lpfnWndProc = WndProc;
    wc.hInstance = hi;
    wc.hCursor = LoadCursor(nullptr, IDC_ARROW);
    wc.hbrBackground = (HBRUSH)(COLOR_BTNFACE + 1);
    wc.style = CS_HREDRAW | CS_VREDRAW;
    wc.lpszClassName = L"ISO226Setup";
    // the program icon (resource 1): title bar / Alt+Tab at the system's sizes for this DPI
    wc.hIcon = (HICON)LoadImageW(hi, MAKEINTRESOURCEW(1), IMAGE_ICON, GetSystemMetrics(SM_CXICON), GetSystemMetrics(SM_CYICON), 0);
    wc.hIconSm = (HICON)LoadImageW(hi, MAKEINTRESOURCEW(1), IMAGE_ICON, GetSystemMetrics(SM_CXSMICON), GetSystemMetrics(SM_CYSMICON), 0);
    RegisterClassExW(&wc);
    HDC sd = GetDC(nullptr);
    const double sc = GetDeviceCaps(sd, LOGPIXELSX) / 96.0;
    ReleaseDC(nullptr, sd);
    RECT wa;
    SystemParametersInfoW(SPI_GETWORKAREA, 0, &wa, 0);
    RECT rc = {0, 0, (int)(720 * sc), (int)(860 * sc)};
    AdjustWindowRect(&rc, WS_OVERLAPPEDWINDOW, FALSE);
    int ww = std::min((int)(rc.right - rc.left), (int)(wa.right - wa.left));
    int wh = std::min((int)(rc.bottom - rc.top), (int)(wa.bottom - wa.top));
    HWND h = CreateWindowExW(0, L"ISO226Setup", L"ISO 226 Loudness Compensation", WS_OVERLAPPEDWINDOW | WS_CLIPCHILDREN | WS_VSCROLL | WS_HSCROLL,
                             wa.left + ((wa.right - wa.left) - ww) / 2, wa.top + ((wa.bottom - wa.top) - wh) / 2, ww, wh, nullptr, nullptr, hi, nullptr);
    ShowWindow(h, show);
    MSG msg;
    while (GetMessageW(&msg, nullptr, 0, 0)) {
        if ((msg.message == WM_MOUSEWHEEL || msg.message == WM_MOUSEHWHEEL) && msg.hwnd != h &&
            (CanScroll(SB_VERT) || CanScroll(SB_HORZ))) {
            POINT pt = {GET_X_LPARAM(msg.lParam), GET_Y_LPARAM(msg.lParam)};
            HWND under = WindowFromPoint(pt);
            const bool own = under == g_list || IsChild(g_list, under) ||
                             (msg.hwnd == g_chk[5] && SendMessageW(g_chk[5], CB_GETDROPPEDSTATE, 0, 0));
            if (!own && GetAncestor(msg.hwnd, GA_ROOT) == h) msg.hwnd = h;
        }
        if (!IsDialogMessageW(h, &msg)) {
            TranslateMessage(&msg);
            DispatchMessageW(&msg);
        }
    }
    return (int)msg.wParam;
}
