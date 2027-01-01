/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.core.spring
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.scaleIn
import androidx.compose.animation.scaleOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import kotlin.math.PI
import kotlin.math.sin

// Like other icons, these leave some space within their bounds. Their proportions are those of the
// symbols in the shade's media controls.

/** Play and pause, one growing out of the other. */
@Composable
fun PlayPauseGlyph(isPlaying: Boolean, color: Color, modifier: Modifier = Modifier) {
    AnimatedContent(
        targetState = isPlaying,
        transitionSpec = {
            (fadeIn(spring(1f, 900f)) + scaleIn(spring(0.62f, 520f), initialScale = 0.4f))
                .togetherWith(
                    fadeOut(spring(1f, 1_400f)) + scaleOut(spring(1f, 900f), targetScale = 0.4f)
                )
        },
        modifier = modifier,
        label = "PlayPause",
    ) { showsPause ->
        Canvas(Modifier.fillMaxSize()) {
            if (showsPause) {
                val bar = Size(size.width * 0.19f, size.height * 0.58f)
                val top = (size.height - bar.height) / 2f
                val corner = CornerRadius(bar.width * 0.27f)
                val inset = size.width * 0.235f
                drawRoundRect(color, Offset(inset, top), bar, corner)
                drawRoundRect(color, Offset(size.width - inset - bar.width, top), bar, corner)
            } else {
                // Shifted right, as a triangle's weight is off its center.
                drawPointer(color, size.width * 0.31f, size.width * 0.48f, size.height * 0.6f)
            }
        }
    }
}

/** An arrowhead against a wall. It darts towards the wall as [progress] runs from 0 to 1. */
@Composable
fun SkipGlyph(
    isForward: Boolean,
    color: Color,
    progress: () -> Float,
    modifier: Modifier = Modifier,
) {
    Canvas(modifier) {
        val dart = sin(progress().coerceIn(0f, 1f) * PI.toFloat()) * size.width * 0.12f
        scale(scaleX = if (isForward) 1f else -1f, scaleY = 1f) {
            drawPointer(color, size.width * 0.22f + dart, size.width * 0.42f, size.height * 0.53f)
            val wall = Size(size.width * 0.09f, size.height * 0.53f)
            drawRoundRect(
                color,
                Offset(size.width * 0.69f + dart * 0.4f, (size.height - wall.height) / 2f),
                wall,
                CornerRadius(wall.width / 2f),
            )
        }
    }
}

/** Progress of something that will finish by itself. */
@Composable
fun ProgressRing(progress: Float, color: Color, track: Color, modifier: Modifier = Modifier) {
    Canvas(modifier.fillMaxSize()) {
        val width = size.minDimension * 0.16f
        val topLeft = Offset(width / 2f, width / 2f)
        val extent = Size(size.width - width, size.height - width)
        val stroke = Stroke(width, cap = StrokeCap.Round)
        drawArc(track, 0f, 360f, useCenter = false, topLeft, extent, style = stroke)
        if (progress > 0f) {
            drawArc(color, -90f, 360f * progress, useCenter = false, topLeft, extent, style = stroke)
        }
    }
}

/** A right-pointing triangle with soft corners, centered vertically. */
private fun DrawScope.drawPointer(color: Color, left: Float, width: Float, height: Float) {
    if (width < 1f || height < 1f) return
    val top = (size.height - height) / 2f
    val path = Path()
    path.addRoundedTriangle(
        Offset(left, top),
        Offset(left + width, size.height / 2f),
        Offset(left, top + height),
        height * 0.15f,
    )
    drawPath(path, color)
}

/** [softness] is how far from each corner the rounding begins. */
private fun Path.addRoundedTriangle(a: Offset, b: Offset, c: Offset, softness: Float) {
    fun towards(from: Offset, to: Offset) =
        from + (to - from) * (softness / (to - from).getDistance()).coerceAtMost(0.5f)

    val start = towards(a, b)
    moveTo(start.x, start.y)
    fun corner(before: Offset, at: Offset, after: Offset) {
        val enter = towards(at, before)
        val leave = towards(at, after)
        lineTo(enter.x, enter.y)
        quadraticTo(at.x, at.y, leave.x, leave.y)
    }
    corner(a, b, c)
    corner(b, c, a)
    corner(c, a, b)
    close()
}
