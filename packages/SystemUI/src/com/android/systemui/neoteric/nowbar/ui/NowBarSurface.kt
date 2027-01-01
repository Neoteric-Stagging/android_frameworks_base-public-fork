/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.graphics.Canvas
import android.view.View
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.RoundRect
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.drawIntoCanvas
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.dimensionResource
import androidx.compose.ui.unit.dp
import com.android.internal.graphics.drawable.BackgroundBlurDrawable
import com.android.systemui.res.R
import kotlin.math.roundToInt

/** Space between the blocks of the open panel, like between those of the volume panel. */
val BlockGap = 4.dp
private val BlockInnerRadius = 8.dp

/**
 * What NowBar is made of: blurred background under a translucent layer of the theme's surface
 * color, the same as the volume panel.
 *
 * The open panel consists of two blocks. They are one until the panel is nearly open, then part.
 */
@Composable
fun Modifier.nowBarSurface(
    motion: NowBarMotion,
    colors: NowBarColors,
    isBlurSupported: Boolean,
): Modifier {
    val view = LocalView.current
    val blurRadius = dimensionResource(R.dimen.volume_dialog_background_surface_blur_radius)
    var blur by remember { mutableStateOf<BlurRegions?>(null) }
    DisposableEffect(view, isBlurSupported) {
        val regions = if (isBlurSupported) BlurRegions.create(view) else null
        blur = regions
        onDispose {
            regions?.release()
            blur = null
        }
    }
    return drawWithCache {
        val outline = Path()
        val blocks = Path()
        // Half of it is clipped away.
        val rim = Stroke(width = 1.dp.toPx())
        val neckReach = 4.dp.toPx()
        val radiusPx = blurRadius.roundToPx()
        onDrawWithContent {
            val opacity = motion.alpha
            if (opacity <= 0f) return@onDrawWithContent
            val metrics = motion.metrics
            val middle = metrics.top + metrics.rowHeight / 2f
            val (upper, lower) = motion.blocks(BlockGap.toPx(), BlockInnerRadius.toPx())

            blocks.rewind()
            blocks.addRoundRect(upper)
            if (lower != null) blocks.addRoundRect(lower)

            outline.rewind()
            outline.addPath(blocks)
            val beadRadius = metrics.rowHeight / 2f * motion.beadPresence.coerceAtMost(1f)
            val beadX = motion.beadCenterX()
            if (beadRadius > 0f) {
                outline.addOval(Rect(Offset(beadX, middle), beadRadius))
                val end = motion.width / 2f - metrics.rowHeight / 2f
                val endX = motion.centerX + if (metrics.isRtl) -end else end
                outline.addLiquidNeck(
                    minOf(endX, beadX),
                    maxOf(endX, beadX),
                    middle,
                    beadRadius,
                    neckReach,
                )
            }

            blur?.let { regions ->
                drawIntoCanvas {
                    regions.draw(
                        it.nativeCanvas,
                        upper,
                        lower,
                        Offset(beadX, middle),
                        beadRadius,
                        radiusPx,
                        opacity,
                    )
                }
            }
            val fill = if (blur != null) colors.surface else colors.opaqueSurface
            drawPath(outline, fill.copy(alpha = fill.alpha * opacity))
            clipPath(blocks) { this@onDrawWithContent.drawContent() }
            clipPath(outline) {
                drawPath(outline, colors.ink.copy(alpha = 0.08f * opacity), style = rim)
            }
        }
    }
}

/** The outline as one block, or as two if the panel has come far enough apart. */
private fun NowBarMotion.blocks(gap: Float, innerRadius: Float): Pair<RoundRect, RoundRect?> {
    val left = centerX - width / 2f
    val right = centerX + width / 2f
    val bottom = top + height
    val outer = CornerRadius(radius)
    val seam = top + splitAt + gap / 2f
    val parting = split
    if (parting <= 0f || bottom < seam + 2f * innerRadius) {
        return RoundRect(left, top, right, bottom, outer) to null
    }
    val halfGap = gap / 2f * parting
    val inner = CornerRadius(innerRadius * parting.coerceAtMost(1f))
    return RoundRect(left, top, right, seam - halfGap, outer, outer, inner, inner) to
        RoundRect(
            left,
            seam + halfGap,
            right,
            bottom,
            inner,
            inner,
            CornerRadius(minOf(radius, (bottom - seam) / 2f)),
            CornerRadius(minOf(radius, (bottom - seam) / 2f)),
        )
}

/** The parts of the screen that SurfaceFlinger blurs behind NowBar's window. */
private class BlurRegions(
    private val upper: BackgroundBlurDrawable,
    private val lower: BackgroundBlurDrawable,
    private val bead: BackgroundBlurDrawable,
) {
    fun draw(
        canvas: Canvas,
        upperBlock: RoundRect,
        lowerBlock: RoundRect?,
        beadCenter: Offset,
        beadRadius: Float,
        blurRadius: Int,
        opacity: Float,
    ) {
        val alpha = (opacity * 255).roundToInt()
        upper.draw(canvas, upperBlock, blurRadius, alpha)
        lower.draw(canvas, lowerBlock, blurRadius, alpha)
        val beadBlock =
            if (beadRadius > 1f) {
                RoundRect(Rect(beadCenter, beadRadius), CornerRadius(beadRadius))
            } else {
                null
            }
        bead.draw(canvas, beadBlock, blurRadius, alpha)
    }

    private fun BackgroundBlurDrawable.draw(
        canvas: Canvas,
        block: RoundRect?,
        blurRadius: Int,
        alpha: Int,
    ) {
        // A radius of 0 withdraws the region from SurfaceFlinger.
        setBlurRadius(if (block == null) 0 else blurRadius)
        if (block == null) return
        setAlpha(alpha)
        // Regions have whole-pixel bounds. Staying inside the block hides the rounding.
        setBounds(
            block.left.toInt() + 1,
            block.top.toInt() + 1,
            block.right.toInt(),
            block.bottom.toInt(),
        )
        setCornerRadius(
            block.topLeftCornerRadius.x,
            block.topRightCornerRadius.x,
            block.bottomLeftCornerRadius.x,
            block.bottomRightCornerRadius.x,
        )
        draw(canvas)
    }

    fun release() {
        upper.setBlurRadius(0)
        lower.setBlurRadius(0)
        bead.setBlurRadius(0)
    }

    companion object {
        fun create(view: View): BlurRegions? {
            val root = view.viewRootImpl ?: return null
            return BlurRegions(
                root.createBackgroundBlurDrawable(),
                root.createBackgroundBlurDrawable(),
                root.createBackgroundBlurDrawable(),
            )
        }
    }
}
