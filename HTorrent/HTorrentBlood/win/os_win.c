/* HTorrent's own bridge to the Windows features that Blood's std has no API for:
 * HTTPS through WinHTTP, name lookups, multicast, file times, the registry, native-messaging pipes and the player process.
 * Copyright (C) 2026 Skonester. Licensed under GPL-3.0. */
#include <winsock2.h>
#include <ws2tcpip.h>
#include <windows.h>
#include <winhttp.h>
#include <shellapi.h>
#include <shobjidl.h>
#include <shlobj.h>
#include <iphlpapi.h>
#include <dxgi1_6.h>
#include <io.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>

#include "toolbar.h"

#ifndef WINHTTP_OPTION_DECOMPRESSION
#define WINHTTP_OPTION_DECOMPRESSION 118
#endif
#ifndef WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3
#define WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3 0x00002000
#endif

static wchar_t *widen(const uint8_t *s, size_t n) {
    if (n > 0x100000) return NULL;
    int len = n ? MultiByteToWideChar(CP_UTF8, 0, (const char *)s, (int)n, NULL, 0) : 0;
    wchar_t *w = calloc((size_t)len + 1, sizeof(wchar_t));
    if (w && len) MultiByteToWideChar(CP_UTF8, 0, (const char *)s, (int)n, w, len);
    return w;
}

static size_t narrow(const wchar_t *w, uint8_t *out, size_t cap) {
    int need = WideCharToMultiByte(CP_UTF8, 0, w, -1, NULL, 0, NULL, NULL);
    if (need <= 1 || (size_t)(need - 1) > cap) return 0;
    char *tmp = malloc((size_t)need);
    if (!tmp) return 0;
    WideCharToMultiByte(CP_UTF8, 0, w, -1, tmp, need, NULL, NULL);
    memcpy(out, tmp, (size_t)need - 1);
    free(tmp);
    return (size_t)need - 1;
}

/* ---- HTTP(S) requests. Each runs on its own thread, so a slow server never holds up a Blood task. ---- */

typedef struct {
    volatile LONG refs, done;
    wchar_t *url, *method, *headers;
    uint8_t *body; size_t body_len;
    int timeout_ms, redirects;
    uint64_t max;
    int status; /* HTTP status, or a negative Windows error; -1 means the reply was larger than allowed */
    uint8_t *data; size_t len, cap;
    wchar_t *location;
} http_req;

static void http_release(http_req *r) {
    if (InterlockedDecrement(&r->refs)) return;
    free(r->url); free(r->method); free(r->headers); free(r->body); free(r->data); free(r->location);
    free(r);
}

static int http_run(http_req *r) {
    int status = 0;
    HINTERNET session = NULL, conn = NULL, req = NULL;
    URL_COMPONENTS u = { .dwStructSize = sizeof u };
    wchar_t host[256] = {0}, *path = NULL;
    u.lpszHostName = host; u.dwHostNameLength = 255;
    u.dwUrlPathLength = (DWORD)-1; u.dwExtraInfoLength = (DWORD)-1; u.dwSchemeLength = (DWORD)-1;
    if (!WinHttpCrackUrl(r->url, 0, 0, &u)) goto fail;
    size_t plen = u.dwUrlPathLength + u.dwExtraInfoLength;
    path = calloc(plen + 2, sizeof(wchar_t));
    if (!path) goto fail;
    if (u.dwUrlPathLength == 0) path[0] = L'/';
    memcpy(path + (u.dwUrlPathLength == 0), u.lpszUrlPath, plen * sizeof(wchar_t));
    wchar_t *hash = wcschr(path, L'#');
    if (hash) *hash = 0;
    int local = !_wcsicmp(host, L"localhost") || !wcsncmp(host, L"127.", 4);
    session = WinHttpOpen(L"HTorrent/2.0", local ? WINHTTP_ACCESS_TYPE_NO_PROXY : WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
                          WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
    if (!session) goto fail;
    WinHttpSetTimeouts(session, r->timeout_ms, r->timeout_ms, r->timeout_ms, r->timeout_ms);
    DWORD protocols = WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_2 | WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3;
    if (!WinHttpSetOption(session, WINHTTP_OPTION_SECURE_PROTOCOLS, &protocols, sizeof protocols)) {
        protocols = WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_2;
        WinHttpSetOption(session, WINHTTP_OPTION_SECURE_PROTOCOLS, &protocols, sizeof protocols);
    }
    DWORD inflate = 3; /* gzip and deflate */
    WinHttpSetOption(session, WINHTTP_OPTION_DECOMPRESSION, &inflate, sizeof inflate);
    conn = WinHttpConnect(session, host, u.nPort, 0);
    if (!conn) goto fail;
    req = WinHttpOpenRequest(conn, r->method, path, NULL, WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES,
                             WINHTTP_FLAG_ESCAPE_DISABLE | (u.nScheme == INTERNET_SCHEME_HTTPS ? WINHTTP_FLAG_SECURE : 0));
    if (!req) goto fail;
    /* Never answer a server's login challenge with the Windows account. */
    DWORD off = WINHTTP_DISABLE_AUTHENTICATION | WINHTTP_DISABLE_COOKIES | (r->redirects ? 0 : WINHTTP_DISABLE_REDIRECTS);
    WinHttpSetOption(req, WINHTTP_OPTION_DISABLE_FEATURE, &off, sizeof off);
    if (r->headers[0]) WinHttpAddRequestHeaders(req, r->headers, (DWORD)-1, WINHTTP_ADDREQ_FLAG_ADD | WINHTTP_ADDREQ_FLAG_REPLACE);
    if (!WinHttpSendRequest(req, WINHTTP_NO_ADDITIONAL_HEADERS, 0, r->body_len ? r->body : WINHTTP_NO_REQUEST_DATA,
                            (DWORD)r->body_len, (DWORD)r->body_len, 0)) goto fail;
    if (!WinHttpReceiveResponse(req, NULL)) goto fail;
    DWORD code = 0, size = sizeof code;
    if (!WinHttpQueryHeaders(req, WINHTTP_QUERY_STATUS_CODE | WINHTTP_QUERY_FLAG_NUMBER, NULL, &code, &size, NULL)) goto fail;
    size = 0;
    WinHttpQueryHeaders(req, WINHTTP_QUERY_LOCATION, NULL, NULL, &size, NULL);
    if (size && size < 65536 && (r->location = calloc(1, size + sizeof(wchar_t))))
        WinHttpQueryHeaders(req, WINHTTP_QUERY_LOCATION, NULL, r->location, &size, NULL);
    for (;;) {
        if (r->cap - r->len < 65536) {
            size_t cap = r->cap ? r->cap * 2 : 131072;
            uint8_t *grown = realloc(r->data, cap);
            if (!grown) { SetLastError(ERROR_OUTOFMEMORY); goto fail; }
            r->data = grown; r->cap = cap;
        }
        DWORD got = 0;
        if (!WinHttpReadData(req, r->data + r->len, 65536, &got)) goto fail;
        if (!got) break;
        r->len += got;
        if (r->len > r->max) { status = -1; goto end; }
    }
    status = (int)code;
    goto end;
fail:
    status = -(int)GetLastError();
    if (!status) status = -(int)ERROR_GEN_FAILURE;
end:
    if (req) WinHttpCloseHandle(req);
    if (conn) WinHttpCloseHandle(conn);
    if (session) WinHttpCloseHandle(session);
    free(path);
    return status;
}

static DWORD WINAPI http_thread(void *arg) {
    http_req *r = arg;
    r->status = http_run(r);
    InterlockedExchange(&r->done, 1);
    http_release(r);
    return 0;
}

uint64_t ht_http_start(const uint8_t *url, size_t url_len, const uint8_t *method, size_t method_len,
                       const uint8_t *headers, size_t headers_len, const uint8_t *body, size_t body_len,
                       int32_t timeout_ms, int32_t redirects, uint64_t max) {
    http_req *r = calloc(1, sizeof *r);
    if (!r) return 0;
    r->refs = 2;
    r->url = widen(url, url_len); r->method = widen(method, method_len); r->headers = widen(headers, headers_len);
    r->timeout_ms = timeout_ms; r->redirects = redirects; r->max = max;
    if (body_len && (r->body = malloc(body_len))) { memcpy(r->body, body, body_len); r->body_len = body_len; }
    HANDLE t = NULL;
    if (r->url && r->method && r->headers && (!body_len || r->body)) t = CreateThread(NULL, 0, http_thread, r, 0, NULL);
    if (!t) { r->refs = 1; http_release(r); return 0; }
    CloseHandle(t);
    return (uint64_t)(uintptr_t)r;
}
int32_t ht_http_done(uint64_t h) { return InterlockedCompareExchange(&((http_req *)(uintptr_t)h)->done, 0, 0); }
int32_t ht_http_status(uint64_t h) { return ((http_req *)(uintptr_t)h)->status; }
uint64_t ht_http_len(uint64_t h) { return ((http_req *)(uintptr_t)h)->len; }
uint64_t ht_http_body(uint64_t h, uint8_t *out, size_t n) {
    http_req *r = (http_req *)(uintptr_t)h;
    if (n > r->len) n = r->len;
    if (n) memcpy(out, r->data, n);
    return n;
}
uint64_t ht_http_location(uint64_t h, uint8_t *out, size_t n) {
    http_req *r = (http_req *)(uintptr_t)h;
    return r->location ? narrow(r->location, out, n) : 0;
}
void ht_http_free(uint64_t h) { if (h) http_release((http_req *)(uintptr_t)h); }

/* ---- Files ---- */

/* out: size, created, modified (100 ns since 1601), attributes. Links are not followed. */
int32_t ht_file_info(const uint8_t *path, size_t n, uint64_t *out, size_t out_len) {
    if (out_len < 4) return 0;
    wchar_t *w = widen(path, n);
    WIN32_FILE_ATTRIBUTE_DATA d;
    int ok = w && GetFileAttributesExW(w, GetFileExInfoStandard, &d);
    free(w);
    if (!ok) return 0;
    out[0] = ((uint64_t)d.nFileSizeHigh << 32) | d.nFileSizeLow;
    out[1] = ((uint64_t)d.ftCreationTime.dwHighDateTime << 32) | d.ftCreationTime.dwLowDateTime;
    out[2] = ((uint64_t)d.ftLastWriteTime.dwHighDateTime << 32) | d.ftLastWriteTime.dwLowDateTime;
    out[3] = d.dwFileAttributes;
    return 1;
}

int32_t ht_open_folder(const uint8_t *path, size_t n) {
    wchar_t *w = widen(path, n);
    DWORD attrs = w ? GetFileAttributesW(w) : INVALID_FILE_ATTRIBUTES;
    /* Only ever folders: this must not start a downloaded program. */
    int ok = attrs != INVALID_FILE_ATTRIBUTES && (attrs & FILE_ATTRIBUTE_DIRECTORY) &&
             (INT_PTR)ShellExecuteW(NULL, L"explore", w, NULL, NULL, SW_SHOWNORMAL) > 32;
    free(w);
    return ok;
}

/* ---- The player. Its processes are in a job that ends with HTorrent. ---- */

int32_t ht_browse(const uint8_t *url, size_t n) {
    wchar_t *w = widen(url, n);
    int ok = w && (!_wcsnicmp(w, L"http://", 7) || !_wcsnicmp(w, L"https://", 8)) &&
             (INT_PTR)ShellExecuteW(NULL, L"open", w, NULL, NULL, SW_SHOWNORMAL) > 32;
    free(w);
    return ok;
}

typedef struct { HANDLE process; wchar_t *url; } player_watch;
/* A player that fails (no WebView2, say) hands its stream to the browser. */
static DWORD WINAPI player_wait(void *arg) {
    player_watch *p = arg;
    DWORD code = 0;
    WaitForSingleObject(p->process, INFINITE);
    if (GetExitCodeProcess(p->process, &code) && code) ShellExecuteW(NULL, L"open", p->url, NULL, NULL, SW_SHOWNORMAL);
    CloseHandle(p->process); free(p->url); free(p);
    return 0;
}

static HANDLE player_job;
int32_t ht_player_start(const uint8_t *command, size_t n, const uint8_t *url, size_t url_len) {
    if (!player_job) {
        player_job = CreateJobObjectW(NULL, NULL);
        JOBOBJECT_EXTENDED_LIMIT_INFORMATION limit = {0};
        limit.BasicLimitInformation.LimitFlags = JOB_OBJECT_LIMIT_KILL_ON_JOB_CLOSE;
        if (player_job) SetInformationJobObject(player_job, JobObjectExtendedLimitInformation, &limit, sizeof limit);
    }
    wchar_t *cmd = widen(command, n);
    STARTUPINFOW si = { .cb = sizeof si };
    PROCESS_INFORMATION pi;
    int ok = cmd && CreateProcessW(NULL, cmd, NULL, NULL, FALSE, CREATE_SUSPENDED, NULL, NULL, &si, &pi);
    if (ok) {
        if (player_job) AssignProcessToJobObject(player_job, pi.hProcess);
        ResumeThread(pi.hThread);
        CloseHandle(pi.hThread);
        player_watch *w = calloc(1, sizeof *w);
        HANDLE t = NULL;
        if (w) {
            w->process = pi.hProcess; w->url = widen(url, url_len);
            t = w->url ? CreateThread(NULL, 0, player_wait, w, 0, NULL) : NULL;
        }
        if (t) CloseHandle(t); else { if (w) { free(w->url); free(w); } CloseHandle(pi.hProcess); }
    }
    free(cmd);
    return ok;
}

/* ---- Chrome's native messaging: the registry entry, and the binary pipes. ---- */

int32_t ht_registry_set(const uint8_t *key, size_t key_len, const uint8_t *value, size_t value_len) {
    wchar_t *k = widen(key, key_len), *v = widen(value, value_len);
    LSTATUS s = ERROR_OUTOFMEMORY;
    if (k && v) s = RegSetKeyValueW(HKEY_CURRENT_USER, k, NULL, REG_SZ, v, (DWORD)((wcslen(v) + 1) * sizeof(wchar_t)));
    free(k); free(v);
    return s == ERROR_SUCCESS;
}
int64_t ht_stdin_read(uint8_t *out, size_t n) {
    DWORD got = 0;
    return ReadFile(GetStdHandle(STD_INPUT_HANDLE), out, (DWORD)n, &got, NULL) ? (int64_t)got : -1;
}
int32_t ht_stdout_write(const uint8_t *data, size_t n) {
    while (n) {
        DWORD put = 0;
        if (!WriteFile(GetStdHandle(STD_OUTPUT_HANDLE), data, (DWORD)n, &put, NULL) || !put) return 0;
        data += put; n -= put;
    }
    return 1;
}

/* ---- Windows on screen ---- */

typedef struct { const wchar_t *title; HWND found; } find_window;
static BOOL CALLBACK match_window(HWND h, LPARAM arg) {
    find_window *f = (find_window *)arg;
    DWORD pid = 0;
    wchar_t text[256];
    GetWindowThreadProcessId(h, &pid);
    if (pid != GetCurrentProcessId() || !GetWindowTextW(h, text, 256) || wcscmp(text, f->title)) return TRUE;
    f->found = h;
    return FALSE;
}
void ht_raise_window(const uint8_t *title, size_t n) {
    wchar_t *w = widen(title, n);
    if (!w) return;
    find_window f = { w, NULL };
    EnumWindows(match_window, (LPARAM)&f);
    if (f.found) {
        if (IsIconic(f.found)) ShowWindow(f.found, SW_RESTORE);
        SetForegroundWindow(f.found);
    }
    free(w);
}
void ht_allow_foreground(void) { AllowSetForegroundWindow(ASFW_ANY); }
void ht_message(const uint8_t *text, size_t n) {
    wchar_t *w = widen(text, n);
    if (w) MessageBoxW(NULL, w, L"HTorrent", MB_OK | MB_ICONERROR | MB_SETFOREGROUND);
    free(w);
}

/* The app has no console: a trap's message goes to the error log instead. */
void ht_errors_to(const uint8_t *path, size_t n) {
    wchar_t *w = widen(path, n);
    if (w && _wfreopen(w, L"a", stderr)) {
        setvbuf(stderr, NULL, _IONBF, 0);
        SetStdHandle(STD_ERROR_HANDLE, (HANDLE)_get_osfhandle(_fileno(stderr)));
    }
    free(w);
}

/* This computer's address on the network that reaches `ip`. Connecting a UDP socket sends nothing. */
uint32_t ht_local_ip_for(uint32_t ip) {
    SOCKET s = socket(AF_INET, SOCK_DGRAM, 0);
    if (s == INVALID_SOCKET) return 0;
    struct sockaddr_in a = { .sin_family = AF_INET, .sin_port = htons(1900) };
    a.sin_addr.s_addr = htonl(ip);
    int len = sizeof a;
    uint32_t out = 0;
    if (!connect(s, (struct sockaddr *)&a, sizeof a) && !getsockname(s, (struct sockaddr *)&a, &len)) out = ntohl(a.sin_addr.s_addr);
    closesocket(s);
    return out;
}

/* ---- Dialogs. Each runs on its own thread, so the window behind it keeps drawing. ---- */

enum { DLG_TORRENTS = 0, DLG_FOLDER = 1, DLG_ERROR = 2, DLG_INFO = 3, DLG_CONFIRM = 4 };
typedef struct { volatile LONG refs, done; int kind; wchar_t *title, *text; HWND owner; wchar_t *result; } dialog;

static void dialog_release(dialog *d) {
    if (InterlockedDecrement(&d->refs)) return;
    free(d->title); free(d->text); free(d->result); free(d);
}

/* Adds one path and a line end to the result. */
static void dialog_add(dialog *d, IShellItem *item) {
    wchar_t *path = NULL;
    if (FAILED(item->lpVtbl->GetDisplayName(item, SIGDN_FILESYSPATH, &path))) return;
    size_t old = d->result ? wcslen(d->result) : 0, more = wcslen(path);
    wchar_t *grown = realloc(d->result, (old + more + 2) * sizeof(wchar_t));
    if (grown) {
        memcpy(grown + old, path, more * sizeof(wchar_t));
        grown[old + more] = L'\n'; grown[old + more + 1] = 0;
        d->result = grown;
    }
    CoTaskMemFree(path);
}

/* Windows' own file dialog: several .torrent files, or one folder. `text` is the folder it opens in. */
static void dialog_pick(dialog *d) {
    HRESULT co = CoInitializeEx(NULL, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
    IFileOpenDialog *dlg = NULL;
    if (SUCCEEDED(CoCreateInstance(&CLSID_FileOpenDialog, NULL, CLSCTX_INPROC_SERVER, &IID_IFileOpenDialog, (void **)&dlg))) {
        DWORD options = 0;
        dlg->lpVtbl->GetOptions(dlg, &options);
        dlg->lpVtbl->SetOptions(dlg, options | FOS_FORCEFILESYSTEM | FOS_NOCHANGEDIR |
                                (d->kind == DLG_FOLDER ? FOS_PICKFOLDERS : FOS_FILEMUSTEXIST | FOS_ALLOWMULTISELECT));
        dlg->lpVtbl->SetTitle(dlg, d->title);
        if (d->kind == DLG_TORRENTS) {
            COMDLG_FILTERSPEC types[] = { { L"Torrent files", L"*.torrent" }, { L"All files", L"*.*" } };
            dlg->lpVtbl->SetFileTypes(dlg, 2, types);
        }
        IShellItem *item = NULL;
        if (d->text[0] && SUCCEEDED(SHCreateItemFromParsingName(d->text, NULL, &IID_IShellItem, (void **)&item))) {
            dlg->lpVtbl->SetFolder(dlg, item);
            item->lpVtbl->Release(item);
        }
        IShellItemArray *all = NULL;
        DWORD count = 0;
        if (SUCCEEDED(dlg->lpVtbl->Show(dlg, d->owner)) && SUCCEEDED(dlg->lpVtbl->GetResults(dlg, &all))) {
            all->lpVtbl->GetCount(all, &count);
            for (DWORD i = 0; i < count; i++) {
                if (FAILED(all->lpVtbl->GetItemAt(all, i, &item))) continue;
                dialog_add(d, item);
                item->lpVtbl->Release(item);
            }
            all->lpVtbl->Release(all);
        }
        dlg->lpVtbl->Release(dlg);
    }
    if (SUCCEEDED(co)) CoUninitialize();
}

static DWORD WINAPI dialog_thread(void *arg) {
    dialog *d = arg;
    if (d->kind == DLG_TORRENTS || d->kind == DLG_FOLDER) dialog_pick(d);
    else {
        UINT look = d->kind == DLG_CONFIRM ? MB_YESNO | MB_ICONWARNING : MB_OK | (d->kind == DLG_ERROR ? MB_ICONERROR : MB_ICONINFORMATION);
        if (MessageBoxW(d->owner, d->text, d->title, look | MB_SETFOREGROUND) == IDYES) d->result = _wcsdup(L"yes");
    }
    InterlockedExchange(&d->done, 1);
    dialog_release(d);
    return 0;
}

/* Opens a dialog over the active window; 0 when it could not open. */
uint64_t ht_dialog_start(int32_t kind, const uint8_t *title, size_t title_len, const uint8_t *text, size_t text_len) {
    dialog *d = calloc(1, sizeof *d);
    if (!d) return 0;
    d->refs = 2; d->kind = kind;
    d->title = widen(title, title_len); d->text = widen(text, text_len);
    HWND front = GetForegroundWindow();
    DWORD pid = 0;
    GetWindowThreadProcessId(front, &pid);
    d->owner = pid == GetCurrentProcessId() ? front : NULL;
    HANDLE t = d->title && d->text ? CreateThread(NULL, 0, dialog_thread, d, 0, NULL) : NULL;
    if (!t) { d->refs = 1; dialog_release(d); return 0; }
    CloseHandle(t);
    return (uint64_t)(uintptr_t)d;
}
int32_t ht_dialog_done(uint64_t h) { return InterlockedCompareExchange(&((dialog *)(uintptr_t)h)->done, 0, 0); }
/* The chosen paths, each ending in a line end, or "yes". Frees the dialog. */
uint64_t ht_dialog_take(uint64_t h, uint8_t *out, size_t n) {
    dialog *d = (dialog *)(uintptr_t)h;
    size_t got = d->result ? narrow(d->result, out, n) : 0;
    dialog_release(d);
    return got;
}

/* One toolbar icon as 22 x 22 RGBA pixels. */
int32_t ht_toolbar_icon(int32_t index, uint8_t *out, size_t n) {
    if (index < 0 || index >= TOOLBAR_ICONS || n < 22 * 22 * 4) return 0;
    const uint8_t *in = toolbar_rgb + index * 22 * 22 * 3;
    for (int i = 0; i < 22 * 22; i++) { out[i * 4] = in[i * 3]; out[i * 4 + 1] = in[i * 3 + 1]; out[i * 4 + 2] = in[i * 3 + 2]; out[i * 4 + 3] = 255; }
    return 1;
}

/* ---- Small things the window and the single-instance check need ---- */

int32_t ht_copy_text(const uint8_t *text, size_t n) {
    wchar_t *w = widen(text, n);
    int ok = 0;
    if (w && OpenClipboard(NULL)) {
        size_t bytes = (wcslen(w) + 1) * sizeof(wchar_t);
        HGLOBAL mem = GlobalAlloc(GMEM_MOVEABLE, bytes);
        void *p = mem ? GlobalLock(mem) : NULL;
        if (p) {
            memcpy(p, w, bytes);
            GlobalUnlock(mem);
            EmptyClipboard();
            ok = SetClipboardData(CF_UNICODETEXT, mem) != NULL;
        }
        if (mem && !ok) GlobalFree(mem);
        CloseClipboard();
    }
    free(w);
    return ok;
}

uint64_t ht_paste_text(uint8_t *out, size_t n) {
    size_t got = 0;
    if (!OpenClipboard(NULL)) return 0;
    HANDLE mem = GetClipboardData(CF_UNICODETEXT);
    const wchar_t *w = mem ? GlobalLock(mem) : NULL;
    if (w) {
        got = narrow(w, out, n);
        GlobalUnlock(mem);
    }
    CloseClipboard();
    return got;
}

static BOOL is_folder(const wchar_t *path) {
    DWORD a = GetFileAttributesW(path);
    return a != INVALID_FILE_ATTRIBUTES && (a & FILE_ATTRIBUTE_DIRECTORY);
}

/* A copy that is complete before it gets the final name; `from` stays. For when `to` is on another drive. */
static BOOL copy_folder(const wchar_t *from, const wchar_t *to) {
    wchar_t src[32768] = {0}, part[32768] = {0};
    /* SHFileOperation takes lists, which end in two zeros. */
    if (swprintf(src, 32767, L"%ls", from) <= 0 || swprintf(part, 32767, L"%ls.part", to) <= 0) return FALSE;
    SHFILEOPSTRUCTW op = { .wFunc = FO_DELETE, .pFrom = part, .fFlags = FOF_NO_UI };
    if (is_folder(part)) SHFileOperationW(&op);
    op = (SHFILEOPSTRUCTW){ .wFunc = FO_COPY, .pFrom = src, .pTo = part, .fFlags = FOF_NO_UI };
    return !is_folder(part) && !SHFileOperationW(&op) && !op.fAnyOperationsAborted && MoveFileExW(part, to, 0);
}

/* Moves an older version's folder to its new place, unless there is something there already.
 * 1: nothing left to do, 0: a running HTorrent uses the old folder, -1: it can't be moved. */
int32_t ht_adopt_folder(const uint8_t *from, size_t from_n, const uint8_t *to, size_t to_n) {
    wchar_t *a = widen(from, from_n), *b = widen(to, to_n);
    int32_t result = -1;
    if (a && b) {
        /* Only an empty folder goes. */
        if (is_folder(a)) RemoveDirectoryW(b);
        if (!is_folder(a) || is_folder(b)) result = 1;
        else {
            wchar_t lock[32768];
            BOOL busy = FALSE;
            if (swprintf(lock, 32768, L"%ls\\instance.lock", a) > 0) {
                HANDLE f = CreateFileW(lock, GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE | FILE_SHARE_DELETE, NULL, OPEN_EXISTING, FILE_ATTRIBUTE_NORMAL, NULL);
                if (f != INVALID_HANDLE_VALUE) {
                    OVERLAPPED at = {0};
                    busy = !LockFileEx(f, LOCKFILE_EXCLUSIVE_LOCK | LOCKFILE_FAIL_IMMEDIATELY, 0, 0xffffffff, 0x7fffffff, &at);
                    CloseHandle(f);
                }
            }
            if (busy) result = 0;
            else {
                wchar_t *cut = wcsrchr(b, L'\\');
                if (cut) {
                    *cut = 0;
                    SHCreateDirectoryExW(NULL, b, NULL);
                    *cut = L'\\';
                }
                result = MoveFileExW(a, b, 0) || copy_folder(a, b) ? 1 : -1;
            }
        }
    }
    free(a);
    free(b);
    return result;
}

/* Locks a file until this process ends, the way Java's FileChannel.tryLock does, so the old Java app and this one
 * never write the same session. 1: ours, 0: another HTorrent has it, -1: the file can't be opened. */
int32_t ht_lock_file(const uint8_t *path, size_t n) {
    wchar_t *w = widen(path, n);
    HANDLE f = w ? CreateFileW(w, GENERIC_READ | GENERIC_WRITE, FILE_SHARE_READ | FILE_SHARE_WRITE, NULL, OPEN_ALWAYS, FILE_ATTRIBUTE_NORMAL, NULL)
                 : INVALID_HANDLE_VALUE;
    free(w);
    if (f == INVALID_HANDLE_VALUE) return -1;
    OVERLAPPED at = {0};
    if (LockFileEx(f, LOCKFILE_EXCLUSIVE_LOCK | LOCKFILE_FAIL_IMMEDIATELY, 0, 0xffffffff, 0x7fffffff, &at)) return 1;
    CloseHandle(f);
    return 0;
}

/* Starts HTorrent through the shell, so it does not inherit the browser's pipes. */
int32_t ht_start_app(const uint8_t *exe, size_t n, const uint8_t *arg, size_t arg_len) {
    wchar_t *w = widen(exe, n), *a = widen(arg, arg_len);
    int ok = w && a && (INT_PTR)ShellExecuteW(NULL, L"open", w, a, NULL, SW_SHOWNORMAL) > 32;
    free(w); free(a);
    return ok;
}

/* ---- Name lookups. getaddrinfo can block for many seconds, so each runs on its own thread. ---- */

#define DNS_MAX 16
typedef struct { volatile LONG refs, done; wchar_t *host; int count; uint8_t addrs[DNS_MAX][17]; } dns_req;

static void dns_release(dns_req *r) {
    if (InterlockedDecrement(&r->refs)) return;
    free(r->host); free(r);
}
static DWORD WINAPI dns_thread(void *arg) {
    dns_req *r = arg;
    WSADATA wsa;
    if (!WSAStartup(MAKEWORD(2, 2), &wsa)) {
        ADDRINFOW hints = { .ai_family = AF_UNSPEC, .ai_socktype = SOCK_STREAM }, *list = NULL;
        if (!GetAddrInfoW(r->host, NULL, &hints, &list)) {
            for (ADDRINFOW *a = list; a && r->count < DNS_MAX; a = a->ai_next) {
                uint8_t *o = r->addrs[r->count];
                if (a->ai_family == AF_INET) { o[0] = 4; memcpy(o + 1, &((struct sockaddr_in *)a->ai_addr)->sin_addr, 4); r->count++; }
                else if (a->ai_family == AF_INET6) { o[0] = 6; memcpy(o + 1, &((struct sockaddr_in6 *)a->ai_addr)->sin6_addr, 16); r->count++; }
            }
            FreeAddrInfoW(list);
        }
        WSACleanup();
    }
    InterlockedExchange(&r->done, 1);
    dns_release(r);
    return 0;
}
uint64_t ht_dns_start(const uint8_t *host, size_t n) {
    dns_req *r = calloc(1, sizeof *r);
    if (!r) return 0;
    r->refs = 2;
    r->host = widen(host, n);
    HANDLE t = r->host ? CreateThread(NULL, 0, dns_thread, r, 0, NULL) : NULL;
    if (!t) { r->refs = 1; dns_release(r); return 0; }
    CloseHandle(t);
    return (uint64_t)(uintptr_t)r;
}
int32_t ht_dns_done(uint64_t h) { return InterlockedCompareExchange(&((dns_req *)(uintptr_t)h)->done, 0, 0); }
/* Fills `out` with 17 bytes an address: 4 or 6, then its bytes. Returns how many. */
uint64_t ht_dns_take(uint64_t h, uint8_t *out, size_t n) {
    dns_req *r = (dns_req *)(uintptr_t)h;
    uint64_t i = 0;
    for (; i < (uint64_t)r->count && (i + 1) * 17 <= n; i++) memcpy(out + i * 17, r->addrs[i], 17);
    return i;
}
void ht_dns_free(uint64_t h) { if (h) dns_release((dns_req *)(uintptr_t)h); }

/* ---- Socket details. `s` is a socket Blood opened and still owns. ---- */

void ht_no_delay(uint64_t s) {
    BOOL on = TRUE;
    setsockopt((SOCKET)s, IPPROTO_TCP, TCP_NODELAY, (const char *)&on, sizeof on);
}
/* Who is at the other end: 16 address bytes (IPv4 as ::ffff:a.b.c.d), then the port. */
int32_t ht_peer_of(uint64_t s, uint8_t *out, size_t n) {
    struct sockaddr_storage a;
    int len = sizeof a;
    if (n < 18 || getpeername((SOCKET)s, (struct sockaddr *)&a, &len)) return 0;
    if (a.ss_family == AF_INET) {
        struct sockaddr_in *v4 = (struct sockaddr_in *)&a;
        memset(out, 0, 10); out[10] = out[11] = 0xff;
        memcpy(out + 12, &v4->sin_addr, 4); memcpy(out + 16, &v4->sin_port, 2);
    } else if (a.ss_family == AF_INET6) {
        struct sockaddr_in6 *v6 = (struct sockaddr_in6 *)&a;
        memcpy(out, &v6->sin6_addr, 16); memcpy(out + 16, &v6->sin6_port, 2);
    } else return 0;
    return 1;
}

/* Local discovery (BEP 14): joins the group, or sends to it, on every network card that is up. */
static int each_card(SOCKET s, int v6, int port, const char *data, int len) {
    ULONG size = 32768;
    IP_ADAPTER_ADDRESSES *cards = NULL;
    ULONG flags = GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER, err = ERROR_BUFFER_OVERFLOW;
    for (int i = 0; i < 3 && err == ERROR_BUFFER_OVERFLOW; i++) {
        free(cards);
        cards = malloc(size);
        if (!cards) return 0;
        err = GetAdaptersAddresses(v6 ? AF_INET6 : AF_INET, flags, NULL, cards, &size);
    }
    int ok = 0;
    for (IP_ADAPTER_ADDRESSES *c = err ? NULL : cards; c; c = c->Next) {
        if (c->OperStatus != IfOperStatusUp || c->IfType == IF_TYPE_SOFTWARE_LOOPBACK || (c->Flags & IP_ADAPTER_NO_MULTICAST)) continue;
        if (v6) {
            struct sockaddr_in6 to = { .sin6_family = AF_INET6, .sin6_port = htons((u_short)port) };
            inet_pton(AF_INET6, "ff15::efc0:988f", &to.sin6_addr);
            DWORD index = c->Ipv6IfIndex;
            struct ipv6_mreq m = { to.sin6_addr, index };
            if (!data) ok += !setsockopt(s, IPPROTO_IPV6, IPV6_ADD_MEMBERSHIP, (char *)&m, sizeof m);
            else if (!setsockopt(s, IPPROTO_IPV6, IPV6_MULTICAST_IF, (char *)&index, sizeof index))
                ok += sendto(s, data, len, 0, (struct sockaddr *)&to, sizeof to) == len;
        } else {
            struct sockaddr_in to = { .sin_family = AF_INET, .sin_port = htons((u_short)port) };
            inet_pton(AF_INET, "239.192.152.143", &to.sin_addr);
            DWORD index = htonl(c->IfIndex); /* 0.0.0.x means the card with that number */
            struct ip_mreq m = { to.sin_addr, { .S_un.S_addr = index } };
            if (!data) ok += !setsockopt(s, IPPROTO_IP, IP_ADD_MEMBERSHIP, (char *)&m, sizeof m);
            else if (!setsockopt(s, IPPROTO_IP, IP_MULTICAST_IF, (char *)&index, sizeof index))
                ok += sendto(s, data, len, 0, (struct sockaddr *)&to, sizeof to) == len;
        }
    }
    free(cards);
    return ok;
}
int32_t ht_lsd_open(uint64_t s, int32_t v6) {
    BOOL on = TRUE;
    DWORD ttl = 1;
    /* Other torrent programs on this computer listen on the same port. */
    setsockopt((SOCKET)s, SOL_SOCKET, SO_REUSEADDR, (const char *)&on, sizeof on);
    struct sockaddr_in a4 = { .sin_family = AF_INET, .sin_port = htons(6771) };
    struct sockaddr_in6 a6 = { .sin6_family = AF_INET6, .sin6_port = htons(6771) };
    if (v6) {
        setsockopt((SOCKET)s, IPPROTO_IPV6, IPV6_V6ONLY, (const char *)&on, sizeof on);
        setsockopt((SOCKET)s, IPPROTO_IPV6, IPV6_MULTICAST_HOPS, (const char *)&ttl, sizeof ttl);
    } else setsockopt((SOCKET)s, IPPROTO_IP, IP_MULTICAST_TTL, (const char *)&ttl, sizeof ttl);
    if (bind((SOCKET)s, v6 ? (struct sockaddr *)&a6 : (struct sockaddr *)&a4, v6 ? sizeof a6 : sizeof a4)) return 0;
    return each_card((SOCKET)s, v6, 6771, NULL, 0) > 0;
}
void ht_lsd_send(uint64_t s, int32_t v6, const uint8_t *data, size_t n) { each_card((SOCKET)s, v6, 6771, (const char *)data, (int)n); }

/* ---- The graphics card the windows are drawn on. ----
 * Blood's ui library takes the card that uses least power. In a PC with two cards that can be one no screen is connected to;
 * every picture is then copied to the other card, and the first one took three seconds to appear. Its call to
 * CreateDXGIFactory2 lands here. It gets a thin wrapper around Windows' factory that offers the cards with a screen first.
 * Only the functions the library uses (Blood 0.0.26) are passed on; Windows itself never sees the wrapper. */

typedef struct { const IDXGIFactory6Vtbl *v; IDXGIFactory6 *real; volatile LONG refs; } cards;

static IDXGIFactory6 *real_factory(IDXGIFactory6 *f) { return ((cards *)f)->real; }

static HRESULT STDMETHODCALLTYPE cards_query(IDXGIFactory6 *f, REFIID iid, void **out) {
    return real_factory(f)->lpVtbl->QueryInterface(real_factory(f), iid, out);
}
static ULONG STDMETHODCALLTYPE cards_add(IDXGIFactory6 *f) { return (ULONG)InterlockedIncrement(&((cards *)f)->refs); }
static ULONG STDMETHODCALLTYPE cards_release(IDXGIFactory6 *f) {
    LONG left = InterlockedDecrement(&((cards *)f)->refs);
    if (!left) { real_factory(f)->lpVtbl->Release(real_factory(f)); free(f); }
    return (ULONG)left;
}
static HRESULT STDMETHODCALLTYPE cards_software(IDXGIFactory6 *f, REFIID iid, void **out) {
    return real_factory(f)->lpVtbl->EnumWarpAdapter(real_factory(f), iid, out);
}
static HRESULT STDMETHODCALLTYPE cards_for_window(IDXGIFactory6 *f, IUnknown *queue, HWND w, const DXGI_SWAP_CHAIN_DESC1 *d,
                                                  const DXGI_SWAP_CHAIN_FULLSCREEN_DESC *full, IDXGIOutput *only, IDXGISwapChain1 **out) {
    return real_factory(f)->lpVtbl->CreateSwapChainForHwnd(real_factory(f), queue, w, d, full, only, out);
}
static HRESULT STDMETHODCALLTYPE cards_for_composition(IDXGIFactory6 *f, IUnknown *queue, const DXGI_SWAP_CHAIN_DESC1 *d,
                                                       IDXGIOutput *only, IDXGISwapChain1 **out) {
    return real_factory(f)->lpVtbl->CreateSwapChainForComposition(real_factory(f), queue, d, only, out);
}
static HRESULT STDMETHODCALLTYPE cards_list(IDXGIFactory6 *f, UINT index, DXGI_GPU_PREFERENCE prefer, REFIID iid, void **out) {
    IDXGIFactory6 *real = real_factory(f);
    UINT seen = 0;
    for (int with_screen = 1; with_screen >= 0; with_screen--) {
        for (UINT i = 0; i < 16; i++) {
            IDXGIAdapter1 *card = NULL;
            if (FAILED(real->lpVtbl->EnumAdapterByGpuPreference(real, i, prefer, &IID_IDXGIAdapter1, (void **)&card)) || !card) break;
            IDXGIOutput *screen = NULL;
            int has = SUCCEEDED(card->lpVtbl->EnumOutputs(card, 0, &screen)) && screen;
            if (screen) screen->lpVtbl->Release(screen);
            int wanted = has == with_screen && seen++ == index;
            HRESULT hr = wanted ? card->lpVtbl->QueryInterface(card, iid, out) : S_OK;
            card->lpVtbl->Release(card);
            if (wanted) return hr;
        }
    }
    *out = NULL;
    return DXGI_ERROR_NOT_FOUND;
}

static HRESULT STDMETHODCALLTYPE cards_unused(void) { return E_NOTIMPL; }

HRESULT WINAPI CreateDXGIFactory2(UINT flags, REFIID iid, void **out) {
    typedef HRESULT (WINAPI *create_fn)(UINT, REFIID, void **);
    static IDXGIFactory6Vtbl table;
    static volatile LONG filled;
    HMODULE dll = LoadLibraryExW(L"dxgi.dll", NULL, LOAD_LIBRARY_SEARCH_SYSTEM32);
    create_fn create = dll ? (create_fn)(void *)GetProcAddress(dll, "CreateDXGIFactory2") : NULL;
    if (!create) return E_NOINTERFACE;
    HRESULT hr = create(flags, iid, out);
    if (FAILED(hr) || !*out || !IsEqualGUID(iid, &IID_IDXGIFactory6)) return hr;
    if (!filled) {
        /* The library makes its factory under a lock, so nobody reads the table while it fills. */
        void **slot = (void **)&table;
        for (size_t i = 0; i < sizeof table / sizeof(void *); i++) slot[i] = (void *)cards_unused;
        table.QueryInterface = cards_query;
        table.AddRef = cards_add;
        table.Release = cards_release;
        table.EnumWarpAdapter = cards_software;
        table.CreateSwapChainForHwnd = cards_for_window;
        table.CreateSwapChainForComposition = cards_for_composition;
        table.EnumAdapterByGpuPreference = cards_list;
        InterlockedExchange(&filled, 1);
    }
    cards *c = malloc(sizeof *c);
    if (!c) return hr;
    c->v = &table;
    c->real = *out;
    c->refs = 1;
    *out = c;
    return hr;
}
