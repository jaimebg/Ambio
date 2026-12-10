package com.jbgsoft.ambio.feature.home.components

import androidx.activity.ComponentActivity
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.junit4.createAndroidComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextMeasurer
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import com.jbgsoft.ambio.core.domain.model.AppMode
import com.jbgsoft.ambio.core.domain.model.TimerState
import com.jbgsoft.ambio.ui.theme.AmbioTheme
import kotlin.math.abs
import kotlin.math.sqrt
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.ParameterizedRobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

/**
 * The countdown has to fit inside the ring it sits in (#24): on one line, with its
 * digits clear of the ring's inner edge, on every dial size HomeScreen picks and at
 * the largest system font size.
 *
 * Measured before the fix: with the theme's 72sp display style the dial overflowed
 * at any font size on the smaller dials — 25:00 crossed the ring of the 240dp dial
 * HomeScreen uses under 600dp of height, and 120:00 broke onto two lines on the
 * 200dp dial it uses under 500dp (every phone in landscape). Font scale itself
 * barely moved the countdown: Android scales text this large non-linearly, so at
 * 200% the 72sp digits grow by a few dp only.
 *
 * Under @GraphicsMode(NATIVE) for real glyph metrics (see ModeToggleLayoutTest),
 * and under AmbioTheme, because the theme is where the 72sp comes from: the
 * Material default displayLarge is 57sp and would hide the overflow.
 */
// SDK pinned to 34: Robolectric 4.16.1 supports at most 36, and its API 36
// shadow needs Java 21 while this toolchain is 17.
@RunWith(ParameterizedRobolectricTestRunner::class)
@Config(sdk = [34], qualifiers = "w411dp-h891dp")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class TimerDisplayFitTest(
    private val dial: Int,
    private val fontScale: Float,
    private val minutes: Int
) {

    companion object {
        // The three sizes HomeScreen's timerDisplaySize can produce at its caps, the
        // default and largest font scales, and the shortest and longest countdowns
        // (custom focus goes up to 120 minutes).
        @JvmStatic
        @ParameterizedRobolectricTestRunner.Parameters(name = "{0}dp dial, font x{1}, {2} min")
        fun cases() = listOf(300, 240, 200).flatMap { dial ->
            listOf(1f, 2f).flatMap { scale -> listOf(25, 120).map { arrayOf<Any>(dial, scale, it) } }
        }

        // CircularProgress draws in a canvas 20dp smaller than the dial, insets the
        // arc by half its 2.5x glow stroke (15dp) and strokes it 12dp wide: the
        // inner edge sits 31dp in from the dial's edge on every side.
        private const val RING_INSET_DP = 31f

        // Roboto's digits stand 0.711em tall; a hair more covers other fonts.
        private const val DIGIT_HEIGHT_EM = 0.75f
    }

    @get:Rule
    val compose = createAndroidComposeRule<ComponentActivity>()

    private val countdown = "%02d:00".format(minutes)

    /**
     * The countdown as drawn, and as it would be at the theme's full size with the
     * same font scale. The semantics layout reports the declared style even after
     * autoSize has picked a smaller size, so the size actually used is read off the
     * ratio of the two widths instead.
     */
    private class Countdown(val layout: TextLayoutResult, val fullWidthPx: Float, val fullFontDp: Float) {
        val inkWidthPx = layout.getLineRight(0) - layout.getLineLeft(0)
        val fontDp = fullFontDp * inkWidthPx / fullWidthPx
    }

    private lateinit var measurer: TextMeasurer
    private lateinit var fullStyle: TextStyle
    private lateinit var scaledDensity: Density

    private fun showDial() {
        compose.setContent {
            val base = LocalDensity.current
            CompositionLocalProvider(LocalDensity provides Density(base.density, fontScale)) {
                AmbioTheme {
                    measurer = rememberTextMeasurer()
                    fullStyle = MaterialTheme.typography.displayLarge
                    scaledDensity = LocalDensity.current
                    TimerDisplay(
                        timerState = TimerState.Idle,
                        mode = AppMode.TIMER,
                        isPlaying = false,
                        selectedMinutes = minutes,
                        size = dial.dp,
                        modifier = Modifier.testTag("dial")
                    )
                }
            }
        }
    }

    private fun countdown(): Countdown {
        val results = mutableListOf<TextLayoutResult>()
        compose.onNodeWithText(countdown, useUnmergedTree = true)
            .fetchSemanticsNode()
            .config[SemanticsActions.GetTextLayoutResult]
            .action!!(results)
        val full = measurer.measure(countdown, fullStyle, density = scaledDensity)
        // toDp through the scaled density, so non-linear font scaling applies exactly
        // as it did when the text was shaped.
        val fullFontDp = with(scaledDensity) { fullStyle.fontSize.toDp().value }
        return Countdown(results.first(), full.getLineRight(0) - full.getLineLeft(0), fullFontDp)
    }

    @Test
    fun `the countdown stays on one line`() {
        showDial()

        assertThat(countdown().layout.lineCount).isEqualTo(1)
    }

    @Test
    fun `the countdown's digits stay inside the ring`() {
        showDial()
        val drawn = countdown()
        val layout = drawn.layout
        val density = compose.activity.resources.displayMetrics.density
        val dialBounds = compose.onNodeWithTag("dial").getUnclippedBoundsInRoot()
        val textBounds = compose.onNodeWithText(countdown, useUnmergedTree = true).getUnclippedBoundsInRoot()

        // Everything in dp, measured from the dial's centre. The line's left and right
        // are not node coordinates: centred text is laid out across the whole width
        // it was offered and the node then shrinks to the line, so only the line's
        // width carries over, centred on the node.
        val centreX = (dialBounds.left.value + dialBounds.right.value) / 2
        val centreY = (dialBounds.top.value + dialBounds.bottom.value) / 2
        val inkWidth = drawn.inkWidthPx / density
        val textCentreX = (textBounds.left.value + textBounds.right.value) / 2
        val baseline = textBounds.top.value + layout.getLineBaseline(0) / density
        val fontDp = drawn.fontDp
        val digitsTop = baseline - fontDp * DIGIT_HEIGHT_EM

        val halfWidth = abs(textCentreX - centreX) + inkWidth / 2
        val farthestY = maxOf(abs(digitsTop - centreY), abs(baseline - centreY))
        val farthestCorner = sqrt(halfWidth * halfWidth + farthestY * farthestY)
        val innerRadius = dial / 2f - RING_INSET_DP

        assertWithMessage("digit box corner vs ring inner radius (dp), font $fontDp dp")
            .that(farthestCorner).isAtMost(innerRadius)
    }

    @Test
    fun `the countdown keeps the theme's full size wherever it already fit`() {
        // The fix shrinks the digits only where they did not fit: on the dial most
        // phones get, at the default font size, 25:00 is drawn exactly as before.
        if (dial != 300 || fontScale != 1f || minutes != 25) return
        showDial()
        val drawn = countdown()

        // Within 1.5dp: the two layouts differ by about 1.25dp (the drawn line comes
        // out a little wider), while one 1sp autoSize step narrows 25:00 by about 2.4dp.
        val density = compose.activity.resources.displayMetrics.density
        assertThat(drawn.inkWidthPx).isWithin(1.5f * density).of(drawn.fullWidthPx)
    }
}
