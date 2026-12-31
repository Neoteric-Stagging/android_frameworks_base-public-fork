/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.graphics.Rect
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.util.lerp
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.launch

/** Fixed measurements of the current display, in pixels. */
data class NowBarMetrics(
    val windowWidth: Int,
    val centerX: Float,
    /** Top of the capsule in every state. */
    val top: Float,
    /** Height of the resting capsule and diameter of the bead. */
    val rowHeight: Float,
    /** Width of the camera the resting content has to stay clear of, or 0. */
    val cutoutWidth: Int,
    val maxCompactWidth: Int,
    val expandedWidth: Int,
    val expandedRadius: Float,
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

    // Width leads and height follows when expanding, which reads as liquid being poured.
    private val spread = Animatable(0f)
    private val drop = Animatable(0f)

    private val compactWidth = Animatable(metrics.rowHeight)
    private val expandedHeight = Animatable(metrics.rowHeight * 3)
    private val bead = Animatable(0f)
    private val press = Animatable(0f)
    private val slide = Animatable(0f)
    private val level = Animatable(-1f)
    private val slosh = Animatable(0f)
    private val ripple = Animatable(1f)
    private var rippleOrigin = Offset.Zero

    val expansion: Float
        get() = drop.value.coerceIn(0f, 1f)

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
            return (width * (1f - pull)).coerceIn(
                metrics.rowHeight * 0.6f,
                metrics.windowWidth.toFloat(),
            )
        }

    val height: Float
        get() {
            val swell = press.value * 2.5f * metrics.density * (1f - expansion)
            val scale = lerp(0.5f, 1f, presence.value.coerceAtMost(1f))
            return (lerp(metrics.rowHeight, expandedHeight.value, drop.value) * scale + swell)
                .coerceAtLeast(metrics.rowHeight * 0.45f)
        }

    val centerX: Float
        get() = metrics.centerX + slide.value * 0.06f

    /** The capsule stays centered on the camera while it is no larger than the row. */
    val top: Float
        get() = metrics.top + (metrics.rowHeight - height).coerceAtLeast(0f) / 2f

    val radius: Float
        get() = minOf(height / 2f, lerp(height / 2f, metrics.expandedRadius, expansion))

    /** Whether the capsule needs more room than the status bar offers. */
    val needsTallWindow: Boolean
        get() = isTouched || isExpanded || drop.value > 0.002f

    val isGone: Boolean
        get() = presence.value <= 0.01f && presence.targetValue == 0f

    fun fill(frame: LiquidGlass.Frame) {
        val halfWidth = width / 2f
        val center = centerX
        frame.left = center - halfWidth
        frame.right = center + halfWidth
        frame.top = top
        frame.bottom = frame.top + height
        frame.radius = radius
        frame.beadRadius = metrics.rowHeight / 2f * beadPresence.coerceAtMost(1f)
        frame.beadX = beadCenterX(center, halfWidth)
        frame.beadY = metrics.top + metrics.rowHeight / 2f
        frame.level = level.value
        frame.slosh = (slosh.value + abs(drop.velocity) * 0.03f).coerceIn(0f, 1f)
        frame.isRtl = metrics.isRtl
        frame.rippleX = rippleOrigin.x
        frame.rippleY = rippleOrigin.y
        frame.ripple = ripple.value
        frame.elevation = expansion
        frame.alpha = alpha
    }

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
            launch { spread.animateTo(1f, spring(0.78f, 480f), velocity ?: spread.velocity) }
            launch { drop.animateTo(1f, spring(0.72f, 300f), velocity ?: drop.velocity) }
        }
    }

    fun collapse(velocity: Float? = null) {
        isExpanded = false
        animate {
            launch { drop.animateTo(0f, spring(0.86f, 430f), velocity ?: drop.velocity) }
            launch { spread.animateTo(0f, spring(0.74f, 360f), velocity ?: spread.velocity) }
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

    /** How far the finger has to move to expand the capsule. */
    val travel: Float
        get() = (expandedHeight.targetValue - metrics.rowHeight).coerceAtLeast(metrics.rowHeight)

    fun touchDown(position: Offset) {
        isTouched = true
        rippleOrigin = position
        animate {
            launch { press.animateTo(1f, spring(0.6f, 900f)) }
            ripple.snapTo(0f)
            ripple.animateTo(1f, tween(RIPPLE_MS, easing = LinearOutSlowInEasing))
        }
    }

    fun touchUp() {
        isTouched = false
        animate { press.animateTo(0f, spring(0.42f, 380f)) }
    }

    fun setBeadVisible(visible: Boolean) = animate {
        bead.animateTo(if (visible) 1f else 0f, spring(0.55f, 260f))
    }

    fun setCompactWidth(width: Int) = animate {
        val target = width.toFloat().coerceAtLeast(metrics.rowHeight)
        if (presence.value < 0.05f) {
            compactWidth.snapTo(target)
        } else {
            compactWidth.animateTo(target, spring(0.7f, 380f))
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

    /** Raises or lowers the liquid, which sloshes in proportion to the change. */
    fun setLevel(target: Float?) {
        if (target == null) {
            animate { level.snapTo(-1f) }
            return
        }
        animate {
            val change = if (level.value < 0f) 0.5f else abs(target - level.value)
            if (level.value < 0f) level.snapTo(0f)
            if (change > 0.01f) {
                launch {
                    slosh.snapTo(maxOf(slosh.value, (change * 3f).coerceIn(0.25f, 0.8f)))
                    slosh.animateTo(0f, tween(SLOSH_MS, easing = LinearOutSlowInEasing))
                }
            }
            level.animateTo(target, spring(0.9f, 60f))
        }
    }

    /** Where the outline is headed; used for touch, where chasing the animation is pointless. */
    fun touchBounds(outRect: Rect) {
        val slop = (6 * metrics.density).toInt()
        val halfWidth = (if (isExpanded) metrics.expandedWidth.toFloat() else restingWidth) / 2f
        val height = if (isExpanded) expandedHeight.targetValue else metrics.rowHeight
        outRect.set(
            (metrics.centerX - halfWidth).toInt() - slop,
            0,
            (metrics.centerX + halfWidth).toInt() + slop,
            (metrics.top + height).toInt() + slop,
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

    private companion object {
        const val RIPPLE_MS = 900
        const val SLOSH_MS = 1_600
    }
}
