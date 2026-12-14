package org.openmw

import org.openmw.linux.GameLink

/**
 * Desktop stand-in for EngineActivity's companion object. On Android these are JNI `external`
 * functions in the same process; here each one is the same native in androidmain.cpp, reached
 * over the game connection. When the game is not connected they do nothing and return null, which
 * the companion already handles (it is how it treats a native that is not there).
 */
class EngineActivity private constructor() {
    companion object {
        // ---- the game's calls into Kotlin (routed by org.openmw.linux.GameCallbacks) ----------

        // ---- calls the companion makes -------------------------------------------------------
        @JvmStatic fun sendCompanionCommand(cmd: String) { GameLink.call("sendCompanionCommand", cmd) }
        @JvmStatic fun setCompanionCursorEnabled(enabled: Boolean) { GameLink.call("setCompanionCursorEnabled", enabled) }
        @JvmStatic fun setCompanionTouchClick(enabled: Boolean) { GameLink.call("setCompanionTouchClick", enabled) }
        @JvmStatic fun setCompanionNavActive(active: Boolean) { GameLink.call("setCompanionNavActive", active) }
        @JvmStatic fun setCompanionQtySelectorOpen(open: Boolean) { GameLink.call("setCompanionQtySelectorOpen", open) }
        @JvmStatic fun companionResetAxes() { GameLink.call("companionResetAxes") }
        @JvmStatic fun setMinimumInteriorBrightness(value: Float) { GameLink.call("setMinimumInteriorBrightness", value) }

        @JvmStatic fun getCompanionFrameTimes(): FloatArray? =
            GameLink.call("getCompanionFrameTimes", wait = true)?.floats?.takeIf { it.isNotEmpty() }

        @JvmStatic fun getCompanionQuickKeys(): String? =
            GameLink.call("getCompanionQuickKeys", wait = true)?.str?.takeIf { it.isNotEmpty() }

        @JvmStatic fun drainCompanionHaptics(): IntArray? =
            GameLink.call("drainCompanionHaptics", wait = true)?.ints?.takeIf { it.isNotEmpty() }

        @JvmStatic fun setCompanionHudHms(on: Boolean) { GameLink.call("setCompanionHudHms", on) }
        @JvmStatic fun setCompanionHudEquipped(on: Boolean) { GameLink.call("setCompanionHudEquipped", on) }
        @JvmStatic fun setCompanionHudMinimap(on: Boolean) { GameLink.call("setCompanionHudMinimap", on) }
        @JvmStatic fun setCompanionHudEffects(on: Boolean) { GameLink.call("setCompanionHudEffects", on) }
        @JvmStatic fun setCompanionHudSneak(on: Boolean) { GameLink.call("setCompanionHudSneak", on) }
        @JvmStatic fun setCompanionHudCrosshair(on: Boolean) { GameLink.call("setCompanionHudCrosshair", on) }
        @JvmStatic fun setCompanionHudEnemy(on: Boolean) { GameLink.call("setCompanionHudEnemy", on) }
        @JvmStatic fun setCompanionHudControllerTooltips(on: Boolean) { GameLink.call("setCompanionHudControllerTooltips", on) }
        @JvmStatic fun setCompanionTouchControls(on: Boolean) { GameLink.call("setCompanionTouchControls", on) }

        @JvmStatic fun setCompanionDsConversation(on: Boolean) { GameLink.call("setCompanionDsConversation", on) }
        @JvmStatic fun setCompanionDsLooting(on: Boolean) { GameLink.call("setCompanionDsLooting", on) }
        @JvmStatic fun setCompanionDsBarter(on: Boolean) { GameLink.call("setCompanionDsBarter", on) }
        @JvmStatic fun setCompanionDsRepair(on: Boolean) { GameLink.call("setCompanionDsRepair", on) }
        @JvmStatic fun setCompanionDsLevelUp(on: Boolean) { GameLink.call("setCompanionDsLevelUp", on) }
        @JvmStatic fun setCompanionDsSpellmaking(on: Boolean) { GameLink.call("setCompanionDsSpellmaking", on) }
        @JvmStatic fun setCompanionDsEnchanting(on: Boolean) { GameLink.call("setCompanionDsEnchanting", on) }
        @JvmStatic fun setCompanionDsAlchemy(on: Boolean) { GameLink.call("setCompanionDsAlchemy", on) }
        @JvmStatic fun setCompanionDsMap(on: Boolean) { GameLink.call("setCompanionDsMap", on) }
        @JvmStatic fun setCompanionDsRestWait(on: Boolean) { GameLink.call("setCompanionDsRestWait", on) }
        @JvmStatic fun setCompanionDsCrimeAlerts(on: Boolean) { GameLink.call("setCompanionDsCrimeAlerts", on) }
        @JvmStatic fun setCompanionDsSpellBuying(on: Boolean) { GameLink.call("setCompanionDsSpellBuying", on) }
        @JvmStatic fun setCompanionDsTraining(on: Boolean) { GameLink.call("setCompanionDsTraining", on) }
        @JvmStatic fun setCompanionDsTravel(on: Boolean) { GameLink.call("setCompanionDsTravel", on) }

        @JvmStatic fun setCompanionGyro(mode: Int, sensitivity: Float, invertX: Boolean, invertY: Boolean) {
            GameLink.call("setCompanionGyro", mode, sensitivity, invertX, invertY)
        }

        /** Waits for the game: the companion looks for the PNG right after this returns. */
        @JvmStatic fun exportIconToPng(iconPath: String, outputPath: String) {
            GameLink.call("exportIconToPng", iconPath, outputPath, wait = true, timeoutMs = 3000)
        }

        @JvmStatic fun getLastResourceName(): String =
            GameLink.call("getLastResourceName", wait = true)?.str ?: ""
    }
}
