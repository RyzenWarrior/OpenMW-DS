// Drives the real companion_linux.cpp the way the engine would.
#include <atomic>
#include <chrono>
#include <cstdio>
#include <cstring>
#include <mutex>
#include <string>
#include <thread>
#include <vector>
#include "companion_linux.hpp"
void emitLine(const char*);
void emitTexture(int, int, int, int);
void emitHud(bool);
extern std::atomic<bool> g_dsMap;
extern std::mutex g_cmdMutex;
extern std::vector<std::string> g_cmds;

// Stands in for linux/src/companion_keys.cpp (which needs SDL).
static void onKey(bool down, int32_t code)
{
    std::fprintf(stderr, "key down=%d code=%d\n", down ? 1 : 0, static_cast<int>(code));
}

int main(int argc, char** argv)
{
    const int seconds = argc > 1 ? std::atoi(argv[1]) : 6;
    OpenMWDS::setKeyHandler(&onKey);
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
        std::this_thread::sleep_for(std::chrono::milliseconds(5));
    }
    render.join();
    std::lock_guard<std::mutex> l(g_cmdMutex);
    std::printf("RESULT lines_sent=%d dsMap=%d commands=%zu", n, g_dsMap.load() ? 1 : 0, g_cmds.size());
    for (auto& c : g_cmds) std::printf(" [%s]", c.c_str());
    std::printf("\n");
    return 0;
}
