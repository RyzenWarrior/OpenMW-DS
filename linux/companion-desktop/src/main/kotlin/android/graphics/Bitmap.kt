package android.graphics

import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.toComposeImageBitmap
import java.awt.image.BufferedImage
import java.nio.ByteBuffer

/**
 * Desktop stand-in for android.graphics.Bitmap: an ARGB int array (ALPHA_8 keeps only the alpha
 * byte, colour black, which is how Android draws an ALPHA_8 bitmap without a paint colour).
 * The Compose image is built once per bitmap and cached, because the companion calls
 * asImageBitmap() inside draw blocks.
 */
class Bitmap private constructor(
    val width: Int,
    val height: Int,
    val config: Config,
    internal val argb: IntArray,
) {
    enum class Config { ALPHA_8, RGB_565, ARGB_8888 }

    @Volatile private var image: ImageBitmap? = null
    @Volatile var isRecycled: Boolean = false
        private set

    fun getPixel(x: Int, y: Int): Int {
        require(x in 0 until width && y in 0 until height) { "pixel $x,$y outside ${width}x$height" }
        return argb[y * width + x]
    }

    fun setPixel(x: Int, y: Int, color: Int) {
        argb[y * width + x] = if (config == Config.ALPHA_8) color and 0xFF000000.toInt() else color
        image = null
    }

    fun getPixels(pixels: IntArray, offset: Int, stride: Int, x: Int, y: Int, w: Int, h: Int) {
        for (row in 0 until h) System.arraycopy(argb, (y + row) * width + x, pixels, offset + row * stride, w)
    }

    /** ALPHA_8: one byte per pixel. ARGB_8888: R, G, B, A bytes per pixel (Android's memory order). */
    fun copyPixelsFromBuffer(src: java.nio.Buffer) {
        val buf = src as ByteBuffer
        when (config) {
            Config.ALPHA_8 -> for (i in argb.indices) argb[i] = (buf.get().toInt() and 0xFF) shl 24
            else -> for (i in argb.indices) {
                val r = buf.get().toInt() and 0xFF
                val g = buf.get().toInt() and 0xFF
                val b = buf.get().toInt() and 0xFF
                val a = buf.get().toInt() and 0xFF
                argb[i] = (a shl 24) or (r shl 16) or (g shl 8) or b
            }
        }
        image = null
    }

    fun recycle() {
        isRecycled = true
    }

    val byteCount: Int get() = if (config == Config.ALPHA_8) width * height else width * height * 4

    internal fun toImageBitmap(): ImageBitmap = image ?: run {
        val bi = BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB)
        bi.setRGB(0, 0, width, height, argb, 0, width)
        bi.toComposeImageBitmap().also { image = it }
    }

    companion object {
        @JvmStatic
        fun createBitmap(width: Int, height: Int, config: Config): Bitmap =
            Bitmap(width, height, config, IntArray(width * height))

        @JvmStatic
        fun createBitmap(colors: IntArray, width: Int, height: Int, config: Config): Bitmap {
            val px = colors.copyOf(width * height)
            if (config == Config.ALPHA_8) for (i in px.indices) px[i] = px[i] and 0xFF000000.toInt()
            return Bitmap(width, height, config, px)
        }

        /** Only the transforms the companion uses: identity and vertical/horizontal flips. */
        @JvmStatic
        fun createBitmap(
            source: Bitmap, x: Int, y: Int, width: Int, height: Int, m: Matrix?, filter: Boolean,
        ): Bitmap {
            val out = IntArray(width * height)
            val flipX = m != null && m.scaleX < 0f
            val flipY = m != null && m.scaleY < 0f
            for (row in 0 until height) {
                val srcRow = y + if (flipY) height - 1 - row else row
                for (col in 0 until width) {
                    val srcCol = x + if (flipX) width - 1 - col else col
                    out[row * width + col] = source.argb[srcRow * source.width + srcCol]
                }
            }
            return Bitmap(width, height, source.config, out)
        }

        internal fun fromBufferedImage(img: BufferedImage): Bitmap {
            val w = img.width
            val h = img.height
            val px = IntArray(w * h)
            img.getRGB(0, 0, w, h, px, 0, w)
            return Bitmap(w, h, Config.ARGB_8888, px)
        }
    }
}
