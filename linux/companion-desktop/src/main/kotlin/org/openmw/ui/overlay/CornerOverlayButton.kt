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
 * The small corner button of the top-screen overlays. Only the Single Screen profile uses it, which
 * the Linux build never selects, so this is a plain version without the corner preference.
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
                .padding(start = 8.dp + (44 * slot).dp, top = 8.dp)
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
