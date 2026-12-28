package jp.co.soramitsu.ui_core.lit

import android.view.View
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Paint
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.drawscope.inset
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInWindow

/**
 * A header whose picture goes on past its own edges: under the status bar, beside a camera cutout, and to both sides
 * of the column a wide window keeps its screens in. It cannot draw there itself, so a [HeaderMarginsCanvas] behind
 * the screen does.
 */
@Stable
class HeaderScene(
    /** The view the header is in. */
    val view: View?,
    /** Where the header is in the window, in pixels. Null while it is not laid out or shows nothing. */
    val bounds: () -> Rect?,
    /** How much of the picture shows above the screen: it makes way for what scrolls up to it. */
    val topShare: () -> Float,
    /** Draws the picture over the whole scope, with the header's top left corner at the offset. */
    val draw: DrawScope.(Offset) -> Unit,
)

/** The header on screen now, if it is one that goes on past its edges. */
object HeaderMargins {
    var scene: HeaderScene? by mutableStateOf(null)
        private set

    fun show(scene: HeaderScene) {
        this.scene = scene
    }

    /** Only the one that is shown: the next screen's header may be there before the last one has gone. */
    fun hide(scene: HeaderScene) {
        if (this.scene === scene) this.scene = null
    }
}

/**
 * The part of the header in front that lies outside its own bounds, drawn wherever this canvas reaches. [screens] is
 * where the screens stand over it, in its own pixels: nothing is drawn behind them, and above them lies [barColor]
 * with the picture over it. A canvas in a screen gives that screen's view as [of], and draws no other's header.
 */
@Composable
fun HeaderMarginsCanvas(
    modifier: Modifier = Modifier,
    of: View? = null,
    screens: () -> Rect? = { null },
    barColor: () -> Color = { Color.Transparent },
) {
    val scene = HeaderMargins.scene?.takeIf { of == null || it.view === of }
    // The header fades from the margins when its screen goes, and into them when it comes back.
    val last = remember { mutableStateOf(scene) }
    if (scene != null) last.value = scene
    val shown by animateFloatAsState(if (scene != null) 1f else 0f, tween(FADE_MS), label = "headerMargins") {
        if (it == 0f) last.value = null
    }
    var corner by remember { mutableStateOf(Offset.Zero) }
    Canvas(modifier.onGloballyPositioned { corner = it.positionInWindow() }) {
        val covered = screens()
        val top = (covered?.top ?: 0f).coerceIn(0f, size.height)
        if (top > 0f) drawRect(barColor(), size = size.copy(height = top))
        val header = last.value ?: return@Canvas
        if (shown <= 0f) return@Canvas
        val bounds = header.bounds()?.translate(-corner) ?: return@Canvas
        fun strip(left: Float, above: Float, right: Float, below: Float, share: Float) {
            if (right - left < 0.5f || below - above < 0.5f || share <= 0f) return
            inset(left, above, size.width - right, size.height - below) {
                drawIntoCanvas { it.saveLayer(Rect(Offset.Zero, size), Paint().apply { alpha = share }) }
                header.draw(this, bounds.topLeft - Offset(left, above))
                drawIntoCanvas { it.restore() }
            }
        }
        val bottom = bounds.bottom.coerceIn(top, size.height)
        strip(0f, 0f, size.width, minOf(top, bounds.bottom.coerceAtLeast(0f)), shown * header.topShare())
        strip(0f, top, minOf(bounds.left, covered?.left ?: bounds.left), bottom, shown)
        strip(maxOf(bounds.right, covered?.right ?: bounds.right), top, size.width, bottom, shown)
    }
}

private const val FADE_MS = 160
