/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.util.lerp
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin

/**
 * A cookie that turns into a soft square as [squareness] goes from 0 to 1.
 *
 * Both are described by how far their edge is from the center in each direction, so anything in
 * between is a shape as well. [turn] rotates the cookie, in radians; the square stays upright.
 */
class CookieShape(private val squareness: Float, private val turn: Float) : Shape {
    override fun createOutline(
        size: Size,
        layoutDirection: LayoutDirection,
        density: Density,
    ): Outline {
        val path = Path()
        val centerX = size.width / 2f
        val centerY = size.height / 2f
        for (step in 0 until STEPS) {
            val angle = step * 2f * PI.toFloat() / STEPS
            val across = cos(angle)
            val down = sin(angle)
            val cookie = 1f - DENT + DENT * cos(LOBES * (angle + turn))
            val square =
                (abs(across).pow(SQUARENESS) + abs(down).pow(SQUARENESS)).pow(-1f / SQUARENESS)
            val reach = lerp(cookie, square, squareness)
            val x = centerX + centerX * reach * across
            val y = centerY + centerY * reach * down
            if (step == 0) path.moveTo(x, y) else path.lineTo(x, y)
        }
        path.close()
        return Outline.Generic(path)
    }

    private companion object {
        const val STEPS = 144
        const val LOBES = 9
        const val DENT = 0.055f
        const val SQUARENESS = 5f
    }
}

/**
 * Adds the skin between two drops that are parting or merging.
 *
 * The drops are circles of the same [radius] on one line, around [left] and [right]. The skin thins
 * as they part and tears once [reach] separates them. It is wound like the other basic shapes, so
 * that overlapping them in one path fills every pixel once.
 */
fun Path.addLiquidNeck(left: Float, right: Float, y: Float, radius: Float, reach: Float) {
    val tension = (right - left - radius) / (radius + reach)
    // Still one drop, or already two.
    if (tension <= 0f || tension >= 1f) return
    val angle = lerp(1.35f, 0.45f, tension)
    val along = radius * cos(angle)
    val away = radius * sin(angle)
    val waist = radius * (1f - tension) * (1f - tension * 0.3f)
    val middle = (left + right) / 2f
    moveTo(left + along, y - away)
    quadraticTo(middle, y - waist, right - along, y - away)
    lineTo(right - along, y + away)
    quadraticTo(middle, y + waist, left + along, y + away)
    close()
}
