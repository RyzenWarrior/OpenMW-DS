package androidx.compose.ui.platform

import android.content.Context
import android.content.res.Configuration
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.staticCompositionLocalOf

/** Android's LocalContext: on the desktop there is one process-wide context. */
val LocalContext = staticCompositionLocalOf<Context> { Context.app }

/** Android's LocalConfiguration; the host provides the bottom screen's size in dp. */
val LocalConfiguration = compositionLocalOf { Configuration() }
