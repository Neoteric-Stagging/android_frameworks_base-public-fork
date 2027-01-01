/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.AwaitPointerEventScope
import androidx.compose.ui.input.pointer.PointerId
import androidx.compose.ui.input.pointer.changedToUp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChange
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.pointer.util.addPointerInputChange
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.unit.dp
import kotlin.math.abs

interface NowBarGestureListener {
    /** Whether there is another activity to swipe to. */
    val canSwitch: Boolean
    /** Whether swiping up puts the activity away. */
    val canTuck: Boolean

    fun onTap(position: Offset)

    fun onLongPress()

    /** The drag crossed the point where letting go changes the state, in either direction. */
    fun onThresholdCrossed()

    fun onExpand(velocity: Float)

    fun onCollapse(velocity: Float)

    fun onSwitch(forward: Boolean)

    fun onTuck()
}

/**
 * Pull down to expand, push up to collapse or put away, swipe sideways to switch.
 *
 * Content such as buttons and the seek bar sees events first and keeps whatever it consumes.
 */
fun Modifier.nowBarGestures(motion: NowBarMotion, listener: () -> NowBarGestureListener) =
    pointerInput(motion) {
        val switchDistance = 56.dp.toPx()
        val flingSpeed = 600.dp.toPx()
        awaitEachGesture {
            // Buttons claim the press, but a swipe may still begin on one. Content that handles the
            // movement or the release consumes that, which cancels the gesture here.
            val down = awaitFirstDown(requireUnconsumed = false)
            val tracker = VelocityTracker().apply { addPointerInputChange(down) }
            motion.touchDown()
            try {
                val start =
                    if (motion.isExpanded) {
                        // Nothing to long-press, and buttons may be held for as long as one likes.
                        awaitGestureStart(down.id, down.position, tracker)
                    } else {
                        withTimeoutOrNull(viewConfiguration.longPressTimeoutMillis) {
                            awaitGestureStart(down.id, down.position, tracker)
                        }
                    }
                when (start) {
                    // Nothing happened until the timeout.
                    null -> {
                        listener().onLongPress()
                        consumeUntilUp(down.id)
                    }
                    GestureStart.Cancelled -> {}
                    is GestureStart.Tap -> listener().onTap(start.position)
                    GestureStart.Vertical ->
                        dragVertically(down.id, tracker, motion, listener(), flingSpeed)
                    GestureStart.Horizontal ->
                        dragHorizontally(
                            down.id,
                            tracker,
                            motion,
                            listener(),
                            flingSpeed,
                            switchDistance,
                        )
                }
            } finally {
                motion.touchUp()
            }
        }
    }

private sealed interface GestureStart {
    data class Tap(val position: Offset) : GestureStart

    data object Vertical : GestureStart

    data object Horizontal : GestureStart

    data object Cancelled : GestureStart
}

private suspend fun AwaitPointerEventScope.awaitGestureStart(
    id: PointerId,
    origin: Offset,
    tracker: VelocityTracker,
): GestureStart {
    while (true) {
        val change =
            awaitPointerEvent().changes.firstOrNull { it.id == id } ?: return GestureStart.Cancelled
        if (change.isConsumed) return GestureStart.Cancelled
        tracker.addPointerInputChange(change)
        if (change.changedToUp()) {
            change.consume()
            return GestureStart.Tap(change.position)
        }
        val moved = change.position - origin
        if (moved.getDistance() > viewConfiguration.touchSlop) {
            change.consume()
            return if (abs(moved.x) > abs(moved.y)) GestureStart.Horizontal
            else GestureStart.Vertical
        }
    }
}

/** Reports the finger's movement until it lifts. Returns its speed, or null if cancelled. */
private suspend fun AwaitPointerEventScope.trackDrag(
    id: PointerId,
    tracker: VelocityTracker,
    onDrag: (Offset) -> Unit,
): Velocity? {
    var total = Offset.Zero
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: return null
        if (change.isConsumed) return null
        tracker.addPointerInputChange(change)
        total += change.positionChange()
        val isUp = change.changedToUp()
        change.consume()
        if (isUp) return tracker.calculateVelocity()
        onDrag(total)
    }
}

private suspend fun AwaitPointerEventScope.consumeUntilUp(id: PointerId) {
    while (true) {
        val change = awaitPointerEvent().changes.firstOrNull { it.id == id } ?: return
        change.consume()
        if (!change.pressed) return
    }
}

private suspend fun AwaitPointerEventScope.dragVertically(
    id: PointerId,
    tracker: VelocityTracker,
    motion: NowBarMotion,
    listener: NowBarGestureListener,
    flingSpeed: Float,
) {
    val wasExpanded = motion.isExpanded
    val origin = if (wasExpanded) 1f else 0f
    // Less than half way is enough; the capsule should feel eager.
    val threshold = if (wasExpanded) 0.72f else 0.32f
    val tuckDistance = motion.metrics.rowHeight * 0.7f
    var fraction = origin
    var pushedUp = 0f
    var isPastThreshold = false

    val velocity =
        trackDrag(id, tracker) { total ->
            fraction = origin + total.y / motion.travel
            pushedUp = if (wasExpanded) 0f else (-total.y).coerceAtLeast(0f)
            if (pushedUp > 0f && listener.canTuck) {
                motion.dragPresenceTo(1f - pushedUp / (motion.metrics.rowHeight * 2f))
            } else {
                if (!wasExpanded) motion.dragPresenceTo(1f)
                motion.dragExpansionTo(fraction)
            }
            val isPast =
                pushedUp > tuckDistance && listener.canTuck ||
                    (fraction > threshold) != wasExpanded
            if (isPast != isPastThreshold) {
                isPastThreshold = isPast
                listener.onThresholdCrossed()
            }
        }

    val speed = velocity?.y ?: 0f
    val isTuck = pushedUp > tuckDistance || pushedUp > 0f && speed < -flingSpeed
    val expands =
        when {
            velocity == null -> wasExpanded
            speed > flingSpeed -> true
            speed < -flingSpeed -> false
            else -> fraction > threshold
        }
    when {
        isTuck && velocity != null && listener.canTuck -> listener.onTuck()
        expands -> listener.onExpand(motion.toExpansionVelocity(speed))
        else -> {
            motion.show()
            listener.onCollapse(motion.toExpansionVelocity(speed))
        }
    }
}

private suspend fun AwaitPointerEventScope.dragHorizontally(
    id: PointerId,
    tracker: VelocityTracker,
    motion: NowBarMotion,
    listener: NowBarGestureListener,
    flingSpeed: Float,
    switchDistance: Float,
) {
    var offset = 0f
    var isPastThreshold = false
    val velocity =
        trackDrag(id, tracker) { total ->
            offset = total.x
            motion.dragSlideTo(if (listener.canSwitch) offset else offset * 0.18f)
            val isPast = listener.canSwitch && abs(offset) > switchDistance
            if (isPast != isPastThreshold) {
                isPastThreshold = isPast
                listener.onThresholdCrossed()
            }
        }
    val speed = velocity?.x ?: 0f
    val isFling = abs(speed) > flingSpeed && speed * offset > 0f
    if (velocity != null && listener.canSwitch && (isFling || abs(offset) > switchDistance)) {
        listener.onSwitch(forward = (offset < 0f) != motion.metrics.isRtl)
    }
    motion.releaseSlide()
}
