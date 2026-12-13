package org.openmw.linux

import android.content.Context
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.launch
import org.openmw.EngineActivity
import org.openmw.companion.DAY_FLOOR_WEATHERS
import org.openmw.companion.GameStateRepository
import org.openmw.companion.GameUiMode
import org.openmw.companion.UiPreferences
import org.openmw.companion.UiSounds

/**
 * What android's EngineActivity.startCompanionScreen does around the companion, minus the
 * top-screen overlays: start the preferences and sounds, then keep the game in step with the
 * player's settings. Each block mirrors the Android one it is named after; keep them in step when
 * EngineActivity changes.
 *
 * Every push is also re-sent whenever a new connection reaches LIVE, because the game may have
 * (re)started after the bottom screen did and on Android both always start together.
 */
object Host {
    private const val TAG = "Host"

    fun start(scope: CoroutineScope) {
        val context = Context.app
        UiPreferences.init(context.applicationContext)
        UiSounds.init(context.applicationContext)

        // Emits each time a connection goes LIVE (replay done). Combined into every push below, so
        // nothing is pushed before the game is there and everything is pushed again after it
        // (re)connects.
        val live: Flow<GameLink.Status> = GameLink.status.filter { it == GameLink.Status.LIVE }
        fun <T> Flow<T>.onEachLive(): Flow<T> = combine(this, live) { v, _ -> v }

        // On Linux there is no touch-controls layout around the companion (that is the Android
        // single-panel phone layout), so the `touch` term of these two is always false.
        scope.launch {
            UiPreferences.gameCursorFlow().onEachLive().collect { enabled ->
                runCatching { EngineActivity.setCompanionCursorEnabled(enabled) }
                    .onFailure { Log.e(TAG, "setCompanionCursorEnabled failed", it) }
            }
        }
        scope.launch {
            UiPreferences.touchInputFlow().onEachLive().collect { enabled ->
                runCatching { EngineActivity.setCompanionTouchClick(enabled) }
                    .onFailure { Log.e(TAG, "setCompanionTouchClick failed", it) }
            }
        }

        val hudPushes: List<Pair<String, (Boolean) -> Unit>> = listOf(
            "hud_vitals" to { on: Boolean -> EngineActivity.setCompanionHudHms(on) },
            "hud_equipped" to { on: Boolean -> EngineActivity.setCompanionHudEquipped(on) },
            "hud_minimap" to { on: Boolean -> EngineActivity.setCompanionHudMinimap(on) },
            "hud_effects" to { on: Boolean -> EngineActivity.setCompanionHudEffects(on) },
            "hud_crosshair" to { on: Boolean -> EngineActivity.setCompanionHudCrosshair(on) },
            "hud_sneak" to { on: Boolean -> EngineActivity.setCompanionHudSneak(on) },
            "hud_enemy" to { on: Boolean -> EngineActivity.setCompanionHudEnemy(on) },
        )
        hudPushes.forEach { (key, push) ->
            scope.launch {
                UiPreferences.hudOnFlow(key).onEachLive().collect { on ->
                    runCatching { push(on) }.onFailure { Log.e(TAG, "setCompanionHud[$key] failed", it) }
                }
            }
        }

        scope.launch {
            UiPreferences.controllerTooltipsEffectiveFlow().onEachLive().collect { on ->
                runCatching { EngineActivity.setCompanionHudControllerTooltips(on) }
                    .onFailure { Log.e(TAG, "setCompanionHud[hud_controller_tooltips] failed", it) }
            }
        }

        scope.launch {
            combine(UiPreferences.nightBrightnessFlow(), GameStateRepository.settingsRequest) { v, _ -> v }
                .onEachLive().collect { v ->
                    runCatching { EngineActivity.sendCompanionCommand("CMP:night_brightness %.4f".format(v)) }
                        .onFailure { Log.e(TAG, "night_brightness push failed", it) }
                }
        }

        DAY_FLOOR_WEATHERS.forEach { w ->
            scope.launch {
                combine(UiPreferences.dayBrightnessFlow(w.weather), GameStateRepository.settingsRequest) { v, _ -> v }
                    .onEachLive().collect { v ->
                        runCatching {
                            EngineActivity.sendCompanionCommand("CMP:day_brightness %s|%.4f".format(w.weather, v))
                        }.onFailure { Log.e(TAG, "day_brightness push failed for ${w.weather}", it) }
                    }
            }
        }

        scope.launch {
            UiPreferences.interiorBrightnessFlow().onEachLive().collect { v ->
                runCatching { EngineActivity.setMinimumInteriorBrightness(v) }
                    .onFailure { Log.e(TAG, "setMinimumInteriorBrightness failed", it) }
            }
        }

        val dsPushes: List<Pair<String, (Boolean) -> Unit>> = listOf(
            "game_ui_conversation" to { on: Boolean -> EngineActivity.setCompanionDsConversation(on) },
            "game_ui_looting" to { on: Boolean -> EngineActivity.setCompanionDsLooting(on) },
            "game_ui_bartering" to { on: Boolean -> EngineActivity.setCompanionDsBarter(on) },
            "game_ui_repair" to { on: Boolean -> EngineActivity.setCompanionDsRepair(on) },
            "game_ui_travel" to { on: Boolean -> EngineActivity.setCompanionDsTravel(on) },
            "game_ui_levelup" to { on: Boolean -> EngineActivity.setCompanionDsLevelUp(on) },
            "game_ui_spellmaking" to { on: Boolean -> EngineActivity.setCompanionDsSpellmaking(on) },
            "game_ui_enchanting" to { on: Boolean -> EngineActivity.setCompanionDsEnchanting(on) },
            "game_ui_alchemy" to { on: Boolean -> EngineActivity.setCompanionDsAlchemy(on) },
            "game_ui_map" to { on: Boolean -> EngineActivity.setCompanionDsMap(on) },
            "game_ui_restwait" to { on: Boolean -> EngineActivity.setCompanionDsRestWait(on) },
            "game_ui_crime" to { on: Boolean -> EngineActivity.setCompanionDsCrimeAlerts(on) },
            "game_ui_spellbuying" to { on: Boolean -> EngineActivity.setCompanionDsSpellBuying(on) },
            "game_ui_training" to { on: Boolean -> EngineActivity.setCompanionDsTraining(on) },
        )

        scope.launch {
            combine(
                UiPreferences.gyroModeFlow(),
                UiPreferences.gyroSensitivityFlow(),
                UiPreferences.gyroInvertXFlow(),
                UiPreferences.gyroInvertYFlow(),
            ) { mode, sensitivity, invertX, invertY ->
                { EngineActivity.setCompanionGyro(mode.nativeCode, sensitivity, invertX, invertY) }
            }.onEachLive().collect { push ->
                runCatching { push() }.onFailure { Log.e(TAG, "setCompanionGyro failed", it) }
            }
        }

        dsPushes.forEach { (key, push) ->
            scope.launch {
                UiPreferences.gameUiModeFlow(key).onEachLive().collect { mode ->
                    runCatching { push(mode == GameUiMode.DS) }
                        .onFailure { Log.e(TAG, "setCompanionDs[$key] failed", it) }
                }
            }
        }

        startNavGate(scope, live)
    }

    /** EngineActivity's controller-nav interception gate, unchanged apart from the re-push. */
    private fun startNavGate(scope: CoroutineScope, live: Flow<GameLink.Status>) {
        scope.launch {
            val dialogueNav = combine(
                GameStateRepository.dialogueNpcName,
                GameStateRepository.dialogueHistory,
                GameStateRepository.dialogueTopics,
                GameStateRepository.dialogueServices,
                GameStateRepository.dialogueChoices,
            ) { npc, hist, topics, services, choices ->
                npc.isNotEmpty() || hist.isNotEmpty() || topics.isNotEmpty() ||
                    services.isNotEmpty() || choices.isNotEmpty()
            }.combine(UiPreferences.gameUiModeFlow("game_ui_conversation")) { active, mode ->
                active && mode == GameUiMode.DS
            }
            fun sessionNav(session: Flow<Any?>, key: String): Flow<Boolean> =
                session.combine(UiPreferences.gameUiModeFlow(key)) { s, mode ->
                    s != null && mode == GameUiMode.DS
                }
            val lootingNav = sessionNav(GameStateRepository.containerSession, "game_ui_looting")
            val barterNav = sessionNav(GameStateRepository.barterSession, "game_ui_bartering")
            val travelNav = sessionNav(GameStateRepository.travelSession, "game_ui_travel")
            val repairNav = sessionNav(GameStateRepository.repairSession, "game_ui_repair")
            val restWaitNav = sessionNav(GameStateRepository.sleepSession, "game_ui_restwait")
            val trainingNav = sessionNav(GameStateRepository.trainingSession, "game_ui_training")
            val spellBuyingNav = sessionNav(GameStateRepository.spellBuyingSession, "game_ui_spellbuying")
            val alchemyNav = sessionNav(GameStateRepository.alchemySession, "game_ui_alchemy")
            val enchantNav = sessionNav(GameStateRepository.enchantSession, "game_ui_enchanting")
            val spellmakingNav = sessionNav(GameStateRepository.spellmakingSession, "game_ui_spellmaking")
            val mapNav = GameStateRepository.mapModeOpen
                .combine(UiPreferences.gameUiModeFlow("game_ui_map")) { open, mode ->
                    open && mode == GameUiMode.DS
                }

            combine(
                listOf(
                    dialogueNav, lootingNav, barterNav, travelNav, repairNav, restWaitNav,
                    trainingNav, spellBuyingNav, alchemyNav, enchantNav, spellmakingNav, mapNav
                )
            ) { arr ->
                arr.any { it }
            }.combine(GameStateRepository.pauseMenuVisible) { anyOverlay, paused ->
                anyOverlay && !paused
            }.combine(GameStateRepository.titleMenuVisible) { active, title ->
                active && !title
            }.combine(anyServiceVanillaUpFlow()) { active, serviceUp ->
                active && !serviceUp
            }.distinctUntilChanged().combine(live) { active, _ -> active }.collect { active ->
                runCatching { EngineActivity.setCompanionNavActive(active) }
                if (!active) runCatching { EngineActivity.companionResetAxes() }
            }
        }
    }

    internal fun anyServiceVanillaUpFlow(): Flow<Boolean> {
        fun serviceOpenVanilla(open: StateFlow<Boolean>, key: String) =
            open.combine(UiPreferences.gameUiModeFlow(key)) { isOpen, mode ->
                isOpen && mode == GameUiMode.VANILLA
            }
        val nativeServiceVanillaUp = combine(
            GameStateRepository.barterSession,
            GameStateRepository.repairSession,
            GameStateRepository.travelSession,
            UiPreferences.gameUiModeFlow("game_ui_bartering"),
            UiPreferences.gameUiModeFlow("game_ui_repair"),
        ) { barter, repair, travel, barterMode, repairMode ->
            Triple(
                barter != null && barterMode == GameUiMode.VANILLA,
                repair != null && repairMode == GameUiMode.VANILLA,
                travel != null,
            )
        }.combine(UiPreferences.gameUiModeFlow("game_ui_travel")) { (barterUp, repairUp, travelPresent), travelMode ->
            barterUp || repairUp || (travelPresent && travelMode == GameUiMode.VANILLA)
        }
        val extraServiceVanillaUp = combine(
            serviceOpenVanilla(GameStateRepository.spellBuyingWindowOpen, "game_ui_spellbuying"),
            serviceOpenVanilla(GameStateRepository.trainingWindowOpen, "game_ui_training"),
            serviceOpenVanilla(GameStateRepository.spellmakingWindowOpen, "game_ui_spellmaking"),
            serviceOpenVanilla(GameStateRepository.enchantingWindowOpen, "game_ui_enchanting"),
            serviceOpenVanilla(GameStateRepository.persuasionWindowOpen, "game_ui_persuasion"),
        ) { spellBuy, train, spellMake, enchant, persuade -> spellBuy || train || spellMake || enchant || persuade }
        return nativeServiceVanillaUp.combine(extraServiceVanillaUp) { base, extra -> base || extra }
    }
}
