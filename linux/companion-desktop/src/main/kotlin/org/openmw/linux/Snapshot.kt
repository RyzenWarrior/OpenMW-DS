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
    suspend fun take(window: Window, out: File) {
        val delaySec = System.getenv("OPENMW_DS_BOTTOM_SNAPSHOT_DELAY")?.toLongOrNull() ?: 15L
        delay(delaySec * 1000)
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
