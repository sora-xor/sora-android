package jp.co.soramitsu.sora.assets

import android.view.View
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.*
import androidx.compose.ui.test.junit4.v2.createAndroidComposeRule
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.test.ext.junit.runners.AndroidJUnit4
import jp.co.soramitsu.common.presentation.compose.components.PercentBar
import jp.co.soramitsu.common.presentation.compose.theme.SoraAppTheme
import jp.co.soramitsu.common.presentation.compose.theme.tokens.headline2
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PercentBarInteractionTest {
    @get:Rule val compose = createAndroidComposeRule<ComponentActivity>()

    @Test fun normalTextRetainsItsHeadlineSizeAndEveryShortcut() = checkBar(1f, dark = false)

    @Test fun doubleTextKeepsFourEqualSingleLineTargetsInDarkMode() = checkBar(2f, dark = true)

    private fun checkBar(scale: Float, dark: Boolean) {
        val taps = mutableListOf<Int>()
        compose.setContent {
            CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = scale)) {
                SoraAppTheme(darkTheme = dark) {
                    Box(Modifier.width(320.dp)) { PercentBar { taps += it } }
                }
            }
        }
        val options = listOf(100, 75, 50, 25)
        val buttons = options.map { percent ->
            compose.onNodeWithText("$percent%").assertIsDisplayed()
                .assertWidthIsAtLeast(48.dp).assertHeightIsAtLeast(48.dp)
        }
        val bounds = buttons.map { it.getUnclippedBoundsInRoot() }
        val rtl = compose.activity.resources.configuration.layoutDirection == View.LAYOUT_DIRECTION_RTL
        assertTrue(bounds.zipWithNext().all { (a, b) ->
            val ordered = if (rtl) b.right <= a.left else a.right <= b.left
            ordered && a.top == b.top && a.bottom == b.bottom
        })
        val sizes = options.map { percent ->
            val layouts = mutableListOf<TextLayoutResult>()
            compose.onNodeWithText("$percent%", useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            val layout = layouts.single()
            assertEquals(1, layout.lineCount)
            assertFalse(
                "$percent% at $scale in ${layout.size} needs ${layout.multiParagraph.width} × ${layout.multiParagraph.height}",
                layout.hasVisualOverflow,
            )
            assertEquals("$percent%".length, layout.getLineEnd(0, visibleEnd = true))
            layout.layoutInput.style.fontSize
        }
        assertEquals(1, sizes.distinct().size)
        if (scale == 1f) assertEquals(headline2.fontSize, sizes.first())
        buttons.forEach { it.performClick() }
        compose.runOnIdle { assertEquals(options, taps) }
    }
}
