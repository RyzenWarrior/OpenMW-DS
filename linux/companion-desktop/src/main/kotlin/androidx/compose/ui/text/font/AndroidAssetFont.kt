package androidx.compose.ui.text.font

import android.content.res.AssetManager
import java.io.File

// Android's font constructors, which live in this package there; on the desktop the equivalents
// are in androidx.compose.ui.text.platform.

/** Android's `Font(path, assetManager)`: reads the bytes through the desktop AssetManager. */
fun Font(
    path: String,
    assetManager: AssetManager,
    weight: FontWeight = FontWeight.Normal,
    style: FontStyle = FontStyle.Normal,
): Font = androidx.compose.ui.text.platform.Font(
    identity = "asset:$path",
    data = assetManager.open(path).use { it.readBytes() },
    weight = weight,
    style = style,
)

/** Android's `Font(file)`. */
fun Font(
    file: File,
    weight: FontWeight = FontWeight.Normal,
    style: FontStyle = FontStyle.Normal,
): Font = androidx.compose.ui.text.platform.Font(file = file, weight = weight, style = style)
