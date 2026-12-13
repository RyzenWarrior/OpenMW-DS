// OpenMW-DS for Linux: test linux/src/companion_top.cpp (the game side of the top-screen panels)
// without the game: an off-screen OSG viewer stands in for OpenMW's, the test plays the bottom
// screen by writing into the shared memory, and checks that
//   - the surface is created at the viewport's size and announced,
//   - nothing is drawn while the panels say "nothing to show",
//   - a frame written by the bottom screen is drawn over the scene (premultiplied blending),
//   - a press on a panel is taken from the game and a press on a transparent part is not.
// Run under Xvfb (needs GLX). Exit code 0 = pass.
#include "companion_linux.hpp"

#include <osg/Group>
#include <osgViewer/Viewer>

#include <SDL.h>

#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <string>

#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>

extern "C" void companionLinuxAttachTop(osg::Group* guiRoot, osgViewer::Viewer* viewer);

static int failures = 0;
#define CHECK(c, what)                                                                                                 \
    do                                                                                                                 \
    {                                                                                                                  \
        if (!(c))                                                                                                      \
        {                                                                                                              \
            std::fprintf(stderr, "FAIL: %s\n", what);                                                                  \
            ++failures;                                                                                                \
        }                                                                                                              \
        else                                                                                                           \
            std::printf("ok: %s\n", what);                                                                             \
    } while (0)

static void readPixel(osgViewer::Viewer& v, int x, int y, unsigned char out[4])
{
    osg::GraphicsContext* gc = v.getCamera()->getGraphicsContext();
    gc->makeCurrent();
    glReadPixels(x, y, 1, 1, GL_RGBA, GL_UNSIGNED_BYTE, out);
    gc->releaseContext();
}

int main()
{
    const int W = 320, H = 200;
    SDL_Init(SDL_INIT_EVENTS);

    osg::ref_ptr<osg::GraphicsContext::Traits> traits = new osg::GraphicsContext::Traits;
    traits->readDISPLAY();
    traits->setUndefinedScreenDetailsToDefaultScreen();
    traits->width = W;
    traits->height = H;
    traits->pbuffer = true;
    traits->doubleBuffer = false;
    traits->alpha = 8;
    osg::ref_ptr<osg::GraphicsContext> gc = osg::GraphicsContext::createGraphicsContext(traits);
    if (!gc)
    {
        std::fprintf(stderr, "no GL context (is DISPLAY set to an X server with GLX?)\n");
        return 2;
    }
    osgViewer::Viewer viewer;
    viewer.setThreadingModel(osgViewer::Viewer::SingleThreaded);
    viewer.getCamera()->setGraphicsContext(gc);
    viewer.getCamera()->setViewport(0, 0, W, H);
    viewer.getCamera()->setClearColor(osg::Vec4(0.f, 0.f, 1.f, 1.f)); // the "game": blue
    viewer.getCamera()->setDrawBuffer(GL_FRONT);
    viewer.getCamera()->setReadBuffer(GL_FRONT);
    osg::ref_ptr<osg::Group> root = new osg::Group;
    osg::ref_ptr<osg::Group> guiRoot = new osg::Group;
    root->addChild(guiRoot);
    viewer.setSceneData(root);
    companionLinuxAttachTop(guiRoot, &viewer);
    viewer.realize();
    viewer.frame();

    const char* rt = std::getenv("XDG_RUNTIME_DIR");
    const std::string path = std::string(rt && *rt ? rt : "/dev/shm") + "/openmw-ds-top-" + std::to_string(getpid()) + "-1";
    const int fd = open(path.c_str(), O_RDWR);
    CHECK(fd >= 0, "the surface was created");
    if (fd < 0)
        return 1;
    const size_t size = 64 + static_cast<size_t>(W) * H * 4;
    auto* m = static_cast<uint8_t*>(mmap(nullptr, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0));
    close(fd);
    uint32_t w, h;
    std::memcpy(&w, m + 12, 4);
    std::memcpy(&h, m + 16, 4);
    CHECK(std::memcmp(m, "OMWDSTOP", 8) == 0 && w == W && h == H, "the surface has the viewport's size");

    unsigned char px[4];
    viewer.frame();
    readPixel(viewer, W / 4, H / 2, px);
    CHECK(px[2] > 200 && px[0] < 30, "nothing is drawn while the panels are hidden");

    // The bottom screen draws: left half transparent, right half opaque red (BGRA, premultiplied).
    uint8_t* pixels = m + 64;
    for (int y = 0; y < H; ++y)
        for (int x = 0; x < W; ++x)
        {
            uint8_t* p = pixels + (static_cast<size_t>(y) * W + x) * 4;
            if (x < W / 2)
                p[0] = p[1] = p[2] = p[3] = 0;
            else
            {
                p[0] = 0;   // B
                p[1] = 0;   // G
                p[2] = 255; // R
                p[3] = 255; // A
            }
        }
    uint32_t seq = 1, flags = 3;
    __atomic_store_n(reinterpret_cast<uint32_t*>(m + 24), seq, __ATOMIC_RELEASE);
    __atomic_store_n(reinterpret_cast<uint32_t*>(m + 28), flags, __ATOMIC_RELEASE);
    viewer.frame();
    viewer.frame();
    readPixel(viewer, W * 3 / 4, H / 2, px);
    CHECK(px[0] > 200 && px[2] < 30, "a panel is drawn over the game");
    readPixel(viewer, W / 4, H / 2, px);
    CHECK(px[2] > 200 && px[0] < 30, "the game shows through transparent parts");

    // A press on the panel is the panel's; one on a transparent part is the game's.
    SDL_FlushEvents(SDL_FIRSTEVENT, SDL_LASTEVENT);
    SDL_Event e{};
    e.type = SDL_MOUSEBUTTONDOWN;
    e.button.button = SDL_BUTTON_LEFT;
    e.button.x = W * 3 / 4;
    e.button.y = H / 2;
    SDL_PushEvent(&e);
    e.type = SDL_MOUSEBUTTONUP;
    SDL_PushEvent(&e);
    SDL_PumpEvents();
    CHECK(SDL_PeepEvents(nullptr, 0, SDL_PEEKEVENT, SDL_MOUSEBUTTONDOWN, SDL_MOUSEBUTTONUP) == 0,
        "a press on a panel does not reach the game");
    e.type = SDL_MOUSEBUTTONDOWN;
    e.button.x = W / 4;
    SDL_PushEvent(&e);
    SDL_PumpEvents();
    CHECK(SDL_PeepEvents(nullptr, 0, SDL_PEEKEVENT, SDL_MOUSEBUTTONDOWN, SDL_MOUSEBUTTONUP) == 1,
        "a press beside the panels reaches the game");

    // Hidden again: drawn no more.
    __atomic_store_n(reinterpret_cast<uint32_t*>(m + 28), 0u, __ATOMIC_RELEASE);
    viewer.frame();
    readPixel(viewer, W * 3 / 4, H / 2, px);
    CHECK(px[2] > 200 && px[0] < 30, "hidden panels are not drawn");

    std::printf(failures ? "top_render_test: FAILED\n" : "top_render_test: OK\n");
    std::fflush(stdout);
    std::_Exit(failures ? 1 : 0);
}
