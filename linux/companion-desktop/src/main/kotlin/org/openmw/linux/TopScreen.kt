package org.openmw.linux

import android.content.Context
import android.content.res.Configuration
import android.util.Log
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.ImageComposeScene
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.PointerButtons
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.PointerType
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.Density
import java.io.File
import java.io.RandomAccessFile
import java.lang.invoke.VarHandle
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import java.util.concurrent.Executors
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.asCoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import org.jetbrains.skia.Bitmap
import org.jetbrains.skia.ImageInfo
import org.openmw.companion.AlchemyTopOverlay
import org.openmw.companion.BarterTopOverlay
import org.openmw.companion.CombatTargetTopOverlay
import org.openmw.companion.ConversationHistoryOverlay
import org.openmw.companion.ConversationLocation
import org.openmw.companion.EnchantingTopOverlay
import org.openmw.companion.FpsTopOverlay
import org.openmw.companion.GameStateRepository
import org.openmw.companion.GameUiMode
import org.openmw.companion.LevelUpTopOverlay
import org.openmw.companion.LootingTopOverlay
import org.openmw.companion.ManualJournalDraftTopOverlay
import org.openmw.companion.MapDsTopOverlay
import org.openmw.companion.PersuasionLocation
import org.openmw.companion.PersuasionTopOverlay
import org.openmw.companion.PlayerCombatTopOverlay
import org.openmw.companion.ProvideTopPanelOpacity
import org.openmw.companion.ScreenLocation
import org.openmw.companion.SpellmakingTopOverlay
import org.openmw.companion.TargetHealthLocation
import org.openmw.companion.TopScreenQuickSlots
import org.openmw.companion.UiPreferences
import org.openmw.ui.overlay.CornerOverlayButton

/**
 * The companion's top-screen panels (EngineActivity's show*TopOverlay windows on Android), drawn
 * off screen at the game window's size into the shared memory the game made
 * (linux/src/companion_top.cpp), which shows them over the game. Taps on them come back as 't'
 * frames. The show conditions are EngineActivity.startCompanionCollectors', one for one.
 */
@OptIn(ExperimentalComposeUiApi::class)
object TopScreen {
    private const val TAG = "TopScreen"
    private const val OFF_SEQ = 24
    private const val OFF_FLAGS = 28
    private const val FLAG_VISIBLE = 1
    private const val FLAG_TAPS = 2

    private val thread = Executors.newSingleThreadExecutor { r -> Thread(r, "top-screen").apply { isDaemon = true } }
    private val dispatcher = thread.asCoroutineDispatcher()
    private val scope = CoroutineScope(SupervisorJob() + dispatcher)

    private var scene: ImageComposeScene? = null
    private var map: MappedByteBuffer? = null
    private var headerSize = 64
    private var width = 0
    private var height = 0
    private var seq = 0
    private var bitmap: Bitmap? = null
    private var touching = false

    /** What is up right now, from the same flows as Android. */
    private val visible = MutableStateFlow(false)
    private val takesTaps = MutableStateFlow(false)

    /** 'W' from the game: where to draw and how big. Called on the link thread. */
    fun onSurface(path: String, w: Int, h: Int, header: Int) {
        scope.launch { open(path, w, h, header) }
    }

    /** 't' from the game: 0 down, 1 move, 2 up, in panel pixels. Called on the link thread. */
    fun onTouch(action: Int, x: Float, y: Float) {
        scope.launch {
            val s = scene ?: return@launch
            val type = when (action) {
                0 -> PointerEventType.Press
                1 -> PointerEventType.Move
                else -> PointerEventType.Release
            }
            if (action == 0) touching = true
            if (action == 2) touching = false
            s.sendPointerEvent(
                eventType = type,
                position = Offset(x, y),
                type = PointerType.Touch,
                buttons = PointerButtons(isPrimaryPressed = action != 2),
            )
        }
    }

    private fun open(path: String, w: Int, h: Int, header: Int) {
        runCatching { scene?.close() }
        scene = null
        map = null
        val m = runCatching {
            RandomAccessFile(File(path), "rw").use { f ->
                f.channel.map(FileChannel.MapMode.READ_WRITE, 0, header.toLong() + w.toLong() * h * 4)
            }.also { it.order(ByteOrder.LITTLE_ENDIAN) }
        }.getOrElse {
            Log.w(TAG, "cannot open the top-screen panels' memory $path: ${it.message}")
            return
        }
        map = m
        width = w
        height = h
        headerSize = header
        seq = 0
        bitmap = Bitmap().apply { allocPixels(ImageInfo.makeN32Premul(w, h)) }
        // The Thor's screens are laid out for 369 dpi; scale with the window's height.
        val density = Density(h / 1080f * 369f / 160f)
        val config = Configuration(
            screenWidthDp = (w / density.density).roundToInt(),
            screenHeightDp = (h / density.density).roundToInt(),
            densityDpi = (density.density * 160f).roundToInt(),
        )
        scene = ImageComposeScene(w, h, density, dispatcher) {
            CompositionLocalProvider(LocalConfiguration provides config) { Panels() }
        }
        Log.i(TAG, "top-screen panels ${w}x$h at density ${"%.2f".format(density.density)}")
        if (!started) {
            started = true
            scope.launch { renderLoop() }
        }
    }

    private var started = false

    private suspend fun renderLoop() {
        var lastFlags = -1
        var lastSeen = false
        while (true) {
            delay(33)
            val s = scene ?: continue
            val m = map ?: continue
            val show = visible.value
            val flags = (if (show) FLAG_VISIBLE else 0) or (if (show && takesTaps.value) FLAG_TAPS else 0)
            // Rendering is also what runs the panels' recomposition, which is how "is anything up"
            // changes at all, so render whenever something changed, shown or not, and once more
            // as the last panel goes so no stale frame lingers.
            run {
                if (show != lastSeen || s.hasInvalidations() || touching) {
                    val img = runCatching { s.render(System.nanoTime()) }.getOrElse {
                        Log.e(TAG, "top-screen frame failed", it)
                        continue
                    }
                    val b = bitmap!!
                    if (img.readPixels(b)) {
                        val px = b.readPixels() ?: continue
                        m.position(headerSize)
                        m.put(px, 0, minOf(px.size, width * height * 4))
                        VarHandle.fullFence()
                        m.putInt(OFF_SEQ, ++seq)
                    }
                    img.close()
                }
            }
            if (flags != lastFlags) {
                VarHandle.fullFence()
                m.putInt(OFF_FLAGS, flags)
                lastFlags = flags
            }
            lastSeen = show
        }
    }

    /** EngineActivity's show conditions, each into a flow of "is this panel up". */
    private object Show {
        val conversation: Flow<Boolean> = run {
            val want = combine(
                GameStateRepository.dialogueNpcName,
                GameStateRepository.dialogueHistory,
                GameStateRepository.dialogueTopics,
                GameStateRepository.dialogueServices,
                GameStateRepository.dialogueChoices,
            ) { npc, hist, topics, services, choices ->
                npc.isNotEmpty() || hist.isNotEmpty() || topics.isNotEmpty() || services.isNotEmpty() || choices.isNotEmpty()
            }.combine(UiPreferences.conversationLocationFlow()) { active, loc -> active && loc != ConversationLocation.BOTTOM }
                .combine(UiPreferences.gameUiModeFlow("game_ui_conversation")) { s, mode -> s && mode == GameUiMode.DS }
            combine(want, Host.anyServiceVanillaUpFlow(), barterSplit(), sessionDs(GameStateRepository.enchantSession, "game_ui_enchanting"),
                sessionDs(GameStateRepository.spellmakingSession, "game_ui_spellmaking"),
            ) { show, serviceUp, barterTop, enchantTop, spellmakingTop ->
                show && !serviceUp && !barterTop && !enchantTop && !spellmakingTop
            }
        }
        val combatTarget: Flow<Boolean> = GameStateRepository.state.map { it.target != null }
            .combine(UiPreferences.targetHealthLocationFlow()) { t, loc -> t && loc == TargetHealthLocation.TOP }
        val playerCombat: Flow<Boolean> = GameStateRepository.state.map { it.target != null }
            .combine(UiPreferences.playerCombatFlow()) { t, on -> t && on }
        val fps: Flow<Boolean> = UiPreferences.fpsOverlayFlow()
        val journalDraft: Flow<Boolean> = GameStateRepository.manualJournalDraft.map { it != null }
        val levelUp = sessionDs(GameStateRepository.levelUpSession, "game_ui_levelup")
        val alchemy = sessionDs(GameStateRepository.alchemySession, "game_ui_alchemy")
        val enchanting = sessionDs(GameStateRepository.enchantSession, "game_ui_enchanting")
        val spellmaking = sessionDs(GameStateRepository.spellmakingSession, "game_ui_spellmaking")
        val mapDs: Flow<Boolean> = GameStateRepository.mapModeOpen
            .combine(UiPreferences.gameUiModeFlow("game_ui_map")) { open, mode -> open && mode == GameUiMode.DS }
        val looting: Flow<Boolean> = combine(
            GameStateRepository.containerSession, UiPreferences.lootingLocationFlow(), UiPreferences.gameUiModeFlow("game_ui_looting"),
        ) { s, loc, mode -> s != null && loc == ScreenLocation.SPLIT && mode == GameUiMode.DS }
        val persuasion: Flow<Boolean> = combine(
            GameStateRepository.persuasionVisible, UiPreferences.persuasionLocationFlow(), UiPreferences.gameUiModeFlow("game_ui_persuasion"),
        ) { v, loc, mode -> v && loc == PersuasionLocation.TOP && mode == GameUiMode.DS }
        val barter = barterSplit()

        fun sessionDs(session: Flow<Any?>, key: String): Flow<Boolean> =
            session.combine(UiPreferences.gameUiModeFlow(key)) { s, mode -> s != null && mode == GameUiMode.DS }

        fun barterSplit(): Flow<Boolean> = combine(
            GameStateRepository.barterSession, UiPreferences.barterLocationFlow(), UiPreferences.gameUiModeFlow("game_ui_bartering"),
        ) { s, loc, mode -> s != null && loc == ScreenLocation.SPLIT && mode == GameUiMode.DS }
    }

    @Composable
    private fun Panels() {
        val conversation by remember { Show.conversation }.collectAsState(false)
        val combatTarget by remember { Show.combatTarget }.collectAsState(false)
        val playerCombat by remember { Show.playerCombat }.collectAsState(false)
        val fps by remember { Show.fps }.collectAsState(false)
        val journalDraft by remember { Show.journalDraft }.collectAsState(false)
        val levelUp by remember { Show.levelUp }.collectAsState(false)
        val alchemy by remember { Show.alchemy }.collectAsState(false)
        val enchanting by remember { Show.enchanting }.collectAsState(false)
        val spellmaking by remember { Show.spellmaking }.collectAsState(false)
        val mapDs by remember { Show.mapDs }.collectAsState(false)
        val looting by remember { Show.looting }.collectAsState(false)
        val persuasion by remember { Show.persuasion }.collectAsState(false)
        val barter by remember { Show.barter }.collectAsState(false)
        val keyboardButton by UiPreferences.topKeyboardButtonFlow().collectAsState()
        val quickSlotsButton by UiPreferences.topQuickSlotsButtonFlow().collectAsState()
        val inGame by remember { GameStateRepository.state.map { it.hasData } }.collectAsState(false)
        val buttons = inGame && (keyboardButton || quickSlotsButton)

        // Interactive ones on Android (showInteractiveTopScreenOverlay / the conversation panel).
        val interactive = conversation || alchemy || enchanting || spellmaking || mapDs || looting || persuasion || barter
        val anything = interactive || buttons || combatTarget || playerCombat || fps || journalDraft || levelUp
        SideEffect {
            visible.value = anything
            takesTaps.value = interactive || buttons
        }

        Box(Modifier.fillMaxSize()) {
            if (conversation) ProvideTopPanelOpacity { ConversationHistoryOverlay() }
            if (combatTarget) ProvideTopPanelOpacity { CombatTargetTopOverlay() }
            if (playerCombat) ProvideTopPanelOpacity { PlayerCombatTopOverlay() }
            if (fps) ProvideTopPanelOpacity { FpsTopOverlay() }
            if (journalDraft) ProvideTopPanelOpacity { ManualJournalDraftTopOverlay() }
            if (levelUp) ProvideTopPanelOpacity { LevelUpTopOverlay() }
            if (alchemy) ProvideTopPanelOpacity { AlchemyTopOverlay() }
            if (enchanting) ProvideTopPanelOpacity { EnchantingTopOverlay() }
            if (spellmaking) ProvideTopPanelOpacity { SpellmakingTopOverlay() }
            if (mapDs) ProvideTopPanelOpacity { MapDsTopOverlay() }
            if (looting) ProvideTopPanelOpacity { LootingTopOverlay() }
            if (persuasion) ProvideTopPanelOpacity { PersuasionTopOverlay() }
            if (barter) ProvideTopPanelOpacity { BarterTopOverlay() }
            // The corner buttons Android draws on the game screen (EngineActivity's composeViewUI).
            if (inGame && keyboardButton) TopKeyboardButton()
            if (inGame && quickSlotsButton) TopScreenQuickSlots(context = Context.app, buttonSlot = if (keyboardButton) 1 else 0)
        }
    }

    /** SingleScreenKeyboardButton.kt's TopScreenKeyboardButton: toggles the bottom screen's keyboard. */
    @Composable
    private fun TopKeyboardButton() {
        CornerOverlayButton(
            context = Context.app,
            iconRes = org.openmw.R.drawable.keyboard_24dp_e8eaed_fill0_wght400_grad0_opsz24,
            contentDescription = "Show keyboard",
        ) {
            if (GameStateRepository.devKeyboardVisible.value) {
                GameStateRepository.hideDevKeyboard()
                GameStateRepository.dismissTextInput()
            } else {
                GameStateRepository.showDevKeyboard()
            }
        }
    }
}
