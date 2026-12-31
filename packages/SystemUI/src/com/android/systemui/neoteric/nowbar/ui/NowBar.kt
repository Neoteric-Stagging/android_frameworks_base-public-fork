/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.graphics.Rect
import android.view.HapticFeedbackConstants
import android.view.View
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.dp
import com.android.internal.graphics.ColorUtils
import com.android.systemui.neoteric.nowbar.domain.NowBarContent
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.resolveSelection
import com.android.systemui.res.R
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first

/** What NowBar needs from the window it lives in, and from the rest of the feature. */
interface NowBarHost {
    val bgDispatcher: CoroutineDispatcher

    /** Emits when the user touches anything but NowBar. */
    val outsideTouches: Flow<Unit>

    fun setTallWindow(isTall: Boolean)

    fun setTouchBounds(bounds: Rect)

    /** Called with the extent of the resting capsule. */
    fun onRestingBoundsChanged(left: Int, right: Int)

    /** The exit animation finished and nothing is on screen anymore. */
    fun onGone()

    fun tuck(activity: NowBarActivity)

    fun holdGlance(held: Boolean)
}

@Composable
fun NowBar(
    content: NowBarContent,
    metrics: NowBarMetrics,
    isBlurSupported: Boolean,
    host: NowBarHost,
    modifier: Modifier = Modifier,
) {
    val scope = rememberCoroutineScope()
    val motion = remember { NowBarMotion(scope, metrics) }
    SideEffect { motion.metrics = metrics }

    var selectedKey by remember { mutableStateOf<String?>(null) }
    var topKeyWhenSelected by remember { mutableStateOf<String?>(null) }
    var isForward by remember { mutableStateOf(true) }
    // Keeps what was there while the capsule animates out.
    var displayed by remember { mutableStateOf<NowBarActivity?>(null) }

    val activities = content.activities
    val selected = resolveSelection(activities, selectedKey, topKeyWhenSelected)
    // Don't replace what the user is looking at with an announcement.
    val glance =
        content.glance?.takeUnless { motion.isExpanded && displayed?.key != it.key }
    val presented = glance ?: selected
    if (presented != null && presented != displayed) displayed = presented
    val activity = displayed
    val isGlance = glance != null
    val secondary = activities.firstOrNull { it.key != presented?.key }

    val view = LocalView.current

    fun switchTo(target: NowBarActivity, forward: Boolean) {
        isForward = forward
        topKeyWhenSelected = activities.firstOrNull()?.key
        selectedKey = target.key
        if (isGlance) content.glance?.let(host::tuck)
    }

    NowBarEffects(motion, presented, secondary != null, host)

    if (activity == null) return

    val colors = rememberColors(activity)
    val playback =
        rememberPlayback(activity, motion.isExpanded, motion.restingWidth, host.bgDispatcher)
    val level = activity.level ?: playback?.fraction
    LaunchedEffect(level) { motion.setLevel(level) }

    val currentActivity by rememberUpdatedState(activity)
    val listener by
        rememberUpdatedState(
            object : NowBarGestureListener {
                override val canSwitch = activities.size > 1 && !isGlance
                override val canTuck = isGlance || activity.canBeTucked

                override fun onTap(position: Offset) {
                    val isOnBead =
                        !motion.isExpanded &&
                            motion.isBeadVisible &&
                            abs(position.x - motion.beadCenterX()) < metrics.rowHeight / 2f + 1
                    when {
                        isOnBead && secondary != null -> {
                            view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                            switchTo(secondary, forward = true)
                        }
                        motion.isExpanded -> openApp()
                        else -> expandNow()
                    }
                }

                override fun onLongPress() {
                    view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                    openApp()
                }

                override fun onThresholdCrossed() {
                    view.performHapticFeedback(HapticFeedbackConstants.CLOCK_TICK)
                }

                override fun onExpand(velocity: Float) = motion.expand(velocity)

                override fun onCollapse(velocity: Float) = motion.collapse(velocity)

                override fun onSwitch(forward: Boolean) {
                    val index = activities.indexOfFirst { it.key == activity.key }
                    if (index < 0) return
                    val step = if (forward) 1 else -1
                    switchTo(activities[(index + step).mod(activities.size)], forward)
                }

                override fun onTuck() {
                    view.performHapticFeedback(HapticFeedbackConstants.GESTURE_END)
                    host.tuck(activity)
                    // Either the next activity takes over or NowBar hides; both start from here.
                    motion.show()
                }

                fun expandNow() {
                    view.performHapticFeedback(HapticFeedbackConstants.CONTEXT_CLICK)
                    motion.expand()
                }

                fun openApp() {
                    val launch = activity.open
                    if (launch != null) {
                        launch()
                        motion.collapse()
                    } else if (!motion.isExpanded) {
                        motion.expand()
                    }
                    if (isGlance && launch != null) host.tuck(activity)
                }
            }
        )

    Box(
        modifier
            .fillMaxSize()
            .liquidGlass(motion, colors, view, isBlurSupported)
            .nowBarGestures(motion) { listener }
    ) {
        // Only exists while needed, and leaves the composition once collapsed.
        val isExpandedNeeded by remember { derivedStateOf { motion.needsTallWindow } }
        Box(Modifier.fillMaxSize().clipToCapsule(motion)) {
            if (isExpandedNeeded) {
                ActivitySwitcher(
                    activity,
                    isForward,
                    Modifier.placeInCapsule(motion, metrics.expandedWidth, isExact = true) {
                        alpha = if (motion.expansion > 0.05f) 1f else 0f
                        translationX = motion.slideOffset
                    },
                ) { shown ->
                    val current = if (shown.key == currentActivity.key) currentActivity else shown
                    NowBarExpanded(
                        activity = current,
                        playback = playback.takeIf { shown.key == currentActivity.key },
                        position = activities.indexOfFirst { it.key == shown.key },
                        count = if (isGlance) 1 else activities.size,
                        metrics = metrics,
                        motion = motion,
                        colors = colors,
                        onAction = { if (current.media == null) motion.collapse() },
                        modifier = Modifier.onSizeChanged { motion.setExpandedHeight(it.height) },
                    )
                }
            }
            CompactLayer(
                activity,
                isGlance,
                isForward,
                metrics,
                motion,
                colors,
                onOpen = activity.open,
                onTuck = { host.tuck(activity) }.takeIf { isGlance || activity.canBeTucked },
                onNext = secondary?.let { next -> { switchTo(next, forward = true) } },
            )
        }
        if (secondary != null) BeadContent(secondary, metrics, motion, colors)
    }
}

/** Connects the motion to the content and to the window. */
@Composable
private fun NowBarEffects(
    motion: NowBarMotion,
    presented: NowBarActivity?,
    hasSecondary: Boolean,
    host: NowBarHost,
) {
    val isPresent = presented != null
    LaunchedEffect(isPresent) {
        if (isPresent) {
            motion.show()
        } else {
            motion.hide()
            snapshotFlow { motion.isGone }.first { it }
            host.onGone()
        }
    }
    LaunchedEffect(hasSecondary && isPresent) { motion.setBeadVisible(hasSecondary && isPresent) }
    LaunchedEffect(Unit) { host.outsideTouches.collect { if (motion.isExpanded) motion.collapse() } }
    LaunchedEffect(Unit) { snapshotFlow { motion.needsTallWindow }.collect(host::setTallWindow) }
    LaunchedEffect(Unit) {
        snapshotFlow { motion.isExpanded || motion.isTouched }.collect(host::holdGlance)
    }
    LaunchedEffect(Unit) {
        // A new instance per change; snapshotFlow compares them by value.
        snapshotFlow { Rect().also(motion::touchBounds) }.collect(host::setTouchBounds)
    }
    LaunchedEffect(Unit) {
        snapshotFlow {
                val metrics = motion.metrics
                val half = motion.restingWidth / 2f
                val bead = if (motion.isBeadVisible) metrics.rowHeight + metrics.beadGap else 0f
                val left = metrics.centerX - half - if (metrics.isRtl) bead else 0f
                val right = metrics.centerX + half + if (metrics.isRtl) 0f else bead
                left.toInt() to right.toInt()
            }
            .collect { (left, right) -> host.onRestingBoundsChanged(left, right) }
    }
}

@Composable
private fun CompactLayer(
    activity: NowBarActivity,
    isGlance: Boolean,
    isForward: Boolean,
    metrics: NowBarMetrics,
    motion: NowBarMotion,
    colors: NowBarColors,
    onOpen: (() -> Unit)?,
    onTuck: (() -> Unit)?,
    onNext: (() -> Unit)?,
) {
    val rowHeight = with(LocalDensity.current) { metrics.rowHeight.toDp() }
    val expandLabel = stringResource(R.string.now_bar_expand)
    val collapseLabel = stringResource(R.string.now_bar_collapse)
    val openLabel = stringResource(R.string.now_bar_open)
    val hideLabel = stringResource(R.string.now_bar_hide)
    val nextLabel = stringResource(R.string.now_bar_next)
    val description = listOfNotNull(activity.source, activity.title).distinct().joinToString()

    fun action(label: String, perform: (() -> Unit)?) =
        perform?.let {
            CustomAccessibilityAction(label) {
                it()
                true
            }
        }

    ActivitySwitcher(
        activity,
        isForward,
        Modifier.placeInCapsule(motion, metrics.maxCompactWidth, isExact = false) {
                val progress = (motion.expansion * 3.2f).coerceIn(0f, 1f)
                alpha = (1f - progress) * motion.alpha
                translationX = motion.slideOffset
                melt(progress)
            }
            .semantics(mergeDescendants = true) {
                contentDescription = description
                if (isGlance) liveRegion = LiveRegionMode.Polite
                onClick(if (motion.isExpanded) collapseLabel else expandLabel) {
                    if (motion.isExpanded) motion.collapse() else motion.expand()
                    true
                }
                customActions =
                    listOfNotNull(
                        action(openLabel, onOpen),
                        action(nextLabel, onNext),
                        action(hideLabel, onTuck),
                    )
            },
    ) { shown ->
        NowBarCompact(
            activity = if (shown.key == activity.key) activity else shown,
            isGlance = isGlance && shown.key == activity.key,
            metrics = metrics,
            motion = motion,
            colors = colors,
            modifier =
                Modifier.height(rowHeight).onSizeChanged {
                    if (shown.key == activity.key) motion.setCompactWidth(it.width)
                },
        )
    }
}

/** The next activity in line, waiting in its own drop beside the capsule. */
@Composable
private fun BeadContent(
    activity: NowBarActivity,
    metrics: NowBarMetrics,
    motion: NowBarMotion,
    colors: NowBarColors,
) {
    val size = with(LocalDensity.current) { metrics.rowHeight.toDp() }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier.size(size).graphicsLayer {
                val presence = motion.beadPresence
                translationX = motion.beadCenterX() - metrics.rowHeight / 2f
                translationY = metrics.top
                alpha = ((presence - 0.4f) / 0.6f).coerceIn(0f, 1f)
                scaleX = presence
                scaleY = presence
            },
    ) {
        Glyph(activity, tint = colors.ink, size = 15.dp)
    }
}

/** Dissolves one activity into another. Updates of the same activity pass straight through. */
@Composable
private fun ActivitySwitcher(
    activity: NowBarActivity,
    isForward: Boolean,
    modifier: Modifier,
    content: @Composable (NowBarActivity) -> Unit,
) {
    AnimatedContent(
        targetState = activity,
        contentKey = { it.key },
        contentAlignment = Alignment.TopCenter,
        transitionSpec = {
            val direction = if (isForward) 1 else -1
            (fadeIn(spring(1f, 380f)) +
                    scaleIn(spring(0.7f, 420f), initialScale = 0.86f) +
                    slideInHorizontally(spring(0.8f, 420f)) { it / 5 * direction })
                .togetherWith(
                    fadeOut(spring(1f, 900f)) +
                        scaleOut(spring(1f, 700f), targetScale = 0.9f) +
                        slideOutHorizontally(spring(1f, 700f)) { -it / 5 * direction }
                )
                // The capsule itself does the resizing.
                .using(SizeTransform(clip = false) { _, _ -> snap() })
        },
        modifier = modifier,
        label = "NowBarActivity",
    ) { shown ->
        Box(meltOnTransition()) { content(shown) }
    }
}

/** Blurs content while it enters or leaves, so that it seems to form out of the glass. */
@Composable
private fun AnimatedVisibilityScope.meltOnTransition(): Modifier {
    val amount =
        transition.animateFloat({ spring(1f, 420f) }, label = "melt") { state ->
            if (state == EnterExitState.Visible) 0f else 1f
        }
    return Modifier.graphicsLayer { melt(amount.value) }
}

private fun GraphicsLayerScope.melt(amount: Float) {
    val radius = amount * 9.dp.toPx()
    renderEffect = if (radius > 0.5f) BlurEffect(radius, radius, TileMode.Decal) else null
}

/**
 * Places content at the top center of the capsule, measured for the state it belongs to rather than
 * for the size the capsule currently has.
 */
private fun Modifier.placeInCapsule(
    motion: NowBarMotion,
    width: Int,
    isExact: Boolean,
    layer: GraphicsLayerScope.() -> Unit,
) = layout { measurable, constraints ->
    val placeable =
        measurable.measure(Constraints(minWidth = if (isExact) width else 0, maxWidth = width))
    layout(constraints.maxWidth, constraints.maxHeight) {
        val metrics = motion.metrics
        placeable.placeWithLayer(
            (metrics.centerX - placeable.width / 2f).toInt(),
            metrics.top.toInt(),
            layerBlock = layer,
        )
    }
}

private fun Modifier.clipToCapsule(motion: NowBarMotion) = drawWithCache {
    val path = Path()
    onDrawWithContent {
        val halfWidth = motion.width / 2f
        val center = motion.centerX
        path.rewind()
        path.addRoundRect(
            RoundRect(
                center - halfWidth,
                motion.top,
                center + halfWidth,
                motion.top + motion.height,
                CornerRadius(motion.radius),
            )
        )
        clipPath(path) { this@onDrawWithContent.drawContent() }
    }
}

@Composable
private fun Modifier.liquidGlass(
    motion: NowBarMotion,
    colors: NowBarColors,
    view: View,
    isBlurSupported: Boolean,
): Modifier {
    val density = LocalDensity.current
    val glass = remember(density) { LiquidGlass(density.density) }
    val frame = remember { LiquidGlass.Frame() }
    var hasBlur by remember { mutableStateOf(false) }
    DisposableEffect(glass, isBlurSupported) {
        if (isBlurSupported) {
            glass.attachBlur(view, with(density) { 22.dp.roundToPx() })
            hasBlur = true
        }
        onDispose {
            glass.detachBlur()
            hasBlur = false
        }
    }
    val opacity =
        when {
            !hasBlur -> 0.96f
            isSystemInDarkTheme() -> 0.58f
            else -> 0.68f
        }
    val tint = MaterialTheme.colorScheme.surfaceContainer.copy(alpha = opacity)
    return drawBehind {
        glass.setColors(tint.toArgb(), colors.accent.toArgb())
        motion.fill(frame)
        glass.draw(drawContext.canvas.nativeCanvas, frame)
    }
}

@Composable
private fun rememberColors(activity: NowBarActivity): NowBarColors {
    val scheme = MaterialTheme.colorScheme
    return remember(activity.accent, scheme) {
        val surface = scheme.surfaceContainer.toArgb()
        // Apps choose colors for their own background, which may not work on ours.
        val accent =
            activity.accent?.let { Color(legibleOn(surface, it, isDark = surface.isDark())) }
                ?: scheme.primary
        NowBarColors(ink = scheme.onSurface, accent = accent, onAccent = accent.contrastingInk())
    }
}

private fun Int.isDark() = ColorUtils.calculateLuminance(this) < 0.5

/** Moves [color] towards white or black until it has enough contrast with [surface]. */
private fun legibleOn(surface: Int, color: Int, isDark: Boolean): Int {
    val target = if (isDark) android.graphics.Color.WHITE else android.graphics.Color.BLACK
    var result = color
    var ratio = 0f
    while (ColorUtils.calculateContrast(result, surface) < MIN_CONTRAST && ratio < 1f) {
        ratio += 0.1f
        result = ColorUtils.blendARGB(color, target, ratio)
    }
    return result
}

private const val MIN_CONTRAST = 4.0
