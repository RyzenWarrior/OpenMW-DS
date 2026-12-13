package org.openmw.ui.overlay

import android.content.Context
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.unit.dp

/**
 * The small corner buttons on the top screen (keyboard, quick slots). A plain version of
 * app/.../SingleScreenKeyboardButton.kt's: top-left corner, 52 dp apart; the corner preference of
 * the Android launcher does not exist here.
 */
@Composable
internal fun CornerOverlayButton(
    context: Context,
    iconRes: Int,
    contentDescription: String,
    slot: Int = 0,
    onClick: () -> Unit,
) {
    Box(Modifier.fillMaxSize()) {
        Box(
            Modifier
                .align(Alignment.TopStart)
                .padding(start = 8.dp + (52 * slot).dp, top = 8.dp)
                .size(40.dp)
                .clip(RoundedCornerShape(8.dp))
                .background(Color(0x99000000))
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center,
        ) {
            Icon(painterResource(id = iconRes), contentDescription, tint = Color(0xFFE8DCC4))
        }
    }
}
