/*
 * openmw-ds-touch: real multi-touch for the bottom-screen app.
 *
 *   openmw-ds-touch <window title>
 *
 * Java's window toolkit only sees a touchscreen as a mouse (one finger, no pinch). This asks the
 * X server (XInput 2.2) for the touch events of the window with the given title and prints them,
 * one per line, for the app to feed to Compose as touch pointers:
 *
 *   ready                      touch events are coming from here on
 *   notouch                    no touchscreen on this display; the app keeps using the mouse path
 *   b <id> <x> <y>             finger down   (window pixels)
 *   u <id> <x> <y>             finger moved
 *   e <id> <x> <y>             finger up
 *
 * Ends when its standard input closes (the app has gone) or the window disappears.
 */
#define _DEFAULT_SOURCE
#include <X11/Xlib.h>
#include <X11/extensions/XInput2.h>
#include <poll.h>
#include <stdio.h>
#include <stdlib.h>
#include <string.h>
#include <unistd.h>

static int g_error;
static int on_error(Display* d, XErrorEvent* e) {
    (void)d;
    g_error = e->error_code;
    return 0;
}

static Window find_named(Display* d, Window w, const char* title, int depth) {
    char* name = NULL;
    if (XFetchName(d, w, &name) && name != NULL) {
        int match = strcmp(name, title) == 0;
        XFree(name);
        if (match) return w;
    }
    if (depth == 0) return 0;
    Window root, parent, *kids = NULL;
    unsigned int n = 0;
    if (!XQueryTree(d, w, &root, &parent, &kids, &n)) return 0;
    Window found = 0;
    for (unsigned int i = 0; i < n && !found; ++i) found = find_named(d, kids[i], title, depth - 1);
    if (kids) XFree(kids);
    return found;
}

static int has_touchscreen(Display* d) {
    int n = 0;
    XIDeviceInfo* devs = XIQueryDevice(d, XIAllDevices, &n);
    int found = 0;
    for (int i = 0; i < n && !found; ++i)
        for (int c = 0; c < devs[i].num_classes; ++c)
            if (devs[i].classes[c]->type == XITouchClass &&
                ((XITouchClassInfo*)devs[i].classes[c])->mode == XIDirectTouch)
                found = 1;
    XIFreeDeviceInfo(devs);
    return found;
}

int main(int argc, char** argv) {
    if (argc < 2) {
        fprintf(stderr, "usage: %s <window title>\n", argv[0]);
        return 2;
    }
    setvbuf(stdout, NULL, _IOLBF, 0);
    Display* d = XOpenDisplay(NULL);
    if (d == NULL) {
        puts("notouch");
        return 0;
    }
    int opcode, ev, err, major = 2, minor = 2;
    if (!XQueryExtension(d, "XInputExtension", &opcode, &ev, &err) || XIQueryVersion(d, &major, &minor) != Success ||
        (major * 10 + minor) < 22 || !has_touchscreen(d)) {
        puts("notouch");
        return 0;
    }
    XSetErrorHandler(on_error);

    Window win = 0;
    for (int i = 0; i < 200 && !win; ++i) { /* up to 20 s for the window to appear */
        win = find_named(d, DefaultRootWindow(d), argv[1], 3);
        if (!win) usleep(100000);
    }
    if (!win) {
        fprintf(stderr, "openmw-ds-touch: no window called \"%s\"\n", argv[1]);
        puts("notouch");
        return 0;
    }

    unsigned char bits[XIMaskLen(XI_LASTEVENT)] = { 0 };
    XISetMask(bits, XI_TouchBegin);
    XISetMask(bits, XI_TouchUpdate);
    XISetMask(bits, XI_TouchEnd);
    XIEventMask mask = { XIAllMasterDevices, sizeof bits, bits };
    g_error = 0;
    XISelectEvents(d, win, &mask, 1);
    XSync(d, False);
    if (g_error) {
        fprintf(stderr, "openmw-ds-touch: cannot take the window's touch events (X error %d)\n", g_error);
        puts("notouch");
        return 0;
    }
    puts("ready");

    struct pollfd fds[2] = { { ConnectionNumber(d), POLLIN, 0 }, { 0, POLLIN, 0 } };
    for (;;) {
        while (XPending(d)) {
            XEvent e;
            XNextEvent(d, &e);
            if (e.type == DestroyNotify) return 0;
            if (e.xcookie.type != GenericEvent || e.xcookie.extension != opcode) continue;
            if (!XGetEventData(d, &e.xcookie)) continue;
            XIDeviceEvent* t = (XIDeviceEvent*)e.xcookie.data;
            const char* kind = e.xcookie.evtype == XI_TouchBegin ? "b"
                             : e.xcookie.evtype == XI_TouchUpdate ? "u"
                             : e.xcookie.evtype == XI_TouchEnd ? "e" : NULL;
            if (kind) printf("%s %d %.1f %.1f\n", kind, t->detail, t->event_x, t->event_y);
            XFreeEventData(d, &e.xcookie);
        }
        if (poll(fds, 2, -1) < 0) continue;
        if (fds[1].revents & (POLLIN | POLLHUP | POLLERR)) {
            char buf[64];
            if (read(0, buf, sizeof buf) <= 0) return 0; /* the app has gone */
        }
    }
}
