package org.openmw.linux

import java.io.File

/**
 * Where things live on Linux. OpenMW's own folders follow its Linux defaults (XDG); the bottom
 * screen keeps its own state beside them under openmw-ds, so the two never mix.
 */
object Paths {
    private val home = System.getProperty("user.home") ?: "/tmp"

    private fun xdg(env: String, fallback: String): File =
        File(System.getenv(env)?.takeIf { it.isNotBlank() } ?: "$home/$fallback")

    /** OpenMW's config folder: openmw.cfg, settings.cfg. */
    val openmwConfig: File = System.getenv("OPENMW_CONFIG_DIR")?.let(::File)
        ?: File(xdg("XDG_CONFIG_HOME", ".config"), "openmw")

    /** OpenMW's data folder: saves, screenshots, logs. */
    val openmwData: File = File(xdg("XDG_DATA_HOME", ".local/share"), "openmw")

    /** The bottom screen's own files (journal notes, icon cache). */
    val dsData: File = File(xdg("XDG_DATA_HOME", ".local/share"), "openmw-ds")

    val prefsDir: File = File(File(xdg("XDG_CONFIG_HOME", ".config"), "openmw-ds"), "prefs")

    val cacheDir: File = File(xdg("XDG_CACHE_HOME", ".cache"), "openmw-ds")

    /**
     * OpenMW's resources folder (fonts, shaders). The launcher passes it in; otherwise the usual
     * install locations, relative to this app first (the bundle puts both side by side).
     */
    val openmwResources: File by lazy {
        val candidates = listOfNotNull(
            System.getenv("OPENMW_RESOURCES")?.let(::File),
            System.getProperty("compose.application.resources.dir")?.let { File(it, "../../share/games/openmw/resources") },
            File("/usr/share/games/openmw/resources"),
            File("/usr/share/openmw/resources"),
            File("/usr/local/share/games/openmw/resources"),
        )
        candidates.firstOrNull { File(it, "vfs").isDirectory } ?: candidates.last()
    }
}
