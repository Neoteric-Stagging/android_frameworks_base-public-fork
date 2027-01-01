/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.text.format.DateUtils
import android.view.HapticFeedbackConstants
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon as MaterialIcon
import androidx.compose.material3.Text
import androidx.compose.material3.ripple
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp as lerpColor
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.style.TextDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.util.lerp
import com.android.compose.animation.Expandable
import com.android.compose.ui.graphics.painter.rememberDrawablePainter
import com.android.systemui.neoteric.nowbar.shared.NowBarMedia
import com.android.systemui.neoteric.nowbar.shared.NowBarMediaButton
import com.android.systemui.neoteric.nowbar.shared.NowBarMediaButton.Symbol
import com.android.systemui.res.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/** Everything below the heading of a media panel. */
@Composable
fun NowBarMediaControls(
    media: NowBarMedia,
    playback: Playback?,
    motion: NowBarMotion,
    colors: NowBarColors,
    onOutputOpened: () -> Unit,
) {
    if (playback != null) {
        Scrubber(
            playback,
            media.isPlaying,
            colors,
            Modifier.hangFromEdge(motion, 0.28f).padding(horizontal = 4.dp),
        )
    }
    // Transport symbols point along the track, not along the text.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        ButtonGroup(Modifier.hangFromEdge(motion, 0.5f)) {
            val isPlaying = media.isPlaying
            media.extra?.let { MediaButton(it, isPlaying, colors, isFirst = true) }
            media.previous?.let {
                MediaButton(it, isPlaying, colors, isFirst = media.extra == null)
            }
            media.playPause?.let { MediaButton(it, isPlaying, colors, isMain = true) }
            media.next?.let { MediaButton(it, isPlaying, colors) }
            OutputButton(media, colors, onOutputOpened)
        }
    }
}

@Composable
private fun RowScope.MediaButton(
    button: NowBarMediaButton,
    isPlaying: Boolean,
    colors: NowBarColors,
    isFirst: Boolean = false,
    isMain: Boolean = false,
) {
    val run = button.action.action
    val description = button.action.contentDescription?.toString()
    val interactions = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val skip = remember { Animatable(0f) }
    val view = LocalView.current
    val container = if (isMain) colors.primary else colors.wash
    val content = if (isMain) colors.onPrimary else colors.ink
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier.groupWeight(this, interactions, if (isMain) 1.7f else 1f)
                .fillMaxHeight()
                // Play is round when it invites a tap, and settles in while playing.
                .clip(groupShape(interactions, isFirst, isLast = false, isMain && !isPlaying))
                .background(container)
                .clickable(
                    interactionSource = interactions,
                    indication = ripple(color = content),
                    enabled = run != null,
                    role = Role.Button,
                ) {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    run?.run()
                    if (button.symbol == Symbol.Previous || button.symbol == Symbol.Next) {
                        scope.launch {
                            skip.snapTo(0f)
                            skip.animateTo(1f, tween(SKIP_MS))
                            skip.snapTo(0f)
                        }
                    }
                }
                .semantics { if (description != null) contentDescription = description }
                .graphicsLayer { alpha = if (run != null || button.symbol == null) 1f else 0.38f },
    ) {
        when (button.symbol) {
            Symbol.Previous -> SkipGlyph(isForward = false, content, { skip.value })
            Symbol.Next -> SkipGlyph(isForward = true, content, { skip.value })
            Symbol.PlayPause -> PlayPauseGlyph(isPlaying, content)
            null ->
                button.action.icon?.let { icon ->
                    MaterialIcon(
                        rememberDrawablePainter(icon),
                        contentDescription = null,
                        tint = content,
                        modifier = Modifier.size(22.dp),
                    )
                }
        }
    }
}

@Composable
private fun RowScope.OutputButton(
    media: NowBarMedia,
    colors: NowBarColors,
    onOpened: () -> Unit,
) {
    val changeOutput = stringResource(R.string.now_bar_change_output)
    val interactions = remember { MutableInteractionSource() }
    Expandable(
        color = colors.wash,
        contentColor = colors.ink,
        shape = groupShape(interactions, isFirst = false, isLast = true),
        onClick = {
            media.openOutputSwitcher(it)
            onOpened()
        },
        onClickLabel = changeOutput,
        interactionSource = interactions,
        defaultMinSize = false,
        modifier =
            Modifier.groupWeight(this, interactions, 1f).fillMaxHeight().semantics {
                contentDescription = media.outputName ?: changeOutput
            },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            MaterialIcon(
                painterResource(R.drawable.ic_speaker_rounded),
                contentDescription = null,
                tint = colors.ink,
                modifier = Modifier.size(22.dp),
            )
        }
    }
}

/** Position within the track. Grab it anywhere; playback only moves when let go. */
@Composable
private fun Scrubber(
    playback: Playback,
    isPlaying: Boolean,
    colors: NowBarColors,
    modifier: Modifier = Modifier,
) {
    val current by rememberUpdatedState(playback)
    var scrub by remember { mutableStateOf<Float?>(null) }
    // Where the user let go, until the player reports that it got there.
    var requested by remember { mutableStateOf<Float?>(null) }
    LaunchedEffect(requested) {
        if (requested == null) return@LaunchedEffect
        delay(SEEK_TIMEOUT_MS)
        requested = null
    }
    LaunchedEffect(playback) {
        val target = requested ?: return@LaunchedEffect
        val distance = abs(playback.fraction - target) * playback.durationMs
        if (distance < SEEK_TOLERANCE_MS) requested = null
    }

    val isScrubbing = scrub != null
    val fraction = scrub ?: requested ?: playback.fraction
    // Waves while the music moves; taut in the hand and while paused.
    val swing =
        animateFloatAsState(
            if (isPlaying && !isScrubbing) 1f else 0f,
            spring(0.8f, 180f),
            label = "swing",
        )
    val clock = rememberPlayClock(isPlaying)
    val wave = remember { Path() }
    val emphasis by
        animateFloatAsState(if (isScrubbing) 1f else 0f, spring(1f, 420f), label = "emphasis")
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val view = LocalView.current
    val description = stringResource(R.string.now_bar_seek)
    val style =
        panelText(12.sp).tabular().copy(textDirection = TextDirection.Ltr)
    val timeColor = lerpColor(colors.quietInk, colors.ink, emphasis)

    fun seekTo(target: Float) {
        requested = target
        current.seekTo(target)
    }

    val elapsed = (playback.durationMs * fraction).toLong()
    Row(
        modifier = modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(elapsed.asDuration(), style = style, color = timeColor)
        Canvas(
            Modifier.weight(1f)
                .height(32.dp)
                .semantics {
                    contentDescription = description
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    if (current.canSeek) {
                        setProgress { target ->
                            seekTo(target.coerceIn(0f, 1f))
                            true
                        }
                    }
                }
                .pointerInput(isRtl) {
                    fun fractionAt(x: Float): Float {
                        val along = (x / size.width).coerceIn(0f, 1f)
                        return if (isRtl) 1f - along else along
                    }
                    awaitEachGesture {
                        val down = awaitFirstDown()
                        if (!current.canSeek) return@awaitEachGesture
                        down.consume()
                        view.performHapticFeedback(HapticFeedbackConstants.GESTURE_START)
                        scrub = fractionAt(down.position.x)
                        try {
                            val completed =
                                horizontalDrag(down.id) { change ->
                                    change.consume()
                                    scrub = fractionAt(change.position.x)
                                }
                            if (completed) {
                                view.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                                scrub?.let(::seekTo)
                            }
                        } finally {
                            scrub = null
                        }
                    }
                }
        ) {
            drawWave(wave, fraction, swing.value, clock.floatValue, emphasis, colors, isRtl)
        }
        Text("-" + (playback.durationMs - elapsed).asDuration(), style = style, color = timeColor)
    }
}

/**
 * What has been played as a wave, a handle, and what is left as a line.
 *
 * [swing] is the height of the wave and [grip] how firmly the handle is held, both 0..1.
 */
private fun DrawScope.drawWave(
    path: Path,
    fraction: Float,
    swing: Float,
    seconds: Float,
    grip: Float,
    colors: NowBarColors,
    isRtl: Boolean,
) {
    val thickness = 4.dp.toPx()
    val stroke = Stroke(thickness, cap = StrokeCap.Round)
    val edge = thickness / 2f
    val middle = size.height / 2f
    val handleWidth = lerp(4.dp.toPx(), 3.dp.toPx(), grip)
    val handleHeight = lerp(20.dp.toPx(), 28.dp.toPx(), grip)
    val handle = (size.width * fraction).coerceIn(handleWidth / 2f, size.width - handleWidth / 2f)
    val gap = handleWidth / 2f + 4.dp.toPx() + edge
    scale(scaleX = if (isRtl) -1f else 1f, scaleY = 1f) {
        val played = handle - gap
        if (played > edge) {
            val amplitude = 3.dp.toPx() * swing
            val length = 24.dp.toPx()
            val phase = seconds * WAVE_SPEED
            val step = 2.dp.toPx()
            path.rewind()
            var x = edge
            while (true) {
                // Flat at both ends, so that the wave neither jumps at the start nor at the handle.
                val ease = minOf(1f, (x - edge) / length * 2f, (played - x) / length * 2f)
                val y = middle + sin(x / length * 2f * PI.toFloat() - phase) * amplitude * ease
                if (x == edge) path.moveTo(x, y) else path.lineTo(x, y)
                if (x >= played) break
                x = minOf(x + step, played)
            }
            drawPath(path, colors.primary, style = stroke)
        }
        val rest = handle + gap
        if (rest < size.width - edge) {
            drawLine(
                colors.ink.copy(alpha = 0.24f),
                Offset(rest, middle),
                Offset(size.width - edge, middle),
                thickness,
                StrokeCap.Round,
            )
        }
        drawRoundRect(
            colors.primary,
            Offset(handle - handleWidth / 2f, middle - handleHeight / 2f),
            Size(handleWidth, handleHeight),
            CornerRadius(handleWidth / 2f),
        )
    }
}

/** "2:22" rather than "02:22". */
private fun Long.asDuration(): String {
    val text = DateUtils.formatElapsedTime(this / 1000)
    return if (text.length == 5 && Character.getNumericValue(text[0]) == 0) text.drop(1) else text
}

private const val WAVE_SPEED = 3.2f
private const val SKIP_MS = 260
private const val SEEK_TIMEOUT_MS = 2_000L
private const val SEEK_TOLERANCE_MS = 1_500f
