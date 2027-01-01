/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon as MaterialIcon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SliderDefaults
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.TextUnit
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.android.compose.animation.Expandable
import com.android.systemui.common.ui.compose.Icon
import com.android.systemui.flashlight.ui.composable.VerticalFlashlightSlider
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.neoteric.nowbar.shared.NowBarAction
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity.Rank
import com.android.systemui.neoteric.nowbar.shared.NowBarMedia
import com.android.systemui.neoteric.nowbar.shared.NowBarTorchStrength
import com.android.systemui.res.R
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel.Content
import com.android.systemui.statusbar.chips.ui.viewmodel.formatTimeRemainingData
import com.android.systemui.statusbar.chips.ui.viewmodel.rememberChronometerState
import com.android.systemui.statusbar.chips.ui.viewmodel.rememberTimeRemainingState
import com.android.systemui.statusbar.chips.ui.viewmodel.toFormatter
import java.text.NumberFormat

/** Distance from the edge of the open panel to its content, on all sides. */
val PanelPadding = 18.dp

/** The theme's colors in the roles NowBar has for them. */
@Immutable
data class NowBarColors(
    val ink: Color,
    val quietInk: Color,
    /** Belongs to the activity: a recording is red in any theme. */
    val accent: Color,
    val primary: Color,
    val onPrimary: Color,
    val error: Color,
    val onError: Color,
    /** Container of secondary elements. */
    val wash: Color,
    /** Translucent, for use over blur. */
    val surface: Color,
    val opaqueSurface: Color,
)

/**
 * The resting capsule: a picture on one side of the camera, a live value on the other.
 *
 * The picture and the waveform are [NowBarEmblems]; this only keeps their places.
 */
@Composable
fun NowBarCompact(
    activity: NowBarActivity,
    isGlance: Boolean,
    isIntroducing: Boolean,
    metrics: NowBarMetrics,
    motion: NowBarMotion,
    colors: NowBarColors,
    modifier: Modifier = Modifier,
) {
    val metric = metricText(activity.metric)
    val number = metric ?: activity.levelText()
    val isNumber = number != null
    // A glance that isn't about a number is about what it says.
    val value = number ?: activity.text.takeIf { isGlance }
    val showsRing = activity.rank == Rank.Task && metric == null && activity.level != null
    val showTitle = isGlance || (value == null && activity.media == null)
    val style = panelText(14.sp, FontWeight.SemiBold).tabular()

    // Both sides stay with their end of the capsule while it stretches.
    val stretch = { (motion.width - motion.restingWidth) / 2f }
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f

    StraddlingRow(
        gap = metrics.cutoutWidth,
        // The line below needs the width; this keeps the status bar clear of it.
        minWidth = if (isIntroducing) metrics.maxCompactWidth else 0,
        maxWidth = if (showTitle) metrics.maxTitledWidth else metrics.maxCompactWidth,
        modifier = modifier,
        leading = {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier.graphicsLayer { translationX = -stretch() * direction },
            ) {
                // Without a title, some air towards the camera gives the capsule its length.
                Spacer(
                    Modifier.width(activity.restingEmblemExtent + if (showTitle) 6.dp else 12.dp)
                )
                AnimatedVisibility(
                    showTitle,
                    // The capsule has to make room first.
                    enter = fadeIn(tween(220, delayMillis = 110)),
                    exit = fadeOut(tween(110)),
                ) {
                    Text(
                        activity.title,
                        style = style,
                        color = colors.ink,
                        maxLines = 1,
                        modifier =
                            Modifier.padding(end = 4.dp)
                                .basicMarquee(iterations = 1, initialDelayMillis = 1_000),
                    )
                }
            }
        },
        trailing = {
            Box(
                contentAlignment = Alignment.CenterEnd,
                modifier = Modifier.graphicsLayer { translationX = stretch() * direction },
            ) {
                when {
                    activity.media != null -> Spacer(Modifier.width(RestingWaveExtent))
                    showsRing ->
                        ProgressRing(
                            activity.level ?: 0f,
                            colors.accent,
                            colors.accent.copy(alpha = 0.28f),
                            Modifier.padding(end = 9.dp).size(18.dp),
                        )
                    value != null ->
                        Text(
                            value,
                            style = style,
                            color = if (isNumber) colors.accent else colors.ink,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(end = 12.dp),
                        )
                }
            }
        },
    )
}

/** What a song calls itself, below the camera. */
@Composable
fun NowBarSecondLine(text: String, colors: NowBarColors, modifier: Modifier = Modifier) {
    Text(
        text,
        style = panelText(13.5.sp, FontWeight.SemiBold),
        color = colors.ink,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        modifier = modifier.padding(horizontal = 16.dp),
    )
}

/**
 * Lays out [leading] and [trailing] on either side of the camera, giving both the same width so
 * that the camera stays in the middle. Without a camera they simply share the space.
 */
@Composable
private fun StraddlingRow(
    gap: Int,
    minWidth: Int,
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
        val needed =
            if (gap > 0) {
                2 * maxOf(startPlaceable.width, endPlaceable.width) + spacing
            } else {
                startPlaceable.width + endPlaceable.width + spacing
            }
        val width = needed.coerceAtLeast(minWidth)
        layout(width, height) {
            startPlaceable.placeRelative(0, (height - startPlaceable.height) / 2)
            endPlaceable.placeRelative(
                width - endPlaceable.width,
                (height - endPlaceable.height) / 2,
            )
        }
    }
}

/** The open panel, except for its [NowBarEmblems]. */
@Composable
fun NowBarExpanded(
    activity: NowBarActivity,
    playback: Playback?,
    position: Int,
    count: Int,
    motion: NowBarMotion,
    effects: NowBarTouchEffects,
    colors: NowBarColors,
    sliderHapticsFactory: SliderHapticsViewModel.Factory,
    onOpen: (() -> Unit)?,
    onAction: () -> Unit,
    onSplit: (Float) -> Unit,
    onHeadingCentered: (Float) -> Unit,
    modifier: Modifier = Modifier,
) {
    val media = activity.media
    val strength = activity.torchStrength
    var previewLevel by remember { mutableStateOf<Int?>(null) }
    // Answering and hanging up sit next to the caller; everything else gets a row of its own.
    val (callActions, rowActions) =
        activity.actions.partition {
            activity.rank == Rank.Call && it.tone != NowBarAction.Tone.Neutral
        }
    val hasBody =
        media != null || strength != null || activity.level != null || rowActions.isNotEmpty()
    Column(modifier.fillMaxWidth()) {
        if (media != null) {
            PlayerHeading(
                activity,
                media,
                motion,
                colors,
                onOpen,
                onAction,
                onHeadingCentered,
                // A player is one thing. Other panels put their controls in a block of their own.
                Modifier.onSizeChanged { onSplit(0f) }
                    .padding(start = PanelPadding, top = PanelPadding, end = PanelPadding)
                    .padding(bottom = 6.dp),
            )
        } else {
            Heading(
                activity,
                motion,
                colors,
                onOpen,
                onHeadingCentered,
                value = previewLevel?.let { asPercent(it.toFloat() / (strength?.max ?: it)) },
                modifier =
                    Modifier.onSizeChanged { onSplit(if (hasBody) it.height.toFloat() else 0f) }
                        .padding(PanelPadding),
            ) {
                callActions.forEach { CallButton(it, colors, onAction) }
            }
        }
        if (hasBody) {
            Column(
                verticalArrangement = Arrangement.spacedBy(if (media != null) 6.dp else 12.dp),
                modifier =
                    if (media != null) Modifier.padding(PlayerBodyPadding)
                    else Modifier.padding(top = BlockGap).padding(BodyPadding),
            ) {
                if (media != null) {
                    NowBarMediaControls(media, playback, motion, effects, colors)
                } else if (strength != null) {
                    Box(Modifier.hangFromEdge(motion, 0.3f)) {
                        TorchBeam(
                            strength,
                            previewLevel,
                            { previewLevel = it },
                            colors,
                            sliderHapticsFactory,
                        )
                    }
                } else if (activity.level != null) {
                    LevelBar(activity.level, colors, Modifier.hangFromEdge(motion, 0.3f))
                }
                if (rowActions.isNotEmpty()) {
                    ButtonGroup(Modifier.hangFromEdge(motion, 0.5f)) {
                        rowActions.forEachIndexed { index, action ->
                            ActionButton(
                                action,
                                colors,
                                isFirst = index == 0,
                                isLast = index == rowActions.lastIndex,
                                onAction,
                            )
                        }
                    }
                }
                if (count > 1) {
                    PageDots(position, count, colors, Modifier.hangFromEdge(motion, 0.6f))
                }
            }
        } else if (count > 1) {
            PageDots(position, count, colors, Modifier.padding(bottom = 12.dp))
        }
    }
}

/**
 * The heading of a player, arranged like in the shade: the app and the output on one line, on either
 * side of the camera, and below them the song.
 */
@Composable
private fun PlayerHeading(
    activity: NowBarActivity,
    media: NowBarMedia,
    motion: NowBarMotion,
    colors: NowBarColors,
    onOpen: (() -> Unit)?,
    onOutputOpened: () -> Unit,
    onCentered: (Float) -> Unit,
    modifier: Modifier,
) {
    val interactions = remember { MutableInteractionSource() }
    Column(modifier.fillMaxWidth().opens(onOpen, motion, interactions)) {
        // The app's icon is one of the emblems.
        Box(
            Modifier.fillMaxWidth().height(AppIconSize).layout { measurable, constraints ->
                val placeable = measurable.measure(constraints)
                layout(placeable.width, placeable.height) {
                    placeable.place(0, 0)
                    onCentered(placeable.height / 2f)
                }
            },
            contentAlignment = Alignment.CenterEnd,
        ) {
            NowBarOutputChip(
                media,
                colors,
                onOutputOpened,
                // Leaves the middle to the camera.
                Modifier.fillMaxWidth(0.4f).wrapContentWidth(Alignment.End),
            )
        }
        Titles(
            activity.title,
            activity.subtitle(),
            colors,
            maxDetailLines = 1,
            Modifier.hangFromEdge(motion, 0.14f).padding(top = 14.dp).pressable(interactions),
        )
    }
}

/** What this is about. Opens the app, if there is one to open. */
@Composable
private fun Heading(
    activity: NowBarActivity,
    motion: NowBarMotion,
    colors: NowBarColors,
    onOpen: (() -> Unit)?,
    onCentered: (Float) -> Unit,
    value: String?,
    modifier: Modifier,
    trailing: @Composable () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val cameraInset =
        with(LocalDensity.current) { motion.metrics.cameraInset.toDp() - PanelPadding }
            .coerceAtLeast(0.dp)
    val metric = value ?: metricText(activity.metric) ?: activity.levelText()

    Row(modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        Row(Modifier.weight(1f).opens(onOpen, motion, interactions).pressable(interactions)) {
            Spacer(Modifier.size(BadgeSize))
            Titles(
                activity.title,
                activity.subtitle(),
                colors,
                maxDetailLines = 2,
                Modifier.weight(1f)
                    .padding(start = 13.dp)
                    .centerBelow(cameraInset, BadgeSize, onCentered),
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
            modifier =
                Modifier.graphicsLayer { translationY = motion.headingCenter - size.height / 2f },
        ) {
            if (metric != null) {
                Text(
                    metric,
                    style = panelText(24.sp, FontWeight.Medium).tabular(),
                    color = colors.accent,
                    maxLines = 1,
                )
            }
            trailing()
        }
    }
}

private fun NowBarActivity.subtitle(): String? =
    (text?.takeIf { it.isNotBlank() } ?: source).takeUnless { it.isBlank() || it == title }

@Composable
private fun Modifier.opens(
    onOpen: (() -> Unit)?,
    motion: NowBarMotion,
    interactions: MutableInteractionSource,
): Modifier {
    if (onOpen == null) return this
    // The second tap of a double tap on the capsule must not land here.
    val isSettled by remember(motion) {
        derivedStateOf { motion.isExpanded && motion.expansion > 0.9f }
    }
    return clickable(
        interactionSource = interactions,
        indication = null,
        enabled = isSettled,
        onClickLabel = stringResource(R.string.now_bar_open),
        onClick = onOpen,
    )
}

@Composable
private fun Titles(
    title: String,
    subtitle: String?,
    colors: NowBarColors,
    maxDetailLines: Int,
    modifier: Modifier,
) {
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1 else 1
    AnimatedContent(
        targetState = title to subtitle,
        contentKey = { it.first },
        // A new song pushes the old one out, like a record being changed.
        transitionSpec = {
            (fadeIn(spring(1f, 260f)) +
                    slideInHorizontally(spring(0.78f, 260f)) { it / 4 * direction })
                .togetherWith(
                    fadeOut(spring(1f, 900f)) +
                        slideOutHorizontally(spring(1f, 420f)) { -it / 5 * direction }
                )
                .using(SizeTransform(clip = false) { _, _ -> snap() })
        },
        modifier = modifier,
        label = "NowBarTitle",
    ) { (name, detail) ->
        Column(Modifier.fillMaxWidth()) {
            Text(
                name,
                style = panelText(16.sp, FontWeight.SemiBold),
                color = colors.ink,
                maxLines = 1,
                modifier = Modifier.glide(),
            )
            if (detail != null) {
                Text(
                    detail,
                    style = panelText(14.5.sp),
                    color = colors.quietInk,
                    maxLines = maxDetailLines,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.padding(top = 1.dp),
                )
            }
        }
    }
}

/**
 * Lets text that is too long for its line glide past, fading at both ends.
 *
 * The line reaches a little beyond its start. Text only gets there while it moves, so the fade
 * doesn't touch it at rest.
 */
private fun Modifier.glide() =
    layout { measurable, constraints ->
            val lead = GlideLead.roundToPx()
            val width = constraints.maxWidth
            val placeable =
                measurable.measure(
                    constraints.copy(minWidth = width + lead, maxWidth = width + lead)
                )
            layout(width, placeable.height) { placeable.placeRelative(-lead, 0) }
        }
        .graphicsLayer { compositingStrategy = CompositingStrategy.Offscreen }
        .drawWithCache {
            val start = GlideLead.toPx() / size.width
            val end = 18.dp.toPx() / size.width
            val isRtl = layoutDirection == LayoutDirection.Rtl
            val mask =
                Brush.horizontalGradient(
                    0f to Color.Transparent,
                    (if (isRtl) end else start) to Color.Black,
                    1f - (if (isRtl) start else end) to Color.Black,
                    1f to Color.Transparent,
                )
            onDrawWithContent {
                drawContent()
                drawRect(mask, blendMode = BlendMode.DstIn)
            }
        }
        .basicMarquee(
            iterations = Int.MAX_VALUE,
            initialDelayMillis = 1_800,
            repeatDelayMillis = 2_400,
        )
        .padding(start = GlideLead)

private val GlideLead = 10.dp

/**
 * Centers text beside a picture of the given [height], but never higher than [inset]: text runs
 * across the middle of the panel, where the camera is.
 */
private fun Modifier.centerBelow(
    inset: Dp,
    height: Dp,
    onCentered: (Float) -> Unit,
) = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.copy(minHeight = 0))
    val top = maxOf((height.roundToPx() - placeable.height) / 2, inset.roundToPx())
    layout(placeable.width, maxOf(height.roundToPx(), top + placeable.height)) {
        placeable.placeRelative(0, top)
        onCentered(top + placeable.height / 2f)
    }
}

@Composable
private fun TorchBeam(
    strength: NowBarTorchStrength,
    previewLevel: Int?,
    onPreview: (Int?) -> Unit,
    colors: NowBarColors,
    hapticsFactory: SliderHapticsViewModel.Factory,
) {
    val value = previewLevel ?: strength.level
    VerticalFlashlightSlider(
        valueRange = 0..strength.max,
        onValueChange = {
            if (it != value) {
                onPreview(it)
                strength.preview(it)
            }
        },
        onValueChangeFinished = {
            strength.commit(it)
            onPreview(null)
        },
        isEnabled = true,
        levelValue = value,
        hapticsViewModelFactory = hapticsFactory,
        colors =
            SliderDefaults.colors(
                thumbColor = colors.ink,
                activeTrackColor = colors.accent,
                inactiveTrackColor = colors.wash,
            ),
    )
}

@Composable
private fun LevelBar(level: Float, colors: NowBarColors, modifier: Modifier = Modifier) {
    val shown by animateFloatAsState(level, spring(1f, 120f), label = "level")
    val isRtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Canvas(modifier.fillMaxWidth().height(7.dp)) {
        drawLevel(shown, size.height, colors.wash, colors.accent, isRtl)
    }
}

/** A horizontal track, [height] pixels thick and filled up to [fraction]. */
fun DrawScope.drawLevel(
    fraction: Float,
    height: Float,
    track: Color,
    fill: Color,
    isRtl: Boolean,
) {
    val top = (size.height - height) / 2f
    val corner = CornerRadius(height / 2f)
    drawRoundRect(track, Offset(0f, top), Size(size.width, height), corner)
    if (fraction <= 0f) return
    val filled = (size.width * fraction).coerceIn(height, size.width)
    drawRoundRect(
        fill,
        Offset(if (isRtl) size.width - filled else 0f, top),
        Size(filled, height),
        corner,
    )
}

@Composable
private fun CallButton(action: NowBarAction, colors: NowBarColors, onAction: () -> Unit) {
    val interactions = remember { MutableInteractionSource() }
    val isAnswer = action.tone == NowBarAction.Tone.Positive
    Expandable(
        color = if (isAnswer) AnswerGreen else colors.error,
        contentColor = if (isAnswer) Color.White else colors.onError,
        // Told apart by shape as well as by color.
        shape = if (isAnswer) CircleShape else RoundedCornerShape(16.dp),
        onClick = { expandable ->
            action.perform(expandable)
            onAction()
        },
        interactionSource = interactions,
        defaultMinSize = false,
        modifier =
            Modifier.pressable(interactions).size(46.dp).semantics {
                contentDescription = action.label
            },
    ) {
        Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            MaterialIcon(
                painterResource(
                    if (isAnswer) com.android.internal.R.drawable.ic_call_answer
                    else com.android.internal.R.drawable.ic_call_decline
                ),
                contentDescription = null,
                tint = if (isAnswer) Color.White else colors.onError,
                modifier = Modifier.size(26.dp),
            )
        }
    }
}

@Composable
private fun RowScope.ActionButton(
    action: NowBarAction,
    colors: NowBarColors,
    isFirst: Boolean,
    isLast: Boolean,
    onAction: () -> Unit,
) {
    val interactions = remember { MutableInteractionSource() }
    val (container, content) =
        when (action.tone) {
            NowBarAction.Tone.Neutral -> colors.wash to colors.ink
            NowBarAction.Tone.Positive -> colors.primary to colors.onPrimary
            NowBarAction.Tone.Destructive -> colors.error to colors.onError
        }
    Expandable(
        color = container,
        contentColor = content,
        shape = groupShape(interactions, isFirst, isLast),
        onClick = { expandable ->
            action.perform(expandable)
            onAction()
        },
        interactionSource = interactions,
        defaultMinSize = false,
        modifier = Modifier.groupWeight(this, interactions, 1f).fillMaxHeight(),
    ) {
        Box(
            Modifier.fillMaxSize().padding(horizontal = 12.dp),
            contentAlignment = Alignment.Center,
        ) {
            Text(
                action.label,
                style = panelText(14.5.sp, FontWeight.SemiBold),
                color = content,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

/** Buttons that belong together and share their space: a pressed one pushes the others aside. */
@Composable
private fun ButtonGroup(modifier: Modifier = Modifier, content: @Composable RowScope.() -> Unit) {
    Row(
        modifier.fillMaxWidth().height(50.dp),
        horizontalArrangement = Arrangement.spacedBy(BlockGap),
        content = content,
    )
}

@Composable
private fun Modifier.groupWeight(
    scope: RowScope,
    interactions: InteractionSource,
    weight: Float,
): Modifier {
    val isPressed by interactions.collectIsPressedAsState()
    val extra by
        animateFloatAsState(if (isPressed) 0.32f else 0f, spring(0.5f, 600f), label = "weight")
    return with(scope) { this@groupWeight.weight((weight + extra).coerceAtLeast(0.1f)) }
}

/** Round at the ends of the group, nearly square inside it, and tighter while pressed. */
@Composable
private fun groupShape(
    interactions: InteractionSource,
    isFirst: Boolean,
    isLast: Boolean,
): Shape {
    val isPressed by interactions.collectIsPressedAsState()
    val start by corner(isPressed, isFirst)
    val end by corner(isPressed, isLast)
    return RoundedCornerShape(
        topStart = start.coerceAtLeast(0.dp),
        bottomStart = start.coerceAtLeast(0.dp),
        topEnd = end.coerceAtLeast(0.dp),
        bottomEnd = end.coerceAtLeast(0.dp),
    )
}

@Composable
private fun corner(isPressed: Boolean, isRound: Boolean) =
    animateDpAsState(
        if (isPressed) 14.dp else if (isRound) 25.dp else 10.dp,
        spring(0.6f, 500f),
        label = "corner",
    )

/** Which of the running activities is showing. */
@Composable
private fun PageDots(position: Int, count: Int, colors: NowBarColors, modifier: Modifier) {
    Row(
        horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
        modifier = modifier.fillMaxWidth(),
    ) {
        val visible = minOf(count, 5)
        val first = (position - visible / 2).coerceIn(0, count - visible)
        repeat(visible) { offset ->
            val color = if (first + offset == position) colors.ink else colors.ink.copy(alpha = 0.3f)
            Box(Modifier.size(5.dp).background(color, CircleShape))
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

/** How far along or how bright the activity is, if it knows. */
private fun NowBarActivity.levelText(): String? =
    (torchStrength?.let { it.level.toFloat() / it.max } ?: level)?.let(::asPercent)

private fun asPercent(fraction: Float): String = NumberFormat.getPercentInstance().format(fraction)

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

/**
 * Lets a row follow the lower edge of the panel by [share] of its movement, so that rows fan out as
 * the panel opens and swing with it when it lands.
 */
fun Modifier.hangFromEdge(motion: NowBarMotion, share: Float) = graphicsLayer {
    translationY = motion.sag * share
}

@Composable
fun Modifier.pressable(interactions: InteractionSource): Modifier {
    val isPressed by interactions.collectIsPressedAsState()
    val scale =
        animateFloatAsState(if (isPressed) 0.95f else 1f, spring(0.55f, 600f), label = "press")
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}

/** The theme's typeface in the sizes NowBar needs. */
@Composable
fun panelText(size: TextUnit, weight: FontWeight = FontWeight.Medium): TextStyle =
    MaterialTheme.typography.bodyMedium.copy(
        fontSize = size,
        lineHeight = size * 1.25f,
        fontWeight = weight,
        letterSpacing = 0.sp,
    )

/** Digits of equal width, so that ticking timers don't jitter. */
fun TextStyle.tabular() = copy(fontFeatureSettings = "tnum")

/**
 * The heading already keeps its distance. The buttons are as far from the edge below them as from
 * the seek bar's line above them.
 */
private val PlayerBodyPadding = PaddingValues(start = 18.dp, end = 18.dp, bottom = 20.dp)

/** Around the block below the heading. Its buttons are round and need less than text. */
private val BodyPadding = PaddingValues(start = 14.dp, top = 12.dp, end = 14.dp, bottom = 14.dp)

private val AnswerGreen = Color(0xFF2E7D4F)
