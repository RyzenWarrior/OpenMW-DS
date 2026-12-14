/*
 * openmw-ds-claim: show the OpenMW-DS bottom screen above ArmadaOS's own bottom-screen UI.
 *
 *   openmw-ds-claim <window title> <app id> <pid to follow>
 *
 * In ArmadaOS Game Mode the bottom screen is a separate Xwayland display behind its own gamescope,
 * which shows the window tagged with the focused Steam app id. Java cannot set X properties, so
 * the bottom-screen app starts this: it finds the top-level window with the given title on
 * $DISPLAY, sets STEAM_GAME and GAMESCOPECTRL_BASELAYER_APPID to the app id, raises it, and keeps
 * re-asserting that every two seconds until <pid> exits (as dusklight-bottom does).
 *
 * libX11 is opened at run time, so this builds without X headers and does nothing where there is
 * no X.
 */
#include <dlfcn.h>
#include <signal.h>
#include <stdint.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <sys/types.h>
#include <unistd.h>

typedef struct _XDisplay XDisplay;
typedef unsigned long XID;

static struct {
    XDisplay* (*OpenDisplay)(const char*);
    XID (*DefaultRootWindow)(XDisplay*);
    XID (*InternAtom)(XDisplay*, const char*, int);
    int (*ChangeProperty)(XDisplay*, XID, XID, XID, int, int, const unsigned char*, int);
    int (*QueryTree)(XDisplay*, XID, XID*, XID*, XID**, unsigned int*);
    int (*FetchName)(XDisplay*, XID, char**);
    int (*RaiseWindow)(XDisplay*, XID);
    int (*Flush)(XDisplay*);
    int (*Free)(void*);
    int (*Sync)(XDisplay*, int);
    void* (*SetErrorHandler)(void*);
} X;

#define X_ATOM_CARDINAL 6
#define X_PROP_MODE_REPLACE 0

static int ignore_errors(XDisplay* d, void* e) {
    (void)d;
    (void)e;
    return 0;
}

static int load_x11(void) {
    void* lib = dlopen("libX11.so.6", RTLD_NOW | RTLD_LOCAL);
    if (lib == NULL) lib = dlopen("libX11.so", RTLD_NOW | RTLD_LOCAL);
    if (lib == NULL) return 0;
#define SYM(field, name) *(void**)&X.field = dlsym(lib, name); if (X.field == NULL) return 0
    SYM(OpenDisplay, "XOpenDisplay");
    SYM(DefaultRootWindow, "XDefaultRootWindow");
    SYM(InternAtom, "XInternAtom");
    SYM(ChangeProperty, "XChangeProperty");
    SYM(QueryTree, "XQueryTree");
    SYM(FetchName, "XFetchName");
    SYM(RaiseWindow, "XRaiseWindow");
    SYM(Flush, "XFlush");
    SYM(Free, "XFree");
    SYM(Sync, "XSync");
    SYM(SetErrorHandler, "XSetErrorHandler");
#undef SYM
    return 1;
}

/* Depth-first over the window tree, at most `depth` levels below `w`. */
static XID find_named(XDisplay* d, XID w, const char* title, int depth) {
    char* name = NULL;
    if (X.FetchName(d, w, &name) && name != NULL) {
        const int match = strcmp(name, title) == 0;
        X.Free(name);
        if (match) return w;
    }
    if (depth == 0) return 0;
    XID root = 0, parent = 0, *kids = NULL;
    unsigned int n = 0;
    if (!X.QueryTree(d, w, &root, &parent, &kids, &n)) return 0;
    XID found = 0;
    for (unsigned int i = 0; i < n && found == 0; ++i) found = find_named(d, kids[i], title, depth - 1);
    if (kids != NULL) X.Free(kids);
    return found;
}

int main(int argc, char** argv) {
    if (argc < 4) {
        fprintf(stderr, "usage: %s <window title> <app id> <pid to follow>\n", argv[0]);
        return 2;
    }
    const char* title = argv[1];
    const uint32_t appid = (uint32_t)strtoul(argv[2], NULL, 10);
    const pid_t follow = (pid_t)atoi(argv[3]);
    if (!load_x11()) {
        fprintf(stderr, "openmw-ds-claim: no libX11, nothing to do\n");
        return 0;
    }
    XDisplay* d = X.OpenDisplay(NULL);
    if (d == NULL) {
        fprintf(stderr, "openmw-ds-claim: cannot open DISPLAY=%s\n", getenv("DISPLAY") ? getenv("DISPLAY") : "");
        return 1;
    }
    X.SetErrorHandler((void*)ignore_errors);
    const XID steamGame = X.InternAtom(d, "STEAM_GAME", 0);
    const XID baseLayer = X.InternAtom(d, "GAMESCOPECTRL_BASELAYER_APPID", 0);
    const XID root = X.DefaultRootWindow(d);
    XID win = 0;
    int announced = 0;
    while (follow <= 0 || kill(follow, 0) == 0) {
        if (win == 0) win = find_named(d, root, title, 3);
        if (win != 0) {
            X.ChangeProperty(d, win, steamGame, X_ATOM_CARDINAL, 32, X_PROP_MODE_REPLACE,
                (const unsigned char*)&appid, 1);
            if (baseLayer != 0)
                X.ChangeProperty(d, win, baseLayer, X_ATOM_CARDINAL, 32, X_PROP_MODE_REPLACE,
                    (const unsigned char*)&appid, 1);
            X.RaiseWindow(d, win);
            X.Sync(d, 0);
            if (!announced) {
                fprintf(stderr, "openmw-ds-claim: claimed the bottom layer for \"%s\" (app id %u, window 0x%lx)\n",
                    title, appid, (unsigned long)win);
                announced = 1;
            }
            sleep(2);
            /* The window may have been re-created; look it up again next time if it is gone. */
            char* name = NULL;
            if (!(X.FetchName(d, win, &name) && name != NULL)) win = 0;
            if (name != NULL) X.Free(name);
        } else {
            usleep(250000);
        }
    }
    return 0;
}
