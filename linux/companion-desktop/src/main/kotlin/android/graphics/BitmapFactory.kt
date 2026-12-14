package android.graphics

import java.io.File
import javax.imageio.ImageIO

/** Desktop stand-in for android.graphics.BitmapFactory (PNG files written by the engine). */
object BitmapFactory {
    @JvmStatic
    fun decodeFile(pathName: String): Bitmap? = runCatching {
        ImageIO.read(File(pathName))?.let { Bitmap.fromBufferedImage(it) }
    }.getOrNull()
}
