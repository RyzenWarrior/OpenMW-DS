// OpenMW-DS for Linux: the parts of the bottom-screen link that need SDL. Built into the game
// only.
//
// Keys from the bottom screen:
// On Android the companion presses keys with SDLActivity.onNativeKeyDown/Up(androidKeyCode),
// which SDL turns into ordinary key events, so the game applies the player's own bindings
// (console, quick keys, F-keys). The Linux bottom screen sends the same Android key codes as 'K'
// frames; this turns them into the same SDL events.
//
// Rumble: on Android, EngineActivity's HapticWatcher drains the companion's haptic events every
// frame (companion-haptics.patch queues them: swing, hit landed, punch landed, hurt, fall) and
// vibrates the phone. Here the same queue drives the controller's motors, with the same strengths.

#include "companion_linux.hpp"

#include <components/debug/debuglog.hpp>

#include <atomic>
#include <chrono>
#include <cstdlib>
#include <string>
#include <thread>

#include <SDL.h>
#include <SDL_events.h>
#include <SDL_gamecontroller.h>
#include <SDL_keyboard.h>
#include <SDL_timer.h>
#include <SDL_video.h>

namespace
{
    // Android KeyEvent.KEYCODE_* -> SDL scancode. Only keys a keyboard has; anything else is
    // ignored (with a log line), as SDL on Android ignores codes it does not map.
    SDL_Scancode toScancode(int32_t code)
    {
        if (code >= 29 && code <= 54) // KEYCODE_A..KEYCODE_Z
            return static_cast<SDL_Scancode>(SDL_SCANCODE_A + (code - 29));
        if (code == 7) // KEYCODE_0
            return SDL_SCANCODE_0;
        if (code >= 8 && code <= 16) // KEYCODE_1..KEYCODE_9
            return static_cast<SDL_Scancode>(SDL_SCANCODE_1 + (code - 8));
        if (code >= 131 && code <= 142) // KEYCODE_F1..KEYCODE_F12
            return static_cast<SDL_Scancode>(SDL_SCANCODE_F1 + (code - 131));
        switch (code)
        {
            case 19: return SDL_SCANCODE_UP;
            case 20: return SDL_SCANCODE_DOWN;
            case 21: return SDL_SCANCODE_LEFT;
            case 22: return SDL_SCANCODE_RIGHT;
            case 55: return SDL_SCANCODE_COMMA;
            case 56: return SDL_SCANCODE_PERIOD;
            case 57: return SDL_SCANCODE_LALT;
            case 58: return SDL_SCANCODE_RALT;
            case 59: return SDL_SCANCODE_LSHIFT;
            case 60: return SDL_SCANCODE_RSHIFT;
            case 61: return SDL_SCANCODE_TAB;
            case 62: return SDL_SCANCODE_SPACE;
            case 66: return SDL_SCANCODE_RETURN;
            case 67: return SDL_SCANCODE_BACKSPACE;
            case 68: return SDL_SCANCODE_GRAVE;
            case 69: return SDL_SCANCODE_MINUS;
            case 70: return SDL_SCANCODE_EQUALS;
            case 71: return SDL_SCANCODE_LEFTBRACKET;
            case 72: return SDL_SCANCODE_RIGHTBRACKET;
            case 73: return SDL_SCANCODE_BACKSLASH;
            case 74: return SDL_SCANCODE_SEMICOLON;
            case 75: return SDL_SCANCODE_APOSTROPHE;
            case 76: return SDL_SCANCODE_SLASH;
            case 92: return SDL_SCANCODE_PAGEUP;
            case 93: return SDL_SCANCODE_PAGEDOWN;
            case 111: return SDL_SCANCODE_ESCAPE;
            case 112: return SDL_SCANCODE_DELETE;
            case 113: return SDL_SCANCODE_LCTRL;
            case 114: return SDL_SCANCODE_RCTRL;
            case 122: return SDL_SCANCODE_HOME;
            case 123: return SDL_SCANCODE_END;
            case 124: return SDL_SCANCODE_INSERT;
            default: return SDL_SCANCODE_UNKNOWN;
        }
    }

    void injectKey(bool down, int32_t androidCode)
    {
        const SDL_Scancode sc = toScancode(androidCode);
        if (sc == SDL_SCANCODE_UNKNOWN)
        {
            Log(Debug::Warning) << "OpenMW-DS: bottom screen key " << androidCode << " has no SDL equivalent";
            return;
        }
        SDL_Event e{};
        e.type = down ? SDL_KEYDOWN : SDL_KEYUP;
        e.key.timestamp = SDL_GetTicks();
        SDL_Window* focus = SDL_GetKeyboardFocus();
        e.key.windowID = focus ? SDL_GetWindowID(focus) : 0;
        e.key.state = down ? SDL_PRESSED : SDL_RELEASED;
        e.key.repeat = 0;
        e.key.keysym.scancode = sc;
        e.key.keysym.sym = SDL_GetKeyFromScancode(sc);
        e.key.keysym.mod = KMOD_NONE;
        // SDL_PushEvent is safe from any thread; the engine's input loop picks it up next frame.
        if (SDL_PushEvent(&e) < 0)
            Log(Debug::Warning) << "OpenMW-DS: could not queue bottom screen key: " << SDL_GetError();
    }

    struct HapticEffect
    {
        int amplitude; // 0..255, as Android's VibrationEffect
        int ms;
    };

    // EngineActivity.HAPTIC_EFFECTS, keyed by companionHapticEvent's code.
    HapticEffect hapticEffect(int code)
    {
        switch (code)
        {
            case 1: return { 50, 30 };   // swing
            case 2: return { 180, 60 };  // weapon hit landed
            case 3: return { 200, 60 };  // punch landed
            case 4: return { 255, 80 };  // player hurt
            case 5: return { 180, 120 }; // fall damage
            default: return { 0, 0 };
        }
    }

    void rumbleAll(const HapticEffect& e)
    {
        if (!SDL_WasInit(SDL_INIT_GAMECONTROLLER))
            return;
        const Uint16 strength = static_cast<Uint16>(e.amplitude * 257);
        const int n = SDL_NumJoysticks();
        for (int i = 0; i < n; ++i)
        {
            if (!SDL_IsGameController(i))
                continue;
            SDL_GameController* c = SDL_GameControllerFromInstanceID(SDL_JoystickGetDeviceInstanceID(i));
            if (c != nullptr)
                SDL_GameControllerRumble(c, strength, strength, static_cast<Uint32>(e.ms));
        }
    }

    void hapticsLoop()
    {
        for (;;)
        {
            std::this_thread::sleep_for(std::chrono::milliseconds(16));
            OpenMWDS::NativeResult r;
            if (!OpenMWDS::callNative("drainCompanionHaptics", {}, r) || r.ints.empty())
                continue;
            // Several in one frame (a swing that lands) would cut each other off: play the strongest.
            HapticEffect best{ 0, 0 };
            for (int code : r.ints)
            {
                const HapticEffect e = hapticEffect(code);
                if (e.amplitude > best.amplitude)
                    best = e;
            }
            if (best.amplitude > 0)
                rumbleAll(best);
        }
    }

    // Installed when the game starts, before main() runs; the link only calls it once a bottom
    // screen is connected.
    const bool installed = [] {
        OpenMWDS::setKeyHandler(&injectKey);
        return true;
    }();
}

// Called once by companionLinuxStart().
extern "C" void companionLinuxStartSdl()
{
    const char* off = std::getenv("OPENMW_DS_RUMBLE");
    if (off != nullptr && std::string(off) == "0")
    {
        Log(Debug::Info) << "OpenMW-DS: rumble off (OPENMW_DS_RUMBLE=0)";
        return;
    }
    std::thread(hapticsLoop).detach();
}
