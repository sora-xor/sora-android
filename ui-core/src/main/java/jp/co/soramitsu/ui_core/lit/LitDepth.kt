package jp.co.soramitsu.ui_core.lit

import android.graphics.Matrix
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.withSave
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.DrawModifierNode
import androidx.compose.ui.node.GlobalPositionAwareModifierNode
import androidx.compose.ui.node.ModifierNodeElement
import androidx.compose.ui.node.invalidateDraw
import androidx.compose.ui.node.requireDensity
import androidx.compose.ui.platform.InspectorInfo
import androidx.compose.ui.util.unpackFloat1
import androidx.compose.ui.util.unpackFloat2
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/** How cards stand in space. The same measures as `LitDepth.swift`; lengths in dp, angles in radians. */
internal object LitDepth {
    /** How far away the eye is. */
    const val EYE = 900f

    /** How far a card has to come in from the bottom edge to stand upright, and how far it lies back before. */
    const val ENTRANCE = 170f
    const val LYING_BACK = 15f * PI.toFloat() / 180f

    /** A card's turn at full tilt. */
    const val LEAN = 2.6f * PI.toFloat() / 180f

    /** How far back a card lies whose top edge is [depth] above the bottom of the page. */
    fun lyingBack(depth: Float): Float {
        val part = 1f - sat(depth / ENTRANCE)
        return LYING_BACK * part * part
    }

    /**
     * Sets [into] to a turn by [acrossX] about the level axis and then by [acrossY] about the upright one, through the
     * point ([x], [y]), seen from [eye] away. Turned back about the level axis, what is below the point comes nearer.
     */
    fun turn(into: Matrix, values: FloatArray, acrossX: Float, acrossY: Float, x: Float, y: Float, eye: Float) {
        values[Matrix.MSCALE_X] = cos(acrossY)
        values[Matrix.MSKEW_X] = sin(acrossX) * sin(acrossY)
        values[Matrix.MTRANS_X] = 0f
        values[Matrix.MSKEW_Y] = 0f
        values[Matrix.MSCALE_Y] = cos(acrossX)
        values[Matrix.MTRANS_Y] = 0f
        values[Matrix.MPERSP_0] = sin(acrossY) / eye
        values[Matrix.MPERSP_1] = -sin(acrossX) * cos(acrossY) / eye
        values[Matrix.MPERSP_2] = 1f
        into.setValues(values)
        into.preTranslate(-x, -y)
        into.postTranslate(x, y)
    }
}

/**
 * A card that stands in space: with [leans] it turns a little with the phone, as a pane on a pivot, and it lies back while
 * the page brings it in from below. Only how it is drawn turns, so nothing about layout, touches or a screen reader's
 * frames changes. [motion] off draws it flat.
 */
fun Modifier.litStanding(motion: Boolean, leans: Boolean = false): Modifier =
    if (motion) graphicsLayer().then(LitStandingElement(leans)) else this

private data class LitStandingElement(val leans: Boolean) : ModifierNodeElement<LitStandingNode>() {
    override fun create() = LitStandingNode(leans)

    override fun update(node: LitStandingNode) {
        node.leans = leans
        node.invalidateDraw()
    }

    override fun InspectorInfo.inspectableProperties() {
        name = "litStanding"
    }
}

private class LitStandingNode(var leans: Boolean) : Modifier.Node(), DrawModifierNode, GlobalPositionAwareModifierNode {
    private var back = 0f
    private val matrix = Matrix()
    private val values = FloatArray(9)

    override fun onGloballyPositioned(coordinates: LayoutCoordinates) {
        val density = requireDensity().density
        val depth = (coordinates.findRootCoordinates().size.height - coordinates.positionInRoot().y) / density
        val now = LitDepth.lyingBack(depth)
        // Redrawn only while it is coming in.
        if (now != back) {
            back = now
            invalidateDraw()
        }
    }

    override fun ContentDrawScope.draw() {
        val light = if (leans) LitLightRig.packed else 0L
        val tiltX = if (leans) unpackFloat1(light) else 0f
        val tiltY = if (leans) unpackFloat2(light) else 0f
        if (back == 0f && tiltX == 0f && tiltY == 0f) return drawContent()
        val eye = LitDepth.EYE * density
        drawContext.canvas.withSave {
            val canvas = drawContext.canvas.nativeCanvas
            if (tiltX != 0f || tiltY != 0f) {
                LitDepth.turn(matrix, values, tiltY * LitDepth.LEAN, -tiltX * LitDepth.LEAN, size.width / 2, size.height / 2, eye)
                canvas.concat(matrix)
            }
            if (back != 0f) {
                LitDepth.turn(matrix, values, back, 0f, size.width / 2, 0f, eye)
                canvas.concat(matrix)
            }
            drawContent()
        }
    }
}
