// OpenMW-DS for Linux: the engine side of the bottom-screen connection.
// See linux/PROTOCOL.md for the wire format and linux/README.md for the overall design.
#pragma once

#include <jni.h>

#include <cstdint>
#include <string>
#include <vector>

namespace OpenMWDS
{
    // Bump when the wire format changes incompatibly; the bottom-screen program refuses a
    // version it does not know (instead of showing broken menus).
    constexpr uint32_t kProtocolVersion = 1;

    struct NativeArg
    {
        char type = 'V'; // 'Z' boolean, 'I' int, 'F' float, 'S' string
        int32_t i = 0;
        float f = 0.f;
        std::string s;
    };

    struct NativeResult
    {
        std::string type = "V"; // "V", "Z", "I", "S", "[I", "[F"
        int32_t i = 0;
        std::string s;
        std::vector<int32_t> ints;
        std::vector<float> floats;
    };

    struct NativeInfo
    {
        const char* name;      // e.g. "setCompanionHudHms"
        const char* signature; // e.g. "(Z)V"
    };

    // A key press from the bottom screen ('K' frame): the Android key code the companion passed to
    // SDLActivity.onNativeKeyDown/Up. Called on the connection's I/O thread.
    using KeyHandler = void (*)(bool down, int32_t androidKeyCode);
    void setKeyHandler(KeyHandler handler);

    // Sends a frame of its own type to the bottom screen (see PROTOCOL.md). sticky: the newest
    // frame of this type is also replayed to bottom screens that connect later.
    void sendFrame(uint8_t type, const std::vector<uint8_t>& payload, bool sticky);

    // Calls one of androidmain.cpp's Java_org_openmw_EngineActivity_* functions by name, the way
    // the bottom screen's 'N' frames do. For game-side helpers (rumble).
    bool callNative(const std::string& name, const std::vector<NativeArg>& args, NativeResult& result);

    // Generated from androidmain.cpp by linux/tools/gen_jni_table.py.
    const std::vector<NativeInfo>& nativeTable();
    bool invokeNative(JNIEnv* env, const std::string& name, const std::vector<NativeArg>& args, NativeResult& result);
}

// Called once from main.cpp, just before the engine starts.
extern "C" void companionLinuxStart();
