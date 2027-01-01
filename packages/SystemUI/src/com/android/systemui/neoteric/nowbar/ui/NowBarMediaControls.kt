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
import androidx.compose.foundation.indication
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon as MaterialIcon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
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
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.center
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.unit.toOffset
import androidx.compose.ui.util.lerp
import com.android.compose.animation.Expandable
import com.android.compose.animation.rememberExpandableController
import com.android.compose.ui.graphics.painter.rememberDrawablePainter
import com.android.systemui.animation.Expandable
import com.android.systemui.neoteric.nowbar.shared.NowBarMedia
import com.android.systemui.neoteric.nowbar.shared.NowBarMediaButton
import com.android.systemui.neoteric.nowbar.shared.NowBarMediaButton.Symbol
import com.android.systemui.res.R
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.sin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

private val ButtonSize = 48.dp
/** As everywhere in the system: half of the container, whether that is visible or not. */
private val ButtonIconSize = ButtonSize / 2

/** Everything below the heading of a media panel. */
@Composable
fun NowBarMediaControls(
    media: NowBarMedia,
    playback: Playback?,
    motion: NowBarMotion,
    effects: NowBarTouchEffects,
    colors: NowBarColors,
) {
    LaunchedEffect(media.isPlaying) { effects.onPlayingChanged(media.isPlaying, colors.primary) }
    if (playback != null) {
        Scrubber(
            playback,
            media.isPlaying,
            colors,
            Modifier.hangFromEdge(motion, 0.28f),
        )
    }
    // Transport symbols point along the track, not along the text.
    CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
        // The outer slots stay when empty, so that play is always in the middle.
        Row(
            Modifier.fillMaxWidth().hangFromEdge(motion, 0.5f),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val isPlaying = media.isPlaying
            Slot { media.extras.getOrNull(0)?.let { MediaButton(it, isPlaying, effects, colors) } }
            Slot { media.previous?.let { MediaButton(it, isPlaying, effects, colors) } }
            Slot {
                media.playPause?.let { MediaButton(it, isPlaying, effects, colors, isMain = true) }
            }
            Slot { media.next?.let { MediaButton(it, isPlaying, effects, colors) } }
            Slot { media.extras.getOrNull(1)?.let { MediaButton(it, isPlaying, effects, colors) } }
        }
    }
}

@Composable
private fun RowScope.Slot(content: @Composable () -> Unit) {
    Box(Modifier.weight(1f).height(ButtonSize), contentAlignment = Alignment.Center) { content() }
}

/**
 * Only play, the [isMain] button, has a container: a square while playing that rounds into a circle
 * when paused. The others are just their symbols.
 */
@Composable
private fun MediaButton(
    button: NowBarMediaButton,
    isPlaying: Boolean,
    effects: NowBarTouchEffects,
    colors: NowBarColors,
    isMain: Boolean = false,
) {
    val run = button.action.action
    val description = button.action.contentDescription?.toString()
    val interactions = remember { MutableInteractionSource() }
    val scope = rememberCoroutineScope()
    val skip = remember { Animatable(0f) }
    val view = LocalView.current
    // Only needed when pressed, so it doesn't have to be observable.
    val placement = remember { arrayOfNulls<LayoutCoordinates>(1) }
    val content = if (isMain) colors.onPrimary else colors.ink
    val squareness =
        animateFloatAsState(if (isPlaying) 1f else 0f, spring(0.6f, 320f), label = "squareness")
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier.onPlaced { placement[0] = it }
                .pressable(interactions)
                .size(ButtonSize)
                .then(
                    if (isMain) {
                        Modifier.graphicsLayer {
                                clip = true
                                shape = SquircleShape(squareness.value)
                            }
                            .background(colors.primary)
                    } else {
                        Modifier
                    }
                )
                .clickable(
                    interactionSource = interactions,
                    indication = ripple(bounded = isMain, radius = 26.dp, color = content),
                    enabled = run != null,
                    role = Role.Button,
                ) {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    if (isMain && !isPlaying) effects.onPlayRequested()
                    run?.run()
                    placement[0]
                        ?.takeIf { it.isAttached }
                        ?.let { it.localToRoot(it.size.center.toOffset()) }
                        ?.let { effects.ripple(it, colors.primary) }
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
        val iconSize = Modifier.size(ButtonIconSize)
        when (button.symbol) {
            Symbol.Previous -> SkipGlyph(isForward = false, content, { skip.value }, iconSize)
            Symbol.Next -> SkipGlyph(isForward = true, content, { skip.value }, iconSize)
            Symbol.PlayPause -> PlayPauseGlyph(isPlaying, content, iconSize)
            null ->
                button.action.icon?.let { icon ->
                    MaterialIcon(
                        rememberDrawablePainter(icon),
                        contentDescription = null,
                        tint = content,
                        modifier = iconSize,
                    )
                }
        }
    }
}

private val OutputChipShape = RoundedCornerShape(12.dp)

/**
 * Names where the sound goes, and lets the user send it somewhere else.
 *
 * Looks like the one in the shade's media controls. Like there, it can be touched well beyond its
 * edges, which takes more height than the line it is on has.
 */
@Composable
fun NowBarOutputChip(
    media: NowBarMedia,
    colors: NowBarColors,
    onOpened: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val changeOutput = stringResource(R.string.now_bar_change_output)
    val interactions = remember { MutableInteractionSource() }
    val expandable = remember { Expandable() }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            modifier
                .wrapContentHeight(unbounded = true)
                .heightIn(min = 48.dp)
                .clickable(
                    interactionSource = interactions,
                    indication = null,
                    onClickLabel = changeOutput,
                    role = Role.Button,
                ) {
                    media.openOutputSwitcher(expandable)
                    onOpened()
                }
                .semantics { contentDescription = media.outputName ?: changeOutput },
    ) {
        Expandable(
            expandable = expandable,
            controller = rememberExpandableController(colors.primary, OutputChipShape),
            defaultMinSize = false,
            modifier = Modifier.pressable(interactions),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier.clip(OutputChipShape)
                        .background(colors.primary)
                        .indication(interactions, ripple(color = colors.onPrimary))
                        .padding(horizontal = 8.dp, vertical = 4.dp),
            ) {
                MaterialIcon(
                    media.outputIcon?.let { rememberDrawablePainter(it) }
                        ?: painterResource(R.drawable.ic_media_home_devices),
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.size(16.dp),
                )
                if (media.outputName != null) {
                    Text(
                        media.outputName,
                        style = MaterialTheme.typography.labelMedium,
                        color = colors.onPrimary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 4.dp),
                    )
                }
            }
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
