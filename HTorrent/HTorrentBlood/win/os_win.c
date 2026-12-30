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
#include <shlwapi.h>
#define SECURITY_WIN32
#include <security.h>
#include <schannel.h>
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
#ifndef WINHTTP_OPTION_NETWORK_INTERFACE_AFFINITY
#define WINHTTP_OPTION_NETWORK_INTERFACE_AFFINITY 105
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

/* ---- The one network adapter everything goes through, when the user chose one. ----
 * It is found by the name Windows shows for it. While it is missing, nothing is sent at all: that is the point of it. */

typedef struct { int on, up; DWORD index4, index6; uint8_t v4[4], v6[16]; int has4, has6; wchar_t name[260]; } binding;
static binding bound;
static SRWLOCK bound_lock = SRWLOCK_INIT;

static binding bound_now(void) {
    AcquireSRWLockShared(&bound_lock);
    binding b = bound;
    ReleaseSRWLockShared(&bound_lock);
    return b;
}

static IP_ADAPTER_ADDRESSES *list_cards(ULONG family) {
    ULONG size = 32768, err = ERROR_BUFFER_OVERFLOW;
    IP_ADAPTER_ADDRESSES *cards = NULL;
    for (int i = 0; i < 3 && err == ERROR_BUFFER_OVERFLOW; i++) {
        free(cards);
        cards = malloc(size);
        if (!cards) return NULL;
        err = GetAdaptersAddresses(family, GAA_FLAG_SKIP_ANYCAST | GAA_FLAG_SKIP_MULTICAST | GAA_FLAG_SKIP_DNS_SERVER, NULL, cards, &size);
    }
    if (err) { free(cards); return NULL; }
    return cards;
}

/* The card's own addresses, without those that only work on its own cable. */
static void read_card(const IP_ADAPTER_ADDRESSES *c, binding *b) {
    for (const IP_ADAPTER_UNICAST_ADDRESS *a = c->FirstUnicastAddress; a; a = a->Next) {
        if (a->DadState != IpDadStatePreferred) continue;
        if (a->Address.lpSockaddr->sa_family == AF_INET && !b->has4) {
            const uint8_t *ip = (const uint8_t *)&((struct sockaddr_in *)a->Address.lpSockaddr)->sin_addr;
            if (ip[0] == 169 && ip[1] == 254) continue;
            memcpy(b->v4, ip, 4); b->has4 = 1; b->index4 = c->IfIndex;
        } else if (a->Address.lpSockaddr->sa_family == AF_INET6 && !b->has6) {
            const uint8_t *ip = (const uint8_t *)&((struct sockaddr_in6 *)a->Address.lpSockaddr)->sin6_addr;
            if (ip[0] == 0xfe && (ip[1] & 0xc0) == 0x80) continue;
            memcpy(b->v6, ip, 16); b->has6 = 1; b->index6 = c->Ipv6IfIndex;
        }
    }
    b->up = c->OperStatus == IfOperStatusUp && (b->has4 || b->has6);
}

/* Looks the chosen adapter up again. Returns 0 when none was chosen, 1 when it is connected and 2 when it isn't.
 * out: has IPv4, has IPv6, the 4 and the 16 bytes of its addresses. */
int32_t ht_bound(uint8_t *out, size_t n) {
    binding b = bound_now();
    if (n < 22) return 0;
    memset(out, 0, 22);
    if (!b.on) return 0;
    binding fresh = { .on = 1 };
    wcscpy_s(fresh.name, 260, b.name);
    IP_ADAPTER_ADDRESSES *cards = list_cards(AF_UNSPEC);
    for (IP_ADAPTER_ADDRESSES *c = cards; c; c = c->Next) {
        if (_wcsicmp(c->FriendlyName, b.name)) continue;
        read_card(c, &fresh);
        break;
    }
    free(cards);
    AcquireSRWLockExclusive(&bound_lock);
    /* Another choice may have been made meanwhile. */
    int same = bound.on && !wcscmp(bound.name, fresh.name);
    if (same) bound = fresh;
    ReleaseSRWLockExclusive(&bound_lock);
    if (!same || !fresh.up) return 2;
    out[0] = (uint8_t)fresh.has4; out[1] = (uint8_t)fresh.has6;
    memcpy(out + 2, fresh.v4, 4); memcpy(out + 6, fresh.v6, 16);
    return 1;
}

/* Chooses the adapter; an empty name frees the choice. */
void ht_bind_to(const uint8_t *name, size_t n) {
    binding b = {0};
    wchar_t *w = widen(name, n);
    /* A name that can't be kept is still a choice: it just never connects. */
    b.on = n > 0;
    if (w && wcslen(w) < 260) wcscpy_s(b.name, 260, w);
    free(w);
    AcquireSRWLockExclusive(&bound_lock);
    if (bound.on != b.on || wcscmp(bound.name, b.name)) bound = b;
    ReleaseSRWLockExclusive(&bound_lock);
    uint8_t out[22];
    ht_bound(out, sizeof out);
}

/* The connected adapters with an address, one line each: the name. */
uint64_t ht_adapters(uint8_t *out, size_t n) {
    size_t at = 0;
    IP_ADAPTER_ADDRESSES *cards = list_cards(AF_UNSPEC);
    for (IP_ADAPTER_ADDRESSES *c = cards; c; c = c->Next) {
        binding b = {0};
        if (c->IfType == IF_TYPE_SOFTWARE_LOOPBACK) continue;
        read_card(c, &b);
        if (!b.up || at + 1 >= n) continue;
        size_t got = narrow(c->FriendlyName, out + at, n - at - 1);
        if (got) { at += got; out[at++] = '\n'; }
    }
    free(cards);
    return at;
}

/* Has a socket send by the chosen adapter alone; `v6` says of which kind it is. */
static int leave_by(SOCKET s, int v6, const binding *b) {
    if (!b->on) return 1;
    if (!b->up || (v6 ? !b->has6 : !b->has4)) return 0;
    DWORD index = v6 ? b->index6 : htonl(b->index4), group = htonl(b->index4);
    if (setsockopt(s, v6 ? IPPROTO_IPV6 : IPPROTO_IP, v6 ? IPV6_UNICAST_IF : IP_UNICAST_IF, (const char *)&index, sizeof index)) return 0;
    if (!v6) setsockopt(s, IPPROTO_IP, IP_MULTICAST_IF, (const char *)&group, sizeof group); /* 0.0.0.x is a card's number */
    return 1;
}
int32_t ht_leave_by(uint64_t s, int32_t v6) {
    binding b = bound_now();
    return leave_by((SOCKET)s, v6, &b);
}

/* Starts connecting a fresh, non-blocking socket by the chosen adapter. `to` has 16 address bytes and the port. */
int32_t ht_connect_by(uint64_t s, int32_t v6, const uint8_t *to, size_t n) {
    binding b = bound_now();
    if (n < 18 || !leave_by((SOCKET)s, v6, &b)) return 0;
    struct sockaddr_in6 own6 = { .sin6_family = AF_INET6 }, to6 = { .sin6_family = AF_INET6 };
    struct sockaddr_in own4 = { .sin_family = AF_INET }, to4 = { .sin_family = AF_INET };
    memcpy(&own6.sin6_addr, b.v6, 16); memcpy(&own4.sin_addr, b.v4, 4);
    memcpy(&to6.sin6_addr, to, 16); memcpy(&to4.sin_addr, to + 12, 4);
    memcpy(&to6.sin6_port, to + 16, 2); memcpy(&to4.sin_port, to + 16, 2);
    int size = v6 ? sizeof own6 : sizeof own4;
    if (bind((SOCKET)s, v6 ? (struct sockaddr *)&own6 : (struct sockaddr *)&own4, size)) return 0;
    return !connect((SOCKET)s, v6 ? (struct sockaddr *)&to6 : (struct sockaddr *)&to4, size) || WSAGetLastError() == WSAEWOULDBLOCK;
}

/* Home and office networks, this computer, and other addresses that aren't the internet. */
static int is_private(const struct sockaddr *a) {
    const uint8_t *p;
    if (a->sa_family == AF_INET6) {
        p = (const uint8_t *)&((const struct sockaddr_in6 *)a)->sin6_addr;
        if (!IN6_IS_ADDR_V4MAPPED(&((const struct sockaddr_in6 *)a)->sin6_addr)) return (p[0] & 0xe0) != 0x20;
        p += 12;
    } else if (a->sa_family == AF_INET) p = (const uint8_t *)&((const struct sockaddr_in *)a)->sin_addr;
    else return 1;
    return p[0] == 0 || p[0] == 10 || p[0] == 127 || p[0] >= 224 || (p[0] == 100 && (p[1] & 0xc0) == 64) || (p[0] == 169 && p[1] == 254) ||
           (p[0] == 172 && (p[1] & 0xf0) == 16) || (p[0] == 192 && p[1] == 168) || (p[0] == 192 && p[1] == 0 && p[2] == 0) || (p[0] == 198 && (p[1] & 0xfe) == 18);
}

/* Whether a host is on the internet (`wanted` 0) or on this network (1), as far as all its addresses go. */
static int host_is(const wchar_t *host, int wanted) {
    WSADATA wsa;
    ADDRINFOW hints = { .ai_family = AF_UNSPEC, .ai_socktype = SOCK_STREAM }, *list = NULL;
    if (WSAStartup(MAKEWORD(2, 2), &wsa)) return 0;
    wchar_t bare[256];
    size_t len = wcslen(host);
    if (len > 2 && len < 256 && host[0] == L'[') { wcsncpy_s(bare, 256, host + 1, len - 2); host = bare; }
    int ok = !GetAddrInfoW(host, NULL, &hints, &list) && list;
    for (ADDRINFOW *a = list; a; a = a->ai_next) if (is_private(a->ai_addr) != wanted) ok = 0;
    if (list) FreeAddrInfoW(list);
    WSACleanup();
    return ok;
}

/* ---- HTTP(S) requests. Each runs on its own thread, so a slow server never holds up a Blood task. ---- */

typedef struct {
    volatile LONG refs, done;
    wchar_t *url, *method, *headers;
    uint8_t *body; size_t body_len;
    int timeout_ms, flags;
    uint64_t max;
    /* The HTTP status, or a negative Windows error. -1: the reply was larger than allowed. -2: the chosen network adapter
     * isn't connected. -3: the address isn't one this request may go to. */
    int status;
    uint8_t *data; volatile size_t len; size_t cap;
    wchar_t *location;
} http_req;

enum {
    HTTP_REDIRECTS = 1,
    HTTP_RAW = 2,    /* No compression: the bytes of a range must stay what they are. */
    HTTP_PUBLIC = 4, /* A torrent named the address, so it must be on the internet, and so must what it redirects to. */
    HTTP_LAN = 8     /* A TV on this network: not by the chosen adapter, and nothing else may be asked this way. */
};

static void http_release(http_req *r) {
    if (InterlockedDecrement(&r->refs)) return;
    free(r->url); free(r->method); free(r->headers); free(r->body); free(r->data); free(r->location);
    free(r);
}

static int http_once(http_req *r, const wchar_t *url, int redirects) {
    int status = 0;
    HINTERNET session = NULL, conn = NULL, req = NULL;
    URL_COMPONENTS u = { .dwStructSize = sizeof u };
    wchar_t host[256] = {0}, *path = NULL;
    u.lpszHostName = host; u.dwHostNameLength = 255;
    u.dwUrlPathLength = (DWORD)-1; u.dwExtraInfoLength = (DWORD)-1; u.dwSchemeLength = (DWORD)-1;
    if (!WinHttpCrackUrl(url, 0, 0, &u)) goto fail;
    size_t plen = u.dwUrlPathLength + u.dwExtraInfoLength;
    path = calloc(plen + 2, sizeof(wchar_t));
    if (!path) goto fail;
    if (u.dwUrlPathLength == 0) path[0] = L'/';
    memcpy(path + (u.dwUrlPathLength == 0), u.lpszUrlPath, plen * sizeof(wchar_t));
    wchar_t *hash = wcschr(path, L'#');
    if (hash) *hash = 0;
    int local = !_wcsicmp(host, L"localhost") || !wcsncmp(host, L"127.", 4);
    binding by = bound_now();
    int bind_it = by.on && !local && !(r->flags & HTTP_LAN);
    if (bind_it && !by.up) { status = -2; goto end; }
    if ((r->flags & HTTP_PUBLIC) && !host_is(host, 0)) { status = -3; goto end; }
    if ((r->flags & HTTP_LAN) && !local && !host_is(host, 1)) { status = -3; goto end; }
    session = WinHttpOpen(L"HTorrent/2.0", local || bind_it || (r->flags & HTTP_LAN) ? WINHTTP_ACCESS_TYPE_NO_PROXY : WINHTTP_ACCESS_TYPE_AUTOMATIC_PROXY,
                          WINHTTP_NO_PROXY_NAME, WINHTTP_NO_PROXY_BYPASS, 0);
    if (!session) goto fail;
    if (bind_it) {
        DWORD index = by.has4 ? by.index4 : by.index6;
        if (!WinHttpSetOption(session, WINHTTP_OPTION_NETWORK_INTERFACE_AFFINITY, &index, sizeof index)) goto fail;
    }
    WinHttpSetTimeouts(session, r->timeout_ms, r->timeout_ms, r->timeout_ms, r->timeout_ms);
    DWORD protocols = WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_2 | WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_3;
    if (!WinHttpSetOption(session, WINHTTP_OPTION_SECURE_PROTOCOLS, &protocols, sizeof protocols)) {
        protocols = WINHTTP_FLAG_SECURE_PROTOCOL_TLS1_2;
        WinHttpSetOption(session, WINHTTP_OPTION_SECURE_PROTOCOLS, &protocols, sizeof protocols);
    }
    DWORD inflate = 3; /* gzip and deflate */
    if (!(r->flags & HTTP_RAW)) WinHttpSetOption(session, WINHTTP_OPTION_DECOMPRESSION, &inflate, sizeof inflate);
    conn = WinHttpConnect(session, host, u.nPort, 0);
    if (!conn) goto fail;
    req = WinHttpOpenRequest(conn, r->method, path, NULL, WINHTTP_NO_REFERER, WINHTTP_DEFAULT_ACCEPT_TYPES,
                             WINHTTP_FLAG_ESCAPE_DISABLE | (u.nScheme == INTERNET_SCHEME_HTTPS ? WINHTTP_FLAG_SECURE : 0));
    if (!req) goto fail;
    /* Never answer a server's login challenge with the Windows account. */
    DWORD off = WINHTTP_DISABLE_AUTHENTICATION | WINHTTP_DISABLE_COOKIES | (redirects ? 0 : WINHTTP_DISABLE_REDIRECTS);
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
        /* Nobody waits for it any more. */
        if (InterlockedCompareExchange(&r->refs, 0, 0) < 2) { SetLastError(ERROR_CANCELLED); goto fail; }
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

static int http_run(http_req *r) {
    if (!(r->flags & HTTP_PUBLIC)) return http_once(r, r->url, r->flags & HTTP_REDIRECTS);
    /* Each step of a redirect is checked like the first address. */
    wchar_t *url = _wcsdup(r->url);
    int status = -(int)ERROR_OUTOFMEMORY;
    for (int hop = 0; url && hop < 6; hop++) {
        status = http_once(r, url, 0);
        if (!(r->flags & HTTP_REDIRECTS) || status < 300 || status > 399 || status == 304 || !r->location) break;
        DWORD size = 8192;
        wchar_t *next = calloc(size, sizeof(wchar_t));
        if (!next || FAILED(UrlCombineW(url, r->location, next, &size, 0))) { free(next); break; }
        free(url); url = next;
        free(r->location); r->location = NULL;
        r->len = 0;
    }
    free(url);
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
                       int32_t timeout_ms, int32_t flags, uint64_t max) {
    http_req *r = calloc(1, sizeof *r);
    if (!r) return 0;
    r->refs = 2;
    r->url = widen(url, url_len); r->method = widen(method, method_len); r->headers = widen(headers, headers_len);
    r->timeout_ms = timeout_ms; r->flags = flags; r->max = max;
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

/* Without a `url` it is the user's own player: that one stays open, and its exit code means nothing to us. */
static HANDLE player_job;
int32_t ht_player_start(const uint8_t *command, size_t n, const uint8_t *url, size_t url_len) {
    int ours = url_len > 0;
    if (ours && !player_job) {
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
        if (ours && player_job) AssignProcessToJobObject(player_job, pi.hProcess);
        ResumeThread(pi.hThread);
        CloseHandle(pi.hThread);
        player_watch *w = ours ? calloc(1, sizeof *w) : NULL;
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

enum { DLG_TORRENTS = 0, DLG_FOLDER = 1, DLG_ERROR = 2, DLG_INFO = 3, DLG_CONFIRM = 4, DLG_PROGRAM = 5 };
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

/* Windows' own file dialog: several .torrent files, one folder, or one program. `text` is the folder it opens in. */
static void dialog_pick(dialog *d) {
    HRESULT co = CoInitializeEx(NULL, COINIT_APARTMENTTHREADED | COINIT_DISABLE_OLE1DDE);
    IFileOpenDialog *dlg = NULL;
    if (SUCCEEDED(CoCreateInstance(&CLSID_FileOpenDialog, NULL, CLSCTX_INPROC_SERVER, &IID_IFileOpenDialog, (void **)&dlg))) {
        DWORD options = 0;
        dlg->lpVtbl->GetOptions(dlg, &options);
        dlg->lpVtbl->SetOptions(dlg, options | FOS_FORCEFILESYSTEM | FOS_NOCHANGEDIR |
                                (d->kind == DLG_FOLDER ? FOS_PICKFOLDERS : d->kind == DLG_PROGRAM ? FOS_FILEMUSTEXIST : FOS_FILEMUSTEXIST | FOS_ALLOWMULTISELECT));
        dlg->lpVtbl->SetTitle(dlg, d->title);
        if (d->kind == DLG_TORRENTS) {
            COMDLG_FILTERSPEC types[] = { { L"Torrent files", L"*.torrent" }, { L"All files", L"*.*" } };
            dlg->lpVtbl->SetFileTypes(dlg, 2, types);
        } else if (d->kind == DLG_PROGRAM) {
            COMDLG_FILTERSPEC types[] = { { L"Programs", L"*.exe" } };
            dlg->lpVtbl->SetFileTypes(dlg, 1, types);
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
    if (d->kind == DLG_TORRENTS || d->kind == DLG_FOLDER || d->kind == DLG_PROGRAM) dialog_pick(d);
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

/* Joins a multicast group, or sends to it, on every network card that is up. */
#define LSD_GROUP 0xefc0988fu /* 239.192.152.143, local discovery (BEP 14) */
static int each_card(SOCKET s, int v6, uint32_t group, int port, const char *data, int len) {
    IP_ADAPTER_ADDRESSES *cards = list_cards(v6 ? AF_INET6 : AF_INET);
    binding by = bound_now();
    int ok = 0;
    for (IP_ADAPTER_ADDRESSES *c = cards; c; c = c->Next) {
        /* Local discovery is part of the torrents' traffic; looking for TVs isn't. */
        if (group == LSD_GROUP && by.on && (!by.up || c->IfIndex != by.index4)) continue;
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
            to.sin_addr.s_addr = htonl(group);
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
    return each_card((SOCKET)s, v6, LSD_GROUP, 6771, NULL, 0) > 0;
}
void ht_lsd_send(uint64_t s, int32_t v6, const uint8_t *data, size_t n) { each_card((SOCKET)s, v6, LSD_GROUP, 6771, (const char *)data, (int)n); }
/* Asks every network this computer is on, for the search for TVs. */
void ht_ask_all(uint64_t s, uint32_t group, int32_t port, const uint8_t *data, size_t n) { each_card((SOCKET)s, 0, group, port, (const char *)data, (int)n); }

/* Has Windows not go to sleep for a while; called again and again while a TV plays. */
void ht_stay_awake(void) { SetThreadExecutionState(ES_SYSTEM_REQUIRED); }

/* ---- The encrypted connection a Chromecast wants. ----
 * Its certificate is its own and can't be checked, as in every program that casts. It only gets an address on this network
 * and carries no secret but the link to the stream. */

typedef struct {
    volatile LONG refs, state; /* 0 connecting, 1 open, -1 over */
    SRWLOCK lock;
    uint8_t *in, *out; size_t in_len, out_len;
    struct sockaddr_in to;
} tls_link;

#define TLS_MOST 1048576

static void tls_release(tls_link *t) {
    if (InterlockedDecrement(&t->refs)) return;
    free(t->in); free(t->out); free(t);
}
static int tls_wanted(tls_link *t) { return InterlockedCompareExchange(&t->refs, 0, 0) > 1; }

static int add_bytes(uint8_t **to, size_t *len, const uint8_t *data, size_t n) {
    if (n > TLS_MOST || *len + n > TLS_MOST) return 0;
    uint8_t *grown = realloc(*to, *len + n + 1);
    if (!grown) return 0;
    memcpy(grown + *len, data, n);
    *to = grown; *len += n;
    return 1;
}

/* 1 when the socket is ready, 0 when the time is up, -1 when it broke. */
static int tls_wait(SOCKET s, int write, int ms) {
    fd_set on, bad;
    FD_ZERO(&on); FD_SET(s, &on); FD_ZERO(&bad); FD_SET(s, &bad);
    struct timeval t = { ms / 1000, (ms % 1000) * 1000 };
    int n = select(0, write ? NULL : &on, write ? &on : NULL, &bad, &t);
    return n < 0 || FD_ISSET(s, &bad) ? -1 : FD_ISSET(s, &on) ? 1 : 0;
}
static int tls_push(SOCKET s, const uint8_t *data, size_t n) {
    while (n) {
        int put = send(s, (const char *)data, (int)n, 0);
        if (put > 0) { data += put; n -= (size_t)put; continue; }
        if (WSAGetLastError() != WSAEWOULDBLOCK || tls_wait(s, 1, 5000) != 1) return 0;
    }
    return 1;
}

static int tls_shake(SOCKET s, CredHandle *cred, CtxtHandle *ctx, uint8_t **raw, size_t *raw_len) {
    DWORD want = ISC_REQ_SEQUENCE_DETECT | ISC_REQ_REPLAY_DETECT | ISC_REQ_CONFIDENTIALITY | ISC_REQ_ALLOCATE_MEMORY | ISC_REQ_STREAM | ISC_REQ_MANUAL_CRED_VALIDATION, got = 0;
    int first = 1;
    uint8_t chunk[16384];
    ULONGLONG until = GetTickCount64() + 10000;
    for (;;) {
        SecBuffer in[2] = { { (ULONG)*raw_len, SECBUFFER_TOKEN, *raw }, { 0, SECBUFFER_EMPTY, NULL } }, out[1] = { { 0, SECBUFFER_TOKEN, NULL } };
        SecBufferDesc ind = { SECBUFFER_VERSION, 2, in }, outd = { SECBUFFER_VERSION, 1, out };
        SECURITY_STATUS r = InitializeSecurityContextW(cred, first ? NULL : ctx, NULL, want, 0, 0, first ? NULL : &ind, 0, ctx, &outd, &got, NULL);
        int sent = 1;
        if (out[0].pvBuffer) {
            if (r == SEC_E_OK || r == SEC_I_CONTINUE_NEEDED) sent = tls_push(s, out[0].pvBuffer, out[0].cbBuffer);
            FreeContextBuffer(out[0].pvBuffer);
        }
        if (r != SEC_E_OK && r != SEC_I_CONTINUE_NEEDED && r != SEC_E_INCOMPLETE_MESSAGE) { if (first) SecInvalidateHandle(ctx); return 0; }
        if (!sent) return 0;
        if (!first && r != SEC_E_INCOMPLETE_MESSAGE) {
            /* What the step didn't use belongs to the next one. */
            size_t left = in[1].BufferType == SECBUFFER_EXTRA ? in[1].cbBuffer : 0;
            memmove(*raw, *raw + *raw_len - left, left);
            *raw_len = left;
        }
        first = 0;
        if (r == SEC_E_OK) return 1;
        if (r == SEC_I_CONTINUE_NEEDED && *raw_len) continue;
        if (GetTickCount64() > until || tls_wait(s, 0, 5000) != 1) return 0;
        int n = recv(s, (char *)chunk, sizeof chunk, 0);
        if (n <= 0 || !add_bytes(raw, raw_len, chunk, (size_t)n)) return 0;
    }
}

static int tls_send_all(tls_link *t, SOCKET s, CtxtHandle *ctx, const SecPkgContext_StreamSizes *z) {
    AcquireSRWLockExclusive(&t->lock);
    uint8_t *data = t->out;
    size_t n = t->out_len, at = 0;
    t->out = NULL; t->out_len = 0;
    ReleaseSRWLockExclusive(&t->lock);
    int ok = 1;
    uint8_t *box = n ? malloc(z->cbHeader + z->cbMaximumMessage + z->cbTrailer) : NULL;
    if (n && !box) ok = 0;
    while (ok && at < n) {
        size_t part = n - at < z->cbMaximumMessage ? n - at : z->cbMaximumMessage;
        memcpy(box + z->cbHeader, data + at, part);
        SecBuffer b[4] = { { z->cbHeader, SECBUFFER_STREAM_HEADER, box }, { (ULONG)part, SECBUFFER_DATA, box + z->cbHeader },
                           { z->cbTrailer, SECBUFFER_STREAM_TRAILER, box + z->cbHeader + part }, { 0, SECBUFFER_EMPTY, NULL } };
        SecBufferDesc d = { SECBUFFER_VERSION, 4, b };
        ok = EncryptMessage(ctx, 0, &d, 0) == SEC_E_OK && tls_push(s, box, b[0].cbBuffer + b[1].cbBuffer + b[2].cbBuffer);
        at += part;
    }
    free(box); free(data);
    return ok;
}

static int tls_open_all(tls_link *t, CtxtHandle *ctx, uint8_t *raw, size_t *raw_len) {
    while (*raw_len) {
        SecBuffer b[4] = { { (ULONG)*raw_len, SECBUFFER_DATA, raw }, { 0, SECBUFFER_EMPTY, NULL }, { 0, SECBUFFER_EMPTY, NULL }, { 0, SECBUFFER_EMPTY, NULL } };
        SecBufferDesc d = { SECBUFFER_VERSION, 4, b };
        SECURITY_STATUS r = DecryptMessage(ctx, &d, 0, NULL);
        if (r == SEC_E_INCOMPLETE_MESSAGE) return 1;
        if (r != SEC_E_OK) return 0;
        const uint8_t *extra = NULL;
        size_t left = 0;
        for (int i = 0; i < 4; i++) {
            if (b[i].BufferType == SECBUFFER_DATA && b[i].cbBuffer) {
                AcquireSRWLockExclusive(&t->lock);
                int ok = add_bytes(&t->in, &t->in_len, b[i].pvBuffer, b[i].cbBuffer);
                ReleaseSRWLockExclusive(&t->lock);
                if (!ok) return 0;
            } else if (b[i].BufferType == SECBUFFER_EXTRA) { extra = b[i].pvBuffer; left = b[i].cbBuffer; }
        }
        if (left) memmove(raw, extra, left);
        *raw_len = left;
    }
    return 1;
}

static DWORD WINAPI tls_thread(void *arg) {
    tls_link *t = arg;
    WSADATA wsa;
    CredHandle cred;
    CtxtHandle ctx;
    SecInvalidateHandle(&cred); SecInvalidateHandle(&ctx);
    uint8_t *raw = NULL, chunk[16384];
    size_t raw_len = 0;
    SOCKET s = INVALID_SOCKET;
    int started = !WSAStartup(MAKEWORD(2, 2), &wsa);
    SCHANNEL_CRED how = { .dwVersion = SCHANNEL_CRED_VERSION, .grbitEnabledProtocols = SP_PROT_TLS1_2_CLIENT,
                          .dwFlags = SCH_CRED_MANUAL_CRED_VALIDATION | SCH_CRED_NO_DEFAULT_CREDS };
    u_long on = 1;
    SecPkgContext_StreamSizes sizes;
    if (!started || (s = socket(AF_INET, SOCK_STREAM, 0)) == INVALID_SOCKET || ioctlsocket(s, FIONBIO, &on)) goto end;
    if (connect(s, (struct sockaddr *)&t->to, sizeof t->to) && (WSAGetLastError() != WSAEWOULDBLOCK || tls_wait(s, 1, 6000) != 1)) goto end;
    if (AcquireCredentialsHandleW(NULL, (LPWSTR)UNISP_NAME_W, SECPKG_CRED_OUTBOUND, NULL, &how, NULL, NULL, &cred, NULL) != SEC_E_OK) goto end;
    if (!tls_shake(s, &cred, &ctx, &raw, &raw_len) || QueryContextAttributesW(&ctx, SECPKG_ATTR_STREAM_SIZES, &sizes) != SEC_E_OK) goto end;
    InterlockedExchange(&t->state, 1);
    /* The last words still go out after the owner let go. */
    for (int last = 0; !last && tls_open_all(t, &ctx, raw, &raw_len);) {
        last = !tls_wanted(t);
        if (!tls_send_all(t, s, &ctx, &sizes)) break;
        int ready = last ? 0 : tls_wait(s, 0, 40);
        if (ready < 0) break;
        if (!ready) continue;
        int n = recv(s, (char *)chunk, sizeof chunk, 0);
        if (n <= 0 || !add_bytes(&raw, &raw_len, chunk, (size_t)n)) break;
    }
end:
    InterlockedExchange(&t->state, -1);
    if (SecIsValidHandle(&ctx)) DeleteSecurityContext(&ctx);
    if (SecIsValidHandle(&cred)) FreeCredentialsHandle(&cred);
    if (s != INVALID_SOCKET) { shutdown(s, SD_SEND); closesocket(s); }
    if (started) WSACleanup();
    free(raw);
    tls_release(t);
    return 0;
}

/* Connects to a device on this network; 0 when that isn't one. */
uint64_t ht_tls_start(uint32_t ip, int32_t port) {
    struct sockaddr_in to = { .sin_family = AF_INET, .sin_port = htons((u_short)port), .sin_addr.s_addr = htonl(ip) };
    tls_link *t = is_private((struct sockaddr *)&to) ? calloc(1, sizeof *t) : NULL;
    if (!t) return 0;
    t->refs = 2; t->to = to;
    InitializeSRWLock(&t->lock);
    HANDLE h = CreateThread(NULL, 0, tls_thread, t, 0, NULL);
    if (!h) { free(t); return 0; }
    CloseHandle(h);
    return (uint64_t)(uintptr_t)t;
}
int32_t ht_tls_state(uint64_t h) { return InterlockedCompareExchange(&((tls_link *)(uintptr_t)h)->state, 0, 0); }
int32_t ht_tls_send(uint64_t h, const uint8_t *data, size_t n) {
    tls_link *t = (tls_link *)(uintptr_t)h;
    AcquireSRWLockExclusive(&t->lock);
    int ok = add_bytes(&t->out, &t->out_len, data, n);
    ReleaseSRWLockExclusive(&t->lock);
    return ok;
}
uint64_t ht_tls_recv(uint64_t h, uint8_t *out, size_t n) {
    tls_link *t = (tls_link *)(uintptr_t)h;
    AcquireSRWLockExclusive(&t->lock);
    if (n > t->in_len) n = t->in_len;
    if (n) { memcpy(out, t->in, n); memmove(t->in, t->in + n, t->in_len - n); t->in_len -= n; }
    ReleaseSRWLockExclusive(&t->lock);
    return n;
}
void ht_tls_free(uint64_t h) { if (h) tls_release((tls_link *)(uintptr_t)h); }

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
