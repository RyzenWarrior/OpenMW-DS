/* openmw-ds-probe: talk to a running OpenMW-DS game over its bottom-screen socket.
 * For checking that the engine side works before (or without) the bottom-screen program.
 *
 *   openmw-ds-probe                    show what the game sends (Ctrl+C to stop)
 *   openmw-ds-probe --summary 30       listen for 30 s, then print counts per kind
 *   openmw-ds-probe natives            list the functions the game accepts
 *   openmw-ds-probe call NAME [ARG...] call one, e.g.  call setCompanionDsMap Z1
 *                                      args: Z0/Z1 boolean, I<n> int, F<x> float, S<text>
 *   openmw-ds-probe cmd "CMP:journal"  send a companion command (sendCompanionCommand)
 *   openmw-ds-probe key 68             press and release a key (Android key code; 68 = ` console)
 *
 * Socket: $OPENMW_DS_SOCKET, else $XDG_RUNTIME_DIR/openmw-ds.sock, else
 * /tmp/openmw-ds-<uid>.sock - the same rule the game uses. Format: linux/PROTOCOL.md.
 */
#define _GNU_SOURCE
#include <errno.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/socket.h>
#include <sys/un.h>
#include <time.h>
#include <unistd.h>

#define PROTOCOL 1

static int g_fd = -1;

static void die(const char* msg) {
    fprintf(stderr, "openmw-ds-probe: %s\n", msg);
    exit(1);
}

static void socket_path(char* out, size_t n) {
    const char* p = getenv("OPENMW_DS_SOCKET");
    const char* rt = getenv("XDG_RUNTIME_DIR");
    if (p && *p) snprintf(out, n, "%s", p);
    else if (rt && *rt) snprintf(out, n, "%s/openmw-ds.sock", rt);
    else snprintf(out, n, "/tmp/openmw-ds-%u.sock", (unsigned)getuid());
}

/* ---- buffers ---- */
typedef struct { uint8_t* b; size_t n, cap; } buf;
static void put(buf* w, const void* p, size_t k) {
    if (w->n + k > w->cap) { w->cap = (w->n + k) * 2 + 64; w->b = realloc(w->b, w->cap); }
    memcpy(w->b + w->n, p, k); w->n += k;
}
static void put_u8(buf* w, uint8_t v) { put(w, &v, 1); }
static void put_u32(buf* w, uint32_t v) { uint8_t c[4] = { v, v >> 8, v >> 16, v >> 24 }; put(w, c, 4); }
static void put_str(buf* w, const char* s) { put_u32(w, (uint32_t)strlen(s)); put(w, s, strlen(s)); }
static void put_f32(buf* w, float f) { uint32_t u; memcpy(&u, &f, 4); put_u32(w, u); }

static void send_frame(uint8_t type, const buf* payload) {
    buf f = { 0 };
    put_u32(&f, (uint32_t)(payload ? payload->n : 0) + 1);
    put_u8(&f, type);
    if (payload) put(&f, payload->b, payload->n);
    size_t at = 0;
    while (at < f.n) {
        ssize_t k = send(g_fd, f.b + at, f.n - at, MSG_NOSIGNAL);
        if (k <= 0) die("connection lost while sending");
        at += (size_t)k;
    }
    free(f.b);
}

static int read_full(void* p, size_t n) {
    size_t at = 0;
    while (at < n) {
        ssize_t k = recv(g_fd, (char*)p + at, n - at, 0);
        if (k < 0 && errno == EINTR) continue;
        if (k <= 0) return 0;
        at += (size_t)k;
    }
    return 1;
}

typedef struct { const uint8_t* p; size_t n, at; } rd;
static uint32_t get_u32(rd* r) {
    if (r->n - r->at < 4) { r->at = r->n; return 0; }
    uint32_t v = r->p[r->at] | r->p[r->at + 1] << 8 | r->p[r->at + 2] << 16 | (uint32_t)r->p[r->at + 3] << 24;
    r->at += 4; return v;
}
static char* get_str(rd* r) {
    uint32_t k = get_u32(r);
    if (r->n - r->at < k) k = (uint32_t)(r->n - r->at);
    char* s = malloc(k + 1); memcpy(s, r->p + r->at, k); s[k] = 0; r->at += k; return s;
}

/* Reads one frame; returns its type, payload in *out (caller frees). 0 on disconnect. */
static uint8_t read_frame(uint8_t** out, size_t* n) {
    uint8_t hdr[4];
    if (!read_full(hdr, 4)) return 0;
    uint32_t len = hdr[0] | hdr[1] << 8 | hdr[2] << 16 | (uint32_t)hdr[3] << 24;
    if (len == 0 || len > 64u * 1024 * 1024) die("bad frame from the game");
    uint8_t* f = malloc(len);
    if (!read_full(f, len)) { free(f); return 0; }
    uint8_t t = f[0];
    *n = len - 1;
    *out = malloc(*n + 1);
    memcpy(*out, f + 1, *n);
    free(f);
    return t;
}

static void connect_game(void) {
    char path[512];
    socket_path(path, sizeof path);
    g_fd = socket(AF_UNIX, SOCK_STREAM, 0);
    struct sockaddr_un a = { .sun_family = AF_UNIX };
    if (strlen(path) >= sizeof a.sun_path) die("socket path too long");
    memcpy(a.sun_path, path, strlen(path) + 1);
    if (connect(g_fd, (struct sockaddr*)&a, sizeof a) != 0) {
        fprintf(stderr, "openmw-ds-probe: cannot connect to %s (%s). Is the game running?\n", path, strerror(errno));
        exit(1);
    }
    buf h = { 0 };
    put_u32(&h, PROTOCOL);
    put_str(&h, "openmw-ds-probe");
    send_frame('H', &h);
    free(h.b);
}

static uint32_t read_hello(int list) {
    uint8_t* p; size_t n;
    uint8_t t = read_frame(&p, &n);
    if (t != 'H') die("the game did not greet (old or wrong program on this socket?)");
    rd r = { p, n, 0 };
    uint32_t proto = get_u32(&r);
    char* who = get_str(&r);
    uint32_t count = get_u32(&r);
    if (!list) fprintf(stderr, "connected: %s, protocol %u, %u native functions\n", who, proto, count);
    for (uint32_t i = 0; i < count; ++i) {
        char* name = get_str(&r); char* sig = get_str(&r);
        if (list) printf("%s%s\n", name, sig);
        free(name); free(sig);
    }
    free(who); free(p);
    if (proto != PROTOCOL) fprintf(stderr, "warning: game speaks protocol %u, this probe %u\n", proto, PROTOCOL);
    return proto;
}

static volatile sig_atomic_t g_stop;
static void on_alarm(int s) { (void)s; g_stop = 1; }

typedef struct { char name[64]; unsigned count; unsigned long bytes; } stat_t;

static void listen_loop(int seconds) {
    stat_t st[64]; int nst = 0;
    unsigned lines = 0;
    if (seconds > 0) { signal(SIGALRM, on_alarm); alarm((unsigned)seconds); }
    for (;;) {
        uint8_t* p; size_t n;
        uint8_t t = read_frame(&p, &n);
        if (g_stop || t == 0) { if (t) free(p); break; }
        if (t == 'E') { fprintf(stderr, "-- end of replay, live from here --\n"); free(p); continue; }
        if (t != 'C') { free(p); continue; }
        rd r = { p, n, 0 };
        char* method = get_str(&r); char* sig = get_str(&r);
        if (seconds > 0) {
            int i;
            for (i = 0; i < nst && strcmp(st[i].name, method); ++i) {}
            if (i == nst && nst < 64) { snprintf(st[nst].name, sizeof st[nst].name, "%s", method); st[nst].count = 0; st[nst].bytes = 0; ++nst; }
            if (i < 64) { st[i].count++; st[i].bytes += n; }
        } else if (!strcmp(method, "onCompanionLine")) {
            char* line = get_str(&r);
            printf("%.300s%s\n", line, strlen(line) > 300 ? " ..." : "");
            ++lines; free(line);
        } else {
            printf("[%s%s, %zu bytes]\n", method, sig, n);
        }
        fflush(stdout);
        free(method); free(sig); free(p);
    }
    if (seconds > 0) {
        printf("%-34s %8s %12s\n", "callback", "count", "bytes");
        for (int i = 0; i < nst; ++i) printf("%-34s %8u %12lu\n", st[i].name, st[i].count, st[i].bytes);
    }
}

static void do_call(const char* name, int argc, char** argv) {
    buf w = { 0 };
    put_u32(&w, 1); /* request id: we want the result */
    put_str(&w, name);
    put_u8(&w, (uint8_t)argc);
    for (int i = 0; i < argc; ++i) {
        const char* a = argv[i];
        switch (a[0]) {
        case 'Z': put_u8(&w, 'Z'); put_u8(&w, a[1] == '1'); break;
        case 'I': put_u8(&w, 'I'); put_u32(&w, (uint32_t)strtol(a + 1, 0, 10)); break;
        case 'F': put_u8(&w, 'F'); put_f32(&w, strtof(a + 1, 0)); break;
        case 'S': put_u8(&w, 'S'); put_str(&w, a + 1); break;
        default: die("arguments look like Z1, I3, F0.5 or Stext");
        }
    }
    send_frame('N', &w);
    free(w.b);
    for (;;) {
        uint8_t* p; size_t n;
        uint8_t t = read_frame(&p, &n);
        if (t == 0) die("game closed the connection");
        if (t != 'R') { free(p); continue; }
        rd r = { p, n, 0 };
        get_u32(&r);
        int ok = r.at < r.n ? p[r.at++] : 0;
        char* type = get_str(&r);
        if (!ok) { fprintf(stderr, "the game does not know %s with those arguments\n", name); exit(1); }
        if (!strcmp(type, "Z") || !strcmp(type, "I")) printf("%d\n", (int32_t)get_u32(&r));
        else if (!strcmp(type, "S")) { char* s = get_str(&r); printf("%s\n", s); free(s); }
        else if (!strcmp(type, "[I") || !strcmp(type, "[F")) {
            uint32_t k = get_u32(&r);
            for (uint32_t i = 0; i < k; ++i) {
                uint32_t u = get_u32(&r);
                if (type[1] == 'I') printf("%s%d", i ? " " : "", (int32_t)u);
                else { float f; memcpy(&f, &u, 4); printf("%s%g", i ? " " : "", f); }
            }
            printf("\n");
        } else printf("ok\n");
        free(type); free(p);
        return;
    }
}

int main(int argc, char** argv) {
    connect_game();
    if (argc >= 2 && !strcmp(argv[1], "natives")) { read_hello(1); return 0; }
    read_hello(0);
    if (argc >= 3 && !strcmp(argv[1], "call")) { do_call(argv[2], argc - 3, argv + 3); return 0; }
    if (argc >= 3 && !strcmp(argv[1], "cmd")) {
        char* a[1]; char s[4096]; snprintf(s, sizeof s, "S%s", argv[2]); a[0] = s;
        do_call("sendCompanionCommand", 1, a); return 0;
    }
    if (argc >= 3 && !strcmp(argv[1], "key")) {
        const int code = atoi(argv[2]);
        for (int down = 1; down >= 0; --down) {
            buf w = { 0 };
            put_u8(&w, (uint8_t)down);
            put_u32(&w, (uint32_t)code);
            send_frame('K', &w);
            free(w.b);
        }
        /* 'K' has no reply; a ping round trip shows the game has read it. */
        buf p = { 0 };
        put_str(&p, "key");
        send_frame('P', &p);
        free(p.b);
        puts("ok");
        return 0;
    }
    if (argc >= 3 && !strcmp(argv[1], "--summary")) { listen_loop(atoi(argv[2])); return 0; }
    if (argc >= 2) { fprintf(stderr, "see the comment at the top of openmw-ds-probe.c for usage\n"); return 2; }
    listen_loop(0);
    return 0;
}
