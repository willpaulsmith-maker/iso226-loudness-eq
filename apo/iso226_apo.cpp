// iso226_apo.cpp - system-effect Audio Processing Object applying ISO 226
// equal-loudness compensation. Build with MSVC + Windows SDK (see build.bat).
//
//   CLSID {48A686E6-241A-428D-B4B5-677587FBA0A1}
//   Settings: HKLM\SOFTWARE\ISO226APO (DWORDs, live-reloaded)
//     ListenDb, RefDb, StrengthPct, LimitDb, Enabled, Extrapolate, KeepLevel, HoldTreble (v17)
//     VinylEnabled, VinylAmountPct, VinylMonoHz, VinylWarmthPct (v16: vinyl stage before the ISO filters),
//     VinylNoisePct, VinylWowPct (v23)
//     PreGainCutDb (v28): 0..12, the input turned down by that much before everything, while the filter or Vinyl is on
//     VocalEnabled, VocalAmountPct (v30): vocal enhancement right after the pre-gain (pc_vocal.c, Surround Player's):
//       voices (the centre channel, or what left and right have in common) lifted, the rest ducked under them
//
#define WIN32_LEAN_AND_MEAN
#define NOMINMAX
#include <windows.h>
#include <unknwn.h>
#include <audioenginebaseapo.h>
#include <mmdeviceapi.h>
#include <endpointvolume.h>
#include <propsys.h>

#include <atomic>
#include <cstdarg>
#include <cstdio>
#include <cstring>
#include <new>
#include <string>
#include <vector>

#include "iso226_dsp.h"
#include "vinyl_dsp.h"
extern "C" {
#include "pc_vocal.h"
}

// {48A686E6-241A-428D-B4B5-677587FBA0A1}
static const CLSID CLSID_ISO226APO =
    {0x48a686e6, 0x241a, 0x428d, {0xb4, 0xb5, 0x67, 0x75, 0x87, 0xfb, 0xa0, 0xa1}};
#define CLSID_STR L"{48A686E6-241A-428D-B4B5-677587FBA0A1}"
#define SETTINGS_KEY L"SOFTWARE\\ISO226APO"

// What Windows passes to IAudioProcessingObject::Initialize for a system effect: the SDK's
// APOInitSystemEffects (APOInitSystemEffects2 starts the same way).
struct InitSystemEffects {
    UINT32 cbSize;
    CLSID clsid;
    IPropertyStore* pAPOEndpointProperties;
    IPropertyStore* pAPOSystemEffectsProperties;
    void* pReserved;
    IMMDeviceCollection* pDeviceCollection;
};

// KSDATAFORMAT_SUBTYPE_IEEE_FLOAT (defined here to avoid pulling in ksmedia.h)
static const GUID kSubtypeFloat =
    {0x00000003, 0x0000, 0x0010, {0x80, 0x00, 0x00, 0xaa, 0x00, 0x38, 0x9b, 0x71}};

static HINSTANCE g_hInst = nullptr;

// Diagnostic log (non-real-time paths only; capped at 1 MB). Dir is created by the installer.
static void Log(const char* fmt, ...) {
    HANDLE f = CreateFileW(L"C:\\ProgramData\\ISO226APO\\apo.log", FILE_APPEND_DATA,
                           FILE_SHARE_READ | FILE_SHARE_WRITE, nullptr, OPEN_ALWAYS,
                           FILE_ATTRIBUTE_NORMAL, nullptr);
    if (f == INVALID_HANDLE_VALUE) return;
    LARGE_INTEGER sz = {};
    if (GetFileSizeEx(f, &sz) && sz.QuadPart < (1 << 20)) {
        char buf[600];
        SYSTEMTIME t;
        GetLocalTime(&t);
        int n = snprintf(buf, sizeof(buf), "%02d:%02d:%02d.%03d pid=%lu tid=%lu ", t.wHour, t.wMinute,
                         t.wSecond, t.wMilliseconds, GetCurrentProcessId(), GetCurrentThreadId());
        va_list ap;
        va_start(ap, fmt);
        n += vsnprintf(buf + n, sizeof(buf) - n - 2, fmt, ap);
        va_end(ap);
        if (n > (int)sizeof(buf) - 3) n = sizeof(buf) - 3;
        buf[n++] = '\r';
        buf[n++] = '\n';
        DWORD w;
        WriteFile(f, buf, n, &w, nullptr);
    }
    CloseHandle(f);
}
static void LogGuid(const char* what, REFIID r) {
    wchar_t g[64] = L"";
    StringFromGUID2(r, g, 64);
    Log("%s %ls", what, g);
}
static std::atomic<long> g_objects{0};
static std::atomic<long> g_locks{0};

// ---------------------------------------------------------------------------
static bool IsFloat32(const UNCOMPRESSEDAUDIOFORMAT& f) {
    return IsEqualGUID(f.guidFormatType, kSubtypeFloat) &&
           f.dwBytesPerSampleContainer == 4 && f.dwValidBitsPerSample == 32 &&
           f.dwSamplesPerFrame >= 1 && f.dwSamplesPerFrame <= 16;
}

static DWORD ReadDword(HKEY k, const wchar_t* name, DWORD def) {
    DWORD v = 0, sz = sizeof(v), type = 0;
    if (k && RegQueryValueExW(k, name, nullptr, &type, (LPBYTE)&v, &sz) == ERROR_SUCCESS &&
        type == REG_DWORD)
        return v;
    return def;
}

// ---------------------------------------------------------------------------
class ISO226APO final : public IAudioProcessingObject,
                        public IAudioProcessingObjectRT,
                        public IAudioProcessingObjectConfiguration,
                        public IAudioSystemEffects {
public:
    explicit ISO226APO(IUnknown* outer = nullptr) : m_outer(outer) {
        m_inner.o = this;
        Log("ISO226APO constructed (aggregated=%d)", outer ? 1 : 0);
        InitializeCriticalSection(&m_cs);
        m_stop = CreateEventW(nullptr, TRUE, FALSE, nullptr);
        m_wake = CreateEventW(nullptr, FALSE, FALSE, nullptr);
        m_reg = CreateEventW(nullptr, FALSE, FALSE, nullptr);
        ++g_objects;
    }

    // ---- IUnknown (supports COM aggregation: the audio engine creates us with an outer unknown) ----
    struct InnerUnk final : IUnknown {
        ISO226APO* o = nullptr;
        STDMETHODIMP QueryInterface(REFIID r, void** p) override { return o->InnerQI(r, p); }
        STDMETHODIMP_(ULONG) AddRef() override { return o->InnerAddRef(); }
        STDMETHODIMP_(ULONG) Release() override { return o->InnerRelease(); }
    } m_inner;
    IUnknown* m_outer = nullptr;

    // Non-delegating versions (identity / lifetime of the object itself)
    HRESULT InnerQI(REFIID riid, void** ppv) {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (riid == __uuidof(IUnknown)) {
            *ppv = static_cast<IUnknown*>(&m_inner);
            LogGuid("QI ok", riid);
            InnerAddRef();
            return S_OK;
        }
        if (riid == __uuidof(IAudioProcessingObject))
            *ppv = static_cast<IAudioProcessingObject*>(this);
        else if (riid == __uuidof(IAudioProcessingObjectRT))
            *ppv = static_cast<IAudioProcessingObjectRT*>(this);
        else if (riid == __uuidof(IAudioProcessingObjectConfiguration))
            *ppv = static_cast<IAudioProcessingObjectConfiguration*>(this);
        else if (riid == __uuidof(IAudioSystemEffects))
            *ppv = static_cast<IAudioSystemEffects*>(this);
        else {
            LogGuid("QI unsupported", riid);
            return E_NOINTERFACE;
        }
        LogGuid("QI ok", riid);
        reinterpret_cast<IUnknown*>(*ppv)->AddRef();  // delegating AddRef (-> outer when aggregated)
        return S_OK;
    }
    ULONG InnerAddRef() { return ++m_ref; }
    ULONG InnerRelease() {
        long r = --m_ref;
        if (r == 0) delete this;
        return r;
    }

    // Delegating versions (what the interface pointers expose)
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        return m_outer ? m_outer->QueryInterface(riid, ppv) : InnerQI(riid, ppv);
    }
    STDMETHODIMP_(ULONG) AddRef() override { return m_outer ? m_outer->AddRef() : InnerAddRef(); }
    STDMETHODIMP_(ULONG) Release() override { return m_outer ? m_outer->Release() : InnerRelease(); }

    // ---- IAudioProcessingObject ----
    STDMETHODIMP Reset() override {
        m_resetState = true;
        return S_OK;
    }
    STDMETHODIMP GetLatency(HNSTIME* pTime) override {
        if (!pTime) return E_POINTER;
        *pTime = 0;
        return S_OK;
    }
    STDMETHODIMP GetRegistrationProperties(APO_REG_PROPERTIES** ppRegProps) override {
        Log("GetRegistrationProperties");
        if (!ppRegProps) return E_POINTER;
        const UINT32 nIf = 4;
        const size_t cb = sizeof(APO_REG_PROPERTIES) + (nIf - 1) * sizeof(IID);
        auto* p = (APO_REG_PROPERTIES*)CoTaskMemAlloc(cb);
        if (!p) return E_OUTOFMEMORY;
        ZeroMemory(p, cb);
        p->clsid = CLSID_ISO226APO;
        p->Flags = (APO_FLAG)(APO_FLAG_INPLACE | APO_FLAG_SAMPLESPERFRAME_MUST_MATCH |
                              APO_FLAG_FRAMESPERSECOND_MUST_MATCH |
                              APO_FLAG_BITSPERSAMPLE_MUST_MATCH);
        wcscpy_s(p->szFriendlyName, L"ISO 226 Loudness Compensation");
        wcscpy_s(p->szCopyrightInfo, L"Public domain");
        p->u32MajorVersion = 1;
        p->u32MinorVersion = 0;
        p->u32MinInputConnections = p->u32MaxInputConnections = 1;
        p->u32MinOutputConnections = p->u32MaxOutputConnections = 1;
        p->u32MaxInstances = 0xFFFFFFFF;
        p->u32NumAPOInterfaces = nIf;
        p->iidAPOInterfaceList[0] = __uuidof(IAudioProcessingObject);
        p->iidAPOInterfaceList[1] = __uuidof(IAudioProcessingObjectRT);
        p->iidAPOInterfaceList[2] = __uuidof(IAudioProcessingObjectConfiguration);
        p->iidAPOInterfaceList[3] = __uuidof(IAudioSystemEffects);
        *ppRegProps = p;
        return S_OK;
    }
    STDMETHODIMP Initialize(UINT32 cb, BYTE* data) override {
        Log("Initialize cbData=%u", cb);
        // which endpoint this instance runs on (for Follow Windows volume): the last device of the
        // collection Windows passes in is the endpoint; else its GUID property gives the id
        if (data && cb >= sizeof(InitSystemEffects) && !m_thread) {   // before the worker exists (it reads m_endpoint)
            const InitSystemEffects* init = reinterpret_cast<const InitSystemEffects*>(data);
            UINT n = 0;
            IMMDevice* d = nullptr;
            LPWSTR id = nullptr;
            if (init->pDeviceCollection && SUCCEEDED(init->pDeviceCollection->GetCount(&n)) && n &&
                SUCCEEDED(init->pDeviceCollection->Item(n - 1, &d)) && SUCCEEDED(d->GetId(&id))) {
                m_endpoint = id;
            } else if (init->pAPOEndpointProperties) {
                PROPVARIANT v;
                PropVariantInit(&v);
                static const PROPERTYKEY kGuid = {{0x1da5d803, 0xd492, 0x4edd, {0x8c, 0x23, 0xe0, 0xc0, 0xff, 0xee, 0x7f, 0x0e}}, 4};
                if (SUCCEEDED(init->pAPOEndpointProperties->GetValue(kGuid, &v)) && v.vt == VT_LPWSTR && v.pwszVal)
                    m_endpoint = std::wstring(L"{0.0.0.00000000}.") + v.pwszVal;   // render endpoints
                PropVariantClear(&v);
            }
            if (id) CoTaskMemFree(id);
            if (d) d->Release();
            Log("endpoint %ls", m_endpoint.empty() ? L"(unknown)" : m_endpoint.c_str());
        }
        if (!m_thread) {
            m_thread = CreateThread(nullptr, 0, &ISO226APO::WorkerThunk, this, 0, nullptr);
        }
        return S_OK;
    }
    STDMETHODIMP IsInputFormatSupported(IAudioMediaType* pOut, IAudioMediaType* pReq,
                                        IAudioMediaType** ppSupported) override {
        return CheckFormat(pOut, pReq, ppSupported);
    }
    STDMETHODIMP IsOutputFormatSupported(IAudioMediaType* pIn, IAudioMediaType* pReq,
                                         IAudioMediaType** ppSupported) override {
        return CheckFormat(pIn, pReq, ppSupported);
    }
    STDMETHODIMP GetInputChannelCount(UINT32* pu32) override {
        if (!pu32) return E_POINTER;
        *pu32 = m_ch ? m_ch : 2;
        return S_OK;
    }

    // ---- IAudioProcessingObjectConfiguration ----
    STDMETHODIMP LockForProcess(UINT32 nIn, APO_CONNECTION_DESCRIPTOR** ppIn, UINT32 nOut,
                                APO_CONNECTION_DESCRIPTOR** ppOut) override {
        if (nIn != 1 || nOut != 1 || !ppIn || !ppOut || !ppIn[0] || !ppIn[0]->pFormat)
            return E_INVALIDARG;
        UNCOMPRESSEDAUDIOFORMAT fmt = {};
        HRESULT hr = ppIn[0]->pFormat->GetUncompressedAudioFormat(&fmt);
        Log("LockForProcess hr=0x%08lx ch=%lu bytes=%lu valid=%lu fs=%.0f type=%08lx", (unsigned long)hr,
            fmt.dwSamplesPerFrame, fmt.dwBytesPerSampleContainer, fmt.dwValidBitsPerSample,
            (double)fmt.fFramesPerSecond, fmt.guidFormatType.Data1);
        if (FAILED(hr)) return hr;
        if (!IsFloat32(fmt)) return APOERR_FORMAT_NOT_SUPPORTED;

        m_ch = fmt.dwSamplesPerFrame;
        m_state.assign((size_t)m_ch * iso226::MAXB * 2, 0.0);
        m_frame.assign(m_ch ? m_ch : 1, 0.0);
        m_lim.init(fmt.fFramesPerSecond);
        m_vin.init(m_ch, fmt.dwChannelMask, fmt.fFramesPerSecond);   // (sizes the wow delay line: not on the audio thread)
        pc_vocal_free(&m_voc);   // (allocates: here, not on the audio thread)
        m_voc = pc_vocal_create((int)fmt.fFramesPerSecond);
        m_mask = fmt.dwChannelMask ? fmt.dwChannelMask : (m_ch == 2 ? 0x3 : m_ch == 6 ? 0x60F : m_ch == 8 ? 0x63F : 0);
        m_localV = vinyl::Coeffs();
        m_fs.store(fmt.fFramesPerSecond);
        m_localVer = 0;  // force pull of fresh coefficients
        m_local = iso226::Coeffs();
        SetEvent(m_wake);  // worker redesigns for this sample rate
        m_locked = true;
        Log("LockForProcess OK");
        return S_OK;
    }
    STDMETHODIMP UnlockForProcess() override {
        Log("UnlockForProcess");
        m_locked = false;
        return S_OK;
    }

    // ---- IAudioProcessingObjectRT (real-time thread: no allocation, no blocking) ----
    STDMETHODIMP_(void) APOProcess(UINT32 nIn, APO_CONNECTION_PROPERTY** ppIn, UINT32 nOut,
                                   APO_CONNECTION_PROPERTY** ppOut) override {
        if (!m_loggedProc.exchange(true)) Log("first APOProcess frames=%u flags=%d", ppIn && ppIn[0] ? ppIn[0]->u32ValidFrameCount : 0, ppIn && ppIn[0] ? (int)ppIn[0]->u32BufferFlags : -1);
        if (nIn < 1 || nOut < 1 || !ppIn || !ppOut) return;
        APO_CONNECTION_PROPERTY* ci = ppIn[0];
        APO_CONNECTION_PROPERTY* co = ppOut[0];
        co->u32ValidFrameCount = ci->u32ValidFrameCount;
        co->u32BufferFlags = ci->u32BufferFlags;

        if (ci->u32BufferFlags == BUFFER_SILENT) {
            std::fill(m_state.begin(), m_state.end(), 0.0);  // let filter tails die
            m_lim.reset();
            m_vin.reset();
            if (m_voc) pc_vocal_reset(m_voc);
            return;
        }
        if (ci->u32BufferFlags != BUFFER_VALID || m_ch == 0) return;

        const UINT32 frames = ci->u32ValidFrameCount;
        float* src = reinterpret_cast<float*>(ci->pBuffer);
        float* dst = reinterpret_cast<float*>(co->pBuffer);
        if (src != dst) memcpy(dst, src, (size_t)frames * m_ch * sizeof(float));

        PullCoeffs();
        if (m_resetState.exchange(false)) {
            std::fill(m_state.begin(), m_state.end(), 0.0);
            m_vin.reset();
        }
        Filter(dst, frames);
    }
    STDMETHODIMP_(UINT32) CalcInputFrames(UINT32 out) override { return out; }
    STDMETHODIMP_(UINT32) CalcOutputFrames(UINT32 in) override { return in; }

private:
    ~ISO226APO() {
        if (m_thread) {
            SetEvent(m_stop);
            WaitForSingleObject(m_thread, 2000);
            CloseHandle(m_thread);
        }
        CloseHandle(m_stop);
        CloseHandle(m_wake);
        CloseHandle(m_reg);
        pc_vocal_free(&m_voc);
        DeleteCriticalSection(&m_cs);
        --g_objects;
    }

    HRESULT CheckFormat(IAudioMediaType* pOther, IAudioMediaType* pReq,
                        IAudioMediaType** ppSupported) {
        HRESULT hr = CheckFormatImpl(pOther, pReq, ppSupported);
        Log("CheckFormat -> 0x%08lx", (unsigned long)hr);
        return hr;
    }
    HRESULT CheckFormatImpl(IAudioMediaType* pOther, IAudioMediaType* pReq,
                            IAudioMediaType** ppSupported) {
        if (!pReq || !ppSupported) return E_POINTER;
        *ppSupported = nullptr;
        UNCOMPRESSEDAUDIOFORMAT f = {};
        HRESULT hrf = pReq->GetUncompressedAudioFormat(&f);
        Log("requested fmt hr=0x%08lx ch=%lu bytes=%lu valid=%lu fs=%.0f type=%08lx other=%s", (unsigned long)hrf,
            f.dwSamplesPerFrame, f.dwBytesPerSampleContainer, f.dwValidBitsPerSample, (double)f.fFramesPerSecond,
            f.guidFormatType.Data1, pOther ? "yes" : "no");
        if (FAILED(hrf) || !IsFloat32(f)) return APOERR_FORMAT_NOT_SUPPORTED;
        if (pOther) {  // in-place: both sides must agree on channels + rate
            UNCOMPRESSEDAUDIOFORMAT o = {};
            if (FAILED(pOther->GetUncompressedAudioFormat(&o)) ||
                o.dwSamplesPerFrame != f.dwSamplesPerFrame ||
                o.fFramesPerSecond != f.fFramesPerSecond)
                return APOERR_FORMAT_NOT_SUPPORTED;
        }
        pReq->AddRef();
        *ppSupported = pReq;
        return S_OK;
    }

    // Copy newer coefficients if the worker has published some (never blocks).
    void PullCoeffs() {
        if (TryEnterCriticalSection(&m_cs)) {
            if (m_pendingVer != m_localVer) {
                m_local = m_pending;
                m_localV = m_pendingV;
                m_localVer = m_pendingVer;
            }
            LeaveCriticalSection(&m_cs);
        }
    }

    void Filter(float* buf, UINT32 frames) {
        const int n = m_local.n;
        const double pre = m_local.pre;
        const bool vin = m_localV.on != 0;
        const double gTarget = m_local.gain;
        const UINT32 ch = m_ch;
        // pre-gain first (eased over ~10 ms, so moving the slider doesn't click), then the vocal enhancement
        if (m_gain != gTarget || m_gain != 1.0)
            for (UINT32 i = 0; i < frames; ++i) {
                if (m_gain != gTarget) {
                    m_gain += (gTarget - m_gain) * m_gainStep;
                    if (std::fabs(m_gain - gTarget) < 1e-6) m_gain = gTarget;
                }
                if (m_gain != 1.0)
                    for (UINT32 c = 0; c < ch; ++c) buf[i * ch + c] = (float)(buf[i * ch + c] * m_gain);
            }
        if (m_voc && m_mask) {   // (ramps itself in and out; untouched at 0)
            void* d[1] = {buf};
            pc_vocal_process(m_voc, d, (int)frames, (int)ch, PC_VOCAL_FLT, m_mask, m_local.vocal);
        }
        if (n == 0 && pre == 1.0 && !vin && !m_lim.active()) {  // bypass
            m_vin.frame(m_localV, nullptr);  // (just notes that the vinyl stage is off)
            return;
        }
        double* f = m_frame.data();
        m_lim.thr = m_local.limThr;
        for (UINT32 i = 0; i < frames; ++i) {
            for (UINT32 c = 0; c < ch; ++c) f[c] = (double)buf[i * ch + c];
            if (vin) m_vin.frame(m_localV, f);   // vinyl stage first, then the loudness filters
            for (UINT32 c = 0; c < ch; ++c) {
                double x = f[c] * pre;
                double* z = &m_state[(size_t)c * iso226::MAXB * 2];
                for (int k = 0; k < n; ++k) {
                    const iso226::Biquad& q = m_local.bq[k];
                    const double y = q.b0 * x + z[2 * k];
                    z[2 * k] = q.b1 * x - q.a1 * y + z[2 * k + 1];
                    z[2 * k + 1] = q.b2 * x - q.a2 * y;
                    x = y;
                }
                // runaway/NaN guard only. It used to clamp at +-4, which clipped boosted bass before the
                // limiter saw it (0.9 at 40 Hz +15 dB is 5.0); boosts go up to 40 dB (x100)
                if (!(x == x)) x = 0.0;
                if (x > 1000.0) x = 1000.0;
                if (x < -1000.0) x = -1000.0;
                f[c] = x;
            }
            // peaks the boost pushes past -1 dBFS (keep level on; with the preamp cut only the odd
            // transient): a smooth gain change on all channels together, not clipping
            m_lim.frame(f, ch);
            for (UINT32 c = 0; c < ch; ++c) buf[i * ch + c] = (float)f[c];
        }
    }

    // ---- worker: watches the registry, redesigns the filters ----
    static DWORD WINAPI WorkerThunk(LPVOID p) {
        static_cast<ISO226APO*>(p)->Worker();
        return 0;
    }

    // ---- Follow Windows volume: the endpoint's master volume, polled on the worker thread ----
    // The filter runs before Windows' volume (a stream effect), so it can't hear the level; with
    // FollowVolume on, the Listening level slider means "at full Windows volume" and the volume's
    // dB (0 at full, negative below) is added to it. With a software volume (no volume control in
    // the device), turning down also leaves headroom after the filter, so the limiter's ceiling
    // rises by the same amount (the Windows mix clips only after the volume).
    bool PollVolume() {   // true when the volume changed enough to redesign
        if (!m_vol) {
            if (m_endpoint.empty() || GetTickCount() - m_volTried < 5000) return false;
            m_volTried = GetTickCount();
            IMMDeviceEnumerator* e = nullptr;
            IMMDevice* d = nullptr;
            if (SUCCEEDED(CoCreateInstance(__uuidof(MMDeviceEnumerator), nullptr, CLSCTX_ALL, __uuidof(IMMDeviceEnumerator), (void**)&e)) &&
                SUCCEEDED(e->GetDevice(m_endpoint.c_str(), &d)) &&
                SUCCEEDED(d->Activate(__uuidof(IAudioEndpointVolume), CLSCTX_ALL, nullptr, (void**)&m_vol))) {
                DWORD hw = 0;
                m_vol->QueryHardwareSupport(&hw);
                m_volSoftware = !(hw & ENDPOINT_HARDWARE_SUPPORT_VOLUME);
                Log("follow volume: watching the endpoint volume (%s)", m_volSoftware ? "software" : "hardware");
            } else {
                Log("follow volume: no endpoint volume yet");
            }
            if (d) d->Release();
            if (e) e->Release();
            if (!m_vol) return false;
        }
        float db = 0;
        if (FAILED(m_vol->GetMasterVolumeLevel(&db))) {   // endpoint gone or reset: reacquire later
            m_vol->Release();
            m_vol = nullptr;
            return false;
        }
        if (db > 0) db = 0;
        if (db < -96) db = -96;
        if (std::fabs(db - m_volDb) < 0.1) return false;
        m_volDb = db;
        return true;
    }

    void Worker() {
        CoInitializeEx(nullptr, COINIT_MULTITHREADED);
        HKEY key = nullptr;
        bool armed = false;
        HANDLE waits[3] = {m_stop, m_reg, m_wake};
        Redesign(key);
        for (;;) {
            if (!key &&
                RegOpenKeyExW(HKEY_LOCAL_MACHINE, SETTINGS_KEY, 0,
                              KEY_READ | KEY_NOTIFY | KEY_WOW64_64KEY, &key) == ERROR_SUCCESS)
                Redesign(key);
            if (key && !armed)
                armed = RegNotifyChangeKeyValue(key, FALSE, REG_NOTIFY_CHANGE_LAST_SET, m_reg,
                                                TRUE) == ERROR_SUCCESS;
            // with Follow Windows volume on, look at the volume 5 times a second
            DWORD r = WaitForMultipleObjects(3, waits, FALSE, m_follow ? 200 : (key ? INFINITE : 2000));
            if (r == WAIT_OBJECT_0) break;                    // stop
            if (r == WAIT_OBJECT_0 + 1) armed = false;        // registry changed
            if (r != WAIT_TIMEOUT) Redesign(key);
            else if (m_follow && PollVolume()) Redesign(key);
        }
        if (key) RegCloseKey(key);
        if (m_vol) { m_vol->Release(); m_vol = nullptr; }
        CoUninitialize();
    }

    void Redesign(HKEY key) {
        iso226::Params p;
        p.listen = (int)ReadDword(key, L"ListenDb", 60);
        p.ref = (int)ReadDword(key, L"RefDb", 83);
        p.strength = (int)ReadDword(key, L"StrengthPct", 100);
        p.limit = (int)ReadDword(key, L"LimitDb", 15);
        p.enabled = (int)ReadDword(key, L"Enabled", 1);
        p.extrapolate = (int)ReadDword(key, L"Extrapolate", 1);
        p.keepLevel = (int)ReadDword(key, L"KeepLevel", 1);
        p.holdTreble = (int)std::min<DWORD>(ReadDword(key, L"HoldTreble", 0), 2);   // 0 fade, 1 hold, 2 slope
        m_follow = ReadDword(key, L"FollowVolume", 0) != 0;
        double thr = iso226::Limiter::T;
        if (m_follow) {
            if (!m_vol) PollVolume();
            if (m_vol) {
                p.listen = (int)std::lround(p.listen + m_volDb);   // the slider is the level at full volume
                if (m_volSoftware) thr = std::min(thr * std::pow(10.0, -m_volDb / 20.0), 100.0);
            }
        }
        p.listen = std::min(std::max(p.listen, 0), 140);
        p.ref = std::min(std::max(p.ref, 0), 140);
        p.strength = std::min(std::max(p.strength, 0), 100);
        p.limit = std::min(std::max(p.limit, 0), 40);

        double fs = m_fs.load();
        if (fs <= 0) fs = 48000.0;
        iso226::Coeffs c;
        iso226::design(p, fs, c);
        c.limThr = thr;
        if (m_follow && m_vol) Log("follow volume: %.1f dB -> listening %d dB, limiter %.2f", m_volDb, p.listen, thr);

        vinyl::Params vp;
        vp.enabled = (int)ReadDword(key, L"VinylEnabled", 0);
        vp.amount = (int)ReadDword(key, L"VinylAmountPct", 100);
        vp.monoHz = (int)ReadDword(key, L"VinylMonoHz", 150);
        vp.warmth = (int)ReadDword(key, L"VinylWarmthPct", 30);
        vp.noise = (int)ReadDword(key, L"VinylNoisePct", 0);
        vp.wow = (int)ReadDword(key, L"VinylWowPct", 0);
        vinyl::Coeffs cv;
        vinyl::design(vp, fs, cv);
        const DWORD cut = std::min<DWORD>(ReadDword(key, L"PreGainCutDb", 0), 12);
        const DWORD voc = ReadDword(key, L"VocalEnabled", 0) ? std::min<DWORD>(ReadDword(key, L"VocalAmountPct", 50), 100) : 0;
        c.vocal = voc / 100.0;
        c.gain = (p.enabled || vp.enabled || voc > 0) && cut > 0 ? std::pow(10.0, -(double)cut / 20.0) : 1.0;
        m_gainStep = 1.0 - std::exp(-1.0 / (0.01 * fs));

        EnterCriticalSection(&m_cs);
        m_pending = c;
        m_pendingV = cv;
        ++m_pendingVer;
        LeaveCriticalSection(&m_cs);
    }

    std::atomic<long> m_ref{1};
    CRITICAL_SECTION m_cs;
    HANDLE m_stop = nullptr, m_wake = nullptr, m_reg = nullptr, m_thread = nullptr;

    std::atomic<double> m_fs{48000.0};
    std::wstring m_endpoint;                 // set in Initialize, then read by the worker only
    IAudioEndpointVolume* m_vol = nullptr;   // worker thread only
    bool m_volSoftware = true;               // worker thread only
    float m_volDb = 0;                       // worker thread only
    DWORD m_volTried = 0;                    // worker thread only
    bool m_follow = false;                   // worker thread only
    UINT32 m_ch = 0;
    bool m_locked = false;
    std::atomic<bool> m_resetState{false};
    std::atomic<bool> m_loggedProc{false};

    iso226::Coeffs m_pending;       // guarded by m_cs
    unsigned m_pendingVer = 0;      // guarded by m_cs
    vinyl::Coeffs m_pendingV;       // guarded by m_cs
    iso226::Coeffs m_local;         // RT thread only
    vinyl::Coeffs m_localV;         // RT thread only
    vinyl::Processor m_vin;         // RT thread only
    PCVocal* m_voc = nullptr;       // vocal enhancement (made in LockForProcess; RT thread only after that)
    unsigned long long m_mask = 0;  // the stream's speaker layout (WAVE bits)
    double m_gain = 1.0;            // RT thread only: the pre-gain now, easing to m_local.gain
    double m_gainStep = 0.002;      // (written by the worker: a double, read whole on x64)
    unsigned m_localVer = 0;        // RT thread only
    std::vector<double> m_state;    // RT thread only: 2 doubles per biquad per channel
    std::vector<double> m_frame;    // RT thread only: one frame between the filters and the limiter
    iso226::Limiter m_lim;          // RT thread only
};

// ---------------------------------------------------------------------------
class Factory final : public IClassFactory {
public:
    STDMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == __uuidof(IUnknown) || riid == __uuidof(IClassFactory)) {
            LogGuid("Factory QI ok", riid);
            *ppv = static_cast<IClassFactory*>(this);
            AddRef();
            return S_OK;
        }
        LogGuid("Factory QI UNSUPPORTED", riid);
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    STDMETHODIMP_(ULONG) AddRef() override { return 2; }   // static lifetime
    STDMETHODIMP_(ULONG) Release() override { return 1; }
    STDMETHODIMP CreateInstance(IUnknown* outer, REFIID riid, void** ppv) override {
        LogGuid("CreateInstance riid", riid);
        if (outer && !(riid == __uuidof(IUnknown))) { Log("CreateInstance: aggregation needs IUnknown"); return CLASS_E_NOAGGREGATION; }
        auto* o = new (std::nothrow) ISO226APO(outer);
        if (!o) { Log("CreateInstance: out of memory"); return E_OUTOFMEMORY; }
        HRESULT hr = o->InnerQI(riid, ppv);
        o->InnerRelease();
        Log("CreateInstance -> 0x%08lx", (unsigned long)hr);
        return hr;
    }
    STDMETHODIMP LockServer(BOOL lock) override {
        lock ? ++g_locks : --g_locks;
        return S_OK;
    }
};
static Factory g_factory;

// ---------------------------------------------------------------------------
// Registration (regsvr32 iso226_apo.dll, run elevated)
static bool SetKeyValue(const wchar_t* sub, const wchar_t* name, DWORD type, const void* data,
                        DWORD cb) {
    HKEY k = nullptr;
    if (RegCreateKeyExW(HKEY_LOCAL_MACHINE, sub, 0, nullptr, 0, KEY_WRITE | KEY_WOW64_64KEY,
                        nullptr, &k, nullptr) != ERROR_SUCCESS)
        return false;
    LONG r = RegSetValueExW(k, name, 0, type, (const BYTE*)data, cb);
    RegCloseKey(k);
    return r == ERROR_SUCCESS;
}
static bool SetStr(const wchar_t* sub, const wchar_t* name, const wchar_t* v) {
    return SetKeyValue(sub, name, REG_SZ, v, (DWORD)((wcslen(v) + 1) * sizeof(wchar_t)));
}
static bool SetDw(const wchar_t* sub, const wchar_t* name, DWORD v) {
    return SetKeyValue(sub, name, REG_DWORD, &v, sizeof(v));
}
static bool DeleteTree(const wchar_t* parent, const wchar_t* child) {
    HKEY k = nullptr;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, parent, 0,
                      DELETE | KEY_ENUMERATE_SUB_KEYS | KEY_QUERY_VALUE | KEY_SET_VALUE |
                          KEY_WOW64_64KEY,
                      &k) != ERROR_SUCCESS)
        return false;
    LONG r = RegDeleteTreeW(k, child);
    RegCloseKey(k);
    return r == ERROR_SUCCESS;
}

STDAPI DllRegisterServer() {
    wchar_t path[MAX_PATH];
    if (!GetModuleFileNameW(g_hInst, path, MAX_PATH)) return E_FAIL;
    const wchar_t* clsKey = L"SOFTWARE\\Classes\\CLSID\\" CLSID_STR;
    const wchar_t* inproc = L"SOFTWARE\\Classes\\CLSID\\" CLSID_STR L"\\InprocServer32";
    const wchar_t* apoKey = L"SOFTWARE\\Classes\\AudioEngine\\AudioProcessingObjects\\" CLSID_STR;
    bool ok = SetStr(clsKey, nullptr, L"ISO 226 Loudness Compensation") &&
              SetStr(inproc, nullptr, path) && SetStr(inproc, L"ThreadingModel", L"Both") &&
              SetStr(apoKey, L"FriendlyName", L"ISO 226 Loudness Compensation") &&
              SetStr(apoKey, L"Copyright", L"Public domain") &&
              SetDw(apoKey, L"MajorVersion", 1) && SetDw(apoKey, L"MinorVersion", 0) &&
              SetDw(apoKey, L"Flags", 0xF) &&  // INPLACE | the three MUST_MATCH flags
              SetDw(apoKey, L"MinInputConnections", 1) && SetDw(apoKey, L"MaxInputConnections", 1) &&
              SetDw(apoKey, L"MinOutputConnections", 1) && SetDw(apoKey, L"MaxOutputConnections", 1) &&
              SetDw(apoKey, L"MaxInstances", 0xFFFFFFFF) && SetDw(apoKey, L"NumAPOInterfaces", 4) &&
              SetStr(apoKey, L"APOInterface0", L"{FD7F2B29-24D0-4b5c-B177-592C39F9CA10}") &&
              SetStr(apoKey, L"APOInterface1", L"{9E1D6A6D-DDBC-4E95-A4C7-AD64BA37846C}") &&
              SetStr(apoKey, L"APOInterface2", L"{0E5ED805-ABA6-49c3-8F9A-2B8C889C4FA8}") &&
              SetStr(apoKey, L"APOInterface3", L"{5FA00F27-ADD6-499a-8A9D-6B98521FA75B}");
    // Default settings (only create if absent so re-registering keeps your values)
    HKEY k = nullptr;
    if (RegOpenKeyExW(HKEY_LOCAL_MACHINE, SETTINGS_KEY, 0, KEY_READ | KEY_WOW64_64KEY, &k) ==
        ERROR_SUCCESS) {
        RegCloseKey(k);
    } else {
        ok = ok && SetDw(SETTINGS_KEY, L"ListenDb", 60) && SetDw(SETTINGS_KEY, L"RefDb", 83) &&
             SetDw(SETTINGS_KEY, L"StrengthPct", 100) && SetDw(SETTINGS_KEY, L"LimitDb", 15) &&
             SetDw(SETTINGS_KEY, L"Enabled", 1) && SetDw(SETTINGS_KEY, L"Extrapolate", 1);
    }
    return ok ? S_OK : E_ACCESSDENIED;
}

STDAPI DllUnregisterServer() {
    DeleteTree(L"SOFTWARE\\Classes\\CLSID", CLSID_STR);
    DeleteTree(L"SOFTWARE\\Classes\\AudioEngine\\AudioProcessingObjects", CLSID_STR);
    return S_OK;  // settings key left in place on purpose
}

STDAPI DllGetClassObject(REFCLSID rclsid, REFIID riid, LPVOID* ppv) {
    LogGuid("DllGetClassObject clsid", rclsid);
    if (!ppv) return E_POINTER;
    if (rclsid != CLSID_ISO226APO) {
        Log("DllGetClassObject: CLSID mismatch");
        *ppv = nullptr;
        return CLASS_E_CLASSNOTAVAILABLE;
    }
    LogGuid("DllGetClassObject riid", riid);
    HRESULT hr = g_factory.QueryInterface(riid, ppv);
    Log("DllGetClassObject -> 0x%08lx", (unsigned long)hr);
    return hr;
}

STDAPI DllCanUnloadNow() { return (g_objects == 0 && g_locks == 0) ? S_OK : S_FALSE; }

BOOL APIENTRY DllMain(HMODULE h, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        g_hInst = h;
        DisableThreadLibraryCalls(h);
        wchar_t exe[MAX_PATH] = L"?";
        GetModuleFileNameW(nullptr, exe, MAX_PATH);
        Log("DLL loaded into %ls", exe);
    }
    return TRUE;
}
