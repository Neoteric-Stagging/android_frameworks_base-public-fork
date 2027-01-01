/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.graphics.Rect
import android.view.HapticFeedbackConstants
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.SizeTransform
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlurEffect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.TileMode
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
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
import androidx.compose.ui.util.lerp
import com.android.compose.theme.LocalAndroidColorScheme
import com.android.internal.graphics.ColorUtils
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.neoteric.nowbar.data.NowBarFootprint
import com.android.systemui.neoteric.nowbar.domain.NowBarContent
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.resolveSelection
import com.android.systemui.res.R
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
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
    fun onRestingBoundsChanged(footprint: NowBarFootprint?)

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
    sliderHapticsFactory: SliderHapticsViewModel.Factory,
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

    // A new song introduces itself.
    var isIntroducing by remember { mutableStateOf(false) }
    LaunchedEffect(activity.key, activity.title) {
        isIntroducing = false
        if (activity.media?.isPlaying != true || motion.isExpanded) return@LaunchedEffect
        delay(INTRODUCTION_DELAY_MS)
        isIntroducing = true
        delay(INTRODUCTION_MS)
        isIntroducing = false
    }
    LaunchedEffect(isIntroducing) { motion.setSwollen(isIntroducing) }

    val colors = rememberPanelColors(activity)
    val pillColors = rememberPillColors(activity)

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
                        !motion.isExpanded -> expandNow()
                    }
                }

                override fun onLongPress() {
                    if (!motion.isExpanded) {
                        view.performHapticFeedback(HapticFeedbackConstants.LONG_PRESS)
                        openApp()
                    }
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

    Box(modifier.fillMaxSize().nowBarGestures(motion) { listener }) {
        // Only exists while needed, and leaves the composition once collapsed.
        val isExpandedNeeded by remember { derivedStateOf { motion.needsTallWindow } }
        Box(Modifier.fillMaxSize().nowBarSurface(motion, colors, isBlurSupported)) {
            if (isExpandedNeeded) {
                NowBarBackdropLayer(activity.media?.backdrop, motion)
                val effects = remember { NowBarTouchEffects(motion) }
                if (activity.media != null) effects.Layer()
                val playback = rememberPlayback(activity, host.bgDispatcher)
                ActivitySwitcher(
                    activity,
                    isForward,
                    Modifier.placeInCapsule(motion, metrics.expandedWidth, isExact = true) {
                        val reveal = motion.reveal
                        alpha = reveal * motion.alpha
                        translationX = motion.slideOffset
                        // Comes into focus while growing with the panel.
                        transformOrigin = TransformOrigin(0.5f, 0f)
                        val scale = lerp(0.84f, 1f, reveal)
                        scaleX = scale
                        scaleY = scale
                        val blur = (1f - reveal) * 9.dp.toPx()
                        renderEffect =
                            if (blur > 0.5f && reveal > 0f) {
                                BlurEffect(blur, blur, TileMode.Decal)
                            } else {
                                null
                            }
                    },
                ) { shown ->
                    val current = if (shown.key == currentActivity.key) currentActivity else shown
                    NowBarExpanded(
                        activity = current,
                        playback = playback.takeIf { shown.key == currentActivity.key },
                        position = activities.indexOfFirst { it.key == shown.key },
                        count = if (isGlance) 1 else activities.size,
                        motion = motion,
                        effects = effects,
                        colors = colors,
                        sliderHapticsFactory = sliderHapticsFactory,
                        onOpen = current.open?.let { launch ->
                            {
                                launch()
                                motion.collapse()
                                if (isGlance) host.tuck(current)
                            }
                        },
                        onAction = { motion.collapse() },
                        modifier =
                            Modifier.onSizeChanged {
                                if (shown.key == currentActivity.key) {
                                    motion.setExpandedHeight(it.height)
                                }
                            },
                        onHeadingCentered = {
                            if (shown.key == currentActivity.key) motion.headingCenter = it
                        },
                        onSplit = {
                            if (shown.key == currentActivity.key) motion.splitAt = it
                        },
                    )
                }
            }
            CompactLayer(
                activity,
                isGlance,
                isIntroducing,
                isForward,
                metrics,
                motion,
                pillColors,
                onOpen = activity.open,
                onTuck = { host.tuck(activity) }.takeIf { isGlance || activity.canBeTucked },
                onNext = secondary?.let { next -> { switchTo(next, forward = true) } },
            )
            NowBarEmblems(activity, motion, pillColors, colors)
            val isSwollen by remember { derivedStateOf { motion.isSwollen } }
            if (isSwollen) {
                NowBarSecondLine(
                    activity.title,
                    pillColors,
                    Modifier.placeInCapsule(motion, metrics.maxCompactWidth, isExact = true) {
                        val reveal = ((motion.swell - 0.35f) / 0.6f).coerceIn(0f, 1f)
                        val dismissal = (motion.expansion * 5f).coerceIn(0f, 1f)
                        alpha = reveal * (1f - dismissal) * motion.alpha
                        translationY += metrics.rowHeight - (1f - reveal) * 8.dp.toPx()
                        translationX = motion.slideOffset
                    },
                )
            }
        }
        if (secondary != null) BeadContent(secondary, metrics, motion)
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
                if (metrics.top >= metrics.statusBarHeight) return@snapshotFlow null
                val half = motion.restingWidth / 2f
                val bead = if (motion.isBeadVisible) metrics.rowHeight + metrics.beadGap else 0f
                val left = metrics.centerX - half - if (metrics.isRtl) bead else 0f
                val right = metrics.centerX + half + if (metrics.isRtl) 0f else bead
                NowBarFootprint(
                    left.toInt(),
                    right.toInt(),
                    // A narrow panel leaves most of the status bar in view.
                    isCoveringStatusBar =
                        motion.isExpanded && metrics.expandedWidth > metrics.windowWidth * 0.8f,
                )
            }
            .collect(host::onRestingBoundsChanged)
    }
}

@Composable
private fun CompactLayer(
    activity: NowBarActivity,
    isGlance: Boolean,
    isIntroducing: Boolean,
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
        Modifier.placeInCapsule(motion, metrics.maxTitledWidth, isExact = false) {
                val progress = (motion.expansion * 3.2f).coerceIn(0f, 1f)
                alpha = (1f - progress) * motion.alpha
                translationX = motion.slideOffset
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
            isIntroducing = isIntroducing && shown.key == activity.key,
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
) {
    val size = with(LocalDensity.current) { metrics.rowHeight.toDp() }
    Box(
        contentAlignment = Alignment.Center,
        modifier =
            Modifier.size(size).graphicsLayer {
                val presence = motion.beadPresence
                translationX = motion.beadCenterX() - metrics.rowHeight / 2f
                translationY = metrics.top
                alpha = ((presence - 0.4f) / 0.6f).coerceIn(0f, 1f) * motion.alpha
                scaleX = presence
                scaleY = presence
            },
    ) {
        val art = activity.media?.artwork
        if (art != null) {
            Image(
                art,
                contentDescription = null,
                modifier = Modifier.size(22.dp).clip(CircleShape),
                filterQuality = FilterQuality.High,
            )
        } else {
            Glyph(activity, tint = rememberPillColors(activity).accent, size = 17.dp)
        }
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
        content(shown)
    }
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
        ) {
            translationY = motion.top - metrics.top.toInt()
            layer()
        }
    }
}

/** Colors on the open panel. */
@Composable
private fun rememberPanelColors(activity: NowBarActivity): NowBarColors {
    val scheme = MaterialTheme.colorScheme
    val effects = LocalAndroidColorScheme.current
    val backdrop = activity.media?.backdrop
    return remember(activity.accent, backdrop, scheme, effects) {
        val base = effects.surfaceEffect0Fallback
        val themed =
            NowBarColors(
                ink = scheme.onSurface,
                quietInk = scheme.onSurfaceVariant,
                accent = activity.accent?.readableOn(base, scheme.onSurface) ?: scheme.primary,
                primary = scheme.primary,
                onPrimary = scheme.onPrimary,
                error = scheme.error,
                onError = scheme.onError,
                wash = effects.surfaceEffect2,
                surface = effects.surfaceEffect0,
                opaqueSurface = base,
            )
        if (backdrop == null) return@remember themed
        // On a picture, colors have to come from that picture.
        val scrim = Color(backdrop.scrim).copy(alpha = 1f)
        themed.copy(
            ink = Color.White,
            quietInk = Color.White.copy(alpha = 0.8f),
            accent = Color(backdrop.primary),
            primary = Color(backdrop.primary),
            onPrimary = Color(backdrop.onPrimary),
            wash = Color.White.copy(alpha = 0.16f),
            surface = scrim,
            opaqueSurface = scrim,
        )
    }
}

/** Colors on the resting capsule, which is black in any theme. */
@Composable
private fun rememberPillColors(activity: NowBarActivity): NowBarColors {
    val panel = rememberPanelColors(activity)
    return remember(activity.accent, panel) {
        val accent = activity.accent ?: panel.accent.toArgb()
        panel.copy(
            ink = Color.White,
            quietInk = Color.White.copy(alpha = 0.72f),
            accent = accent.readableOn(Color.Black, Color.White),
            wash = Color.White.copy(alpha = 0.15f),
        )
    }
}

/** Lets a changing title and cover settle first. */
private const val INTRODUCTION_DELAY_MS = 350L
private const val INTRODUCTION_MS = 4_200L

/** This color, moved towards [ink] until it can be told apart from [background]. */
private fun Int.readableOn(background: Color, ink: Color): Color {
    var result = this
    for (step in 1..10) {
        if (ColorUtils.calculateContrast(result, background.toArgb()) >= 3.5) break
        result = ColorUtils.blendARGB(this, ink.toArgb(), step / 10f)
    }
    return Color(result)
}
