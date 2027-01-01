/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.util.lerp
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Fixed measurements of the current display, in pixels. */
data class NowBarMetrics(
    val windowWidth: Int,
    val horizontalMargin: Float,
    val centerX: Float,
    /** Top of the compact capsule. */
    val top: Float,
    val statusBarHeight: Int,
    /** Height of the resting capsule and diameter of the bead. */
    val rowHeight: Float,
    /** What a second line adds to the resting capsule. */
    val secondLineHeight: Float,
    /** Width of the camera the resting content has to stay clear of, or 0. */
    val cutoutWidth: Int,
    val maxCompactWidth: Int,
    /** Like [maxCompactWidth], for the rare capsule that has to spell something out. */
    val maxTitledWidth: Int,
    val expandedWidth: Int,
    val expandedRadius: Float,
    /** How far the camera reaches into the capsule from its top, or 0. */
    val cameraInset: Float,
    val beadGap: Float,
    val density: Float,
    val isRtl: Boolean,
)

/**
 * All motion of NowBar.
 *
 * The outline is a function of a few independent springs, never of keyframes: each can be grabbed,
 * retargeted or thrown at any time and carries its velocity along. Values are only read while
 * drawing, so a running animation neither recomposes nor lays out anything.
 */
@Stable
class NowBarMotion(private val scope: CoroutineScope, metrics: NowBarMetrics) {

    var metrics by mutableStateOf(metrics)

    /** Whether the capsule is expanded or on its way there. */
    var isExpanded by mutableStateOf(false)
        private set

    /** Whether a finger is down on the capsule. */
    var isTouched by mutableStateOf(false)
        private set

    /** 0 while hidden inside the camera, 1 when out. */
    private val presence = Animatable(0f)

    // Width leads and height follows when expanding.
    private val spread = Animatable(0f)
    private val drop = Animatable(0f)

    private val compactWidth = Animatable(metrics.rowHeight)
    private val expandedHeight = Animatable(metrics.rowHeight * 3)
    private val bead = Animatable(0f)
    private val press = Animatable(0f)
    private val slide = Animatable(0f)
    private val bulge = Animatable(0f)

    /** How far the resting capsule has swollen to hold a second line, 0..1 plus overshoot. */
    val swell: Float
        get() = bulge.value.coerceAtLeast(0f)

    val isSwollen: Boolean
        get() = bulge.value > 0.002f || bulge.targetValue > 0f

    val expansion: Float
        get() = drop.value.coerceIn(0f, 1f)

    /** How far the content of the open panel has come into focus. */
    val reveal: Float
        get() = ((drop.value - 0.3f) / 0.6f).coerceIn(0f, 1f)

    /** Middle of the heading's text, from the top of the heading. Everything beside it aligns. */
    var headingCenter by mutableFloatStateOf(0f)

    /** Where the open panel parts into two blocks, from its top, or 0 if it stays whole. */
    var splitAt by mutableFloatStateOf(0f)

    /** How far the blocks have come apart, 0..1 plus overshoot. */
    val split: Float
        get() = if (splitAt > 0f) ((drop.value - 0.62f) / 0.38f).coerceAtLeast(0f) else 0f

    /** How far the panel's lower edge is from where it will rest; positive while it overshoots. */
    val sag: Float
        get() = (drop.value - 1f) * travel

    /** How far the content has been dragged sideways, in pixels. */
    val slideOffset: Float
        get() = slide.value

    val beadPresence: Float
        get() = (bead.value * (1f - drop.value * 2.5f)).coerceIn(0f, 1.1f)

    val alpha: Float
        get() = (presence.value * 2.5f).coerceIn(0f, 1f)

    val width: Float
        get() {
            val compact = lerp(metrics.rowHeight, compactWidth.value, presence.value)
            val swell = press.value * 7f * metrics.density * (1f - expansion)
            // A fast drop pulls the sides in a little, and landing lets them out again.
            val pull = (drop.velocity * 0.007f).coerceIn(-0.035f, 0.035f)
            val width = lerp(compact, metrics.expandedWidth.toFloat(), spread.value) + swell
            // Leave the margin some give, or the sides would hit a wall when the panel lands.
            val availableWidth =
                2f *
                    (minOf(centerX, metrics.windowWidth - centerX) -
                        metrics.horizontalMargin * 0.35f)
            return (width * (1f - pull))
                .coerceAtLeast(metrics.rowHeight * 0.6f)
                .coerceAtMost(availableWidth.coerceAtLeast(0f))
        }

    val height: Float
        get() {
            val swell = press.value * 2.5f * metrics.density * (1f - expansion)
            val scale = lerp(0.5f, 1f, presence.value.coerceAtMost(1f))
            val resting = metrics.rowHeight + bulge.value * metrics.secondLineHeight
            return (lerp(resting, expandedHeight.value, drop.value) * scale + swell)
                .coerceAtLeast(metrics.rowHeight * 0.45f)
        }

    val centerX: Float
        get() = metrics.centerX + slide.value * 0.1f

    /** Stays put while the capsule opens: the panel grows out of the camera. */
    val top: Float
        get() = metrics.top + (metrics.rowHeight - height).coerceAtLeast(0f) / 2f

    val radius: Float
        get() = minOf(height / 2f, lerp(height / 2f, metrics.expandedRadius, expansion))

    /** Whether the capsule needs more room than the status bar offers. */
    val needsTallWindow: Boolean
        get() = isTouched || isExpanded || drop.value > 0.002f || isSwollen

    val isGone: Boolean
        get() = presence.value <= 0.01f && presence.targetValue == 0f

    fun beadCenterX(center: Float = centerX, halfWidth: Float = width / 2f): Float {
        val radius = metrics.rowHeight / 2f
        // Travels from inside the end of the capsule to beside it.
        val offset = halfWidth - radius + (2f * radius + metrics.beadGap) * beadPresence
        return if (metrics.isRtl) center - offset else center + offset
    }

    fun show() = animate { presence.animateTo(1f, spring(0.62f, 420f)) }

    fun hide() {
        isExpanded = false
        animate {
            launch { drop.animateTo(0f, spring(0.95f, 700f)) }
            launch { spread.animateTo(0f, spring(0.95f, 700f)) }
            launch { bead.animateTo(0f, spring(1f, 900f)) }
            presence.animateTo(0f, spring(1f, 520f))
        }
    }

    /** [velocity] is in expansions per second; by default the current motion carries on. */
    fun expand(velocity: Float? = null) {
        isExpanded = true
        animate {
            launch { spread.animateTo(1f, spring(0.7f, 330f), velocity ?: spread.velocity) }
            launch { drop.animateTo(1f, spring(0.66f, 210f), velocity ?: drop.velocity) }
        }
    }

    fun collapse(velocity: Float? = null) {
        isExpanded = false
        animate {
            // The sides snap past their rest and back, as if the camera pulled the panel in.
            launch { drop.animateTo(0f, spring(0.8f, 360f), velocity ?: drop.velocity) }
            launch { spread.animateTo(0f, spring(0.68f, 270f), velocity ?: spread.velocity) }
        }
    }

    /** Pulls the capsule to [fraction] of its expansion, with resistance beyond either end. */
    fun dragExpansionTo(fraction: Float) = animate {
        val resisted =
            when {
                fraction > 1f -> 1f + resist(fraction - 1f)
                fraction < 0f -> -resist(-fraction)
                else -> fraction
            }
        val inverse = 1f - resisted.coerceIn(0f, 1f)
        spread.snapTo(1f - inverse * inverse + (resisted - 1f).coerceAtLeast(0f) * 0.3f)
        drop.snapTo(resisted)
    }

    /** Pushes the resting capsule back towards the camera. */
    fun dragPresenceTo(fraction: Float) = animate {
        presence.snapTo(fraction.coerceIn(0.35f, 1f))
    }

    fun dragSlideTo(offset: Float) = animate { slide.snapTo(offset) }

    fun releaseSlide() = animate { slide.animateTo(0f, spring(0.68f, 420f)) }

    /** Converts a finger's vertical speed to expansions per second. */
    fun toExpansionVelocity(pixelsPerSecond: Float) = pixelsPerSecond / travel

    /** Height of the open panel at rest. */
    val openHeight: Float
        get() = expandedHeight.targetValue

    /** How far the finger has to move to expand the capsule. */
    val travel: Float
        get() = (expandedHeight.targetValue - metrics.rowHeight).coerceAtLeast(metrics.rowHeight)

    fun touchDown() {
        isTouched = true
        animate { press.animateTo(1f, spring(0.6f, 900f)) }
    }

    fun touchUp() {
        isTouched = false
        animate { press.animateTo(0f, spring(0.42f, 380f)) }
    }

    fun setSwollen(swollen: Boolean) = animate {
        if (swollen) bulge.animateTo(1f, spring(0.6f, 190f))
        else bulge.animateTo(0f, spring(0.8f, 300f))
    }

    fun setBeadVisible(visible: Boolean) = animate {
        bead.animateTo(if (visible) 1f else 0f, spring(0.52f, 150f))
    }

    fun setCompactWidth(width: Int) = animate {
        val target = width.toFloat().coerceAtLeast(metrics.rowHeight)
        if (presence.value < 0.05f) {
            compactWidth.snapTo(target)
        } else {
            compactWidth.animateTo(target, spring(0.62f, 240f))
        }
    }

    fun setExpandedHeight(height: Int) = animate {
        val target = height.toFloat()
        if (drop.value < 0.01f) {
            expandedHeight.snapTo(target)
        } else {
            expandedHeight.animateTo(target, spring(0.8f, 420f))
        }
    }

    /** Where the outline is headed; used for touch, where chasing the animation is pointless. */
    fun touchBounds(outRect: Rect) {
        val slop = (6 * metrics.density).toInt()
        val halfWidth = (if (isExpanded) metrics.expandedWidth.toFloat() else restingWidth) / 2f
        val height =
            if (isExpanded) expandedHeight.targetValue
            else metrics.rowHeight + bulge.targetValue * metrics.secondLineHeight
        val top = metrics.top
        outRect.set(
            (metrics.centerX - halfWidth).toInt() - slop,
            (top.toInt() - slop).coerceAtLeast(0),
            (metrics.centerX + halfWidth).toInt() + slop,
            (top + height).toInt() + slop,
        )
        val beadExtent = (metrics.rowHeight + metrics.beadGap).toInt()
        if (!isExpanded && bead.targetValue > 0f) {
            if (metrics.isRtl) outRect.left -= beadExtent else outRect.right += beadExtent
        }
    }

    val restingWidth: Float
        get() = compactWidth.targetValue

    val isBeadVisible: Boolean
        get() = bead.targetValue > 0f

    /** Undispatched, so that a gesture and the frame that follows it always agree. */
    private fun animate(block: suspend CoroutineScope.() -> Unit) {
        scope.launch(start = CoroutineStart.UNDISPATCHED) { coroutineScope(block) }
    }

    private fun resist(overshoot: Float) = overshoot / (1f + overshoot * 3f) * 0.55f
}
