/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RuntimeShader
import android.view.View
import com.android.internal.graphics.drawable.BackgroundBlurDrawable

/**
 * The material NowBar is made of.
 *
 * One signed distance field describes the capsule and the bead next to it, so they pull apart and
 * flow back together like drops of the same liquid. Lighting, the liquid level and touch ripples
 * are all derived from that field in a single pass. What is behind the glass is blurred by
 * SurfaceFlinger, if the device supports it.
 */
class LiquidGlass(private val density: Float) {

    /** Everything that can change from one frame to the next. Reused to avoid allocations. */
    class Frame {
        var left = 0f
        var top = 0f
        var right = 0f
        var bottom = 0f
        var radius = 0f
        var beadX = 0f
        var beadY = 0f
        var beadRadius = 0f
        /** 0..1, or negative if there is no liquid. */
        var level = -1f
        /** How agitated the surface of the liquid is, 0..1. */
        var slosh = 0f
        var isRtl = false
        var rippleX = 0f
        var rippleY = 0f
        /** 0..1; at 1 the ripple has faded. */
        var ripple = 1f
        /** 0 at rest, 1 when fully expanded. */
        var elevation = 0f
        var alpha = 1f
    }

    private val shader = RuntimeShader(SHADER)
    private val paint = Paint().apply { this.shader = this@LiquidGlass.shader }

    private var capsuleBlur: BackgroundBlurDrawable? = null
    private var beadBlur: BackgroundBlurDrawable? = null

    /** Starts blurring what's behind [view]'s window. */
    fun attachBlur(view: View, radiusPx: Int) {
        val viewRoot = view.viewRootImpl ?: return
        capsuleBlur = viewRoot.createBackgroundBlurDrawable().apply { setBlurRadius(radiusPx) }
        beadBlur = viewRoot.createBackgroundBlurDrawable().apply { setBlurRadius(radiusPx) }
    }

    fun detachBlur() {
        // A radius of 0 makes the drawables withdraw their region from SurfaceFlinger.
        capsuleBlur?.setBlurRadius(0)
        beadBlur?.setBlurRadius(0)
        capsuleBlur = null
        beadBlur = null
    }

    fun setColors(tint: Int, accent: Int) {
        shader.setColorUniform("uTint", tint)
        shader.setColorUniform("uAccent", accent)
    }

    fun draw(canvas: Canvas, frame: Frame) {
        drawBlur(canvas, frame)

        shader.setFloatUniform(
            "uCenter",
            (frame.left + frame.right) / 2f,
            (frame.top + frame.bottom) / 2f,
        )
        shader.setFloatUniform(
            "uHalf",
            (frame.right - frame.left) / 2f,
            (frame.bottom - frame.top) / 2f,
        )
        shader.setFloatUniform("uRadius", frame.radius)
        shader.setFloatUniform("uBead", frame.beadX, frame.beadY, frame.beadRadius)
        shader.setFloatUniform("uLevel", frame.level)
        shader.setFloatUniform("uSlosh", frame.slosh)
        shader.setFloatUniform("uFlow", if (frame.isRtl) -1f else 1f)
        shader.setFloatUniform("uRipple", frame.rippleX, frame.rippleY, frame.ripple)
        shader.setFloatUniform("uElevation", frame.elevation)
        shader.setFloatUniform("uAlpha", frame.alpha)
        shader.setFloatUniform("uDp", density)

        val margin = SHADOW_DP * density
        canvas.drawRect(
            minOf(frame.left, frame.beadX - frame.beadRadius) - margin,
            frame.top - margin,
            maxOf(frame.right, frame.beadX + frame.beadRadius) + margin,
            frame.bottom + margin,
            paint,
        )
    }

    private fun drawBlur(canvas: Canvas, frame: Frame) {
        val alpha = (frame.alpha * 255).toInt()
        // Regions have integer bounds. Keeping them inside the anti-aliased rim hides the rounding.
        capsuleBlur?.apply {
            setAlpha(alpha)
            setBounds(
                frame.left.toInt() + 1,
                frame.top.toInt() + 1,
                frame.right.toInt() - 1,
                frame.bottom.toInt() - 1,
            )
            setCornerRadius(frame.radius - 1)
            draw(canvas)
        }
        beadBlur?.apply {
            val radius = frame.beadRadius - 1
            setAlpha(if (radius > 1) alpha else 0)
            if (radius > 1) {
                setBounds(
                    (frame.beadX - radius).toInt(),
                    (frame.beadY - radius).toInt(),
                    (frame.beadX + radius).toInt(),
                    (frame.beadY + radius).toInt(),
                )
                setCornerRadius(radius)
                draw(canvas)
            }
        }
    }

    companion object {
        const val SHADOW_DP = 14f

        /** AGSL. */
        const val SHADER =
            """
            uniform float2 uCenter;
            uniform float2 uHalf;
            uniform float uRadius;
            uniform float3 uBead;
            uniform float uLevel;
            uniform float uSlosh;
            uniform float uFlow;
            uniform float3 uRipple;
            uniform float uElevation;
            uniform float uAlpha;
            uniform float uDp;
            layout(color) uniform half4 uTint;
            layout(color) uniform half4 uAccent;

            // Distance to the capsule and the bead, blended so that they share a neck when close.
            float field(float2 p) {
                float2 q = abs(p - uCenter) - uHalf + uRadius;
                float capsule = min(max(q.x, q.y), 0.0) + length(max(q, 0.0)) - uRadius;
                if (uBead.z < 1.0) return capsule;
                float bead = length(p - uBead.xy) - uBead.z;
                float k = 7.0 * uDp;
                float h = max(k - abs(capsule - bead), 0.0) / k;
                return min(capsule, bead) - h * h * k * 0.25;
            }

            // Height of the ring that travels outwards from the last touch.
            float ripple(float2 p) {
                float travelled = uRipple.z * 170.0 * uDp;
                float offset = (length(p - uRipple.xy) - travelled) / (11.0 * uDp);
                float fade = 1.0 - uRipple.z;
                return exp(-offset * offset) * fade * fade;
            }

            half4 main(float2 p) {
                float wave = uRipple.z < 1.0 ? ripple(p) : 0.0;
                float d = field(p) - wave * 0.9 * uDp;

                if (d > 0.75) {
                    float spread = mix(5.0, 12.0, uElevation) * uDp;
                    float shade = exp(-d * d / (spread * spread)) * mix(0.10, 0.22, uElevation);
                    return half4(0.0, 0.0, 0.0, half(shade * uAlpha));
                }

                // The surface is flat inside and curves down over the bevel.
                float bevel = min(9.0 * uDp, min(uHalf.x, uHalf.y));
                float slope = 1.0 - clamp(-d / bevel, 0.0, 1.0);
                float2 gradient = float2(field(p + float2(1.0, 0.0)) - field(p - float2(1.0, 0.0)),
                                         field(p + float2(0.0, 1.0)) - field(p - float2(0.0, 1.0)));
                float2 normal = gradient / max(length(gradient), 0.001);

                float3 accent = float3(uAccent.rgb);
                float3 color = float3(uTint.rgb);
                // More to read when expanded, so let less of the background through.
                float opacity = mix(uTint.a, 1.0, uElevation * 0.45);
                float height = clamp((p.y - uCenter.y) / uHalf.y * 0.5 + 0.5, 0.0, 1.0);
                color += (0.5 - height) * 0.07;

                if (uLevel >= 0.0) {
                    float edge = uCenter.x + uFlow * uHalf.x * (2.0 * uLevel - 1.0);
                    float swell = sin(p.y / (5.0 * uDp) + uSlosh * 14.0) * uSlosh * 5.0 * uDp;
                    // Surface tension makes the liquid climb the glass.
                    float climb = slope * slope * 2.5 * uDp;
                    float depth = uFlow * (edge - p.x) + swell + climb;
                    float full = step(0.999, uLevel);
                    float inside = max(smoothstep(-0.7, 0.7, depth), full);
                    float strength = mix(0.46, 0.20, uElevation);
                    color = mix(color, accent, inside * strength);
                    opacity = mix(opacity, 1.0, inside * strength * 0.5);
                    float meniscus = exp(-depth * depth / (2.2 * uDp * uDp)) * (1.0 - full);
                    color += accent * meniscus * 0.35 * step(0.001, uLevel);
                }

                // Key light from the top left, and what the glass passes on to the far side.
                float facing = dot(normal, float2(-0.45, -0.89));
                float glow = slope * slope;
                color += pow(max(facing, 0.0), 2.5) * glow * 0.42;
                color += accent * pow(max(-facing, 0.0), 2.0) * glow * 0.34;
                float rim = smoothstep(-1.3 * uDp, -0.2 * uDp, d);
                float rimLight = rim * (0.12 + 0.5 * abs(facing));
                color += rimLight * 0.55;
                opacity = clamp(opacity + rimLight * 0.35 + glow * 0.10, 0.0, 1.0);

                color += mix(float3(1.0), accent, 0.5) * wave * 0.30;

                float coverage = clamp(0.5 - d, 0.0, 1.0);
                float a = opacity * coverage * uAlpha;
                return half4(half3(clamp(color, 0.0, 1.0) * a), half(a));
            }
            """
    }
}
