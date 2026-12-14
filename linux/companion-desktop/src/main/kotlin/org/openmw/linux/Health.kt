package org.openmw.linux

import java.io.File
import org.json.JSONObject

/**
 * What the updater (linux/updater/openmw-ds-launch) reads after a session to decide whether a new
 * version works: did the bottom screen reach the game, get its replay, and receive in-game data.
 * Written to $OPENMW_DS_HEALTH_FILE, else $XDG_RUNTIME_DIR/openmw-ds-health.json, else
 * /tmp/openmw-ds-health-<uid>.json (a fixed place, because armada-run-bottom may not pass our
 * environment through). Each milestone is the time it was first reached, in ms since the epoch.
 */
object Health {
    private val file: File by lazy {
        System.getenv("OPENMW_DS_HEALTH_FILE")?.takeIf { it.isNotBlank() }?.let(::File)
            ?: System.getenv("XDG_RUNTIME_DIR")?.takeIf { it.isNotBlank() }?.let { File(it, "openmw-ds-health.json") }
            ?: File("/tmp/openmw-ds-health-${uid()}.json")
    }
    private val reached = LinkedHashMap<String, Long>()

    private fun uid(): Int = runCatching {
        java.nio.file.Files.getAttribute(File(System.getProperty("user.home")).toPath(), "unix:uid") as Int
    }.getOrDefault(0)

    /** "started", "linked" (hello), "live" (replay done), "ingame" (first stats line), "save" (a save loaded). */
    fun mark(milestone: String) {
        synchronized(reached) {
            if (reached.containsKey(milestone)) return
            reached[milestone] = System.currentTimeMillis()
            val o = JSONObject()
            o.put("pid", ProcessHandle.current().pid())
            o.put("version", org.openmw.BuildConfig.RELEASE_VERSION)
            o.put("protocol", GameLink.PROTOCOL)
            for ((k, v) in reached) o.put(k, v)
            runCatching {
                val tmp = File(file.path + ".part")
                tmp.writeText(o.toString())
                tmp.renameTo(file)
            }
        }
    }
}
