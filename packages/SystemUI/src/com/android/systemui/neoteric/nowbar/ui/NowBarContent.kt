/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.text.format.DateUtils
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.horizontalDrag
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon as MaterialIcon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.ProgressBarRangeInfo
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.progressBarRangeInfo
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.setProgress
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.android.compose.animation.Expandable
import com.android.compose.ui.graphics.painter.rememberDrawablePainter
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.media.controls.shared.model.MediaAction
import com.android.systemui.neoteric.nowbar.shared.NowBarAction
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.NowBarMedia
import com.android.systemui.res.R
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel.Content
import com.android.systemui.statusbar.chips.ui.viewmodel.formatTimeRemainingData
import com.android.systemui.statusbar.chips.ui.viewmodel.rememberChronometerState
import com.android.systemui.statusbar.chips.ui.viewmodel.rememberTimeRemainingState
import com.android.systemui.statusbar.chips.ui.viewmodel.toFormatter
import java.text.NumberFormat
import kotlin.math.PI
import kotlin.math.sin

/** Colors of the ink on the glass. */
data class NowBarColors(val ink: Color, val accent: Color, val onAccent: Color) {
    val quietInk = ink.copy(alpha = 0.72f)
    val wash = ink.copy(alpha = 0.10f)
}

/** The resting capsule: a glyph on one side of the camera, a live value on the other. */
@Composable
fun NowBarCompact(
    activity: NowBarActivity,
    isGlance: Boolean,
    metrics: NowBarMetrics,
    motion: NowBarMotion,
    colors: NowBarColors,
    modifier: Modifier = Modifier,
) {
    val metric = metricText(activity.metric)
    val value =
        metric
            ?: activity.level?.let { NumberFormat.getPercentInstance().format(it) }
            // A glance that isn't about a number is about what it says.
            ?: activity.text.takeIf { isGlance }
    val showTitle = isGlance || (value == null && activity.media == null)
    val style = MaterialTheme.typography.labelLarge.tabular()

    // Both sides stay with their end of the capsule while it stretches.
    val stretch = { (motion.width - motion.restingWidth) / 2f }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f

    StraddlingRow(
        gap = metrics.cutoutWidth,
        maxWidth = metrics.maxCompactWidth,
        modifier = modifier,
        leading = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier =
                    Modifier.graphicsLayer { translationX = -stretch() * direction }
                        .padding(start = 7.dp),
            ) {
                val art = activity.media?.artwork
                if (art != null) {
                    Image(art, contentDescription = null, Modifier.size(20.dp).clip(CircleShape))
                } else {
                    Glyph(activity, tint = colors.accent, size = 17.dp)
                }
                if (showTitle) {
                    Text(
                        activity.title,
                        style = style,
                        color = colors.ink,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(start = 6.dp),
                    )
                }
            }
        },
        trailing = {
            Box(
                contentAlignment = Alignment.CenterEnd,
                modifier =
                    Modifier.graphicsLayer { translationX = stretch() * direction }
                        .padding(end = 10.dp),
            ) {
                when {
                    activity.media != null ->
                        Pulse(
                            isPlaying = activity.media.isPlaying,
                            trigger = activity.title,
                            color = colors.accent,
                        )
                    value != null ->
                        Text(
                            value,
                            style = style,
                            color = colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                }
            }
        },
    )
}

/**
 * Lays out [leading] and [trailing] on either side of the camera, giving both the same width so
 * that the camera stays in the middle. Without a camera they simply share the space.
 */
@Composable
private fun StraddlingRow(
    gap: Int,
    maxWidth: Int,
    leading: @Composable () -> Unit,
    trailing: @Composable () -> Unit,
    modifier: Modifier = Modifier,
) {
    Layout(contents = listOf(leading, trailing), modifier = modifier) { (start, end), constraints ->
        val height = constraints.maxHeight
        val spacing = if (gap > 0) gap else 8.dp.roundToPx()
        val available = (maxWidth - spacing).coerceAtLeast(0)
        val side = if (gap > 0) available / 2 else available
        val endPlaceable = end.first().measure(Constraints(maxWidth = side, maxHeight = height))
        val startLimit = if (gap > 0) side else available - endPlaceable.width
        val startPlaceable =
            start.first().measure(Constraints(maxWidth = startLimit, maxHeight = height))
        val width =
            if (gap > 0) {
                2 * maxOf(startPlaceable.width, endPlaceable.width) + spacing
            } else {
                startPlaceable.width + endPlaceable.width + spacing
            }
        layout(width, height) {
            startPlaceable.placeRelative(0, (height - startPlaceable.height) / 2)
            endPlaceable.placeRelative(
                width - endPlaceable.width,
                (height - endPlaceable.height) / 2,
            )
        }
    }
}

/** The expanded capsule. */
@Composable
fun NowBarExpanded(
    activity: NowBarActivity,
    playback: Playback?,
    position: Int,
    count: Int,
    metrics: NowBarMetrics,
    motion: NowBarMotion,
    colors: NowBarColors,
    onAction: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(modifier.fillMaxWidth().padding(horizontal = 18.dp)) {
        Header(activity, metrics, motion, colors, onAction)
        if (activity.media != null) {
            MediaBody(activity, activity.media, playback, motion, colors)
        } else {
            ActivityBody(activity, motion, colors)
        }
        if (activity.actions.isNotEmpty()) {
            Row(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                modifier = Modifier.reveal(motion, 2).padding(top = 14.dp),
            ) {
                activity.actions.forEach { action ->
                    ActionButton(action, colors, onAction, Modifier.weight(1f))
                }
            }
        }
        if (count > 1) {
            Dots(position, count, colors, Modifier.reveal(motion, 3).padding(top = 12.dp))
        }
        Spacer(Modifier.height(if (count > 1) 10.dp else 18.dp))
    }
}

/** Continues the resting capsule: same row, same places, same clearance for the camera. */
@Composable
private fun Header(
    activity: NowBarActivity,
    metrics: NowBarMetrics,
    motion: NowBarMotion,
    colors: NowBarColors,
    onAction: () -> Unit,
) {
    val rowHeight = with(LocalDensity.current) { metrics.rowHeight.toDp() }
    val cutoutWidth = with(LocalDensity.current) { metrics.cutoutWidth.toDp() }
    val style = MaterialTheme.typography.labelMedium.tabular()
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().height(rowHeight).reveal(motion, 0),
    ) {
        val collapseLabel = stringResource(R.string.now_bar_collapse)
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier =
                Modifier.weight(1f).semantics(mergeDescendants = true) {
                    onClick(collapseLabel) {
                        motion.collapse()
                        true
                    }
                },
        ) {
            Glyph(activity, tint = colors.accent, size = 16.dp)
            Text(
                activity.source,
                style = style,
                color = colors.quietInk,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.padding(start = 6.dp),
            )
        }
        Spacer(Modifier.width(cutoutWidth))
        Box(contentAlignment = Alignment.CenterEnd, modifier = Modifier.weight(1f)) {
            val output = activity.media?.outputName
            if (output != null) {
                Expandable(
                    color = Color.Transparent,
                    contentColor = colors.accent,
                    shape = CircleShape,
                    onClick = { expandable ->
                        activity.media?.openOutputSwitcher?.invoke(expandable)
                        onAction()
                    },
                    onClickLabel = stringResource(R.string.now_bar_change_output),
                    defaultMinSize = false,
                ) {
                    Text(
                        output,
                        style = style,
                        color = colors.accent,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                    )
                }
            } else if (activity.level != null) {
                Text(
                    NumberFormat.getPercentInstance().format(activity.level),
                    style = style,
                    color = colors.accent,
                )
            }
        }
    }
}

@Composable
private fun ActivityBody(activity: NowBarActivity, motion: NowBarMotion, colors: NowBarColors) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).reveal(motion, 1),
    ) {
        Column(Modifier.weight(1f)) {
            Text(
                activity.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.ink,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
            )
            if (activity.text != null) {
                Text(
                    activity.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.quietInk,
                    maxLines = 3,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 2.dp),
                )
            }
        }
        metricText(activity.metric)?.let { metric ->
            Text(
                metric,
                style = MaterialTheme.typography.headlineMedium.tabular(),
                fontWeight = FontWeight.Medium,
                color = colors.accent,
                maxLines = 1,
                modifier = Modifier.padding(start = 12.dp).widthIn(max = 150.dp),
            )
        }
    }
}

@Composable
private fun MediaBody(
    activity: NowBarActivity,
    media: NowBarMedia,
    playback: Playback?,
    motion: NowBarMotion,
    colors: NowBarColors,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        modifier = Modifier.fillMaxWidth().padding(top = 8.dp).reveal(motion, 1),
    ) {
        if (media.artwork != null) {
            Image(
                media.artwork,
                contentDescription = null,
                modifier = Modifier.size(52.dp).clip(RoundedCornerShape(16.dp)),
            )
            Spacer(Modifier.width(12.dp))
        }
        Column(Modifier.weight(1f)) {
            Text(
                activity.title,
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                color = colors.ink,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            if (activity.text != null) {
                Text(
                    activity.text,
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.quietInk,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                )
            }
        }
    }
    if (playback != null) {
        SeekRail(playback, colors, Modifier.reveal(motion, 2).padding(top = 8.dp))
    }
    Row(
        horizontalArrangement = Arrangement.SpaceEvenly,
        verticalAlignment = Alignment.CenterVertically,
        modifier =
            Modifier.fillMaxWidth()
                .reveal(motion, 3)
                .padding(top = if (playback != null) 0.dp else 12.dp),
    ) {
        media.previous?.let { TransportButton(it, colors) }
        media.playPause?.let { PlayButton(it, media.isPlaying, colors) }
        media.next?.let { TransportButton(it, colors) }
        media.extra?.let { TransportButton(it, colors) }
    }
}

@Composable
private fun TransportButton(action: MediaAction, colors: NowBarColors) {
    MediaButton(action, Color.Transparent, colors.ink, CircleShape, Modifier.size(48.dp))
}

/** Rounds up while paused and squares off while playing. */
@Composable
private fun PlayButton(action: MediaAction, isPlaying: Boolean, colors: NowBarColors) {
    val corner by
        animateDpAsState(if (isPlaying) 17.dp else 26.dp, spring(0.5f, 380f), label = "corner")
    val width by
        animateDpAsState(if (isPlaying) 64.dp else 52.dp, spring(0.55f, 380f), label = "width")
    MediaButton(
        action,
        colors.accent,
        colors.onAccent,
        RoundedCornerShape(corner.coerceAtLeast(0.dp)),
        Modifier.size(width, 52.dp),
    )
}

@Composable
private fun MediaButton(
    action: MediaAction,
    container: Color,
    content: Color,
    shape: Shape,
    modifier: Modifier,
) {
    val interactions = remember { MutableInteractionSource() }
    val description = action.contentDescription?.toString()
    val run = action.action
    Expandable(
        color = container,
        contentColor = content,
        shape = shape,
        onClick = if (run != null) { _ -> run.run() } else null,
        interactionSource = interactions,
        modifier =
            modifier.pressable(interactions).semantics {
                if (description != null) contentDescription = description
            },
    ) {
        action.icon?.let { icon ->
            MaterialIcon(
                rememberDrawablePainter(icon),
                contentDescription = null,
                tint = if (run != null) content else content.copy(alpha = 0.38f),
                modifier = Modifier.size(24.dp),
            )
        }
    }
}

@Composable
private fun ActionButton(
    action: NowBarAction,
    colors: NowBarColors,
    onAction: () -> Unit,
    modifier: Modifier,
) {
    val interactions = remember { MutableInteractionSource() }
    val scheme = MaterialTheme.colorScheme
    val (container, content) =
        when (action.tone) {
            NowBarAction.Tone.Neutral -> colors.wash to colors.ink
            NowBarAction.Tone.Positive -> colors.accent to colors.onAccent
            NowBarAction.Tone.Destructive -> scheme.error to scheme.onError
        }
    Expandable(
        color = container,
        contentColor = content,
        shape = CircleShape,
        onClick = { expandable ->
            action.perform(expandable)
            onAction()
        },
        interactionSource = interactions,
        modifier = modifier.height(44.dp).pressable(interactions),
    ) {
        Text(
            action.label,
            style = MaterialTheme.typography.labelLarge,
            color = content,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(horizontal = 12.dp),
        )
    }
}

/** Position within the track. Grab it anywhere; the track only moves when let go. */
@Composable
private fun SeekRail(playback: Playback, colors: NowBarColors, modifier: Modifier = Modifier) {
    val current by rememberUpdatedState(playback)
    var scrub by remember { mutableStateOf<Float?>(null) }
    val fraction = scrub ?: playback.fraction
    val thickness by
        animateDpAsState(if (scrub != null) 10.dp else 5.dp, spring(0.5f, 500f), label = "rail")
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    val style = MaterialTheme.typography.labelSmall.tabular()
    val description = stringResource(R.string.now_bar_seek)

    Column(modifier.fillMaxWidth()) {
        Canvas(
            Modifier.fillMaxWidth()
                .height(28.dp)
                .semantics {
                    contentDescription = description
                    progressBarRangeInfo = ProgressBarRangeInfo(fraction, 0f..1f)
                    if (current.canSeek) {
                        setProgress { target ->
                            current.seekTo(target)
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
                        scrub = fractionAt(down.position.x)
                        val completed =
                            horizontalDrag(down.id) { change ->
                                change.consume()
                                scrub = fractionAt(change.position.x)
                            }
                        if (completed) scrub?.let { current.seekTo(it) }
                        scrub = null
                    }
                }
        ) {
            val height = thickness.toPx()
            val top = (size.height - height) / 2f
            val corner = CornerRadius(height / 2f)
            drawRoundRect(colors.wash, Offset(0f, top), Size(size.width, height), corner)
            val filled = (size.width * fraction).coerceAtLeast(height)
            drawRoundRect(
                colors.accent,
                Offset(if (isRtl) size.width - filled else 0f, top),
                Size(filled, height),
                corner,
            )
        }
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            val elapsed = (playback.durationMs * fraction).toLong()
            Text(elapsed.asDuration(), style = style, color = colors.quietInk)
            Text(playback.durationMs.asDuration(), style = style, color = colors.quietInk)
        }
    }
}

/** Which of the running activities is showing. */
@Composable
private fun Dots(position: Int, count: Int, colors: NowBarColors, modifier: Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.CenterHorizontally),
        modifier = modifier.fillMaxWidth(),
    ) {
        repeat(count) { index ->
            val width by
                animateDpAsState(
                    if (index == position) 16.dp else 5.dp,
                    spring(0.6f, 400f),
                    label = "dot",
                )
            Box(
                Modifier.size(width.coerceAtLeast(0.dp), 5.dp)
                    .background(if (index == position) colors.accent else colors.wash, CircleShape)
            )
        }
    }
}

@Composable
fun Glyph(activity: NowBarActivity, tint: Color, size: Dp, modifier: Modifier = Modifier) {
    val icon = activity.icon
    if (icon != null) {
        Icon(icon, modifier.size(size), tint)
    } else {
        Box(modifier.size(size), contentAlignment = Alignment.Center) {
            Box(Modifier.size(size / 2).background(tint, CircleShape))
        }
    }
}

/**
 * Sign of life for playing media.
 *
 * Dances for a moment when playback starts or the track changes, then holds its pose: an endless
 * animation in the status bar would keep the display from ever going idle.
 */
@Composable
private fun Pulse(isPlaying: Boolean, trigger: Any, color: Color) {
    val time = remember { Animatable(0f) }
    val energy by
        animateFloatAsState(if (isPlaying) 1f else 0f, spring(0.7f, 200f), label = "energy")
    LaunchedEffect(isPlaying, trigger) {
        if (isPlaying) {
            time.snapTo(0f)
            time.animateTo(1f, tween(PULSE_MS, easing = LinearEasing))
        }
    }
    Canvas(Modifier.size(16.dp, 14.dp)) {
        val bar = size.width / 7f
        val envelope = 1f - time.value * time.value
        repeat(4) { index ->
            val beat = sin(time.value * 2f * PI.toFloat() * PULSE_BEATS[index] + index)
            val pose = PULSE_POSE[index]
            val level = (pose + beat * envelope * 0.38f).coerceIn(0.2f, 1f)
            val height = (size.height * level * energy).coerceAtLeast(bar)
            drawRoundRect(
                color,
                Offset(index * bar * 2f, (size.height - height) / 2f),
                Size(bar, height),
                CornerRadius(bar / 2f),
            )
        }
    }
}

private const val PULSE_MS = 5_000
private val PULSE_BEATS = floatArrayOf(7f, 10f, 8f, 11f)
private val PULSE_POSE = floatArrayOf(0.5f, 0.85f, 0.65f, 0.4f)

/** Short text for a chip's [content], ticking if it is a timer. Null if there is none. */
@Composable
private fun metricText(content: Content?): String? =
    when (content) {
        null,
        is Content.IconOnly -> null
        is Content.Text -> content.text
        is Content.TextVariants -> content.textVariants.firstOrNull()
        is Content.Countdown ->
            NumberFormat.getIntegerInstance().format(content.secondsUntilStarted)
        is Content.Timer ->
            rememberChronometerState(
                    chronometer = content.value,
                    formatter = content.format.toFormatter(),
                    timeSource = content.timeSource,
                )
                .currentTimeText
        is Content.ShortTimeDelta ->
            rememberTimeRemainingState(content.time, content.timeSource).timeRemainingData?.let {
                formatTimeRemainingData(it)
            }
    }

/** Rises into place as the capsule opens, one element after the other. */
private fun Modifier.reveal(motion: NowBarMotion, order: Int) = graphicsLayer {
    val progress = ((motion.expansion - 0.18f - order * 0.09f) / 0.5f).coerceIn(0f, 1f)
    alpha = progress
    translationY = (1f - progress) * (order + 1) * 9.dp.toPx()
}

@Composable
private fun Modifier.pressable(interactions: InteractionSource): Modifier {
    val isPressed by interactions.collectIsPressedAsState()
    val scale by
        animateFloatAsState(if (isPressed) 0.9f else 1f, spring(0.45f, 700f), label = "press")
    return graphicsLayer {
        scaleX = scale
        scaleY = scale
    }
}

/** Digits of equal width, so that ticking timers don't jitter. */
private fun TextStyle.tabular() = copy(fontFeatureSettings = "tnum")

private fun Long.asDuration(): String = DateUtils.formatElapsedTime(this / 1000)

/** Black or white, whichever reads better on this color. */
fun Color.contrastingInk(): Color = if (luminance() > 0.4f) Color.Black else Color.White
