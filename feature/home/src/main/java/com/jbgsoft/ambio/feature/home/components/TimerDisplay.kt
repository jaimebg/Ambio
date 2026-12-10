package com.jbgsoft.ambio.feature.home.components

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ContentTransform
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.text.TextAutoSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.jbgsoft.ambio.core.domain.model.AppMode
import com.jbgsoft.ambio.core.domain.model.TimerState
import com.jbgsoft.ambio.feature.home.R

private const val MODE_TRANSITION_DURATION = 300

// CircularProgress's arc sits this far in from the dial's edge on every side: its
// canvas is 20dp smaller, the arc is inset by half the 2.5x glow stroke, and the
// 12dp stroke itself takes the rest.
private val RING_INSET = 31.dp

// The text column may use this share of the ring's inner diameter. Measured, not
// guessed: at it the countdown's digits clear the ring on every dial HomeScreen
// picks, and 25:00 still gets the theme's full 72sp on the 300dp dial.
private const val TEXT_WIDTH_SHARE = 0.75f

@Composable
fun TimerDisplay(
    timerState: TimerState,
    mode: AppMode,
    isPlaying: Boolean,
    selectedMinutes: Int,
    modifier: Modifier = Modifier,
    stepLabel: String? = null,
    size: Dp = 300.dp
) {
    val progress = when (timerState) {
        is TimerState.Running -> timerState.progress
        is TimerState.Paused -> timerState.remainingMs.toFloat() / timerState.totalMs.toFloat()
        is TimerState.Idle -> 1f
        is TimerState.Completed -> 0f
    }

    val isAnimating = timerState is TimerState.Running && isPlaying

    // In Ambient mode the only timer is the sleep countdown, and it shows while it
    // runs or waits; with none, the mode has no end and the dial says so.
    val displayText = when {
        mode == AppMode.AMBIENT && timerState is TimerState.Running -> formatTime(timerState.remainingMs)
        mode == AppMode.AMBIENT && timerState is TimerState.Paused -> formatTime(timerState.remainingMs)
        mode == AppMode.AMBIENT -> "∞"
        timerState is TimerState.Running -> formatTime(timerState.remainingMs)
        timerState is TimerState.Paused -> formatTime(timerState.remainingMs)
        timerState is TimerState.Completed -> "00:00"
        else -> formatTime(selectedMinutes * 60 * 1000L)
    }

    val subtitleText = when {
        mode == AppMode.AMBIENT && timerState is TimerState.Running -> stringResource(R.string.state_sleep_timer)
        mode == AppMode.AMBIENT && timerState is TimerState.Paused -> stringResource(R.string.state_paused)
        mode == AppMode.AMBIENT -> stringResource(R.string.state_ambient_mode)
        // Running only: a paused plan has to say so, and this is the only place
        // the dial spells that out.
        stepLabel != null && timerState is TimerState.Running -> stepLabel
        timerState is TimerState.Running && timerState.isBreak -> stringResource(R.string.state_break_time)
        timerState is TimerState.Running -> stringResource(R.string.state_focus)
        timerState is TimerState.Paused -> stringResource(R.string.state_paused)
        timerState is TimerState.Completed && timerState.wasBreak -> stringResource(R.string.state_break_over)
        timerState is TimerState.Completed -> stringResource(R.string.state_completed)
        else -> stringResource(R.string.state_ready)
    }

    // CircularProgress is 20dp smaller than container to leave room for glow effect
    val circularProgressSize = size - 20.dp
    // The text has to stay inside the ring (#24). The dial shrinks to 200dp on short
    // screens (every phone in landscape), where the 72sp countdown used to cross the
    // ring, and 120:00 broke onto two lines.
    val textMaxWidth = (size - RING_INSET * 2) * TEXT_WIDTH_SHARE
    val countdownStyle = MaterialTheme.typography.displayLarge

    Box(
        contentAlignment = Alignment.Center,
        modifier = modifier.size(size)
    ) {
        CircularProgress(
            progress = progress,
            isAnimating = isAnimating,
            size = circularProgressSize,
            modifier = Modifier.size(circularProgressSize)
        )

        Column(
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            // Animate display text when switching modes
            AnimatedContent(
                targetState = mode to displayText,
                transitionSpec = {
                    if (initialState.first != targetState.first) {
                        // Mode change: scale + fade animation
                        (fadeIn(tween(MODE_TRANSITION_DURATION)) +
                            scaleIn(tween(MODE_TRANSITION_DURATION), initialScale = 0.8f))
                            .togetherWith(
                                fadeOut(tween(MODE_TRANSITION_DURATION)) +
                                    scaleOut(tween(MODE_TRANSITION_DURATION), targetScale = 0.8f)
                            )
                    } else {
                        // Timer tick: no animation (instant update)
                        ContentTransform(
                            targetContentEnter = fadeIn(tween(0)),
                            initialContentExit = fadeOut(tween(0))
                        )
                    }
                },
                label = "displayText"
            ) { (_, text) ->
                // One line, shrunk only as far as the ring needs: where the digits fit
                // they keep the theme's size and the user's font scale.
                Text(
                    text = text,
                    style = countdownStyle,
                    color = MaterialTheme.colorScheme.onBackground,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false,
                    autoSize = TextAutoSize.StepBased(
                        minFontSize = 24.sp,
                        maxFontSize = countdownStyle.fontSize,
                        stepSize = 1.sp
                    ),
                    modifier = Modifier.widthIn(max = textMaxWidth)
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            // Animate subtitle text when changing
            AnimatedContent(
                targetState = subtitleText,
                transitionSpec = {
                    fadeIn(tween(MODE_TRANSITION_DURATION))
                        .togetherWith(fadeOut(tween(MODE_TRANSITION_DURATION)))
                },
                label = "subtitleText"
            ) { text ->
                Text(
                    text = text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    textAlign = TextAlign.Center,
                    // Wraps inside the ring rather than running across it; not
                    // auto-sized, so it keeps the size the user's font scale asks for.
                    modifier = Modifier
                        .widthIn(max = textMaxWidth)
                        .semantics { liveRegion = LiveRegionMode.Polite }
                )
            }
        }
    }
}

private fun formatTime(milliseconds: Long): String {
    val totalSeconds = (milliseconds / 1000).toInt()
    val minutes = totalSeconds / 60
    val seconds = totalSeconds % 60
    return "%02d:%02d".format(minutes, seconds)
}
