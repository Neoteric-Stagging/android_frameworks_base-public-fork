/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.FloatState
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.MotionDurationScale
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.util.lerp
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import kotlin.coroutines.coroutineContext
import kotlin.math.sin
import kotlinx.coroutines.delay

/** An element that exists once and travels between its place at rest and in the open panel. */
private class Traveller(val open: DpSize, val restScale: Float, val restInset: Dp, val openInset: Dp)

private val Artwork = Traveller(DpSize(60.dp, 60.dp), 23f / 60f, 7.dp, PanelPadding)
private val Badge = Traveller(DpSize(46.dp, 46.dp), 0.75f, 1.5.dp, PanelPadding)
private val Wave = Traveller(DpSize(25.dp, 21.dp), 0.72f, 10.dp, PanelPadding + 2.dp)

/** Side length of the picture that leads the open panel. */
val NowBarActivity.emblemSize: Dp
    get() = (if (media != null) Artwork else Badge).open.width

/** Room the picture takes at the start of the resting capsule. */
val NowBarActivity.restingEmblemExtent: Dp
    get() = if (media != null) 30.dp else 28.dp

/** Room the waveform takes at the end of the resting capsule. */
val RestingWaveExtent = 28.dp

/**
 * What identifies the activity: its picture and, for media, the waveform.
 *
 * Neither belongs to the resting or the open layout. They move with the outline, which is what makes
 * the two read as one object.
 */
@Composable
fun NowBarEmblems(activity: NowBarActivity, motion: NowBarMotion, colors: NowBarColors) {
    AnimatedContent(
        targetState = activity to colors,
        contentKey = { it.first.key },
        transitionSpec = {
            // This fills the window, whose height changes at once. Animating that would drag the
            // elements along.
            fadeIn(spring(1f, 380f)).togetherWith(fadeOut(spring(1f, 900f))).using(null)
        },
        modifier = Modifier.fillMaxSize(),
        label = "NowBarEmblems",
    ) { (shown, shownColors) ->
        Box(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
            val media = shown.media
            val traveller = if (media != null) Artwork else Badge
            val clock = rememberPlayClock(media?.isPlaying == true)
            Emblem(shown, motion, shownColors, clock, Modifier.travel(traveller, true, motion))
            if (media != null) {
                Waveform(
                    media.isPlaying,
                    shownColors.accent,
                    clock,
                    Modifier.travel(Wave, false, motion),
                )
            }
        }
    }
}

@Composable
private fun Emblem(
    activity: NowBarActivity,
    motion: NowBarMotion,
    colors: NowBarColors,
    clock: FloatState,
    modifier: Modifier,
) {
    val media = activity.media
    if (media == null) {
        Box(
            modifier.drawBehind {
                drawCircle(colors.accent.copy(alpha = 0.2f * motion.expansion))
            },
            contentAlignment = Alignment.Center,
        ) {
            Glyph(activity, colors.accent, 24.dp)
        }
        return
    }
    AnimatedContent(
        media.artwork,
        modifier.graphicsLayer {
            clip = true
            shape = CookieShape(squareness = motion.expansion, turn = clock.floatValue * 0.45f)
        },
        transitionSpec = {
            // The old cover stays underneath, so that the surface never shines through.
            fadeIn(spring(1f, 200f)).togetherWith(ExitTransition.KeepUntilTransitionsFinished)
        },
        label = "Artwork",
    ) { art ->
        if (art != null) {
            // The resting size is a fraction of this; plain filtering would make it shimmer.
            Image(
                art,
                contentDescription = null,
                modifier = Modifier.fillMaxSize(),
                filterQuality = FilterQuality.High,
            )
        } else {
            Box(
                Modifier.fillMaxSize().drawBehind { drawRect(colors.wash) },
                contentAlignment = Alignment.Center,
            ) {
                Glyph(activity, colors.ink, 30.dp)
            }
        }
    }
}

private fun Modifier.travel(traveller: Traveller, isAtStart: Boolean, motion: NowBarMotion) =
    size(traveller.open).graphicsLayer {
        val progress = motion.expansion
        val metrics = motion.metrics
        val scale = lerp(traveller.restScale, 1f, progress)
        val width = size.width * scale
        // A swollen capsule is rounder at the top; keep clear of its corners.
        val restInset = traveller.restInset.toPx() + motion.swell * 7.dp.toPx()
        val inset = lerp(restInset, traveller.openInset.toPx(), progress)
        val isOnLeft = isAtStart != metrics.isRtl
        val halfWidth = motion.width / 2f
        val openCenter = PanelPadding.toPx() + emblemCenter(traveller).toPx()
        val restCenter =
            minOf(motion.height, metrics.rowHeight) / 2f + motion.swell * 4.dp.toPx()

        transformOrigin = TransformOrigin(0f, 0f)
        scaleX = scale
        scaleY = scale
        translationX =
            motion.slideOffset +
                if (isOnLeft) motion.centerX - halfWidth + inset
                else motion.centerX + halfWidth - inset - width
        translationY =
            motion.top + lerp(restCenter, openCenter, progress) - size.height * scale / 2f
        // There is only room for both once the capsule has come out of the camera.
        alpha = if (isAtStart) motion.alpha else ((motion.alpha - 0.5f) * 2f).coerceIn(0f, 1f)
    }

/** The waveform shares its line with the artwork. */
private fun emblemCenter(traveller: Traveller): Dp =
    (if (traveller === Badge) Badge else Artwork).open.height / 2

/** Seconds of playback seen so far; drives everything that moves with the music. */
@Composable
fun rememberPlayClock(isPlaying: Boolean): FloatState {
    val seconds = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(isPlaying) {
        // Hold still if the user removed animations.
        if (!isPlaying || coroutineContext[MotionDurationScale]?.scaleFactor == 0f) {
            return@LaunchedEffect
        }
        val origin = seconds.floatValue
        var start = -1L
        while (true) {
            withFrameNanos { now ->
                if (start < 0L) start = now
                seconds.floatValue = origin + (now - start) / 1e9f
            }
            // These are small. Half the frames look the same and let the display slow down.
            delay(CLOCK_FRAME_GAP_MS)
        }
    }
    return seconds
}

/** Sign of life for playing media; settles into a row of dots while paused. */
@Composable
private fun Waveform(isPlaying: Boolean, color: Color, clock: FloatState, modifier: Modifier) {
    val energy =
        animateFloatAsState(if (isPlaying) 1f else 0f, spring(0.75f, 160f), label = "energy")
    Canvas(modifier) {
        val bar = size.width / (WAVE_WEIGHTS.size * 2 - 1)
        val corner = CornerRadius(bar / 2f)
        val seconds = clock.floatValue
        WAVE_WEIGHTS.forEachIndexed { index, weight ->
            val slow = sin(seconds * WAVE_SLOW[index] + index * 1.9f)
            val fast = sin(seconds * WAVE_FAST[index] + index * 0.8f)
            val level = (0.58f + 0.26f * slow + 0.16f * fast) * weight * energy.value
            val height = (size.height * level).coerceIn(bar, size.height)
            drawRoundRect(
                color,
                Offset(index * bar * 2f, (size.height - height) / 2f),
                Size(bar, height),
                corner,
            )
        }
    }
}

private const val CLOCK_FRAME_GAP_MS = 24L
private val WAVE_WEIGHTS = floatArrayOf(0.62f, 0.9f, 1f, 0.84f, 0.56f)
private val WAVE_SLOW = floatArrayOf(5.1f, 6.7f, 4.3f, 7.3f, 5.9f)
private val WAVE_FAST = floatArrayOf(11.3f, 9.1f, 12.7f, 10.3f, 13.9f)
