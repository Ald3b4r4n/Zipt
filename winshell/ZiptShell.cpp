// Zipt — item do menu de contexto do Explorador do Windows 11 (IExplorerCommand).
//
// O menu novo do Windows 11 só mostra itens de apps com identidade de pacote; esta DLL é
// registrada por um pacote MSIX "esparso" (winshell/AppxManifest.xml) que aponta para a
// pasta de instalação do Zipt. Cada comando só monta a linha de comando e chama Zipt.exe,
// que já trata --extract-here, --extract-folder, --extract-to, --test, --compress, --zip e --7z.
//
// Compilar: ver scripts/build-winshell.ps1 (llvm-mingw, x86_64).

#define WIN32_LEAN_AND_MEAN
#ifndef UNICODE
#define UNICODE
#endif
#ifndef _UNICODE
#define _UNICODE
#endif
#include <windows.h>
#include <shlobj.h>
#include <shobjidl.h>
#include <shlwapi.h>
#include <new>

// {875F8822-2535-4AFD-BF65-45778F8CA527}
static const CLSID CLSID_ZiptCommand = {0x875f8822, 0x2535, 0x4afd, {0xbf, 0x65, 0x45, 0x77, 0x8f, 0x8c, 0xa5, 0x27}};

static HMODULE g_module = nullptr;
static LONG g_objects = 0;
static LONG g_locks = 0;

// ------------------------------------------------------------------ utilidades

// Mesma lista de ArchiveFormat.associations no núcleo (FormatsTest confere).
static const wchar_t* const kArchiveExts[] = {
    L".zip", L".7z", L".rar", L".tar", L".gz", L".tgz", L".cab", L".bz2", L".xz", L".tbz2", L".tbz", L".txz",
    L".zst", L".tzst", L".lz4", L".lzma", L".tlz", L".lz", L".z", L".taz", L".lzh", L".lha", L".iso", L".cpio",
    L".deb", L".zipx", L".jar", L".apk", L".cbz", L".cbr", L".cb7",
};

static bool IsArchive(const wchar_t* path) {
    const wchar_t* ext = PathFindExtensionW(path);
    if (!ext || !*ext) return false;
    for (auto e : kArchiveExts) {
        if (lstrcmpiW(ext, e) == 0) return true;
    }
    return false;
}

static bool EndsWithI(const wchar_t* s, size_t len, const wchar_t* suffix) {
    size_t n = lstrlenW(suffix);
    return len >= n && lstrcmpiW(s + len - n, suffix) == 0;
}

/** "Fotos.tar.gz" -> "Fotos"; "Jogo.part1.rar" -> "Jogo". */
static void ArchiveBaseName(const wchar_t* path, wchar_t* out, size_t cap) {
    lstrcpynW(out, PathFindFileNameW(path), (int)cap);
    size_t len = lstrlenW(out);
    static const wchar_t* const compound[] = {
        L".tar.gz", L".tar.bz2", L".tar.xz", L".tar.zst", L".tar.lz4", L".tar.lzma", L".tar.lz", L".tar.z",
    };
    for (auto c : compound) {
        if (EndsWithI(out, len, c)) {
            out[len - lstrlenW(c)] = 0;
            return;
        }
    }
    wchar_t* dot = PathFindExtensionW(out);
    if (dot && *dot) *dot = 0;
    // .partN de RAR em volumes
    len = lstrlenW(out);
    wchar_t* p = out + len;
    while (p > out && iswdigit(p[-1])) --p;
    if (p < out + len && p - out >= 5 && _wcsnicmp(p - 5, L".part", 5) == 0) p[-5] = 0;
}

/** Zipt.exe: sobe a partir da pasta da DLL (…\Zipt\app\resources\ZiptShell.dll). */
static bool FindZiptExe(wchar_t* out, size_t cap) {
    wchar_t dir[MAX_PATH];
    if (!GetModuleFileNameW(g_module, dir, MAX_PATH)) return false;
    PathRemoveFileSpecW(dir);
    for (int i = 0; i < 4; ++i) {
        wchar_t candidate[MAX_PATH];
        if (PathCombineW(candidate, dir, L"Zipt.exe") && PathFileExistsW(candidate)) {
            lstrcpynW(out, candidate, (int)cap);
            return true;
        }
        if (!PathRemoveFileSpecW(dir)) break;
    }
    return false;
}

struct Selection {
    static const int kMax = 512;
    wchar_t* paths[kMax] = {};
    int count = 0;
    bool allArchives = true;

    ~Selection() {
        for (int i = 0; i < count; ++i) CoTaskMemFree(paths[i]);
    }

    bool Load(IShellItemArray* items) {
        if (!items) return false;
        DWORD n = 0;
        if (FAILED(items->GetCount(&n)) || n == 0) return false;
        for (DWORD i = 0; i < n && count < kMax; ++i) {
            IShellItem* item = nullptr;
            if (FAILED(items->GetItemAt(i, &item))) return false;
            PWSTR path = nullptr;
            HRESULT hr = item->GetDisplayName(SIGDN_FILESYSPATH, &path);
            item->Release();
            if (FAILED(hr) || !path) return false;  // itens virtuais (bibliotecas, celulares…) não
            DWORD attrs = GetFileAttributesW(path);
            bool isDir = attrs != INVALID_FILE_ATTRIBUTES && (attrs & FILE_ATTRIBUTE_DIRECTORY);
            if (isDir || !IsArchive(path)) allArchives = false;
            paths[count++] = path;
        }
        return count > 0;
    }

    /** Extração só faz sentido com um único compactado selecionado. */
    bool SingleArchive() const { return count == 1 && allArchives; }
};

static HRESULT DupString(const wchar_t* s, LPWSTR* out) { return SHStrDupW(s, out); }

// ------------------------------------------------------------------ comandos

enum class Kind {
    Root,
    Open,
    ExtractHere,
    ExtractFolder,
    ExtractTo,
    Test,
    Compress,
    Zip,
    SevenZip,
};

static const wchar_t* ArgFor(Kind k) {
    switch (k) {
        case Kind::ExtractHere: return L"--extract-here";
        case Kind::ExtractFolder: return L"--extract-folder";
        case Kind::ExtractTo: return L"--extract-to";
        case Kind::Test: return L"--test";
        case Kind::Compress: return L"--compress";
        case Kind::Zip: return L"--zip";
        case Kind::SevenZip: return L"--7z";
        default: return L"";
    }
}

static HRESULT Launch(Kind kind, IShellItemArray* items) {
    Selection sel;
    if (!sel.Load(items)) return E_FAIL;
    wchar_t exe[MAX_PATH];
    if (!FindZiptExe(exe, MAX_PATH)) return HRESULT_FROM_WIN32(ERROR_FILE_NOT_FOUND);

    // "exe" --modo "a" "b" …
    size_t cap = 64 + lstrlenW(exe);
    for (int i = 0; i < sel.count; ++i) cap += lstrlenW(sel.paths[i]) + 4;
    wchar_t* cmd = (wchar_t*)CoTaskMemAlloc(cap * sizeof(wchar_t));
    if (!cmd) return E_OUTOFMEMORY;
    cmd[0] = 0;
    lstrcatW(cmd, L"\"");
    lstrcatW(cmd, exe);
    lstrcatW(cmd, L"\"");
    const wchar_t* arg = ArgFor(kind);
    if (*arg) {
        lstrcatW(cmd, L" ");
        lstrcatW(cmd, arg);
    }
    for (int i = 0; i < sel.count; ++i) {
        lstrcatW(cmd, L" \"");
        lstrcatW(cmd, sel.paths[i]);
        lstrcatW(cmd, L"\"");
    }

    STARTUPINFOW si = {sizeof(si)};
    PROCESS_INFORMATION pi = {};
    BOOL ok = CreateProcessW(exe, cmd, nullptr, nullptr, FALSE, 0, nullptr, nullptr, &si, &pi);
    CoTaskMemFree(cmd);
    if (!ok) return HRESULT_FROM_WIN32(GetLastError());
    // Deixa a janela do Zipt vir para frente.
    AllowSetForegroundWindow(pi.dwProcessId);
    CloseHandle(pi.hThread);
    CloseHandle(pi.hProcess);
    return S_OK;
}

class Command;

class SubCommandEnum final : public IEnumExplorerCommand {
public:
    SubCommandEnum(IExplorerCommand** cmds, ULONG count) : count_(count) {
        InterlockedIncrement(&g_objects);
        for (ULONG i = 0; i < count; ++i) {
            cmds_[i] = cmds[i];
            cmds_[i]->AddRef();
        }
    }

    // IUnknown
    IFACEMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == IID_IEnumExplorerCommand) {
            *ppv = static_cast<IEnumExplorerCommand*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return InterlockedIncrement(&refs_); }
    IFACEMETHODIMP_(ULONG) Release() override {
        ULONG r = InterlockedDecrement(&refs_);
        if (r == 0) delete this;
        return r;
    }

    // IEnumExplorerCommand
    IFACEMETHODIMP Next(ULONG celt, IExplorerCommand** out, ULONG* fetched) override {
        ULONG n = 0;
        while (n < celt && pos_ < count_) {
            out[n] = cmds_[pos_++];
            out[n]->AddRef();
            ++n;
        }
        if (fetched) *fetched = n;
        return n == celt ? S_OK : S_FALSE;
    }
    IFACEMETHODIMP Skip(ULONG celt) override {
        pos_ = (pos_ + celt > count_) ? count_ : pos_ + celt;
        return pos_ < count_ ? S_OK : S_FALSE;
    }
    IFACEMETHODIMP Reset() override {
        pos_ = 0;
        return S_OK;
    }
    IFACEMETHODIMP Clone(IEnumExplorerCommand** out) override {
        if (!out) return E_POINTER;
        auto* e = new (std::nothrow) SubCommandEnum(cmds_, count_);
        if (!e) return E_OUTOFMEMORY;
        e->pos_ = pos_;
        *out = e;
        return S_OK;
    }

private:
    ~SubCommandEnum() {
        for (ULONG i = 0; i < count_; ++i) cmds_[i]->Release();
        InterlockedDecrement(&g_objects);
    }
    LONG refs_ = 1;
    IExplorerCommand* cmds_[8] = {};
    ULONG count_ = 0;
    ULONG pos_ = 0;
};

class Command final : public IExplorerCommand {
public:
    explicit Command(Kind kind) : kind_(kind) { InterlockedIncrement(&g_objects); }

    // IUnknown
    IFACEMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == IID_IExplorerCommand) {
            *ppv = static_cast<IExplorerCommand*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return InterlockedIncrement(&refs_); }
    IFACEMETHODIMP_(ULONG) Release() override {
        ULONG r = InterlockedDecrement(&refs_);
        if (r == 0) delete this;
        return r;
    }

    // IExplorerCommand
    IFACEMETHODIMP GetTitle(IShellItemArray* items, LPWSTR* name) override {
        Selection sel;
        bool loaded = sel.Load(items);
        wchar_t buf[MAX_PATH + 64];
        switch (kind_) {
            case Kind::Root:
                return DupString(loaded && sel.SingleArchive() ? L"Extrair com Zipt" : L"Compactar com Zipt", name);
            case Kind::Open: return DupString(L"Abrir no Zipt", name);
            case Kind::ExtractHere: return DupString(L"Extrair aqui", name);
            case Kind::ExtractFolder: {
                wchar_t base[MAX_PATH] = L"";
                if (loaded) ArchiveBaseName(sel.paths[0], base, MAX_PATH);
                wsprintfW(buf, L"Extrair para \"%s\\\"", base);
                return DupString(buf, name);
            }
            case Kind::ExtractTo: return DupString(L"Extrair para…", name);
            case Kind::Test: return DupString(L"Testar integridade", name);
            case Kind::Compress: return DupString(L"Compactar com opções…", name);
            case Kind::Zip:
            case Kind::SevenZip: {
                wchar_t base[MAX_PATH] = L"Arquivo";
                if (loaded) {
                    if (sel.count == 1) {
                        lstrcpynW(base, PathFindFileNameW(sel.paths[0]), MAX_PATH);
                        DWORD attrs = GetFileAttributesW(sel.paths[0]);
                        bool isDir = attrs != INVALID_FILE_ATTRIBUTES && (attrs & FILE_ATTRIBUTE_DIRECTORY);
                        if (!isDir) PathRemoveExtensionW(base);
                    } else {
                        // Vários itens: nome da pasta onde estão (o Zipt sugere o mesmo).
                        wchar_t dir[MAX_PATH];
                        lstrcpynW(dir, sel.paths[0], MAX_PATH);
                        PathRemoveFileSpecW(dir);
                        lstrcpynW(base, PathFindFileNameW(dir), MAX_PATH);
                    }
                }
                wsprintfW(buf, L"Compactar em \"%s.%s\"", base, kind_ == Kind::Zip ? L"zip" : L"7z");
                return DupString(buf, name);
            }
        }
        return E_NOTIMPL;
    }

    IFACEMETHODIMP GetIcon(IShellItemArray*, LPWSTR* icon) override {
        if (kind_ != Kind::Root) {
            *icon = nullptr;
            return E_NOTIMPL;
        }
        wchar_t exe[MAX_PATH];
        if (!FindZiptExe(exe, MAX_PATH)) return E_FAIL;
        wchar_t buf[MAX_PATH + 8];
        wsprintfW(buf, L"%s,0", exe);
        return DupString(buf, icon);
    }

    IFACEMETHODIMP GetToolTip(IShellItemArray*, LPWSTR* tip) override {
        *tip = nullptr;
        return E_NOTIMPL;
    }

    IFACEMETHODIMP GetCanonicalName(GUID* guid) override {
        *guid = kind_ == Kind::Root ? CLSID_ZiptCommand : GUID_NULL;
        return S_OK;
    }

    IFACEMETHODIMP GetState(IShellItemArray* items, BOOL, EXPCMDSTATE* state) override {
        Selection sel;
        if (!sel.Load(items)) {
            *state = ECS_HIDDEN;
            return S_OK;
        }
        bool extract = kind_ == Kind::Open || kind_ == Kind::ExtractHere || kind_ == Kind::ExtractFolder ||
                       kind_ == Kind::ExtractTo || kind_ == Kind::Test;
        bool quick = kind_ == Kind::Zip || kind_ == Kind::SevenZip;
        // Extração só para um compactado; compactar direto não se oferece para um compactado.
        *state = (extract && !sel.SingleArchive()) || (quick && sel.SingleArchive()) ? ECS_HIDDEN : ECS_ENABLED;
        return S_OK;
    }

    IFACEMETHODIMP Invoke(IShellItemArray* items, IBindCtx*) override {
        if (kind_ == Kind::Root) return S_OK;
        return Launch(kind_, items);
    }

    IFACEMETHODIMP GetFlags(EXPCMDFLAGS* flags) override {
        *flags = kind_ == Kind::Root ? ECF_HASSUBCOMMANDS
                 : kind_ == Kind::Compress ? ECF_SEPARATORBEFORE
                                           : ECF_DEFAULT;
        return S_OK;
    }

    IFACEMETHODIMP EnumSubCommands(IEnumExplorerCommand** out) override {
        if (kind_ != Kind::Root) {
            *out = nullptr;
            return E_NOTIMPL;
        }
        // Os de extração se escondem (GetState) quando a seleção não é um único compactado.
        static const Kind kinds[] = {
            Kind::ExtractHere, Kind::ExtractFolder, Kind::ExtractTo, Kind::Open, Kind::Test,
            Kind::Zip, Kind::SevenZip, Kind::Compress,
        };
        IExplorerCommand* cmds[8];
        ULONG n = 0;
        for (Kind k : kinds) {
            auto* c = new (std::nothrow) Command(k);
            if (!c) break;
            cmds[n++] = c;
        }
        auto* e = new (std::nothrow) SubCommandEnum(cmds, n);
        for (ULONG i = 0; i < n; ++i) cmds[i]->Release();
        if (!e) return E_OUTOFMEMORY;
        *out = e;
        return S_OK;
    }

private:
    ~Command() { InterlockedDecrement(&g_objects); }
    LONG refs_ = 1;
    Kind kind_;
};

// ------------------------------------------------------------------ fábrica COM

class Factory final : public IClassFactory {
public:
    IFACEMETHODIMP QueryInterface(REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        if (riid == IID_IUnknown || riid == IID_IClassFactory) {
            *ppv = static_cast<IClassFactory*>(this);
            AddRef();
            return S_OK;
        }
        *ppv = nullptr;
        return E_NOINTERFACE;
    }
    IFACEMETHODIMP_(ULONG) AddRef() override { return 2; }
    IFACEMETHODIMP_(ULONG) Release() override { return 1; }

    IFACEMETHODIMP CreateInstance(IUnknown* outer, REFIID riid, void** ppv) override {
        if (!ppv) return E_POINTER;
        *ppv = nullptr;
        if (outer) return CLASS_E_NOAGGREGATION;
        auto* c = new (std::nothrow) Command(Kind::Root);
        if (!c) return E_OUTOFMEMORY;
        HRESULT hr = c->QueryInterface(riid, ppv);
        c->Release();
        return hr;
    }
    IFACEMETHODIMP LockServer(BOOL lock) override {
        if (lock) InterlockedIncrement(&g_locks);
        else InterlockedDecrement(&g_locks);
        return S_OK;
    }
};

static Factory g_factory;

extern "C" BOOL WINAPI DllMain(HINSTANCE instance, DWORD reason, LPVOID) {
    if (reason == DLL_PROCESS_ATTACH) {
        g_module = instance;
        DisableThreadLibraryCalls(instance);
    }
    return TRUE;
}

STDAPI DllGetClassObject(REFCLSID clsid, REFIID riid, void** ppv) {
    if (!ppv) return E_POINTER;
    *ppv = nullptr;
    if (clsid != CLSID_ZiptCommand) return CLASS_E_CLASSNOTAVAILABLE;
    return g_factory.QueryInterface(riid, ppv);
}

STDAPI DllCanUnloadNow() {
    return (g_objects == 0 && g_locks == 0) ? S_OK : S_FALSE;
}

