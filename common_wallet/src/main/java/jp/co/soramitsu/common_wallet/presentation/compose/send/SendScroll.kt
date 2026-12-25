package jp.co.soramitsu.common_wallet.presentation.compose.send

import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp

/**
 * Scrolls behind the button that is pinned under it. Where more is hidden there (the keyboard is
 * open, larger text), the content fades out towards the button instead of being cut by it.
 */
@Composable
internal fun Modifier.scrollsBehindButton(scrollState: ScrollState): Modifier {
    val faded = if (scrollState.canScrollForward) {
        graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }.drawWithContent {
            drawContent()
            drawRect(
                brush = Brush.verticalGradient(
                    colors = listOf(Color.Black, Color.Transparent),
                    startY = size.height - FADE.toPx(),
                    endY = size.height,
                ),
                blendMode = BlendMode.DstIn,
            )
        }
    } else {
        this
    }
    return faded.verticalScroll(scrollState)
}

private val FADE = 24.dp
