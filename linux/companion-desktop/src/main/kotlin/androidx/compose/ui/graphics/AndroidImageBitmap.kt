package androidx.compose.ui.graphics

/** Android's `Bitmap.asImageBitmap()`, for the desktop Bitmap stand-in. Cached per bitmap. */
fun android.graphics.Bitmap.asImageBitmap(): ImageBitmap = toImageBitmap()
