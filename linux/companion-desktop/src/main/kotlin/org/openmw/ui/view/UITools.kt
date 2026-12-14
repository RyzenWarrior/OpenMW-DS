package org.openmw.ui.view

import java.io.File
import org.openmw.Constants

// The two settings.cfg readers the companion uses, same parsing as app/.../ui/view/UITools.kt
// (that file is mostly Android launcher UI, so it is not compiled here).

/** Current `[GUI] scaling factor` in settings.cfg, or null if absent/unparseable. */
fun readGuiScalingFromConfig(): Float? {
    val file = File(Constants.SETTINGS_FILE)
    if (!file.exists()) return null
    var value: Float? = null
    runCatching {
        var inGui = false
        file.forEachLine { line ->
            val t = line.trim()
            when {
                t.startsWith("[") && t.endsWith("]") -> inGui = t.equals("[GUI]", ignoreCase = true)
                inGui && !t.startsWith("#") &&
                    t.substringBefore('=', "").trim().equals("scaling factor", ignoreCase = true) ->
                    value = t.substringAfter('=', "").trim().toFloatOrNull()
            }
        }
    }.onFailure { return null }
    return value?.takeIf { it > 0f }
}

/** `[Video] resolution x/y` from settings.cfg, landscape order, or null. */
fun readGameResolutionFromConfig(): Pair<Int, Int>? {
    val file = File(Constants.SETTINGS_FILE)
    if (!file.exists()) return null
    var x = 0
    var y = 0
    runCatching {
        file.forEachLine { line ->
            val trimmed = line.trimStart()
            when {
                trimmed.startsWith("resolution x") ->
                    x = trimmed.substringAfter('=', "").trim().toIntOrNull() ?: x
                trimmed.startsWith("resolution y") ->
                    y = trimmed.substringAfter('=', "").trim().toIntOrNull() ?: y
            }
        }
    }.onFailure { return null }
    if (x <= 0 || y <= 0) return null
    return Pair(maxOf(x, y), minOf(x, y))
}
