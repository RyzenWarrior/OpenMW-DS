package org.libsdl.app

import org.openmw.linux.GameLink

/**
 * The two SDLActivity entry points the companion uses to press keys in the game (console, F-keys,
 * quick keys). On Android they feed SDL in the same process; here they go to the game as 'K'
 * frames, and the game turns the Android key code into an SDL key event.
 */
object SDLActivity {
    @JvmStatic fun onNativeKeyDown(keycode: Int) = GameLink.key(keycode, true)
    @JvmStatic fun onNativeKeyUp(keycode: Int) = GameLink.key(keycode, false)
}
