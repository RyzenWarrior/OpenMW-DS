package org.openmw.linux

import android.util.Log
import java.util.concurrent.ConcurrentHashMap
import org.openmw.companion.GameStateRepository

/**
 * The game's calls into "Kotlin", as android's EngineActivity companion object routes them
 * (EngineActivity.onCompanionLine and friends), so GameStateRepository sees exactly what it sees
 * on the Thor.
 */
object GameCallbacks {
    private val unknown = ConcurrentHashMap.newKeySet<String>()

    fun dispatch(method: String, a: List<Any?>) {
        when (method) {
            "onCompanionLine" -> {
                val line = a[0] as String
                // Milestones for the updater's health check (Health.kt).
                if (line.startsWith("COMPANION_STATS:")) Health.mark("ingame")
                else if (line.startsWith("COMPANION_SAVE_ID:")) Health.mark("save")
                GameStateRepository.onJniLine(line)
            }
            "onCompanionMapTexture" -> GameStateRepository.onMapTexture(
                a[0] as Int, a[1] as Int, a[2] as Int, a[3] as Int, a[4] as Int,
                a[5] as Float, a[6] as Float, a[7] as Float, a[8] as Float, a[9] as Float,
                a[10] as ByteArray,
            )
            "onCompanionGlobalMapBase" -> GameStateRepository.onGlobalMapBase(
                a[0] as Int, a[1] as Int, a[2] as Int, a[3] as Int, a[4] as Int, a[5] as Int, a[6] as ByteArray,
            )
            "onCompanionGlobalMapOverlay" -> GameStateRepository.onGlobalMapOverlay(
                a[0] as Int, a[1] as Int, a[2] as ByteArray,
            )
            "onCompanionMapFog" -> GameStateRepository.onMapFog(
                a[0] as Int, a[1] as Int, a[2] as Int, a[3] as Int, a[4] as Int, a[5] as ByteArray,
            )
            "onHudVisibilityChanged" -> GameStateRepository.setHudVisible(a[0] as Boolean)
            else -> if (unknown.add(method)) Log.w("GameCallbacks", "game calls $method, which this bottom screen does not know")
        }
    }
}
