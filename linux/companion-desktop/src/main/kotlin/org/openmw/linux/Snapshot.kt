package org.openmw.linux

import android.content.FileSharedPreferences
import android.util.Log
import java.awt.Robot
import java.awt.Window
import java.io.File
import javax.imageio.ImageIO
import kotlin.system.exitProcess
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/**
 * For automated checks (linux/tests/bottom-smoke.sh): after OPENMW_DS_BOTTOM_SNAPSHOT_DELAY
 * seconds (default 15), save what the window shows to a PNG, print a one-line summary, and exit
 * if OPENMW_DS_BOTTOM_SNAPSHOT_EXIT=1.
 */
object Snapshot {
    private fun runAction(window: Window, action: String) {
        val robot = Robot()
        val kind = action.substringBefore(':')
        val n = action.substringAfter(':').split(',').map { it.trim().toInt() }
        val ox = window.locationOnScreen.x
        val oy = window.locationOnScreen.y
        val mask = java.awt.event.InputEvent.BUTTON1_DOWN_MASK
        when (kind) {
            "tap" -> {
                robot.mouseMove(ox + n[0], oy + n[1])
                robot.delay(50)
                robot.mousePress(mask)
                robot.delay(80)
                robot.mouseRelease(mask)
            }
            "drag" -> {
                robot.mouseMove(ox + n[0], oy + n[1])
                robot.delay(50)
                robot.mousePress(mask)
                val steps = 20
                for (i in 1..steps) {
                    robot.mouseMove(ox + n[0] + (n[2] - n[0]) * i / steps, oy + n[1] + (n[3] - n[1]) * i / steps)
                    robot.delay(15)
                }
                robot.mouseRelease(mask)
            }
            else -> Log.w("Snapshot", "unknown action $action")
        }
        Log.i("Snapshot", "did $action")
    }

    suspend fun take(window: Window, out: File) {
        val delaySec = System.getenv("OPENMW_DS_BOTTOM_SNAPSHOT_DELAY")?.toLongOrNull() ?: 15L
        val actions = System.getenv("OPENMW_DS_BOTTOM_SNAPSHOT_ACTIONS").orEmpty()
            .split(';').map { it.trim() }.filter { it.isNotEmpty() }
        delay(maxOf(0L, delaySec * 1000 - actions.size * 2500L))
        // Scripted input before the picture, e.g. "tap:140,988;drag:620,700,620,300" (window pixels).
        for (a in actions) {
            withContext(Dispatchers.IO) { runAction(window, a) }
            delay(2500)
        }
        val bounds = window.bounds
        val img = withContext(Dispatchers.IO) { Robot().createScreenCapture(bounds) }
        var nonBlack = 0
        val colors = HashSet<Int>()
        for (y in 0 until img.height step 2) for (x in 0 until img.width step 2) {
            val c = img.getRGB(x, y) and 0xFFFFFF
            if (c != 0) nonBlack++
            if (colors.size < 5000) colors += c
        }
        val samples = ((img.height + 1) / 2) * ((img.width + 1) / 2)
        withContext(Dispatchers.IO) {
            ImageIO.write(img, "png", out)
            // A small JPEG too, for CI logs.
            val w = maxOf(1, img.width / 4)
            val h = maxOf(1, img.height / 4)
            val thumb = java.awt.image.BufferedImage(w, h, java.awt.image.BufferedImage.TYPE_INT_RGB)
            thumb.createGraphics().apply {
                setRenderingHint(java.awt.RenderingHints.KEY_INTERPOLATION, java.awt.RenderingHints.VALUE_INTERPOLATION_BILINEAR)
                drawImage(img, 0, 0, w, h, null)
                dispose()
            }
            ImageIO.write(thumb, "jpg", File(out.path.removeSuffix(".png") + ".thumb.jpg"))
        }
        println(
            "SNAPSHOT ${img.width}x${img.height} nonblack=${"%.1f".format(100.0 * nonBlack / samples)}% " +
                "colors=${colors.size} link=${GameLink.status.value} file=$out"
        )
        System.out.flush()
        if (System.getenv("OPENMW_DS_BOTTOM_SNAPSHOT_EXIT") == "1") {
            Log.i("Snapshot", "done; exiting")
            FileSharedPreferences.flush()
            exitProcess(0)
        }
    }
}
