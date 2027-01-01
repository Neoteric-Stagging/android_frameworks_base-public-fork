/*
 * SPDX-FileCopyrightText: Ghosuto (Lunaris AOSP)
 * SPDX-FileCopyrightText: Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shared.clocks.maker

import android.graphics.Color
import android.graphics.Typeface
import com.android.systemui.plugins.keyguard.ui.clocks.ClockSettings
import org.json.JSONArray
import org.json.JSONObject

const val CLOCK_MAKER_ID = "CLOCK_MAKER"

enum class ClockMakerLayout(val label: String) {
    STACKED("Stacked"),
    HORIZONTAL("Inline"),
    SPLIT_STACKED("Split"),
    MINIMAL("Minimal"),
    VERTICAL_BAR("Accent"),
    OUTLINE_DUO("Duo"),
    BIG_HOUR("Hero"),
    SIDE_DATE("Side Date"),
    ANALOG("Analog"),
    PILL("Glass Pill"),
    IOS_STACKED("Tall"),
    WORD_CLOCK("Words"),
    SPLIT_DIAGONAL("Diagonal"),
    DOT_MATRIX("Matrix"),
    STACKED_RIGHT("Editorial"),
    TWO_ROW_COMPACT("Badge");

    companion object {
        fun fromName(value: String?): ClockMakerLayout =
            entries.firstOrNull { it.name == value } ?: STACKED
    }
}

enum class ClockMakerAlignment(val label: String) {
    START("Start"),
    CENTER("Center"),
    END("End");

    companion object {
        fun fromName(value: String?): ClockMakerAlignment =
            entries.firstOrNull { it.name == value } ?: CENTER
    }
}

enum class ClockMakerDatePosition(val label: String) {
    NONE("Hidden"),
    TOP("Above"),
    BOTTOM("Below"),
    INLINE("Inline");

    companion object {
        fun fromName(value: String?): ClockMakerDatePosition =
            entries.firstOrNull { it.name == value } ?: BOTTOM
    }
}

enum class ClockMakerDateFormat(val label: String, val skeleton: String) {
    SHORT("Thu, Dec 31", "EEEMMMd"),
    LONG("Thursday, Dec 31", "EEEEMMMd"),
    NUMERIC("12/31", "MMMd"),
    DAY_DATE("THU 31", "EEEd");

    companion object {
        fun fromName(value: String?): ClockMakerDateFormat =
            entries.firstOrNull { it.name == value } ?: SHORT
    }
}

enum class ClockMakerFrameStyle(val label: String) {
    NONE("None"),
    OUTLINE("Border"),
    FROSTED("Glass"),
    UNDERLINE("Underline"),
    CORNERS("Brackets");

    companion object {
        fun fromName(value: String?): ClockMakerFrameStyle =
            entries.firstOrNull { it.name == value } ?: NONE
    }
}

enum class ClockMakerLabelPosition(val label: String) {
    NONE("Hidden"),
    TOP("Above"),
    BOTTOM("Below");

    companion object {
        fun fromName(value: String?): ClockMakerLabelPosition =
            entries.firstOrNull { it.name == value } ?: NONE
    }
}

enum class ClockMakerSeparator(val label: String, val value: String) {
    DOT("•", "  •  "),
    PIPE("|", "  |  "),
    SLASH("/", "  /  "),
    DASH("—", "  —  "),
    SPACE("Space", "   ");

    companion object {
        fun fromName(value: String?): ClockMakerSeparator =
            entries.firstOrNull { it.name == value } ?: DOT
    }
}

enum class ClockMakerColorMode(val label: String) {
    WALLPAPER("Wallpaper"),
    CUSTOM("Solid"),
    TWO_TONE("Two-tone");

    companion object {
        fun fromName(value: String?): ClockMakerColorMode =
            entries.firstOrNull { it.name == value } ?: WALLPAPER
    }
}

enum class ClockMakerFillMode(val label: String) {
    FILLED("Filled"),
    OUTLINE("Outline"),
    GRADIENT("Gradient"),
    FILL_AND_OUTLINE("Fill+Edge");

    companion object {
        fun fromName(value: String?): ClockMakerFillMode =
            entries.firstOrNull { it.name == value } ?: FILLED
    }
}

enum class ClockMakerEditMode(val label: String) {
    ALL("All"),
    SEPARATE("H / M"),
    DIGITS("Digits");

    companion object {
        fun fromName(value: String?): ClockMakerEditMode =
            entries.firstOrNull { it.name == value } ?: ALL
    }
}

/**
 * Per-element transform & style override used for Separate (Hour/Minute) and Per-Digit
 * ("Edit all" / individual H1, H2, M1, M2) customization.
 */
data class ClockMakerElementStyle(
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val scale: Float = 1f,
    val rotation: Float = 0f,
    val color: Int? = null,
    val fontFamily: String? = null,
) {
    val isDefault: Boolean
        get() =
            offsetX == 0f &&
                offsetY == 0f &&
                scale == 1f &&
                rotation == 0f &&
                color == null &&
                fontFamily.isNullOrBlank()

    fun clamped(): ClockMakerElementStyle =
        copy(
            offsetX = offsetX.coerceIn(-0.4f, 0.4f),
            offsetY = offsetY.coerceIn(-0.4f, 0.4f),
            scale = scale.coerceIn(0.5f, 1.8f),
            rotation = rotation.coerceIn(-45f, 45f),
            fontFamily = fontFamily?.takeIf { it.isNotBlank() },
        )

    fun toJson(): JSONObject {
        val c = clamped()
        return JSONObject().apply {
            if (c.offsetX != 0f) put("ox", c.offsetX.toDouble())
            if (c.offsetY != 0f) put("oy", c.offsetY.toDouble())
            if (c.scale != 1f) put("sc", c.scale.toDouble())
            if (c.rotation != 0f) put("rot", c.rotation.toDouble())
            if (c.color != null) put("col", c.color)
            if (c.fontFamily != null) put("fnt", c.fontFamily)
        }
    }

    companion object {
        val DEFAULT = ClockMakerElementStyle()

        fun fromJson(json: JSONObject?): ClockMakerElementStyle {
            if (json == null) return DEFAULT
            return ClockMakerElementStyle(
                    offsetX = json.optDouble("ox", 0.0).toFloat(),
                    offsetY = json.optDouble("oy", 0.0).toFloat(),
                    scale = json.optDouble("sc", 1.0).toFloat(),
                    rotation = json.optDouble("rot", 0.0).toFloat(),
                    color = if (json.has("col") && !json.isNull("col")) json.optInt("col") else null,
                    fontFamily = json.optString("fnt", "").takeIf { it.isNotBlank() },
                )
                .clamped()
        }
    }
}

/**
 * Complete serializable configuration for Neoteric's Clock Maker clock.
 *
 * Persisted inside [ClockSettings.metadata] under [METADATA_KEY] so SystemUI and ThemePicker share
 * the existing `Settings.Secure.LOCK_SCREEN_CUSTOM_CLOCK_FACE` pipeline with no extra settings
 * keys or IPC layers.
 */
data class ClockMakerConfig(
    val layout: ClockMakerLayout = ClockMakerLayout.STACKED,
    val alignment: ClockMakerAlignment = ClockMakerAlignment.CENTER,
    val fontFamily: String = DEFAULT_FONT_FAMILY,
    val fontWeight: Int = 600,
    val fontWidth: Float = 100f,
    val fontRound: Float = 50f,
    val fontSlant: Float = 0f,
    val isItalic: Boolean = false,
    val sizeScale: Float = 1.0f,
    val stretchX: Float = 1.0f,
    val stretchY: Float = 1.0f,
    val offsetX: Float = 0f,
    val offsetY: Float = 0f,
    val rotation: Float = 0f,
    val lineSpacing: Float = 0.0f,
    val letterSpacing: Float = 0.0f,
    val digitSpacing: Float = 0.0f,
    val showLeadingZero: Boolean = true,
    val showSeconds: Boolean = false,
    val showAmPm: Boolean = false,
    val datePosition: ClockMakerDatePosition = ClockMakerDatePosition.BOTTOM,
    val dateFormat: ClockMakerDateFormat = ClockMakerDateFormat.SHORT,
    val showWeather: Boolean = false,
    val showAlarm: Boolean = false,
    val showQuickLook: Boolean = false,
    val colorMode: ClockMakerColorMode = ClockMakerColorMode.WALLPAPER,
    val primaryColor: Int = DEFAULT_PRIMARY_COLOR,
    val secondaryColor: Int = DEFAULT_SECONDARY_COLOR,
    val fillMode: ClockMakerFillMode = ClockMakerFillMode.FILLED,
    val gradientAngle: Float = 90f,
    val gradientEndColor: Int? = null,
    val strokeWidthDp: Float = 2.5f,
    val strokeColor: Int? = null,
    val opacity: Float = 1.0f,
    val showShadow: Boolean = false,
    val shadowRadiusDp: Float = 10f,
    val shadowOffsetYDp: Float = 3f,
    val shadowColor: Int = DEFAULT_SHADOW_COLOR,
    val pillAlpha: Float = 0.24f,
    val tiltParallax: Boolean = false,
    val customImageUri: String? = null,
    val depthEnabled: Boolean = false,
    val depthSubjectUri: String? = null,
    val depthStrength: Float = 0.55f,
    val depthScale: Float = 1.0f,
    val depthOffsetY: Float = 0.0f,
    val depthOpacity: Float = 1.0f,
    val depthParallax: Boolean = true,
    val depth3dText: Boolean = false,
    val depth3dLayers: Int = 6,
    val depth3dColor: Int? = null,
    val customLabel: String? = null,
    val labelPosition: ClockMakerLabelPosition = ClockMakerLabelPosition.NONE,
    val showColon: Boolean = true,
    val blinkColon: Boolean = false,
    val useTabularDigits: Boolean = true,
    val uppercaseDate: Boolean = false,
    val dateSeparator: ClockMakerSeparator = ClockMakerSeparator.DOT,
    val skewX: Float = 0f,
    val showGlow: Boolean = false,
    val glowRadiusDp: Float = 14f,
    val glowColor: Int? = null,
    val frameStyle: ClockMakerFrameStyle = ClockMakerFrameStyle.NONE,
    val frameCornerRadiusDp: Float = 24f,
    val framePaddingDp: Float = 16f,
    val frameColor: Int? = null,
    val hideSmartspace: Boolean = true,
    val dynamicClock: Boolean = true,
    val dynamicClockScale: Float = 0.68f,
    val musicClockEnabled: Boolean = false,
    val editMode: ClockMakerEditMode = ClockMakerEditMode.ALL,
    val hourStyle: ClockMakerElementStyle = ClockMakerElementStyle.DEFAULT,
    val minuteStyle: ClockMakerElementStyle = ClockMakerElementStyle.DEFAULT,
    val digitStyles: List<ClockMakerElementStyle> = DEFAULT_DIGIT_STYLES,
) {
    fun clamped(): ClockMakerConfig {
        val paddedDigits =
            List(4) { idx -> (digitStyles.getOrNull(idx) ?: ClockMakerElementStyle.DEFAULT).clamped() }
        return copy(
            fontFamily = fontFamily.ifBlank { DEFAULT_FONT_FAMILY },
            fontWeight = fontWeight.coerceIn(MIN_WEIGHT, MAX_WEIGHT),
            fontWidth = fontWidth.coerceIn(MIN_WIDTH_AXIS, MAX_WIDTH_AXIS),
            fontRound = fontRound.coerceIn(MIN_ROUND_AXIS, MAX_ROUND_AXIS),
            fontSlant = fontSlant.coerceIn(MIN_SLANT_AXIS, MAX_SLANT_AXIS),
            sizeScale = sizeScale.coerceIn(MIN_SIZE_SCALE, MAX_SIZE_SCALE),
            stretchX = stretchX.coerceIn(MIN_STRETCH, MAX_STRETCH_X),
            stretchY = stretchY.coerceIn(MIN_STRETCH, MAX_STRETCH_Y),
            offsetX = offsetX.coerceIn(MIN_OFFSET_X, MAX_OFFSET_X),
            offsetY = offsetY.coerceIn(MIN_OFFSET_Y, MAX_OFFSET_Y),
            rotation = rotation.coerceIn(MIN_ROTATION, MAX_ROTATION),
            lineSpacing = lineSpacing.coerceIn(MIN_LINE_SPACING, MAX_LINE_SPACING),
            letterSpacing = letterSpacing.coerceIn(MIN_LETTER_SPACING, MAX_LETTER_SPACING),
            digitSpacing = digitSpacing.coerceIn(MIN_DIGIT_SPACING, MAX_DIGIT_SPACING),
            gradientAngle = ((gradientAngle % 360f) + 360f) % 360f,
            strokeWidthDp = strokeWidthDp.coerceIn(MIN_STROKE_WIDTH_DP, MAX_STROKE_WIDTH_DP),
            opacity = opacity.coerceIn(MIN_OPACITY, MAX_OPACITY),
            shadowRadiusDp = shadowRadiusDp.coerceIn(MIN_SHADOW_RADIUS_DP, MAX_SHADOW_RADIUS_DP),
            shadowOffsetYDp = shadowOffsetYDp.coerceIn(0f, MAX_SHADOW_OFFSET_DP),
            pillAlpha = pillAlpha.coerceIn(0.08f, 0.70f),
            customImageUri = customImageUri?.takeIf { it.isNotBlank() },
            depthSubjectUri = depthSubjectUri?.takeIf { it.isNotBlank() },
            depthStrength = depthStrength.coerceIn(0f, 1f),
            depthScale = depthScale.coerceIn(MIN_DEPTH_SCALE, MAX_DEPTH_SCALE),
            depthOffsetY = depthOffsetY.coerceIn(MIN_DEPTH_OFFSET_Y, MAX_DEPTH_OFFSET_Y),
            depthOpacity = depthOpacity.coerceIn(MIN_DEPTH_OPACITY, 1f),
            depth3dLayers = depth3dLayers.coerceIn(MIN_DEPTH_3D_LAYERS, MAX_DEPTH_3D_LAYERS),
            customLabel = customLabel?.trim()?.take(40)?.takeIf { it.isNotEmpty() },
            skewX = skewX.coerceIn(MIN_SKEW_X, MAX_SKEW_X),
            glowRadiusDp = glowRadiusDp.coerceIn(MIN_GLOW_RADIUS_DP, MAX_GLOW_RADIUS_DP),
            frameCornerRadiusDp = frameCornerRadiusDp.coerceIn(0f, MAX_FRAME_RADIUS_DP),
            framePaddingDp = framePaddingDp.coerceIn(MIN_FRAME_PADDING_DP, MAX_FRAME_PADDING_DP),
            dynamicClockScale = dynamicClockScale.coerceIn(MIN_DYNAMIC_SCALE, MAX_DYNAMIC_SCALE),
            hourStyle = hourStyle.clamped(),
            minuteStyle = minuteStyle.clamped(),
            digitStyles = paddedDigits,
        )
    }

    fun toFontVariationSettings(): String {
        val c = clamped()
        return "'wght' ${c.fontWeight}, 'wdth' ${c.fontWidth.toInt()}, 'ROND' ${c.fontRound.toInt()}, 'slnt' ${c.fontSlant.toInt()}"
    }

    fun toJson(): JSONObject {
        val c = clamped()
        return JSONObject().apply {
            put(KEY_LAYOUT, c.layout.name)
            put(KEY_ALIGNMENT, c.alignment.name)
            put(KEY_FONT_FAMILY, c.fontFamily)
            put(KEY_FONT_WEIGHT, c.fontWeight)
            put(KEY_FONT_WIDTH, c.fontWidth.toDouble())
            put(KEY_FONT_ROUND, c.fontRound.toDouble())
            put(KEY_FONT_SLANT, c.fontSlant.toDouble())
            put(KEY_IS_ITALIC, c.isItalic)
            put(KEY_SIZE_SCALE, c.sizeScale.toDouble())
            put(KEY_STRETCH_X, c.stretchX.toDouble())
            put(KEY_STRETCH_Y, c.stretchY.toDouble())
            put(KEY_OFFSET_X, c.offsetX.toDouble())
            put(KEY_OFFSET_Y, c.offsetY.toDouble())
            put(KEY_ROTATION, c.rotation.toDouble())
            put(KEY_LINE_SPACING, c.lineSpacing.toDouble())
            put(KEY_LETTER_SPACING, c.letterSpacing.toDouble())
            put(KEY_DIGIT_SPACING, c.digitSpacing.toDouble())
            put(KEY_LEADING_ZERO, c.showLeadingZero)
            put(KEY_SHOW_SECONDS, c.showSeconds)
            put(KEY_SHOW_AM_PM, c.showAmPm)
            put(KEY_DATE_POSITION, c.datePosition.name)
            put(KEY_DATE_FORMAT, c.dateFormat.name)
            put(KEY_SHOW_WEATHER, c.showWeather)
            put(KEY_SHOW_ALARM, c.showAlarm)
            put(KEY_SHOW_QUICK_LOOK, c.showQuickLook)
            put(KEY_COLOR_MODE, c.colorMode.name)
            put(KEY_PRIMARY_COLOR, c.primaryColor)
            put(KEY_SECONDARY_COLOR, c.secondaryColor)
            put(KEY_FILL_MODE, c.fillMode.name)
            put(KEY_GRADIENT_ANGLE, c.gradientAngle.toDouble())
            if (c.gradientEndColor != null) put(KEY_GRADIENT_END_COLOR, c.gradientEndColor)
            put(KEY_STROKE_WIDTH_DP, c.strokeWidthDp.toDouble())
            if (c.strokeColor != null) put(KEY_STROKE_COLOR, c.strokeColor)
            put(KEY_OPACITY, c.opacity.toDouble())
            put(KEY_SHOW_SHADOW, c.showShadow)
            put(KEY_SHADOW_RADIUS_DP, c.shadowRadiusDp.toDouble())
            put(KEY_SHADOW_OFFSET_Y_DP, c.shadowOffsetYDp.toDouble())
            put(KEY_SHADOW_COLOR, c.shadowColor)
            put(KEY_PILL_ALPHA, c.pillAlpha.toDouble())
            put(KEY_TILT_PARALLAX, c.tiltParallax)
            if (c.customImageUri != null) put(KEY_CUSTOM_IMAGE_URI, c.customImageUri)
            put(KEY_DEPTH_ENABLED, c.depthEnabled)
            if (c.depthSubjectUri != null) put(KEY_DEPTH_SUBJECT_URI, c.depthSubjectUri)
            put(KEY_DEPTH_STRENGTH, c.depthStrength.toDouble())
            put(KEY_DEPTH_SCALE, c.depthScale.toDouble())
            put(KEY_DEPTH_OFFSET_Y, c.depthOffsetY.toDouble())
            put(KEY_DEPTH_OPACITY, c.depthOpacity.toDouble())
            put(KEY_DEPTH_PARALLAX, c.depthParallax)
            put(KEY_DEPTH_3D_TEXT, c.depth3dText)
            put(KEY_DEPTH_3D_LAYERS, c.depth3dLayers)
            if (c.depth3dColor != null) put(KEY_DEPTH_3D_COLOR, c.depth3dColor)
            if (c.customLabel != null) put(KEY_CUSTOM_LABEL, c.customLabel)
            put(KEY_LABEL_POSITION, c.labelPosition.name)
            put(KEY_SHOW_COLON, c.showColon)
            put(KEY_BLINK_COLON, c.blinkColon)
            put(KEY_TABULAR_DIGITS, c.useTabularDigits)
            put(KEY_UPPERCASE_DATE, c.uppercaseDate)
            put(KEY_DATE_SEPARATOR, c.dateSeparator.name)
            put(KEY_SKEW_X, c.skewX.toDouble())
            put(KEY_SHOW_GLOW, c.showGlow)
            put(KEY_GLOW_RADIUS_DP, c.glowRadiusDp.toDouble())
            if (c.glowColor != null) put(KEY_GLOW_COLOR, c.glowColor)
            put(KEY_FRAME_STYLE, c.frameStyle.name)
            put(KEY_FRAME_RADIUS_DP, c.frameCornerRadiusDp.toDouble())
            put(KEY_FRAME_PADDING_DP, c.framePaddingDp.toDouble())
            if (c.frameColor != null) put(KEY_FRAME_COLOR, c.frameColor)
            put(KEY_HIDE_SMARTSPACE, c.hideSmartspace)
            put(KEY_DYNAMIC_CLOCK, c.dynamicClock)
            put(KEY_DYNAMIC_CLOCK_SCALE, c.dynamicClockScale.toDouble())
            put(KEY_MUSIC_CLOCK, c.musicClockEnabled)
            put(KEY_EDIT_MODE, c.editMode.name)
            if (!c.hourStyle.isDefault) put(KEY_HOUR_STYLE, c.hourStyle.toJson())
            if (!c.minuteStyle.isDefault) put(KEY_MINUTE_STYLE, c.minuteStyle.toJson())
            if (c.digitStyles.any { !it.isDefault }) {
                put(
                    KEY_DIGIT_STYLES,
                    JSONArray().apply { c.digitStyles.forEach { put(it.toJson()) } },
                )
            }
        }
    }

    companion object {
        const val METADATA_KEY = "clockMaker"
        const val DEFAULT_FONT_FAMILY = "google-sans-flex-clock"

        const val MIN_WEIGHT = 100
        const val MAX_WEIGHT = 1000
        const val MIN_WIDTH_AXIS = 50f
        const val MAX_WIDTH_AXIS = 150f
        const val MIN_ROUND_AXIS = 0f
        const val MAX_ROUND_AXIS = 100f
        const val MIN_SLANT_AXIS = -12f
        const val MAX_SLANT_AXIS = 0f

        const val MIN_SIZE_SCALE = 0.60f
        const val MAX_SIZE_SCALE = 1.50f
        const val MIN_STRETCH = 0.55f
        const val MAX_STRETCH_X = 1.60f
        const val MAX_STRETCH_Y = 1.80f
        const val MIN_OFFSET_X = -0.42f
        const val MAX_OFFSET_X = 0.42f
        const val MIN_OFFSET_Y = -0.38f
        const val MAX_OFFSET_Y = 0.38f
        const val MIN_ROTATION = -45f
        const val MAX_ROTATION = 45f

        const val MIN_LINE_SPACING = -0.30f
        const val MAX_LINE_SPACING = 0.40f
        const val MIN_LETTER_SPACING = -0.12f
        const val MAX_LETTER_SPACING = 0.25f
        const val MIN_DIGIT_SPACING = -0.15f
        const val MAX_DIGIT_SPACING = 0.30f

        const val MIN_STROKE_WIDTH_DP = 1.0f
        const val MAX_STROKE_WIDTH_DP = 8.0f
        const val MIN_OPACITY = 0.25f
        const val MAX_OPACITY = 1.0f
        const val MIN_SHADOW_RADIUS_DP = 2.0f
        const val MAX_SHADOW_RADIUS_DP = 20.0f
        const val MAX_SHADOW_OFFSET_DP = 10.0f

        const val MIN_DEPTH_SCALE = 0.60f
        const val MAX_DEPTH_SCALE = 1.50f
        const val MIN_DEPTH_OFFSET_Y = -0.25f
        const val MAX_DEPTH_OFFSET_Y = 0.25f
        const val MIN_DEPTH_OPACITY = 0.30f
        const val MIN_DEPTH_3D_LAYERS = 2
        const val MAX_DEPTH_3D_LAYERS = 12

        const val MIN_SKEW_X = -0.35f
        const val MAX_SKEW_X = 0.35f
        const val MIN_GLOW_RADIUS_DP = 4f
        const val MAX_GLOW_RADIUS_DP = 28f
        const val MAX_FRAME_RADIUS_DP = 40f
        const val MIN_FRAME_PADDING_DP = 8f
        const val MAX_FRAME_PADDING_DP = 32f
        const val MIN_DYNAMIC_SCALE = 0.45f
        const val MAX_DYNAMIC_SCALE = 0.90f

        const val DEFAULT_PRIMARY_COLOR = Color.WHITE
        val DEFAULT_SECONDARY_COLOR = Color.parseColor("#8AB4F8")
        val DEFAULT_SHADOW_COLOR = Color.argb(128, 0, 0, 0)

        val DEFAULT_DIGIT_STYLES = List(4) { ClockMakerElementStyle.DEFAULT }

        private const val KEY_LAYOUT = "layout"
        private const val KEY_ALIGNMENT = "alignment"
        private const val KEY_FONT_FAMILY = "font"
        private const val KEY_FONT_WEIGHT = "weight"
        private const val KEY_FONT_WIDTH = "width"
        private const val KEY_FONT_ROUND = "round"
        private const val KEY_FONT_SLANT = "slant"
        private const val KEY_IS_ITALIC = "italic"
        private const val KEY_SIZE_SCALE = "scale"
        private const val KEY_STRETCH_X = "stretchX"
        private const val KEY_STRETCH_Y = "stretchY"
        private const val KEY_OFFSET_X = "offsetX"
        private const val KEY_OFFSET_Y = "offsetY"
        private const val KEY_ROTATION = "rotation"
        private const val KEY_LINE_SPACING = "lineSpacing"
        private const val KEY_LETTER_SPACING = "letterSpacing"
        private const val KEY_DIGIT_SPACING = "digitSpacing"
        private const val KEY_LEADING_ZERO = "leadingZero"
        private const val KEY_SHOW_SECONDS = "seconds"
        private const val KEY_SHOW_AM_PM = "ampm"
        private const val KEY_DATE_POSITION = "datePos"
        private const val KEY_DATE_FORMAT = "dateFmt"
        private const val KEY_SHOW_WEATHER = "weather"
        private const val KEY_SHOW_ALARM = "alarm"
        private const val KEY_SHOW_QUICK_LOOK = "quickLook"
        private const val KEY_COLOR_MODE = "colorMode"
        private const val KEY_PRIMARY_COLOR = "primaryColor"
        private const val KEY_SECONDARY_COLOR = "secondaryColor"
        private const val KEY_FILL_MODE = "fillMode"
        private const val KEY_GRADIENT_ANGLE = "gradAngle"
        private const val KEY_GRADIENT_END_COLOR = "gradEnd"
        private const val KEY_STROKE_WIDTH_DP = "strokeWidth"
        private const val KEY_STROKE_COLOR = "strokeColor"
        private const val KEY_OPACITY = "opacity"
        private const val KEY_SHOW_SHADOW = "shadow"
        private const val KEY_SHADOW_RADIUS_DP = "shadowRadius"
        private const val KEY_SHADOW_OFFSET_Y_DP = "shadowOffY"
        private const val KEY_SHADOW_COLOR = "shadowColor"
        private const val KEY_PILL_ALPHA = "pillAlpha"
        private const val KEY_TILT_PARALLAX = "tilt"
        private const val KEY_CUSTOM_IMAGE_URI = "bgUri"
        private const val KEY_DEPTH_ENABLED = "depthOn"
        private const val KEY_DEPTH_SUBJECT_URI = "depthUri"
        private const val KEY_DEPTH_STRENGTH = "depthStr"
        private const val KEY_DEPTH_SCALE = "depthScale"
        private const val KEY_DEPTH_OFFSET_Y = "depthOffY"
        private const val KEY_DEPTH_OPACITY = "depthAlpha"
        private const val KEY_DEPTH_PARALLAX = "depthTilt"
        private const val KEY_DEPTH_3D_TEXT = "depth3d"
        private const val KEY_DEPTH_3D_LAYERS = "depth3dN"
        private const val KEY_DEPTH_3D_COLOR = "depth3dCol"
        private const val KEY_CUSTOM_LABEL = "label"
        private const val KEY_LABEL_POSITION = "labelPos"
        private const val KEY_SHOW_COLON = "colon"
        private const val KEY_BLINK_COLON = "blinkColon"
        private const val KEY_TABULAR_DIGITS = "tabular"
        private const val KEY_UPPERCASE_DATE = "upperDate"
        private const val KEY_DATE_SEPARATOR = "dateSep"
        private const val KEY_SKEW_X = "skewX"
        private const val KEY_SHOW_GLOW = "glow"
        private const val KEY_GLOW_RADIUS_DP = "glowRadius"
        private const val KEY_GLOW_COLOR = "glowCol"
        private const val KEY_FRAME_STYLE = "frame"
        private const val KEY_FRAME_RADIUS_DP = "frameR"
        private const val KEY_FRAME_PADDING_DP = "framePad"
        private const val KEY_FRAME_COLOR = "frameCol"
        private const val KEY_HIDE_SMARTSPACE = "hideSs"
        private const val KEY_DYNAMIC_CLOCK = "dynClock"
        private const val KEY_DYNAMIC_CLOCK_SCALE = "dynScale"
        private const val KEY_MUSIC_CLOCK = "musicClk"
        private const val KEY_EDIT_MODE = "editMode"
        private const val KEY_HOUR_STYLE = "hourStyle"
        private const val KEY_MINUTE_STYLE = "minStyle"
        private const val KEY_DIGIT_STYLES = "digits"

        val DEFAULT = ClockMakerConfig()

        fun fromJson(json: JSONObject?): ClockMakerConfig {
            if (json == null) return DEFAULT
            val digitsArr = json.optJSONArray(KEY_DIGIT_STYLES)
            val parsedDigits =
                if (digitsArr != null) {
                    List(4) { idx ->
                        ClockMakerElementStyle.fromJson(digitsArr.optJSONObject(idx))
                    }
                } else {
                    DEFAULT_DIGIT_STYLES
                }
            return ClockMakerConfig(
                    layout = ClockMakerLayout.fromName(json.optString(KEY_LAYOUT, null)),
                    alignment = ClockMakerAlignment.fromName(json.optString(KEY_ALIGNMENT, null)),
                    fontFamily =
                        json.optString(KEY_FONT_FAMILY, DEFAULT_FONT_FAMILY)
                            .ifBlank { DEFAULT_FONT_FAMILY },
                    fontWeight = json.optInt(KEY_FONT_WEIGHT, DEFAULT.fontWeight),
                    fontWidth =
                        json.optDouble(KEY_FONT_WIDTH, DEFAULT.fontWidth.toDouble()).toFloat(),
                    fontRound =
                        json.optDouble(KEY_FONT_ROUND, DEFAULT.fontRound.toDouble()).toFloat(),
                    fontSlant =
                        json.optDouble(KEY_FONT_SLANT, DEFAULT.fontSlant.toDouble()).toFloat(),
                    isItalic = json.optBoolean(KEY_IS_ITALIC, DEFAULT.isItalic),
                    sizeScale =
                        json.optDouble(KEY_SIZE_SCALE, DEFAULT.sizeScale.toDouble()).toFloat(),
                    stretchX = json.optDouble(KEY_STRETCH_X, DEFAULT.stretchX.toDouble()).toFloat(),
                    stretchY = json.optDouble(KEY_STRETCH_Y, DEFAULT.stretchY.toDouble()).toFloat(),
                    offsetX = json.optDouble(KEY_OFFSET_X, DEFAULT.offsetX.toDouble()).toFloat(),
                    offsetY = json.optDouble(KEY_OFFSET_Y, DEFAULT.offsetY.toDouble()).toFloat(),
                    rotation = json.optDouble(KEY_ROTATION, DEFAULT.rotation.toDouble()).toFloat(),
                    lineSpacing =
                        json.optDouble(KEY_LINE_SPACING, DEFAULT.lineSpacing.toDouble()).toFloat(),
                    letterSpacing =
                        json.optDouble(KEY_LETTER_SPACING, DEFAULT.letterSpacing.toDouble())
                            .toFloat(),
                    digitSpacing =
                        json.optDouble(KEY_DIGIT_SPACING, DEFAULT.digitSpacing.toDouble())
                            .toFloat(),
                    showLeadingZero = json.optBoolean(KEY_LEADING_ZERO, DEFAULT.showLeadingZero),
                    showSeconds = json.optBoolean(KEY_SHOW_SECONDS, DEFAULT.showSeconds),
                    showAmPm = json.optBoolean(KEY_SHOW_AM_PM, DEFAULT.showAmPm),
                    datePosition =
                        ClockMakerDatePosition.fromName(json.optString(KEY_DATE_POSITION, null)),
                    dateFormat =
                        ClockMakerDateFormat.fromName(json.optString(KEY_DATE_FORMAT, null)),
                    showWeather = json.optBoolean(KEY_SHOW_WEATHER, DEFAULT.showWeather),
                    showAlarm = json.optBoolean(KEY_SHOW_ALARM, DEFAULT.showAlarm),
                    showQuickLook = json.optBoolean(KEY_SHOW_QUICK_LOOK, DEFAULT.showQuickLook),
                    colorMode = ClockMakerColorMode.fromName(json.optString(KEY_COLOR_MODE, null)),
                    primaryColor = json.optInt(KEY_PRIMARY_COLOR, DEFAULT_PRIMARY_COLOR),
                    secondaryColor = json.optInt(KEY_SECONDARY_COLOR, DEFAULT_SECONDARY_COLOR),
                    fillMode = ClockMakerFillMode.fromName(json.optString(KEY_FILL_MODE, null)),
                    gradientAngle =
                        json.optDouble(KEY_GRADIENT_ANGLE, DEFAULT.gradientAngle.toDouble())
                            .toFloat(),
                    gradientEndColor =
                        if (json.has(KEY_GRADIENT_END_COLOR) && !json.isNull(KEY_GRADIENT_END_COLOR))
                            json.optInt(KEY_GRADIENT_END_COLOR)
                        else null,
                    strokeWidthDp =
                        json.optDouble(KEY_STROKE_WIDTH_DP, DEFAULT.strokeWidthDp.toDouble())
                            .toFloat(),
                    strokeColor =
                        if (json.has(KEY_STROKE_COLOR) && !json.isNull(KEY_STROKE_COLOR))
                            json.optInt(KEY_STROKE_COLOR)
                        else null,
                    opacity = json.optDouble(KEY_OPACITY, DEFAULT.opacity.toDouble()).toFloat(),
                    showShadow = json.optBoolean(KEY_SHOW_SHADOW, DEFAULT.showShadow),
                    shadowRadiusDp =
                        json.optDouble(KEY_SHADOW_RADIUS_DP, DEFAULT.shadowRadiusDp.toDouble())
                            .toFloat(),
                    shadowOffsetYDp =
                        json.optDouble(KEY_SHADOW_OFFSET_Y_DP, DEFAULT.shadowOffsetYDp.toDouble())
                            .toFloat(),
                    shadowColor = json.optInt(KEY_SHADOW_COLOR, DEFAULT_SHADOW_COLOR),
                    pillAlpha =
                        json.optDouble(KEY_PILL_ALPHA, DEFAULT.pillAlpha.toDouble()).toFloat(),
                    tiltParallax = json.optBoolean(KEY_TILT_PARALLAX, DEFAULT.tiltParallax),
                    customImageUri =
                        json.optString(KEY_CUSTOM_IMAGE_URI, "").takeIf { it.isNotBlank() },
                    depthEnabled = json.optBoolean(KEY_DEPTH_ENABLED, DEFAULT.depthEnabled),
                    depthSubjectUri =
                        json.optString(KEY_DEPTH_SUBJECT_URI, "").takeIf { it.isNotBlank() },
                    depthStrength =
                        json.optDouble(KEY_DEPTH_STRENGTH, DEFAULT.depthStrength.toDouble())
                            .toFloat(),
                    depthScale =
                        json.optDouble(KEY_DEPTH_SCALE, DEFAULT.depthScale.toDouble()).toFloat(),
                    depthOffsetY =
                        json.optDouble(KEY_DEPTH_OFFSET_Y, DEFAULT.depthOffsetY.toDouble())
                            .toFloat(),
                    depthOpacity =
                        json.optDouble(KEY_DEPTH_OPACITY, DEFAULT.depthOpacity.toDouble())
                            .toFloat(),
                    depthParallax = json.optBoolean(KEY_DEPTH_PARALLAX, DEFAULT.depthParallax),
                    depth3dText = json.optBoolean(KEY_DEPTH_3D_TEXT, DEFAULT.depth3dText),
                    depth3dLayers = json.optInt(KEY_DEPTH_3D_LAYERS, DEFAULT.depth3dLayers),
                    depth3dColor =
                        if (json.has(KEY_DEPTH_3D_COLOR) && !json.isNull(KEY_DEPTH_3D_COLOR))
                            json.optInt(KEY_DEPTH_3D_COLOR)
                        else null,
                    customLabel =
                        json.optString(KEY_CUSTOM_LABEL, "").takeIf { it.isNotBlank() },
                    labelPosition =
                        ClockMakerLabelPosition.fromName(json.optString(KEY_LABEL_POSITION, null)),
                    showColon = json.optBoolean(KEY_SHOW_COLON, DEFAULT.showColon),
                    blinkColon = json.optBoolean(KEY_BLINK_COLON, DEFAULT.blinkColon),
                    useTabularDigits = json.optBoolean(KEY_TABULAR_DIGITS, DEFAULT.useTabularDigits),
                    uppercaseDate = json.optBoolean(KEY_UPPERCASE_DATE, DEFAULT.uppercaseDate),
                    dateSeparator =
                        ClockMakerSeparator.fromName(json.optString(KEY_DATE_SEPARATOR, null)),
                    skewX = json.optDouble(KEY_SKEW_X, DEFAULT.skewX.toDouble()).toFloat(),
                    showGlow = json.optBoolean(KEY_SHOW_GLOW, DEFAULT.showGlow),
                    glowRadiusDp =
                        json.optDouble(KEY_GLOW_RADIUS_DP, DEFAULT.glowRadiusDp.toDouble())
                            .toFloat(),
                    glowColor =
                        if (json.has(KEY_GLOW_COLOR) && !json.isNull(KEY_GLOW_COLOR))
                            json.optInt(KEY_GLOW_COLOR)
                        else null,
                    frameStyle =
                        ClockMakerFrameStyle.fromName(json.optString(KEY_FRAME_STYLE, null)),
                    frameCornerRadiusDp =
                        json.optDouble(KEY_FRAME_RADIUS_DP, DEFAULT.frameCornerRadiusDp.toDouble())
                            .toFloat(),
                    framePaddingDp =
                        json.optDouble(KEY_FRAME_PADDING_DP, DEFAULT.framePaddingDp.toDouble())
                            .toFloat(),
                    frameColor =
                        if (json.has(KEY_FRAME_COLOR) && !json.isNull(KEY_FRAME_COLOR))
                            json.optInt(KEY_FRAME_COLOR)
                        else null,
                    hideSmartspace = json.optBoolean(KEY_HIDE_SMARTSPACE, DEFAULT.hideSmartspace),
                    dynamicClock = json.optBoolean(KEY_DYNAMIC_CLOCK, DEFAULT.dynamicClock),
                    dynamicClockScale =
                        json.optDouble(KEY_DYNAMIC_CLOCK_SCALE, DEFAULT.dynamicClockScale.toDouble())
                            .toFloat(),
                    musicClockEnabled = json.optBoolean(KEY_MUSIC_CLOCK, DEFAULT.musicClockEnabled),
                    editMode = ClockMakerEditMode.fromName(json.optString(KEY_EDIT_MODE, null)),
                    hourStyle = ClockMakerElementStyle.fromJson(json.optJSONObject(KEY_HOUR_STYLE)),
                    minuteStyle =
                        ClockMakerElementStyle.fromJson(json.optJSONObject(KEY_MINUTE_STYLE)),
                    digitStyles = parsedDigits,
                )
                .clamped()
        }

        fun fromSettings(settings: ClockSettings?): ClockMakerConfig =
            fromJson(settings?.metadata?.optJSONObject(METADATA_KEY))

        fun writeToMetadata(metadata: JSONObject, config: ClockMakerConfig): JSONObject =
            metadata.put(METADATA_KEY, config.toJson())

        fun sameInMetadata(a: JSONObject?, b: JSONObject?): Boolean =
            a?.optJSONObject(METADATA_KEY)?.toString() == b?.optJSONObject(METADATA_KEY)?.toString()

        /** Resolves an installed font family safely from the un-overridden system font map. */
        fun resolveTypeface(familyName: String, weight: Int, isItalic: Boolean): Typeface {
            val fontMap = Typeface.getSystemFontMap().orEmpty()
            val base =
                fontMap[familyName]
                    ?: fontMap[DEFAULT_FONT_FAMILY]
                    ?: fontMap["sans-serif"]
                    ?: Typeface.DEFAULT
            return Typeface.create(base, weight.coerceIn(100, 1000), isItalic)
        }
    }
}
