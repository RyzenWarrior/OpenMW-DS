package org.openmw.utils

import android.content.Context

/**
 * On Linux the bottom screen is its own window and app, so it is always the plain two-screen
 * arrangement: not single screen, not Custom, never hosted by an Android Activity.
 */
object DisplayRoles {
    fun singleScreen(context: Context): Boolean = false
    fun isCustom(context: Context): Boolean = false
    fun companionUsesActivity(context: Context): Boolean = false
}

/** Referenced by the companion only in comments; present so its import resolves. */
object GameFilesPreferences
