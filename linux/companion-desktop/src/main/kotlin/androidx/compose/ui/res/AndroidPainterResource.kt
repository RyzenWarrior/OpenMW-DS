package androidx.compose.ui.res

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.painter.BitmapPainter
import androidx.compose.ui.graphics.painter.Painter
import androidx.compose.ui.graphics.toComposeImageBitmap
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.unit.dp
import org.openmw.R

/**
 * Android's `painterResource(id)`, resolved through the desktop [R] table to a classpath file:
 * a PNG, or a simple Android vector drawable (paths with a solid fill), which is all the
 * companion uses.
 */
@Composable
fun painterResource(id: Int): Painter {
    val path = R.drawable.path(id)
    return if (path.endsWith(".xml")) {
        rememberVectorPainter(remember(path) { loadAndroidVector(path) })
    } else {
        remember(path) { BitmapPainter(loadPng(path)) }
    }
}

private fun resourceBytes(path: String): ByteArray =
    (Thread.currentThread().contextClassLoader ?: R::class.java.classLoader)
        .getResourceAsStream(path)?.use { it.readBytes() }
        ?: error("missing resource $path")

private fun loadPng(path: String) =
    org.jetbrains.skia.Image.makeFromEncoded(resourceBytes(path)).toComposeImageBitmap()

private fun attr(xml: String, name: String): String? =
    Regex("""android:$name\s*=\s*"([^"]*)"""").find(xml)?.groupValues?.get(1)

private fun dpValue(s: String?): Float = s?.removeSuffix("dp")?.toFloatOrNull() ?: 24f

private fun parseColor(s: String?): Color {
    if (s == null || !s.startsWith("#")) return Color.White
    val hex = s.substring(1)
    val v = hex.toLong(16)
    return when (hex.length) {
        6 -> Color(0xFF000000 or v)
        8 -> Color(v)
        else -> Color.White
    }
}

private fun loadAndroidVector(path: String): ImageVector {
    val xml = String(resourceBytes(path))
    val root = xml.substringAfter("<vector").substringBefore(">")
    val builder = ImageVector.Builder(
        defaultWidth = dpValue(attr(root, "width")).dp,
        defaultHeight = dpValue(attr(root, "height")).dp,
        viewportWidth = attr(root, "viewportWidth")?.toFloatOrNull() ?: 24f,
        viewportHeight = attr(root, "viewportHeight")?.toFloatOrNull() ?: 24f,
    )
    Regex("""<path\b([^>]*)/?>""").findAll(xml).forEach { m ->
        val p = m.groupValues[1]
        val data = attr(p, "pathData") ?: return@forEach
        builder.addPath(
            pathData = addPathNodes(data),
            fill = SolidColor(parseColor(attr(p, "fillColor"))),
        )
    }
    return builder.build()
}
