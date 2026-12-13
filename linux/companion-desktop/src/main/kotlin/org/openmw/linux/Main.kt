package org.openmw.linux

import android.content.FileSharedPreferences
import android.content.res.Configuration
import android.util.Log
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Window
import androidx.compose.ui.window.WindowPlacement
import androidx.compose.ui.window.WindowPosition
import androidx.compose.ui.window.application
import androidx.compose.ui.window.rememberWindowState
import java.awt.GraphicsEnvironment
import java.awt.Rectangle
import java.io.File
import java.util.Locale
import kotlin.math.roundToInt
import kotlin.system.exitProcess
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import org.openmw.companion.AdaptiveDimmedWindow
import org.openmw.companion.CompanionScreen
import org.openmw.companion.GameStateRepository
import org.openmw.companion.OptionsMenuOverlay

/** The Thor's bottom panel: 1240 x 1080 px at 369 dpi, the size the companion is laid out for. */
private const val DESIGN_W_PX = 1240f
private const val DESIGN_H_PX = 1080f
private const val DESIGN_DENSITY = 369f / 160f
private const val DESIGN_H_DP = DESIGN_H_PX / DESIGN_DENSITY

const val WINDOW_TITLE = "OpenMW-DS Bottom Screen"

private fun env(name: String): String? = System.getenv(name)?.takeIf { it.isNotBlank() }

/** Where the window goes and how. */
private data class Placement(val bounds: Rectangle?, val undecorated: Boolean, val why: String)

private fun choosePlacement(): Placement {
    val windowed = env("OPENMW_DS_BOTTOM_WINDOWED") == "1"
    val armada = env("OPENMW_DS_BOTTOM_MODE") == "armada"
    val screens = runCatching { GraphicsEnvironment.getLocalGraphicsEnvironment().screenDevices.toList() }
        .getOrDefault(emptyList())
    val bounds = screens.map { it.defaultConfiguration.bounds }
    if (windowed || bounds.isEmpty()) return Placement(null, false, "windowed")
    if (armada) {
        // ArmadaOS Game Mode: started through armada-run-bottom on the bottom screen's own X display.
        return Placement(bounds.first(), true, "Game Mode bottom screen ${bounds.first().width}x${bounds.first().height}")
    }
    env("OPENMW_DS_BOTTOM_SCREEN")?.toIntOrNull()?.let { i ->
        bounds.getOrNull(i)?.let { return Placement(it, true, "screen $i (OPENMW_DS_BOTTOM_SCREEN)") }
    }
    if (bounds.size == 1) return Placement(null, false, "only one screen, so a window")
    // Desktop with two or more screens: the smallest screen that is not the primary one, which on
    // the Thor in Desktop Mode is the bottom panel.
    val primary = GraphicsEnvironment.getLocalGraphicsEnvironment().defaultScreenDevice.defaultConfiguration.bounds
    val pick = bounds.filter { it != primary }.minByOrNull { it.width.toLong() * it.height }!!
    return Placement(pick, true, "screen ${bounds.indexOf(pick)} of ${bounds.size}")
}

/**
 * Lays the companion out exactly as on the Thor's bottom screen: the density makes the window
 * [DESIGN_H_DP] tall, and LocalConfiguration reports the resulting size in dp (the item info popup
 * clamps to it). Same rule as CompanionTouchLayout.kt's ScaledCompanion.
 */
@Composable
private fun ThorScaled(content: @Composable () -> Unit) {
    BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black)) {
        val current = LocalDensity.current
        val boxH = constraints.maxHeight.toFloat()
        val boxW = constraints.maxWidth.toFloat()
        val density = if (boxH > 0f) Density(boxH / DESIGN_H_DP, current.fontScale) else current
        val configuration = remember(boxW, boxH, density) {
            Configuration(
                screenWidthDp = (boxW / density.density).roundToInt(),
                screenHeightDp = (boxH / density.density).roundToInt(),
                densityDpi = (density.density * 160f).roundToInt(),
            )
        }
        CompositionLocalProvider(
            LocalDensity provides density,
            LocalConfiguration provides configuration,
        ) { content() }
    }
}

/**
 * A message from the updater (linux/updater/openmw-ds-launch), e.g. "the update was rolled back":
 * shown over the companion for a few seconds after start, once.
 */
@Composable
private fun UpdaterNotice() {
    val text = remember {
        runCatching {
            val f = File(Paths.dsData, "notice.txt")
            if (!f.isFile || System.currentTimeMillis() - f.lastModified() > 6 * 3600_000L) return@runCatching null
            f.readText().trim().also { f.renameTo(File(Paths.dsData, "notice.shown.txt")) }
        }.getOrNull()?.takeIf { it.isNotEmpty() }
    }
    var visible by remember { mutableStateOf(text != null) }
    LaunchedEffect(text) {
        if (text != null) {
            kotlinx.coroutines.delay(15_000)
            visible = false
        }
    }
    if (visible && text != null) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
            Text(
                text,
                color = Color(0xFFE8DCC4), fontSize = 14.sp,
                modifier = Modifier.padding(12.dp).background(Color(0xE6201810)).padding(14.dp),
            )
        }
    }
}

/**
 * EngineActivity.showPauseOverlay: the companion's options menu over the bottom screen while the
 * game's pause or title menu is open. Kept composed (only shrunk to nothing) while a keyboard is up,
 * as Android sets it GONE rather than removing it, so the menu keeps its place.
 */
@Composable
private fun PauseOptions() {
    val pause by GameStateRepository.pauseMenuVisible.collectAsState()
    val title by GameStateRepository.titleMenuVisible.collectAsState()
    val textInput by GameStateRepository.textInputRequest.collectAsState()
    val devKeyboard by GameStateRepository.devKeyboardVisible.collectAsState()
    if (!(pause || title)) return
    val keyboardUp = textInput != null || devKeyboard
    Box(if (keyboardUp) Modifier.size(0.dp).clipToBounds() else Modifier.fillMaxSize()) {
        AdaptiveDimmedWindow { OptionsMenuOverlay() }
    }
}

@Composable
private fun LinkNotice() {
    val status by GameLink.status.collectAsState()
    if (status == GameLink.Status.INCOMPATIBLE) {
        Box(Modifier.fillMaxSize().background(Color(0xCC000000)), contentAlignment = Alignment.Center) {
            Text(
                "This bottom screen does not match the game's version.\nReinstall OpenMW-DS so both come from the same build.",
                color = Color(0xFFE8DCC4), fontSize = 16.sp, modifier = Modifier.padding(24.dp),
            )
        }
    }
}

fun main(args: Array<String>) {
    // The companion formats commands with "%.4f"; the game parses them with a '.'.
    Locale.setDefault(Locale.Category.FORMAT, Locale.US)
    if ("--version" in args) {
        println("openmw-ds-bottom ${org.openmw.BuildConfig.RELEASE_VERSION} (protocol ${GameLink.PROTOCOL})")
        return
    }
    if ("--debug" in args) Log.verbose = true

    val exitWithGame = env("OPENMW_DS_EXIT_WITH_GAME") == "1"
    GameLink.onDisconnected = {
        if (exitWithGame) {
            Log.i("Main", "the game has gone; closing the bottom screen")
            FileSharedPreferences.flush()
            exitProcess(0)
        }
    }
    // Also follow the game's process, in case it ends before it ever connects.
    env("OPENMW_DS_GAME_PID")?.toLongOrNull()?.let { pid ->
        ProcessHandle.of(pid).ifPresent { game ->
            game.onExit().thenRun {
                if (exitWithGame) {
                    Log.i("Main", "the game process has ended; closing the bottom screen")
                    FileSharedPreferences.flush()
                    exitProcess(0)
                }
            }
        }
    }
    Health.mark("started")
    GameLink.start()
    Host.start(CoroutineScope(SupervisorJob() + Dispatchers.Default))

    val placement = choosePlacement()
    Log.i("Main", "bottom screen: ${placement.why}")

    application {
        val b = placement.bounds
        val state = rememberWindowState(
            placement = WindowPlacement.Floating,
            position = if (b != null) WindowPosition(b.x.dp, b.y.dp) else WindowPosition(Alignment.Center),
            size = if (b != null) DpSize(b.width.dp, b.height.dp)
            else DpSize((DESIGN_W_PX / 2).dp, (DESIGN_H_PX / 2).dp),
        )
        Window(
            onCloseRequest = {
                FileSharedPreferences.flush()
                exitApplication()
            },
            state = state,
            title = WINDOW_TITLE,
            undecorated = placement.undecorated,
            resizable = !placement.undecorated,
            // Not focusable by default: a tap on the bottom screen must not take keyboard and
            // controller focus away from the game window. OPENMW_DS_BOTTOM_FOCUSABLE=1 to allow it.
            focusable = env("OPENMW_DS_BOTTOM_FOCUSABLE") == "1",
        ) {
            LaunchedEffect(Unit) {
                if (env("OPENMW_DS_BOTTOM_MOUSE") != "1") TouchInput.install(window)
                if (env("OPENMW_DS_BOTTOM_MODE") == "armada") GamescopeClaim.start(WINDOW_TITLE)
            }
            env("OPENMW_DS_BOTTOM_SNAPSHOT")?.let { out ->
                LaunchedEffect(Unit) { Snapshot.take(window, File(out)) }
            }
            ThorScaled {
                CompanionScreen()
                PauseOptions()
                LinkNotice()
                UpdaterNotice()
            }
        }
    }
}

/**
 * Tags our X window so gamescope shows it on ArmadaOS's bottom screen, through the small
 * openmw-ds-claim helper installed next to the game (it keeps re-asserting while we run).
 */
object GamescopeClaim {
    fun start(title: String) {
        val helper = env("OPENMW_DS_CLAIM")?.let(::File)
            ?: listOfNotNull(
                System.getProperty("compose.application.resources.dir")?.let { File(it, "../../bin/openmw-ds-claim") },
                File("/usr/bin/openmw-ds-claim"),
            ).firstOrNull { it.canExecute() }
        if (helper == null || !helper.canExecute()) {
            Log.w("Main", "openmw-ds-claim not found; gamescope may not show this window")
            return
        }
        val appId = env("OPENMW_DS_BOTTOM_APPID") ?: "852199"
        runCatching {
            ProcessBuilder(helper.absolutePath, title, appId, ProcessHandle.current().pid().toString())
                .inheritIO().start()
        }.onFailure { Log.w("Main", "could not start ${helper}: ${it.message}") }
    }
}
