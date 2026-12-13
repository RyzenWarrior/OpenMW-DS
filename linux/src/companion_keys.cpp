// OpenMW-DS for Linux: key presses from the bottom screen.
//
// On Android the companion presses keys with SDLActivity.onNativeKeyDown/Up(androidKeyCode),
// which SDL turns into ordinary key events, so the game applies the player's own bindings
// (console, quick keys, F-keys). The Linux bottom screen sends the same Android key codes as 'K'
// frames; this turns them into the same SDL events. Built into the game only (needs SDL).

#include "companion_linux.hpp"

#include <components/debug/debuglog.hpp>

#include <SDL_events.h>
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

    // Installed when the game starts, before main() runs; the link only calls it once a bottom
    // screen is connected.
    const bool installed = [] {
        OpenMWDS::setKeyHandler(&injectKey);
        return true;
    }();
}
