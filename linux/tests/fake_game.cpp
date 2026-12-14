// Drives the real companion_linux.cpp the way the engine would.
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstdlib>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include "companion_linux.hpp"
#include <fcntl.h>
#include <sys/mman.h>
#include <unistd.h>
void emitLine(const char*);
void emitTexture(int, int, int, int);
void emitHud(bool);
extern std::atomic<bool> g_dsMap;
extern std::mutex g_cmdMutex;
extern std::vector<std::string> g_cmds;

// Stands in for linux/src/companion_sdl.cpp (which needs SDL).
static void onKey(bool down, int32_t code)
{
    std::fprintf(stderr, "key down=%d code=%d\n", down ? 1 : 0, static_cast<int>(code));
}

// A top-screen surface like linux/src/companion_top.cpp makes (FAKE_TOP=WxH), and an optional
// tap on it (FAKE_TOP_TAP=x,y,seconds), so the bottom-screen app's top-screen renderer can be tested.
static uint8_t* g_top = nullptr;
static int g_topW = 0, g_topH = 0;

static void putU32(std::vector<uint8_t>& p, uint32_t v)
{
    for (int i = 0; i < 4; ++i)
        p.push_back(static_cast<uint8_t>(v >> (8 * i)));
}

static void putF32(std::vector<uint8_t>& p, float f)
{
    uint32_t v;
    std::memcpy(&v, &f, 4);
    putU32(p, v);
}

static void makeTop(const char* spec, const char* dir)
{
    if (std::sscanf(spec, "%dx%d", &g_topW, &g_topH) != 2)
        return;
    const std::string path = std::string(dir) + "/fake-top";
    const size_t size = 64 + static_cast<size_t>(g_topW) * g_topH * 4;
    const int fd = open(path.c_str(), O_RDWR | O_CREAT | O_TRUNC, 0600);
    if (fd < 0 || ftruncate(fd, static_cast<off_t>(size)) != 0)
        return;
    g_top = static_cast<uint8_t*>(mmap(nullptr, size, PROT_READ | PROT_WRITE, MAP_SHARED, fd, 0));
    close(fd);
    std::memcpy(g_top, "OMWDSTOP", 8);
    std::vector<uint8_t> p;
    putU32(p, static_cast<uint32_t>(path.size()));
    p.insert(p.end(), path.begin(), path.end());
    putU32(p, static_cast<uint32_t>(g_topW));
    putU32(p, static_cast<uint32_t>(g_topH));
    putU32(p, 64);
    OpenMWDS::sendFrame('W', p, true);
}

static void topReport()
{
    if (g_top == nullptr)
        return;
    uint32_t seq, flags;
    std::memcpy(&seq, g_top + 24, 4);
    std::memcpy(&flags, g_top + 28, 4);
    size_t opaque = 0;
    for (size_t i = 0; i < static_cast<size_t>(g_topW) * g_topH; ++i)
        if (g_top[64 + i * 4 + 3] > 8)
            ++opaque;
    std::printf("TOP seq=%u flags=%u opaque=%zu\n", seq, flags, opaque);
    std::fflush(stdout);
}

int main(int argc, char** argv)
{
    const int seconds = argc > 1 ? std::atoi(argv[1]) : 6;
    OpenMWDS::setKeyHandler(&onKey);
    if (const char* top = std::getenv("FAKE_TOP"))
        makeTop(top, std::getenv("FAKE_DIR") ? std::getenv("FAKE_DIR") : "/tmp");
    float tapX = -1, tapY = -1;
    int tapAt = -1;
    if (const char* tap = std::getenv("FAKE_TOP_TAP"))
        std::sscanf(tap, "%f,%f,%d", &tapX, &tapY, &tapAt);
    const auto t0 = std::chrono::steady_clock::now();
    companionLinuxStart();
    // Before anyone connects: these must be replayed to the bottom screen when it does.
    emitLine("COMPANION_SAVE_ID:early-save");
    emitTexture(0, 0, 64, 64);
    emitTexture(0, 0, 64, 64); // same segment again: only the latest is kept
    emitTexture(1, 0, 64, 64);
    emitHud(true);
    const auto end = std::chrono::steady_clock::now() + std::chrono::seconds(seconds);
    int n = 0;
    // A render thread sending images while the engine thread sends lines.
    std::thread render([&] {
        int k = 0;
        while (std::chrono::steady_clock::now() < end) { emitTexture(k % 5, 1, 128, 128); ++k; std::this_thread::sleep_for(std::chrono::milliseconds(20)); }
    });
    while (std::chrono::steady_clock::now() < end)
    {
        char buf[512];
        // Same shape as companion.lua's COMPANION_STATS, so the bottom screen leaves its splash.
        std::snprintf(buf, sizeof buf,
            "COMPANION_STATS:{\"health\":{\"current\":%d,\"max\":100},\"magicka\":{\"current\":40,\"max\":80},"
            "\"fatigue\":{\"current\":150,\"max\":200},\"cell\":\"Seyda Neen\",\"cellExt\":true,\"cellGX\":-2,"
            "\"cellGY\":-9,\"pos\":{\"x\":-11000,\"y\":-71000,\"z\":100},\"rotZ\":0.5,\"gold\":42}",
            n++ % 100);
        emitLine(buf);
        if (tapAt >= 0 && std::chrono::steady_clock::now() - t0 > std::chrono::seconds(tapAt))
        {
            topReport(); // before the tap
            for (uint8_t action : { 0, 2 })
            {
                std::vector<uint8_t> p{ action };
                putF32(p, tapX);
                putF32(p, tapY);
                OpenMWDS::sendFrame('t', p, false);
            }
            tapAt = -1;
        }
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    render.join();
    topReport();
    std::lock_guard<std::mutex> l(g_cmdMutex);
    std::printf("RESULT lines_sent=%d dsMap=%d commands=%zu", n, g_dsMap.load() ? 1 : 0, g_cmds.size());
    for (auto& c : g_cmds) std::printf(" [%s]", c.c_str());
    std::printf("\n");
    return 0;
}
