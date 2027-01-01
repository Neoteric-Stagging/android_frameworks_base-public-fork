/*
 * SPDX-FileCopyrightText: Ghosuto (Lunaris AOSP)
 * SPDX-FileCopyrightText: Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shared.clocks.maker

import android.animation.ValueAnimator
import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.icu.text.DateFormat
import android.icu.util.Calendar
import android.icu.util.TimeZone
import android.net.Uri
import android.system.Os
import android.system.OsConstants
import android.text.TextPaint
import android.view.View
import android.view.animation.DecelerateInterpolator
import com.android.systemui.plugins.keyguard.data.model.AlarmData
import com.android.systemui.plugins.keyguard.data.model.WeatherData
import com.android.systemui.plugins.keyguard.ui.clocks.TimeFormatKind
import java.util.Locale
import java.util.concurrent.Executors
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * Unified, lightweight Canvas-based clock view powering Neoteric's Clock Maker.
 *
 * Implements 10 distinct clock layouts (including Analog and Glass Pill), per-hour/minute and
 * per-digit transform/color/font overrides, global drag offset, rotation, One UI-style glyph
 * stretching, variable font axes, angled gradients, fill+outline, custom shadow, seconds ticker,
 * QuickLook weather/alarm/date chips, optional 3D tilt-shift parallax, and burn-in-safe AOD.
 */
@SuppressLint("ViewConstructor")
class ClockMakerView(
    context: Context,
    private val isLargeClock: Boolean,
    initialConfig: ClockMakerConfig = ClockMakerConfig.DEFAULT,
) : View(context) {

    var config: ClockMakerConfig = initialConfig.clamped()
        set(value) {
            val clamped = value.clamped()
            if (field == clamped) return
            val oldDateFmt = field.dateFormat
            val oldSeconds = field.showSeconds || field.blinkColon
            val oldTilt = field.tiltParallax || (field.depthEnabled && field.depthParallax)
            val oldSubjectUri = field.depthSubjectUri
            field = clamped
            if (oldDateFmt != clamped.dateFormat) dateFormatter = null
            invalidateCaches()
            val newSeconds = clamped.showSeconds || clamped.blinkColon
            if (oldSeconds != newSeconds) updateSecondsTicker()
            val newTilt = clamped.tiltParallax || (clamped.depthEnabled && clamped.depthParallax)
            if (oldTilt != newTilt) updateTiltListener()
            if (oldSubjectUri != clamped.depthSubjectUri) loadDepthSubjectIfNeeded()
            updateMusicTicker()
            refreshTimeInternal(notifyLayout = false)
            requestLayout()
            invalidate()
        }

    var lockscreenColor: Int = Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            invalidateShader()
            invalidate()
        }

    var aodColor: Int = Color.WHITE
        set(value) {
            if (field == value) return
            field = value
            invalidate()
        }

    var dozeFraction: Float = 0f
        set(value) {
            val clamped = value.coerceIn(0f, 1f)
            if (field == clamped) return
            field = clamped
            invalidateCaches()
            updateSecondsTicker()
            updateTiltListener()
            updateMusicTicker()
            requestLayout()
            invalidate()
        }

    var timeZone: TimeZone = TimeZone.getDefault()
        set(value) {
            field = value
            calendar.timeZone = value
            dateFormatter = null
            refreshTime()
        }

    var locale: Locale = Locale.getDefault()
        set(value) {
            field = value
            dateFormatter = null
            refreshTime()
        }

    var formatKind: TimeFormatKind = TimeFormatKind.getFromContext(context)
        set(value) {
            if (field == value) return
            field = value
            refreshTime()
        }

    var weatherText: String = ""
        private set

    var alarmText: String = ""
        private set

    fun setWeatherData(data: WeatherData) {
        weatherText = "${data.temperature}°${if (data.useCelsius) "C" else "F"}"
        requestLayout()
        invalidate()
    }

    fun setAlarmData(data: AlarmData) {
        val triggerMs = data.nextAlarmMillis
        alarmText =
            if (triggerMs != null && triggerMs > 0L) {
                val fmt =
                    DateFormat.getInstanceForSkeleton(
                        if (formatKind == TimeFormatKind.FULL_DAY) "Hm" else "hm",
                        locale,
                    )
                fmt.timeZone = timeZone
                "⏰ ${fmt.format(triggerMs)}"
            } else {
                ""
            }
        requestLayout()
        invalidate()
    }

    private var baseFontSizePx: Float = if (isLargeClock) dp(112f) else dp(58f)

    private val calendar: Calendar = Calendar.getInstance(timeZone)
    private var hourText = "12"
    private var minuteText = "00"
    private var secondText = "00"
    private var amPmText = ""
    private var fullTimeText = "12:00"
    private var dateText = ""
    private var hourVal = 12
    private var minuteVal = 0
    private var secondVal = 0
    private var dateFormatter: DateFormat? = null

    private val primaryPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
    private val secondaryPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
    private val strokePaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
    private val metaPaint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply { isSubpixelText = true }
    private val shapePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val handPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { strokeCap = Paint.Cap.ROUND }
    private val bounds = Rect()
    private val bounds2 = Rect()
    private val pillRect = RectF()
    private val subjectPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
    private val subjectDestRect = RectF()
    private var depthSubjectBitmap: Bitmap? = null
    private var loadedSubjectUri: String? = null
    private var isDepthPass = false
    private var depthLayerColor = Color.DKGRAY

    // Lunaris-style Dynamic Clock state (smoothly scales/shifts when notifications appear).
    private var hasNotifications: Boolean = false
    private var notificationFraction: Float = 0f
    private var dynamicAnimator: ValueAnimator? = null

    // Music Clock state (shows animated equalizer pulse when media is active).
    private var isMediaActive: Boolean = false
    private var musicPhase: Float = 0f
    private val musicTickRunnable =
        object : Runnable {
            override fun run() {
                if (!isAttachedToWindow || !isMediaActive || !config.musicClockEnabled || dozeFraction > 0.5f) {
                    return
                }
                musicPhase += 0.38f
                invalidate()
                postDelayed(this, 80L)
            }
        }

    fun setHasMedia(active: Boolean) {
        if (isMediaActive == active) return
        isMediaActive = active
        updateMusicTicker()
        invalidate()
    }

    private fun updateMusicTicker() {
        removeCallbacks(musicTickRunnable)
        if (isAttachedToWindow && isMediaActive && config.musicClockEnabled && dozeFraction <= 0.5f) {
            post(musicTickRunnable)
        }
    }

    fun setHasNotifications(present: Boolean, animate: Boolean = true) {
        if (hasNotifications == present) return
        hasNotifications = present
        updateContentBottom()
        val target = if (present) 1f else 0f
        dynamicAnimator?.cancel()
        if (!animate || !isAttachedToWindow) {
            notificationFraction = target
            invalidate()
            return
        }
        dynamicAnimator =
            ValueAnimator.ofFloat(notificationFraction, target).apply {
                duration = 280L
                interpolator = DecelerateInterpolator()
                addUpdateListener { anim ->
                    notificationFraction = anim.animatedValue as Float
                    invalidate()
                }
                start()
            }
    }

    private val _contentBottom = MutableStateFlow<Int?>(0)

    /**
     * How far below the top of this view its drawing ends, so that notifications and media can
     * start there. Dragging the clock moves the drawing but not the view.
     *
     * Null if the clock was dragged down so far that there is more room above it.
     */
    val contentBottom: StateFlow<Int?> = _contentBottom.asStateFlow()

    /** Mirrors the transformation in [onDraw], for the state the clock is heading to. */
    private fun updateContentBottom() {
        val height = measuredHeight
        val isShrunk = config.dynamicClock && hasNotifications
        val scale = if (isShrunk) config.dynamicClockScale else 1f
        val shift =
            config.offsetY * resources.displayMetrics.heightPixels * 0.45f -
                if (isShrunk) height * 0.22f else 0f
        _contentBottom.value =
            if (shift > height * 0.25f) {
                null
            } else {
                (height / 2f * (1f + scale) + shift).roundToInt().coerceAtLeast(0)
            }
    }

    private val typefaceCache = HashMap<String, Typeface>(6)
    private var cachedGradient: LinearGradient? = null
    private var gradKeyW = -1f
    private var gradKeyH = -1f
    private var gradKeyStart = 0
    private var gradKeyEnd = 0
    private var gradKeyAngle = -1f

    private var measuredContentWidth = 0f
    private var measuredContentHeight = 0f

    // Seconds / blinking colon ticker — active only when attached, non-dozing, and needed.
    private val secondTickRunnable =
        object : Runnable {
            override fun run() {
                val needsTick = config.showSeconds || (config.showColon && config.blinkColon)
                if (!isAttachedToWindow || !needsTick || dozeFraction > 0.5f) return
                refreshTimeInternal(notifyLayout = false)
                invalidate()
                val delayMs = 1000L - (System.currentTimeMillis() % 1000L)
                postDelayed(this, delayMs.coerceAtLeast(100L))
            }
        }

    // 3D tilt-shift parallax sensor listener.
    private var sensorManager: SensorManager? = null
    private var tiltSensor: Sensor? = null
    private var tiltRegistered = false
    private var tiltX = 0f
    private var tiltY = 0f
    private val rotMatrix = FloatArray(9)
    private val orientationAngles = FloatArray(3)
    private val tiltListener =
        object : SensorEventListener {
            override fun onSensorChanged(event: SensorEvent) {
                SensorManager.getRotationMatrixFromVector(rotMatrix, event.values)
                SensorManager.getOrientation(rotMatrix, orientationAngles)
                // Clamp gently so parallax feels tactile and subtle.
                val targetX = (orientationAngles[2] * 14f).coerceIn(-12f, 12f)
                val targetY = (orientationAngles[1] * 14f).coerceIn(-12f, 12f)
                if (abs(targetX - tiltX) > 0.15f || abs(targetY - tiltY) > 0.15f) {
                    tiltX += (targetX - tiltX) * 0.25f
                    tiltY += (targetY - tiltY) * 0.25f
                    invalidate()
                }
            }

            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) {}
        }

    init {
        importantForAccessibility = IMPORTANT_FOR_ACCESSIBILITY_YES
        refreshTimeInternal(notifyLayout = false)
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        updateSecondsTicker()
        updateTiltListener()
        updateMusicTicker()
        loadDepthSubjectIfNeeded()
    }

    override fun onDetachedFromWindow() {
        removeCallbacks(secondTickRunnable)
        removeCallbacks(musicTickRunnable)
        unregisterTiltListener()
        dynamicAnimator?.cancel()
        dynamicAnimator = null
        super.onDetachedFromWindow()
    }

    private fun loadDepthSubjectIfNeeded() {
        val uriStr = if (isLargeClock && config.depthEnabled) config.depthSubjectUri else null
        if (uriStr == loadedSubjectUri) return
        loadedSubjectUri = uriStr
        if (uriStr.isNullOrBlank()) {
            depthSubjectBitmap = null
            invalidate()
            return
        }
        val appCtx = context.applicationContext
        val maxDim = resources.displayMetrics.widthPixels.coerceIn(720, 1440)
        DEPTH_DECODE_EXECUTOR.execute {
            val decoded =
                try {
                    val uri = Uri.parse(uriStr)
                    appCtx.contentResolver.openFileDescriptor(uri, "r")?.use { pfd ->
                        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                        BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, opts)
                        Os.lseek(pfd.fileDescriptor, 0L, OsConstants.SEEK_SET)
                        var sample = 1
                        while (opts.outWidth / sample > maxDim || opts.outHeight / sample > maxDim) {
                            sample *= 2
                        }
                        val decodeOpts =
                            BitmapFactory.Options().apply {
                                inSampleSize = sample
                                inPreferredConfig = Bitmap.Config.ARGB_8888
                            }
                        BitmapFactory.decodeFileDescriptor(pfd.fileDescriptor, null, decodeOpts)
                    }
                } catch (_: Exception) {
                    null
                }
            post {
                if (loadedSubjectUri == uriStr) {
                    depthSubjectBitmap = decoded
                    invalidate()
                }
            }
        }
    }

    private fun updateSecondsTicker() {
        removeCallbacks(secondTickRunnable)
        val needsTick = config.showSeconds || (config.showColon && config.blinkColon)
        if (isAttachedToWindow && needsTick && dozeFraction <= 0.5f) {
            post(secondTickRunnable)
        }
    }

    private fun updateTiltListener() {
        val wantsTilt = config.tiltParallax || (config.depthEnabled && config.depthParallax)
        if (isAttachedToWindow && isLargeClock && wantsTilt && dozeFraction <= 0.5f) {
            if (!tiltRegistered) {
                val sm =
                    sensorManager
                        ?: (context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager)
                            ?.also { sensorManager = it }
                val sensor =
                    tiltSensor
                        ?: sm?.getDefaultSensor(Sensor.TYPE_ROTATION_VECTOR)?.also {
                            tiltSensor = it
                        }
                if (sm != null && sensor != null) {
                    sm.registerListener(tiltListener, sensor, SensorManager.SENSOR_DELAY_UI)
                    tiltRegistered = true
                }
            }
        } else {
            unregisterTiltListener()
            tiltX = 0f
            tiltY = 0f
        }
    }

    private fun unregisterTiltListener() {
        if (tiltRegistered) {
            sensorManager?.unregisterListener(tiltListener)
            tiltRegistered = false
        }
    }

    fun setFontSizePx(fontSizePx: Float) {
        if (fontSizePx <= 0f || abs(baseFontSizePx - fontSizePx) < 0.5f) return
        baseFontSizePx = fontSizePx
        invalidateShader()
        updateTextMetrics()
        requestLayout()
        invalidate()
    }

    fun refreshTime() {
        refreshTimeInternal(notifyLayout = true)
    }

    private fun refreshTimeInternal(notifyLayout: Boolean) {
        calendar.timeInMillis = System.currentTimeMillis()
        val is24Hour = formatKind == TimeFormatKind.FULL_DAY
        val rawHour =
            if (is24Hour) {
                calendar.get(Calendar.HOUR_OF_DAY)
            } else {
                val h = calendar.get(Calendar.HOUR)
                if (h == 0) 12 else h
            }
        hourVal = rawHour
        minuteVal = calendar.get(Calendar.MINUTE)
        secondVal = calendar.get(Calendar.SECOND)

        hourText = if (config.showLeadingZero) String.format(locale, "%02d", hourVal) else "$hourVal"
        minuteText = String.format(locale, "%02d", minuteVal)
        secondText = String.format(locale, "%02d", secondVal)
        amPmText =
            if (!is24Hour && config.showAmPm) {
                if (calendar.get(Calendar.AM_PM) == Calendar.AM) "AM" else "PM"
            } else {
                ""
            }
        val colon = if (config.showColon) ":" else " "
        fullTimeText =
            if (config.showSeconds && dozeFraction <= 0.5f) {
                "$hourText$colon$minuteText$colon$secondText"
            } else {
                "$hourText$colon$minuteText"
            }

        val formatter =
            dateFormatter
                ?: DateFormat.getInstanceForSkeleton(config.dateFormat.skeleton, locale).apply {
                    timeZone = this@ClockMakerView.timeZone
                    dateFormatter = this
                }
        formatter.timeZone = timeZone
        dateText = formatter.format(calendar.time)
        if (config.dateFormat == ClockMakerDateFormat.DAY_DATE || config.uppercaseDate) {
            dateText = dateText.uppercase(locale)
        }
        contentDescription = "$fullTimeText $dateText"
        if (notifyLayout) {
            updateTextMetrics()
            requestLayout()
            invalidate()
        }
    }

    private fun invalidateCaches() {
        typefaceCache.clear()
        invalidateShader()
    }

    private fun invalidateShader() {
        cachedGradient = null
        gradKeyW = -1f
    }

    private fun resolveTypefaceCached(family: String, weight: Int, italic: Boolean): Typeface {
        val isDozing = dozeFraction > 0.5f
        val effectiveWeight = if (isDozing) min(weight, AOD_MAX_WEIGHT) else weight
        val key = "$family|$effectiveWeight|$italic"
        return typefaceCache.getOrPut(key) {
            ClockMakerConfig.resolveTypeface(family, effectiveWeight, italic)
        }
    }

    private fun resolveEffectiveLayout(): ClockMakerLayout {
        return if (!isLargeClock) {
            when (config.layout) {
                ClockMakerLayout.MINIMAL -> ClockMakerLayout.MINIMAL
                ClockMakerLayout.VERTICAL_BAR -> ClockMakerLayout.VERTICAL_BAR
                ClockMakerLayout.OUTLINE_DUO -> ClockMakerLayout.OUTLINE_DUO
                ClockMakerLayout.PILL -> ClockMakerLayout.PILL
                else -> ClockMakerLayout.HORIZONTAL
            }
        } else {
            config.layout
        }
    }

    private fun resolveTimeTextSizePx(layout: ClockMakerLayout): Float {
        val layoutFactor =
            when (layout) {
                ClockMakerLayout.STACKED -> if (isLargeClock) 0.94f else 0.72f
                ClockMakerLayout.SPLIT_STACKED -> if (isLargeClock) 0.90f else 0.68f
                ClockMakerLayout.OUTLINE_DUO -> if (isLargeClock) 0.92f else 0.68f
                ClockMakerLayout.BIG_HOUR -> if (isLargeClock) 1.02f else 0.70f
                ClockMakerLayout.SIDE_DATE -> if (isLargeClock) 0.66f else 0.76f
                ClockMakerLayout.ANALOG -> if (isLargeClock) 0.24f else 0.70f
                ClockMakerLayout.PILL -> if (isLargeClock) 0.56f else 0.70f
                ClockMakerLayout.HORIZONTAL -> if (isLargeClock) 0.62f else 0.78f
                ClockMakerLayout.MINIMAL -> if (isLargeClock) 0.50f else 0.66f
                ClockMakerLayout.VERTICAL_BAR -> if (isLargeClock) 0.66f else 0.72f
                ClockMakerLayout.IOS_STACKED -> if (isLargeClock) 1.06f else 0.74f
                ClockMakerLayout.WORD_CLOCK -> if (isLargeClock) 0.34f else 0.48f
                ClockMakerLayout.SPLIT_DIAGONAL -> if (isLargeClock) 0.78f else 0.68f
                ClockMakerLayout.DOT_MATRIX -> if (isLargeClock) 0.68f else 0.70f
                ClockMakerLayout.STACKED_RIGHT -> if (isLargeClock) 0.96f else 0.72f
                ClockMakerLayout.TWO_ROW_COMPACT -> if (isLargeClock) 0.88f else 0.70f
            }
        return (baseFontSizePx * layoutFactor * config.sizeScale).coerceIn(
            dp(20f),
            if (isLargeClock) dp(220f) else dp(88f),
        )
    }

    private fun resolveDateTextSizePx(timeSizePx: Float): Float {
        return if (config.layout == ClockMakerLayout.ANALOG && isLargeClock) {
            dp(15f) * config.sizeScale.coerceIn(0.8f, 1.3f)
        } else {
            (timeSizePx * (if (isLargeClock) 0.16f else 0.24f)).coerceIn(dp(12f), dp(24f))
        }
    }

    private fun resolveColors(): Pair<Int, Int> {
        val basePrimary =
            when (config.colorMode) {
                ClockMakerColorMode.WALLPAPER -> lockscreenColor
                ClockMakerColorMode.CUSTOM,
                ClockMakerColorMode.TWO_TONE -> config.primaryColor
            }
        val baseSecondary =
            when (config.colorMode) {
                ClockMakerColorMode.WALLPAPER -> shiftColorLightness(lockscreenColor, 0.80f)
                ClockMakerColorMode.CUSTOM -> basePrimary
                ClockMakerColorMode.TWO_TONE -> config.secondaryColor
            }
        return blendColor(basePrimary, aodColor, dozeFraction) to
            blendColor(baseSecondary, aodColor, dozeFraction)
    }

    private fun buildMetaSummary(): String {
        if (!isLargeClock) return ""
        val parts = ArrayList<String>(3)
        if (config.datePosition != ClockMakerDatePosition.NONE && dateText.isNotBlank()) {
            parts.add(dateText)
        }
        if ((config.showWeather || config.showQuickLook) && weatherText.isNotBlank()) {
            parts.add(weatherText)
        } else if (config.showQuickLook && weatherText.isBlank()) {
            parts.add("22°")
        }
        if ((config.showAlarm || config.showQuickLook) && alarmText.isNotBlank()) {
            parts.add(alarmText)
        }
        val label = config.customLabel
        val base = parts.joinToString(config.dateSeparator.value)
        if (isLargeClock && !label.isNullOrBlank() && config.labelPosition != ClockMakerLabelPosition.NONE) {
            return when {
                base.isBlank() -> label
                config.labelPosition == ClockMakerLabelPosition.TOP -> "$label${config.dateSeparator.value}$base"
                else -> "$base${config.dateSeparator.value}$label"
            }
        }
        return base
    }

    private fun configurePaints() {
        val layout = resolveEffectiveLayout()
        val timeSize = resolveTimeTextSizePx(layout)
        val tf = resolveTypefaceCached(config.fontFamily, config.fontWeight, config.isItalic)
        val strokePx = dp(config.strokeWidthDp)
        val (primaryColor, secondaryColor) = resolveColors()
        val alphaMultiplier = lerp(config.opacity, 0.90f, dozeFraction)
        val alpha = (255f * alphaMultiplier).roundToInt().coerceIn(0, 255)
        val isDozing = dozeFraction > 0.5f
        val fVar = config.toFontVariationSettings()

        val baseLetterSpacing =
            (if (layout == ClockMakerLayout.MINIMAL) config.letterSpacing + 0.04f
            else config.letterSpacing) + config.digitSpacing * 0.5f

        primaryPaint.apply {
            typeface = tf
            textSize = timeSize
            letterSpacing = baseLetterSpacing
            textSkewX = config.skewX
            fontFeatureSettings = if (config.useTabularDigits) "tnum" else "pnum"
            try {
                fontVariationSettings = fVar
            } catch (_: Exception) {}
            color = primaryColor
            this.alpha = alpha
            strokeJoin = Paint.Join.ROUND
            strokeCap = Paint.Cap.ROUND
            strokeWidth = strokePx
            style =
                if (config.fillMode == ClockMakerFillMode.OUTLINE && !isDozing) {
                    Paint.Style.STROKE
                } else {
                    Paint.Style.FILL
                }
            shader = null
            if (config.showGlow && !isDozing) {
                val gc = config.glowColor ?: primaryColor
                setShadowLayer(dp(config.glowRadiusDp), 0f, 0f, gc)
            } else if (config.showShadow && !isDozing) {
                setShadowLayer(
                    dp(config.shadowRadiusDp),
                    0f,
                    dp(config.shadowOffsetYDp),
                    config.shadowColor,
                )
            } else {
                clearShadowLayer()
            }
        }

        secondaryPaint.apply {
            set(primaryPaint)
            color = secondaryColor
            this.alpha = alpha
            if (layout == ClockMakerLayout.OUTLINE_DUO && !isDozing) {
                style = Paint.Style.STROKE
                strokeWidth = strokePx
            } else if (config.fillMode == ClockMakerFillMode.OUTLINE && !isDozing) {
                style = Paint.Style.STROKE
                strokeWidth = strokePx
            } else {
                style = Paint.Style.FILL
            }
            shader = null
        }

        strokePaint.apply {
            set(primaryPaint)
            style = Paint.Style.STROKE
            strokeWidth = strokePx
            color = blendColor(config.strokeColor ?: secondaryColor, aodColor, dozeFraction)
            this.alpha = alpha
            shader = null
            clearShadowLayer()
        }

        metaPaint.apply {
            typeface = resolveTypefaceCached(config.fontFamily, 500, false)
            textSize = resolveDateTextSizePx(timeSize)
            letterSpacing = 0.02f
            color =
                if (config.colorMode == ClockMakerColorMode.TWO_TONE && !isDozing) secondaryColor
                else primaryColor
            this.alpha = (alpha * 0.90f).roundToInt().coerceIn(0, 255)
            style = Paint.Style.FILL
            if (config.showShadow && !isDozing) {
                setShadowLayer(dp(6f), 0f, dp(2f), config.shadowColor)
            } else {
                clearShadowLayer()
            }
        }
    }

    private fun applyGradientIfNeeded(paint: TextPaint, w: Float, h: Float, primaryColor: Int, secondaryColor: Int) {
        if (config.fillMode != ClockMakerFillMode.GRADIENT || dozeFraction > 0.5f || w <= 0f || h <= 0f) {
            paint.shader = null
            return
        }
        val gradStart = primaryColor
        val gradEnd =
            config.gradientEndColor
                ?: if (config.colorMode == ClockMakerColorMode.CUSTOM) {
                    shiftColorLightness(primaryColor, 0.65f)
                } else {
                    secondaryColor
                }
        val angle = config.gradientAngle
        if (
            cachedGradient == null ||
                abs(gradKeyW - w) > 2f ||
                abs(gradKeyH - h) > 2f ||
                gradKeyStart != gradStart ||
                gradKeyEnd != gradEnd ||
                abs(gradKeyAngle - angle) > 0.5f
        ) {
            val rad = Math.toRadians(angle.toDouble())
            val cx = w / 2f
            val cy = h / 2f
            val dx = (cos(rad) * w / 2f).toFloat()
            val dy = (sin(rad) * h / 2f).toFloat()
            cachedGradient =
                LinearGradient(cx - dx, cy - dy, cx + dx, cy + dy, gradStart, gradEnd, Shader.TileMode.CLAMP)
            gradKeyW = w
            gradKeyH = h
            gradKeyStart = gradStart
            gradKeyEnd = gradEnd
            gradKeyAngle = angle
        }
        paint.shader = cachedGradient
    }

    private fun getMetaLine(): String {
        return buildMetaSummary()
    }

    private fun updateTextMetrics() {
        configurePaints()
        val layout = resolveEffectiveLayout()
        val timeSize = primaryPaint.textSize
        val extraLineGap = timeSize * config.lineSpacing
        val metaLine = getMetaLine()
        val showMeta = metaLine.isNotBlank() && config.datePosition != ClockMakerDatePosition.INLINE
        val metaH =
            if (showMeta) {
                metaPaint.getTextBounds(metaLine, 0, metaLine.length, bounds)
                bounds.height().toFloat() + dp(12f)
            } else {
                0f
            }
        val pad =
            dp(10f) +
                (if (config.showGlow) dp(config.glowRadiusDp) else if (config.showShadow) dp(config.shadowRadiusDp) else 0f) +
                (if (config.frameStyle != ClockMakerFrameStyle.NONE && isLargeClock) dp(config.framePaddingDp) else 0f) +
                (if (
                    config.fillMode == ClockMakerFillMode.OUTLINE ||
                        config.fillMode == ClockMakerFillMode.FILL_AND_OUTLINE ||
                        layout == ClockMakerLayout.OUTLINE_DUO
                ) {
                    primaryPaint.strokeWidth
                } else {
                    0f
                })

        when (layout) {
            ClockMakerLayout.ANALOG -> {
                val dialSize = (dp(190f) * config.sizeScale).coerceIn(dp(110f), dp(270f))
                measuredContentWidth = dialSize + pad * 2f
                measuredContentHeight = dialSize + metaH + pad * 2f
            }
            ClockMakerLayout.STACKED,
            ClockMakerLayout.SPLIT_STACKED,
            ClockMakerLayout.OUTLINE_DUO,
            ClockMakerLayout.IOS_STACKED,
            ClockMakerLayout.STACKED_RIGHT -> {
                primaryPaint.getTextBounds(hourText, 0, hourText.length, bounds)
                secondaryPaint.getTextBounds(minuteText, 0, minuteText.length, bounds2)
                val splitOffset = if (layout == ClockMakerLayout.SPLIT_STACKED) timeSize * 0.22f else 0f
                val defaultGap =
                    when (layout) {
                        ClockMakerLayout.IOS_STACKED -> timeSize * -0.02f
                        else -> timeSize * 0.08f
                    }
                val lineGap = max(dp(1f), defaultGap + extraLineGap)
                val stripeW = if (layout == ClockMakerLayout.STACKED_RIGHT) dp(14f) else 0f
                measuredContentWidth =
                    (max(bounds.width(), bounds2.width()) + splitOffset + stripeW) * config.stretchX + pad * 2f
                measuredContentHeight =
                    (bounds.height() + lineGap + bounds2.height()) * config.stretchY + metaH + pad * 2f
            }
            ClockMakerLayout.WORD_CLOCK -> {
                val (w1, w2) = timeToWords(hourVal, minuteVal)
                primaryPaint.getTextBounds(w1, 0, w1.length, bounds)
                secondaryPaint.getTextBounds(w2, 0, w2.length, bounds2)
                measuredContentWidth = max(bounds.width(), bounds2.width()) * config.stretchX + pad * 2f
                measuredContentHeight =
                    (bounds.height() + dp(10f) + bounds2.height()) * config.stretchY + metaH + pad * 2f
            }
            ClockMakerLayout.SPLIT_DIAGONAL -> {
                primaryPaint.getTextBounds(hourText, 0, hourText.length, bounds)
                secondaryPaint.getTextBounds(minuteText, 0, minuteText.length, bounds2)
                measuredContentWidth =
                    (bounds.width() + bounds2.width() + dp(26f)) * config.stretchX + pad * 2f
                measuredContentHeight =
                    (bounds.height() + bounds2.height() * 0.55f) * config.stretchY + metaH + pad * 2f
            }
            ClockMakerLayout.DOT_MATRIX -> {
                primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
                measuredContentWidth = (bounds.width() + dp(34f)) * config.stretchX + pad * 2f
                measuredContentHeight = (bounds.height() + dp(30f)) * config.stretchY + metaH + pad * 2f
            }
            ClockMakerLayout.TWO_ROW_COMPACT -> {
                primaryPaint.getTextBounds(hourText, 0, hourText.length, bounds)
                measuredContentWidth = (bounds.width() + dp(78f)) * config.stretchX + pad * 2f
                measuredContentHeight = (bounds.height() + dp(10f)) * config.stretchY + metaH + pad * 2f
            }
            ClockMakerLayout.BIG_HOUR -> {
                primaryPaint.getTextBounds(hourText, 0, hourText.length, bounds)
                val smallSize = timeSize * 0.46f
                val oldSize = secondaryPaint.textSize
                secondaryPaint.textSize = smallSize
                secondaryPaint.getTextBounds(minuteText, 0, minuteText.length, bounds2)
                secondaryPaint.textSize = oldSize
                measuredContentWidth =
                    (bounds.width() + dp(12f) + bounds2.width()) * config.stretchX + pad * 2f
                measuredContentHeight =
                    max(bounds.height(), bounds2.height() * 2).toFloat() * config.stretchY + metaH + pad * 2f
            }
            ClockMakerLayout.SIDE_DATE -> {
                primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
                val sideW = if (dateText.isNotBlank()) dp(68f) else 0f
                measuredContentWidth =
                    (bounds.width() + sideW) * config.stretchX + pad * 2f
                measuredContentHeight = bounds.height() * config.stretchY + pad * 2f
            }
            ClockMakerLayout.PILL -> {
                primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
                measuredContentWidth =
                    (bounds.width() + dp(40f)) * config.stretchX + pad * 2f
                measuredContentHeight =
                    (bounds.height() + dp(26f)) * config.stretchY + metaH + pad * 2f
            }
            ClockMakerLayout.VERTICAL_BAR -> {
                primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
                measuredContentWidth =
                    (bounds.width() + dp(18f)) * config.stretchX + pad * 2f
                measuredContentHeight = bounds.height() * config.stretchY + metaH + pad * 2f
            }
            ClockMakerLayout.HORIZONTAL,
            ClockMakerLayout.MINIMAL -> {
                primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
                val amPmW =
                    if (amPmText.isNotEmpty()) {
                        metaPaint.getTextBounds(amPmText, 0, amPmText.length, bounds2)
                        bounds2.width() + dp(6f)
                    } else {
                        0f
                    }
                measuredContentWidth = (bounds.width() + amPmW) * config.stretchX + pad * 2f
                measuredContentHeight = bounds.height() * config.stretchY + metaH + pad * 2f
            }
        }
        // Account slightly for rotation so corners don't clip aggressively.
        if (abs(config.rotation) > 1f) {
            val rad = Math.toRadians(abs(config.rotation).toDouble())
            val w = measuredContentWidth
            val h = measuredContentHeight
            measuredContentWidth = (w * cos(rad) + h * sin(rad)).toFloat()
            measuredContentHeight = (w * sin(rad) + h * cos(rad)).toFloat()
        }
    }

    override fun onMeasure(widthMeasureSpec: Int, heightMeasureSpec: Int) {
        updateTextMetrics()
        val desiredW = max(ceil(measuredContentWidth).toInt(), suggestedMinimumWidth)
        val desiredH = max(ceil(measuredContentHeight).toInt(), suggestedMinimumHeight)
        setMeasuredDimension(
            resolveSize(desiredW, widthMeasureSpec),
            resolveSize(desiredH, heightMeasureSpec),
        )
        updateContentBottom()
    }

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        configurePaints()

        val layout = resolveEffectiveLayout()
        val (primaryColor, secondaryColor) = resolveColors()
        applyGradientIfNeeded(
            primaryPaint,
            width.toFloat(),
            height.toFloat(),
            primaryColor,
            secondaryColor,
        )
        applyGradientIfNeeded(
            secondaryPaint,
            width.toFloat(),
            height.toFloat(),
            primaryColor,
            secondaryColor,
        )

        val cx = width / 2f
        val cy = height / 2f
        val shiftX = if (isLargeClock) config.offsetX * resources.displayMetrics.widthPixels * 0.45f else 0f
        val shiftY = if (isLargeClock) config.offsetY * resources.displayMetrics.heightPixels * 0.45f else 0f
        val isDozing = dozeFraction > 0.5f
        val dynFrac = if (isLargeClock && config.dynamicClock && !isDozing) notificationFraction else 0f
        val dynScale = lerp(1f, config.dynamicClockScale, dynFrac)
        val dynShiftY = -height * 0.22f * dynFrac
        val clockTiltScale = if (config.depthEnabled && config.depthParallax) 0.55f + config.depthStrength * 0.45f else 1f

        // 1. Optional 3D extruded depth layers behind the clock digits.
        if (config.depth3dText && !isDozing && layout != ClockMakerLayout.ANALOG) {
            val layers = config.depth3dLayers.coerceIn(2, 12)
            val baseDepthCol =
                config.depth3dColor ?: shiftColorLightness(primaryColor, 0.36f)
            val stepPx = dp(1.2f + config.depthStrength * 2.2f)
            val savedPrimaryColor = primaryPaint.color
            val savedSecondaryColor = secondaryPaint.color
            val savedPrimaryShader = primaryPaint.shader
            val savedSecondaryShader = secondaryPaint.shader
            primaryPaint.shader = null
            secondaryPaint.shader = null
            primaryPaint.clearShadowLayer()
            secondaryPaint.clearShadowLayer()
            isDepthPass = true
            for (layer in layers downTo 1) {
                val frac = layer.toFloat() / layers
                val alpha = ((1f - frac * 0.65f) * 210f * config.opacity).roundToInt().coerceIn(20, 220)
                depthLayerColor = Color.argb(alpha, Color.red(baseDepthCol), Color.green(baseDepthCol), Color.blue(baseDepthCol))
                primaryPaint.color = depthLayerColor
                secondaryPaint.color = depthLayerColor
                val savedDepth = canvas.save()
                try {
                    canvas.translate(
                        shiftX + tiltX * clockTiltScale + layer * stepPx * 0.65f,
                        shiftY + dynShiftY + tiltY * clockTiltScale + layer * stepPx,
                    )
                    canvas.scale(dynScale, dynScale, cx, cy)
                    canvas.rotate(config.rotation, cx, cy)
                    canvas.scale(config.stretchX, config.stretchY, cx, cy)
                    when (layout) {
                        ClockMakerLayout.STACKED,
                        ClockMakerLayout.SPLIT_STACKED,
                        ClockMakerLayout.OUTLINE_DUO,
                        ClockMakerLayout.IOS_STACKED,
                        ClockMakerLayout.STACKED_RIGHT -> drawStacked(canvas, layout)
                        ClockMakerLayout.WORD_CLOCK -> drawWordClock(canvas)
                        ClockMakerLayout.SPLIT_DIAGONAL -> drawDiagonal(canvas, depthLayerColor)
                        ClockMakerLayout.DOT_MATRIX -> drawDotMatrix(canvas, depthLayerColor, depthLayerColor)
                        ClockMakerLayout.TWO_ROW_COMPACT -> drawTwoRowBadge(canvas, depthLayerColor)
                        ClockMakerLayout.BIG_HOUR -> drawBigHour(canvas)
                        ClockMakerLayout.SIDE_DATE -> drawSideDate(canvas, depthLayerColor)
                        ClockMakerLayout.PILL -> drawPill(canvas, depthLayerColor, depthLayerColor)
                        ClockMakerLayout.VERTICAL_BAR -> drawVerticalBar(canvas, depthLayerColor)
                        ClockMakerLayout.HORIZONTAL,
                        ClockMakerLayout.MINIMAL -> drawInline(canvas)
                        ClockMakerLayout.ANALOG -> {}
                    }
                } finally {
                    canvas.restoreToCount(savedDepth)
                }
            }
            isDepthPass = false
            primaryPaint.color = savedPrimaryColor
            secondaryPaint.color = savedSecondaryColor
            primaryPaint.shader = savedPrimaryShader
            secondaryPaint.shader = savedSecondaryShader
        }

        // 2. Main clock layer (plus optional frame decoration).
        val savedCanvas = canvas.save()
        try {
            // Apply drag position, dynamic clock shift/scale, 3D tilt parallax, rotation, and stretch.
            canvas.translate(shiftX + tiltX * clockTiltScale, shiftY + dynShiftY + tiltY * clockTiltScale)
            canvas.scale(dynScale, dynScale, cx, cy)
            canvas.rotate(config.rotation, cx, cy)
            if (isLargeClock && !isDozing && config.frameStyle != ClockMakerFrameStyle.NONE) {
                drawFrame(canvas, primaryColor, secondaryColor)
            }
            if (layout != ClockMakerLayout.ANALOG) {
                canvas.scale(config.stretchX, config.stretchY, cx, cy)
            }

            when (layout) {
                ClockMakerLayout.ANALOG -> drawAnalog(canvas, primaryColor, secondaryColor)
                ClockMakerLayout.STACKED,
                ClockMakerLayout.SPLIT_STACKED,
                ClockMakerLayout.OUTLINE_DUO,
                ClockMakerLayout.IOS_STACKED,
                ClockMakerLayout.STACKED_RIGHT -> drawStacked(canvas, layout)
                ClockMakerLayout.WORD_CLOCK -> drawWordClock(canvas)
                ClockMakerLayout.SPLIT_DIAGONAL -> drawDiagonal(canvas, secondaryColor)
                ClockMakerLayout.DOT_MATRIX -> drawDotMatrix(canvas, primaryColor, secondaryColor)
                ClockMakerLayout.TWO_ROW_COMPACT -> drawTwoRowBadge(canvas, secondaryColor)
                ClockMakerLayout.BIG_HOUR -> drawBigHour(canvas)
                ClockMakerLayout.SIDE_DATE -> drawSideDate(canvas, secondaryColor)
                ClockMakerLayout.PILL -> drawPill(canvas, primaryColor, secondaryColor)
                ClockMakerLayout.VERTICAL_BAR -> drawVerticalBar(canvas, secondaryColor)
                ClockMakerLayout.HORIZONTAL,
                ClockMakerLayout.MINIMAL -> drawInline(canvas)
            }
        } finally {
            canvas.restoreToCount(savedCanvas)
        }

        // 3. Foreground depth subject cutout rendered over the clock so time sits behind the subject.
        val subject = depthSubjectBitmap
        if (isLargeClock && config.depthEnabled && !isDozing && subject != null && !subject.isRecycled) {
            val fgParallax = if (config.depthParallax) -(0.7f + config.depthStrength * 0.9f) else 0f
            val baseScale =
                min(width.toFloat() / subject.width, height.toFloat() / subject.height) *
                    config.depthScale
            val drawW = subject.width * baseScale
            val drawH = subject.height * baseScale
            val left = (width - drawW) / 2f + tiltX * fgParallax
            val top =
                (height - drawH) / 2f + config.depthOffsetY * height + tiltY * fgParallax
            subjectDestRect.set(left, top, left + drawW, top + drawH)
            subjectPaint.alpha = (255f * config.depthOpacity).roundToInt().coerceIn(0, 255)
            canvas.drawBitmap(subject, null, subjectDestRect, subjectPaint)
        }

        // 4. Optional Music Clock equalizer indicator when media is active.
        if (isLargeClock && config.musicClockEnabled && isMediaActive && !isDozing) {
            drawMusicEqualizer(canvas, secondaryColor, cx, height - dp(10f) + dynShiftY * 0.35f)
        }
    }

    private fun drawStyledText(
        canvas: Canvas,
        text: String,
        x: Float,
        baseline: Float,
        basePaint: TextPaint,
        element: ClockMakerElementStyle?,
    ) {
        val el = element?.takeIf { !it.isDefault }
        if (el == null) {
            canvas.drawText(text, x, baseline, basePaint)
            if (config.fillMode == ClockMakerFillMode.FILL_AND_OUTLINE && dozeFraction <= 0.5f) {
                canvas.drawText(text, x, baseline, strokePaint)
            }
            return
        }

        val savedColor = basePaint.color
        val savedTypeface = basePaint.typeface
        val savedShader = basePaint.shader
        if (!isDepthPass && el.color != null && dozeFraction <= 0.5f) {
            basePaint.shader = null
            basePaint.color = el.color
        }
        if (el.fontFamily != null) {
            basePaint.typeface =
                resolveTypefaceCached(el.fontFamily, config.fontWeight, config.isItalic)
        }
        val tw = basePaint.measureText(text)
        val pivotX = x + tw / 2f
        val pivotY = baseline - basePaint.textSize * 0.35f
        val offPx = basePaint.textSize * 0.65f
        val savedCanvas = canvas.save()
        try {
            canvas.translate(el.offsetX * offPx, el.offsetY * offPx)
            canvas.rotate(el.rotation, pivotX, pivotY)
            canvas.scale(el.scale, el.scale, pivotX, pivotY)
            canvas.drawText(text, x, baseline, basePaint)
            if (
                !isDepthPass &&
                    config.fillMode == ClockMakerFillMode.FILL_AND_OUTLINE &&
                    dozeFraction <= 0.5f
            ) {
                canvas.drawText(text, x, baseline, strokePaint)
            }
        } finally {
            canvas.restoreToCount(savedCanvas)
        }
        basePaint.color = savedColor
        basePaint.typeface = savedTypeface
        basePaint.shader = savedShader
    }

    private fun drawDigitRun(
        canvas: Canvas,
        digits: String,
        startX: Float,
        baseline: Float,
        paint: TextPaint,
        digitOffset: Int,
        fallbackGroupStyle: ClockMakerElementStyle?,
    ) {
        if (config.editMode == ClockMakerEditMode.DIGITS && isLargeClock) {
            var cursorX = startX
            for (i in digits.indices) {
                val ch = digits[i].toString()
                val slot = (digitOffset + i).coerceIn(0, 3)
                val style = config.digitStyles.getOrNull(slot)
                drawStyledText(canvas, ch, cursorX, baseline, paint, style)
                cursorX += paint.measureText(ch) + paint.textSize * config.digitSpacing * 0.3f
            }
        } else {
            val groupStyle =
                if (config.editMode == ClockMakerEditMode.SEPARATE && isLargeClock) {
                    fallbackGroupStyle
                } else {
                    null
                }
            drawStyledText(canvas, digits, startX, baseline, paint, groupStyle)
        }
    }

    private fun alignX(contentW: Float, padX: Float): Float {
        val effectiveAlign = if (!isLargeClock) ClockMakerAlignment.START else config.alignment
        return when (effectiveAlign) {
            ClockMakerAlignment.START -> padX
            ClockMakerAlignment.CENTER -> (width - contentW) / 2f
            ClockMakerAlignment.END -> width - contentW - padX
        }
    }

    private fun drawMeta(canvas: Canvas, baseline: Float, meta: String, padX: Float) {
        if (meta.isBlank()) return
        metaPaint.getTextBounds(meta, 0, meta.length, bounds)
        val x = alignX(bounds.width().toFloat(), padX) - bounds.left
        canvas.drawText(meta, x, baseline, metaPaint)
    }

    private fun drawStacked(canvas: Canvas, layout: ClockMakerLayout) {
        val timeSize = primaryPaint.textSize
        val extraLineGap = timeSize * config.lineSpacing
        val meta = getMetaLine()
        val showMeta = meta.isNotBlank() && config.datePosition != ClockMakerDatePosition.INLINE
        val metaGap = dp(12f)
        val metaH =
            if (showMeta) {
                metaPaint.getTextBounds(meta, 0, meta.length, bounds)
                bounds.height().toFloat()
            } else 0f
        val metaTotal = if (showMeta) metaH + metaGap else 0f

        primaryPaint.getTextBounds(hourText, 0, hourText.length, bounds)
        val hW = bounds.width().toFloat()
        val hH = bounds.height().toFloat()
        val hLeft = bounds.left.toFloat()
        val hTop = bounds.top.toFloat()

        secondaryPaint.getTextBounds(minuteText, 0, minuteText.length, bounds2)
        val mW = bounds2.width().toFloat()
        val mH = bounds2.height().toFloat()
        val mLeft = bounds2.left.toFloat()
        val mTop = bounds2.top.toFloat()

        val lineGap =
            max(
                dp(1f),
                (if (layout == ClockMakerLayout.IOS_STACKED) timeSize * -0.02f else timeSize * 0.08f) +
                    extraLineGap,
            )
        val splitOffset = if (layout == ClockMakerLayout.SPLIT_STACKED) timeSize * 0.22f else 0f
        val stripeW = if (layout == ClockMakerLayout.STACKED_RIGHT) dp(4f) else 0f
        val stripeGap = if (layout == ClockMakerLayout.STACKED_RIGHT) dp(10f) else 0f
        val blockH = hH + lineGap + mH + metaTotal
        var topY = (height - blockH) / 2f
        val padX = dp(8f) + primaryPaint.strokeWidth * 0.5f

        if (showMeta && config.datePosition == ClockMakerDatePosition.TOP) {
            drawMeta(canvas, topY + metaH, meta, padX)
            topY += metaTotal
        }

        val hX =
            when (layout) {
                ClockMakerLayout.SPLIT_STACKED -> alignX(hW + splitOffset, padX) - hLeft
                ClockMakerLayout.STACKED_RIGHT -> width - padX - stripeW - stripeGap - hW - hLeft
                else -> alignX(hW, padX) - hLeft
            }
        drawDigitRun(canvas, hourText, hX, topY - hTop, primaryPaint, 0, config.hourStyle)

        val mX =
            when (layout) {
                ClockMakerLayout.SPLIT_STACKED ->
                    alignX(mW + splitOffset, padX) + splitOffset - mLeft
                ClockMakerLayout.STACKED_RIGHT -> width - padX - stripeW - stripeGap - mW - mLeft
                else -> alignX(mW, padX) - mLeft
            }
        drawDigitRun(
            canvas,
            minuteText,
            mX,
            topY + hH + lineGap - mTop,
            secondaryPaint,
            2,
            config.minuteStyle,
        )

        if (layout == ClockMakerLayout.STACKED_RIGHT && !isDepthPass) {
            shapePaint.style = Paint.Style.FILL
            shapePaint.color =
                if (config.colorMode == ClockMakerColorMode.TWO_TONE) config.secondaryColor
                else primaryPaint.color
            shapePaint.alpha = (255 * config.opacity).roundToInt().coerceIn(0, 255)
            val sx = width - padX - stripeW
            canvas.drawRoundRect(sx, topY, sx + stripeW, topY + hH + lineGap + mH, stripeW, stripeW, shapePaint)
        }

        if (showMeta && config.datePosition == ClockMakerDatePosition.BOTTOM) {
            drawMeta(canvas, topY + hH + lineGap + mH + metaGap + metaH, meta, padX)
        }
    }

    private fun drawWordClock(canvas: Canvas) {
        val (w1, w2) = timeToWords(hourVal, minuteVal)
        val meta = getMetaLine()
        val showMeta = meta.isNotBlank() && config.datePosition != ClockMakerDatePosition.INLINE
        val metaH =
            if (showMeta) {
                metaPaint.getTextBounds(meta, 0, meta.length, bounds)
                bounds.height().toFloat() + dp(10f)
            } else 0f

        primaryPaint.getTextBounds(w1, 0, w1.length, bounds)
        val h1 = bounds.height().toFloat()
        val t1 = bounds.top.toFloat()
        val l1 = bounds.left.toFloat()
        val ww1 = bounds.width().toFloat()

        secondaryPaint.getTextBounds(w2, 0, w2.length, bounds2)
        val h2 = bounds2.height().toFloat()
        val t2 = bounds2.top.toFloat()
        val l2 = bounds2.left.toFloat()
        val ww2 = bounds2.width().toFloat()

        val gap = dp(8f)
        var topY = (height - (h1 + gap + h2 + metaH)) / 2f
        val padX = dp(8f)
        if (showMeta && config.datePosition == ClockMakerDatePosition.TOP) {
            drawMeta(canvas, topY + metaH - dp(10f), meta, padX)
            topY += metaH
        }
        drawStyledText(canvas, w1, alignX(ww1, padX) - l1, topY - t1, primaryPaint, config.hourStyle)
        drawStyledText(
            canvas,
            w2,
            alignX(ww2, padX) - l2,
            topY + h1 + gap - t2,
            secondaryPaint,
            config.minuteStyle,
        )
        if (showMeta && config.datePosition == ClockMakerDatePosition.BOTTOM) {
            drawMeta(canvas, topY + h1 + gap + h2 + metaH - dp(2f), meta, padX)
        }
    }

    private fun drawDiagonal(canvas: Canvas, accentColor: Int) {
        primaryPaint.getTextBounds(hourText, 0, hourText.length, bounds)
        secondaryPaint.getTextBounds(minuteText, 0, minuteText.length, bounds2)
        val hW = bounds.width().toFloat()
        val hH = bounds.height().toFloat()
        val mW = bounds2.width().toFloat()
        val mH = bounds2.height().toFloat()
        val slashGap = dp(24f)
        val totalW = hW + slashGap + mW
        val totalH = hH + mH * 0.50f
        val startX = alignX(totalW, dp(8f))
        val topY = (height - totalH) / 2f

        drawDigitRun(canvas, hourText, startX - bounds.left, topY - bounds.top, primaryPaint, 0, config.hourStyle)
        if (!isDepthPass) {
            shapePaint.style = Paint.Style.STROKE
            shapePaint.strokeWidth = dp(3f)
            shapePaint.strokeCap = Paint.Cap.ROUND
            shapePaint.color = accentColor
            shapePaint.alpha = (255 * config.opacity).roundToInt().coerceIn(0, 255)
            val sx = startX + hW + slashGap * 0.5f
            canvas.drawLine(sx + dp(10f), topY + dp(4f), sx - dp(10f), topY + totalH - dp(4f), shapePaint)
        }
        drawDigitRun(
            canvas,
            minuteText,
            startX + hW + slashGap - bounds2.left,
            topY + totalH - mH - bounds2.top,
            secondaryPaint,
            2,
            config.minuteStyle,
        )
    }

    private fun drawDotMatrix(canvas: Canvas, primaryColor: Int, accentColor: Int) {
        primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
        val padX = dp(20f)
        val padY = dp(16f)
        val boxW = bounds.width() + padX * 2f
        val boxH = bounds.height() + padY * 2f
        val startX = alignX(boxW, dp(6f))
        val topY = (height - boxH) / 2f

        if (!isDepthPass && dozeFraction <= 0.5f) {
            pillRect.set(startX, topY, startX + boxW, topY + boxH)
            shapePaint.style = Paint.Style.FILL
            shapePaint.color = Color.argb((255 * config.pillAlpha).roundToInt(), 0, 0, 0)
            canvas.drawRoundRect(pillRect, dp(22f), dp(22f), shapePaint)

            shapePaint.color = primaryColor
            shapePaint.alpha = 46
            val step = dp(12f)
            var gx = startX + dp(10f)
            while (gx < startX + boxW - dp(8f)) {
                var gy = topY + dp(10f)
                while (gy < topY + boxH - dp(8f)) {
                    canvas.drawCircle(gx, gy, dp(1.2f), shapePaint)
                    gy += step
                }
                gx += step
            }

            shapePaint.color = accentColor
            shapePaint.alpha = 235
            canvas.drawCircle(startX + boxW - dp(12f), topY + dp(12f), dp(3.5f), shapePaint)
        }

        drawInlineDigits(canvas, startX + padX - bounds.left, topY + padY - bounds.top)
    }

    private fun drawTwoRowBadge(canvas: Canvas, accentColor: Int) {
        primaryPaint.getTextBounds(hourText, 0, hourText.length, bounds)
        val hW = bounds.width().toFloat()
        val hH = bounds.height().toFloat()
        val badgeW = dp(64f)
        val gap = dp(14f)
        val totalW = hW + gap + badgeW
        val startX = alignX(totalW, dp(8f))
        val topY = (height - hH) / 2f

        drawDigitRun(canvas, hourText, startX - bounds.left, topY - bounds.top, primaryPaint, 0, config.hourStyle)

        val bx = startX + hW + gap
        if (!isDepthPass) {
            pillRect.set(bx, topY + dp(2f), bx + badgeW, topY + hH - dp(2f))
            shapePaint.style = Paint.Style.FILL
            shapePaint.color = accentColor
            shapePaint.alpha = (255 * config.opacity * 0.90f).roundToInt().coerceIn(0, 255)
            canvas.drawRoundRect(pillRect, dp(16f), dp(16f), shapePaint)

            val savedColor = metaPaint.color
            val savedSize = metaPaint.textSize
            val savedAlpha = metaPaint.alpha
            metaPaint.color = if (Color.luminance(accentColor) > 0.55f) Color.BLACK else Color.WHITE
            metaPaint.alpha = 255
            metaPaint.textSize = dp(22f)
            val mw = metaPaint.measureText(minuteText)
            canvas.drawText(minuteText, bx + (badgeW - mw) / 2f, topY + hH * 0.48f, metaPaint)

            metaPaint.textSize = dp(11f)
            metaPaint.alpha = 220
            val dayShort = dateText.take(6).uppercase(locale)
            val dw = metaPaint.measureText(dayShort)
            canvas.drawText(dayShort, bx + (badgeW - dw) / 2f, topY + hH * 0.78f, metaPaint)
            metaPaint.color = savedColor
            metaPaint.textSize = savedSize
            metaPaint.alpha = savedAlpha
        }
    }

    private fun drawMusicEqualizer(canvas: Canvas, accentColor: Int, cx: Float, bottomY: Float) {
        val barCount = 5
        val barW = dp(3.5f)
        val gap = dp(5f)
        val totalW = barCount * barW + (barCount - 1) * gap
        val startX = cx - totalW / 2f
        shapePaint.style = Paint.Style.FILL
        shapePaint.color = accentColor
        shapePaint.alpha = 230
        for (i in 0 until barCount) {
            val h = dp(5f + (abs(sin(musicPhase + i * 0.9f)) * 11f))
            val x = startX + i * (barW + gap)
            canvas.drawRoundRect(x, bottomY - h, x + barW, bottomY, barW / 2f, barW / 2f, shapePaint)
        }
    }

    private fun timeToWords(hour: Int, minute: Int): Pair<String, String> {
        val ones =
            arrayOf(
                "TWELVE", "ONE", "TWO", "THREE", "FOUR", "FIVE", "SIX", "SEVEN", "EIGHT", "NINE",
                "TEN", "ELEVEN", "TWELVE", "THIRTEEN", "FOURTEEN", "FIFTEEN", "SIXTEEN",
                "SEVENTEEN", "EIGHTEEN", "NINETEEN",
            )
        val tens = arrayOf("", "", "TWENTY", "THIRTY", "FORTY", "FIFTY")
        val hWord = ones[(hour % 12).let { if (it == 0) 0 else it }]
        val mWord =
            when {
                minute == 0 -> "O'CLOCK"
                minute < 10 -> "OH ${ones[minute]}"
                minute < 20 -> ones[minute]
                minute % 10 == 0 -> tens[minute / 10]
                else -> "${tens[minute / 10]} ${ones[minute % 10]}"
            }
        return hWord to mWord
    }

    private fun drawBigHour(canvas: Canvas) {
        val meta = getMetaLine()
        val showMeta = meta.isNotBlank() && config.datePosition != ClockMakerDatePosition.INLINE
        val metaGap = dp(12f)
        val metaH =
            if (showMeta) {
                metaPaint.getTextBounds(meta, 0, meta.length, bounds)
                bounds.height().toFloat()
            } else 0f
        val metaTotal = if (showMeta) metaH + metaGap else 0f

        primaryPaint.getTextBounds(hourText, 0, hourText.length, bounds)
        val hW = bounds.width().toFloat()
        val hH = bounds.height().toFloat()
        val hTop = bounds.top.toFloat()
        val hLeft = bounds.left.toFloat()

        val savedSize = secondaryPaint.textSize
        secondaryPaint.textSize = primaryPaint.textSize * 0.44f
        secondaryPaint.getTextBounds(minuteText, 0, minuteText.length, bounds2)
        val mW = bounds2.width().toFloat()
        val mH = bounds2.height().toFloat()
        val mTop = bounds2.top.toFloat()
        val mLeft = bounds2.left.toFloat()

        val gap = dp(12f)
        val totalW = hW + gap + mW
        val blockH = hH + metaTotal
        var topY = (height - blockH) / 2f
        val padX = dp(8f)

        if (showMeta && config.datePosition == ClockMakerDatePosition.TOP) {
            drawMeta(canvas, topY + metaH, meta, padX)
            topY += metaTotal
        }

        val startX = alignX(totalW, padX)
        drawDigitRun(canvas, hourText, startX - hLeft, topY - hTop, primaryPaint, 0, config.hourStyle)
        val minY = topY + (hH - mH) / 2f - mTop
        drawDigitRun(
            canvas,
            minuteText,
            startX + hW + gap - mLeft,
            minY,
            secondaryPaint,
            2,
            config.minuteStyle,
        )
        secondaryPaint.textSize = savedSize

        if (showMeta && config.datePosition == ClockMakerDatePosition.BOTTOM) {
            drawMeta(canvas, topY + hH + metaGap + metaH, meta, padX)
        }
    }

    private fun drawSideDate(canvas: Canvas, accentColor: Int) {
        primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
        val tW = bounds.width().toFloat()
        val tH = bounds.height().toFloat()
        val divW = dp(2.5f)
        val divGap = dp(12f)
        val parts = dateText.split(" ", limit = 2)
        val sideTop = parts.getOrNull(0).orEmpty()
        val sideBot = parts.getOrNull(1).orEmpty()
        val sideW =
            if (isLargeClock) {
                max(metaPaint.measureText(sideTop), metaPaint.measureText(sideBot))
            } else {
                0f
            }
        val totalW = tW + (if (sideW > 0f) divGap * 2f + divW + sideW else 0f)
        val topY = (height - tH) / 2f
        val startX = alignX(totalW, dp(8f))
        val baseline = topY - bounds.top

        drawInlineDigits(canvas, startX - bounds.left, baseline)

        if (sideW > 0f) {
            val divX = startX + tW + divGap
            shapePaint.color = accentColor
            shapePaint.alpha = (255 * config.opacity * 0.75f).roundToInt().coerceIn(0, 255)
            shapePaint.style = Paint.Style.FILL
            canvas.drawRoundRect(divX, topY + dp(2f), divX + divW, topY + tH - dp(2f), divW, divW, shapePaint)
            val textX = divX + divW + divGap
            canvas.drawText(sideTop, textX, topY + tH * 0.42f, metaPaint)
            canvas.drawText(sideBot, textX, topY + tH * 0.86f, metaPaint)
        }
    }

    private fun drawPill(canvas: Canvas, primaryColor: Int, secondaryColor: Int) {
        primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
        val meta = getMetaLine()
        val showMeta = meta.isNotBlank() && config.datePosition != ClockMakerDatePosition.INLINE
        val metaH =
            if (showMeta) {
                metaPaint.getTextBounds(meta, 0, meta.length, bounds2)
                bounds2.height().toFloat() + dp(10f)
            } else 0f

        val pillPadX = dp(24f)
        val pillPadY = dp(16f)
        val pillW = bounds.width() + pillPadX * 2f
        val pillH = bounds.height() + pillPadY * 2f
        val totalH = pillH + metaH
        var topY = (height - totalH) / 2f
        val startX = alignX(pillW, dp(6f))

        if (showMeta && config.datePosition == ClockMakerDatePosition.TOP) {
            drawMeta(canvas, topY + metaH - dp(10f), meta, dp(8f))
            topY += metaH
        }

        if (dozeFraction <= 0.5f) {
            pillRect.set(startX, topY, startX + pillW, topY + pillH)
            val radius = pillH / 2f
            shapePaint.style = Paint.Style.FILL
            shapePaint.color = Color.argb((255 * config.pillAlpha).roundToInt(), 0, 0, 0)
            canvas.drawRoundRect(pillRect, radius, radius, shapePaint)
            shapePaint.style = Paint.Style.STROKE
            shapePaint.strokeWidth = dp(1.2f)
            shapePaint.color =
                Color.argb(
                    (255 * (config.pillAlpha + 0.18f).coerceAtMost(0.75f)).roundToInt(),
                    Color.red(secondaryColor),
                    Color.green(secondaryColor),
                    Color.blue(secondaryColor),
                )
            canvas.drawRoundRect(pillRect, radius, radius, shapePaint)
        }

        val tx = startX + pillPadX - bounds.left
        val ty = topY + pillPadY - bounds.top
        drawInlineDigits(canvas, tx, ty)

        if (showMeta && config.datePosition == ClockMakerDatePosition.BOTTOM) {
            drawMeta(canvas, topY + pillH + metaH - dp(2f), meta, dp(8f))
        }
    }

    private fun drawVerticalBar(canvas: Canvas, accentColor: Int) {
        primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
        val meta = getMetaLine()
        val showMeta = meta.isNotBlank() && config.datePosition != ClockMakerDatePosition.INLINE
        val metaGap = dp(10f)
        val metaH =
            if (showMeta) {
                metaPaint.getTextBounds(meta, 0, meta.length, bounds2)
                bounds2.height().toFloat()
            } else 0f
        val metaTotal = if (showMeta) metaH + metaGap else 0f

        val barW = dp(4f)
        val barGap = dp(12f)
        val totalW = barW + barGap + bounds.width()
        val blockH = bounds.height() + metaTotal
        var topY = (height - blockH) / 2f
        val padX = dp(8f)

        if (showMeta && config.datePosition == ClockMakerDatePosition.TOP) {
            drawMeta(canvas, topY + metaH, meta, padX)
            topY += metaTotal
        }

        val startX = alignX(totalW, padX)
        shapePaint.style = Paint.Style.FILL
        shapePaint.color = accentColor
        shapePaint.alpha = (255 * config.opacity).roundToInt().coerceIn(0, 255)
        canvas.drawRoundRect(
            startX,
            topY + dp(2f),
            startX + barW,
            topY + bounds.height() - dp(2f),
            barW / 2f,
            barW / 2f,
            shapePaint,
        )
        drawInlineDigits(canvas, startX + barW + barGap - bounds.left, topY - bounds.top)

        if (showMeta && config.datePosition == ClockMakerDatePosition.BOTTOM) {
            drawMeta(canvas, topY + bounds.height() + metaGap + metaH, meta, padX)
        }
    }

    private fun drawInline(canvas: Canvas) {
        primaryPaint.getTextBounds(fullTimeText, 0, fullTimeText.length, bounds)
        val meta = getMetaLine()
        val showMeta = meta.isNotBlank() && config.datePosition != ClockMakerDatePosition.INLINE
        val metaGap = dp(10f)
        val metaH =
            if (showMeta) {
                metaPaint.getTextBounds(meta, 0, meta.length, bounds2)
                bounds2.height().toFloat()
            } else 0f
        val metaTotal = if (showMeta) metaH + metaGap else 0f
        val amPmW =
            if (amPmText.isNotEmpty()) metaPaint.measureText(amPmText) + dp(6f) else 0f

        val blockH = bounds.height() + metaTotal
        var topY = (height - blockH) / 2f
        val padX = dp(8f)

        if (showMeta && config.datePosition == ClockMakerDatePosition.TOP) {
            drawMeta(canvas, topY + metaH, meta, padX)
            topY += metaTotal
        }

        val startX = alignX(bounds.width() + amPmW, padX) - bounds.left
        val baseline = topY - bounds.top
        drawInlineDigits(canvas, startX, baseline)
        if (amPmText.isNotEmpty()) {
            canvas.drawText(amPmText, startX + bounds.width() + dp(6f), baseline, metaPaint)
        }

        if (showMeta && config.datePosition == ClockMakerDatePosition.BOTTOM) {
            drawMeta(canvas, topY + bounds.height() + metaGap + metaH, meta, padX)
        }
    }

    private fun drawInlineDigits(canvas: Canvas, x: Float, baseline: Float) {
        val separateColors =
            config.colorMode == ClockMakerColorMode.TWO_TONE && dozeFraction <= 0.5f
        val customPerElement =
            isLargeClock &&
                (config.editMode == ClockMakerEditMode.SEPARATE ||
                    config.editMode == ClockMakerEditMode.DIGITS)

        if (separateColors || customPerElement) {
            var cursor = x
            drawDigitRun(canvas, hourText, cursor, baseline, primaryPaint, 0, config.hourStyle)
            cursor += primaryPaint.measureText(hourText)
            val showColonNow =
                config.showColon && (!config.blinkColon || (secondVal % 2 == 0))
            val colonStr = if (config.showColon) ":" else " "
            if (showColonNow) {
                canvas.drawText(colonStr, cursor, baseline, primaryPaint)
            }
            cursor += primaryPaint.measureText(colonStr)
            drawDigitRun(
                canvas,
                minuteText,
                cursor,
                baseline,
                if (separateColors) secondaryPaint else primaryPaint,
                2,
                config.minuteStyle,
            )
            if (config.showSeconds && dozeFraction <= 0.5f) {
                cursor += primaryPaint.measureText(minuteText)
                canvas.drawText("$colonStr$secondText", cursor, baseline, metaPaint)
            }
        } else {
            drawStyledText(canvas, fullTimeText, x, baseline, primaryPaint, null)
        }
    }

    private fun drawFrame(canvas: Canvas, primaryColor: Int, secondaryColor: Int) {
        val inset = dp(4f)
        val r = dp(config.frameCornerRadiusDp)
        val frameCol = config.frameColor ?: secondaryColor
        val alphaInt = (255f * config.opacity).roundToInt().coerceIn(0, 255)
        pillRect.set(inset, inset, width - inset, height - inset)
        when (config.frameStyle) {
            ClockMakerFrameStyle.NONE -> {}
            ClockMakerFrameStyle.OUTLINE -> {
                shapePaint.style = Paint.Style.STROKE
                shapePaint.strokeWidth = dp(2f)
                shapePaint.color = frameCol
                shapePaint.alpha = (alphaInt * 0.85f).roundToInt()
                canvas.drawRoundRect(pillRect, r, r, shapePaint)
            }
            ClockMakerFrameStyle.FROSTED -> {
                shapePaint.style = Paint.Style.FILL
                shapePaint.color = Color.argb((255 * config.pillAlpha).roundToInt(), 0, 0, 0)
                canvas.drawRoundRect(pillRect, r, r, shapePaint)
                shapePaint.style = Paint.Style.STROKE
                shapePaint.strokeWidth = dp(1.2f)
                shapePaint.color = frameCol
                shapePaint.alpha = (alphaInt * 0.45f).roundToInt()
                canvas.drawRoundRect(pillRect, r, r, shapePaint)
            }
            ClockMakerFrameStyle.UNDERLINE -> {
                val y = height - inset - dp(2f)
                shapePaint.style = Paint.Style.FILL
                shapePaint.color = frameCol
                shapePaint.alpha = alphaInt
                canvas.drawRoundRect(
                    width * 0.16f,
                    y - dp(3f),
                    width * 0.84f,
                    y,
                    dp(2f),
                    dp(2f),
                    shapePaint,
                )
            }
            ClockMakerFrameStyle.CORNERS -> {
                val len = min(width, height) * 0.18f
                val sw = dp(2.5f)
                shapePaint.style = Paint.Style.STROKE
                shapePaint.strokeWidth = sw
                shapePaint.strokeCap = Paint.Cap.ROUND
                shapePaint.color = frameCol
                shapePaint.alpha = alphaInt
                // Top-left
                canvas.drawLine(inset, inset, inset + len, inset, shapePaint)
                canvas.drawLine(inset, inset, inset, inset + len, shapePaint)
                // Top-right
                canvas.drawLine(width - inset - len, inset, width - inset, inset, shapePaint)
                canvas.drawLine(width - inset, inset, width - inset, inset + len, shapePaint)
                // Bottom-left
                canvas.drawLine(inset, height - inset, inset + len, height - inset, shapePaint)
                canvas.drawLine(inset, height - inset - len, inset, height - inset, shapePaint)
                // Bottom-right
                canvas.drawLine(width - inset - len, height - inset, width - inset, height - inset, shapePaint)
                canvas.drawLine(width - inset, height - inset - len, width - inset, height - inset, shapePaint)
            }
        }
    }

    private fun drawAnalog(canvas: Canvas, primaryColor: Int, secondaryColor: Int) {
        val meta = getMetaLine()
        val showMeta = meta.isNotBlank() && config.datePosition != ClockMakerDatePosition.INLINE
        val metaH =
            if (showMeta) {
                metaPaint.getTextBounds(meta, 0, meta.length, bounds)
                bounds.height().toFloat() + dp(12f)
            } else 0f

        val dialSize = (dp(180f) * config.sizeScale).coerceIn(dp(105f), dp(260f))
        val radius = dialSize / 2f
        val cx = width / 2f
        val cy = (height - metaH) / 2f + (if (config.datePosition == ClockMakerDatePosition.TOP) metaH * 0.5f else 0f)
        val isDozing = dozeFraction > 0.5f

        // Dial background/ring.
        if (config.fillMode == ClockMakerFillMode.OUTLINE || isDozing) {
            shapePaint.style = Paint.Style.STROKE
            shapePaint.strokeWidth = dp(config.strokeWidthDp.coerceAtMost(4f))
            shapePaint.color = primaryColor
            shapePaint.alpha = (255 * config.opacity).roundToInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, radius, shapePaint)
        } else {
            shapePaint.style = Paint.Style.FILL
            shapePaint.color = Color.argb((255 * config.pillAlpha).roundToInt(), 0, 0, 0)
            canvas.drawCircle(cx, cy, radius, shapePaint)
            shapePaint.style = Paint.Style.STROKE
            shapePaint.strokeWidth = dp(2f)
            shapePaint.color = primaryColor
            shapePaint.alpha = (255 * config.opacity * 0.65f).roundToInt().coerceIn(0, 255)
            canvas.drawCircle(cx, cy, radius, shapePaint)
        }

        // Hour ticks.
        handPaint.color = primaryColor
        for (i in 0 until 12) {
            val angle = Math.toRadians((i * 30 - 90).toDouble())
            val isQuarter = i % 3 == 0
            val outer = radius - dp(8f)
            val inner = outer - if (isQuarter) dp(12f) else dp(6f)
            handPaint.strokeWidth = if (isQuarter) dp(3f) else dp(1.5f)
            handPaint.alpha = (255 * config.opacity * (if (isQuarter) 0.95f else 0.5f)).roundToInt()
            canvas.drawLine(
                cx + (cos(angle) * inner).toFloat(),
                cy + (sin(angle) * inner).toFloat(),
                cx + (cos(angle) * outer).toFloat(),
                cy + (sin(angle) * outer).toFloat(),
                handPaint,
            )
        }

        // Hour hand.
        val h12 = (hourVal % 12) + minuteVal / 60f
        val hourAngle = Math.toRadians((h12 * 30f - 90f).toDouble())
        handPaint.color = primaryColor
        handPaint.alpha = (255 * config.opacity).roundToInt()
        handPaint.strokeWidth = dp(5f)
        canvas.drawLine(
            cx,
            cy,
            cx + (cos(hourAngle) * radius * 0.48f).toFloat(),
            cy + (sin(hourAngle) * radius * 0.48f).toFloat(),
            handPaint,
        )

        // Minute hand.
        val minAngle = Math.toRadians((minuteVal * 6f - 90f).toDouble())
        handPaint.strokeWidth = dp(3.5f)
        canvas.drawLine(
            cx,
            cy,
            cx + (cos(minAngle) * radius * 0.72f).toFloat(),
            cy + (sin(minAngle) * radius * 0.72f).toFloat(),
            handPaint,
        )

        // Second hand.
        if (config.showSeconds && !isDozing) {
            val secAngle = Math.toRadians((secondVal * 6f - 90f).toDouble())
            handPaint.color = secondaryColor
            handPaint.strokeWidth = dp(2f)
            canvas.drawLine(
                cx,
                cy,
                cx + (cos(secAngle) * radius * 0.78f).toFloat(),
                cy + (sin(secAngle) * radius * 0.78f).toFloat(),
                handPaint,
            )
        }

        // Center pivot cap.
        shapePaint.style = Paint.Style.FILL
        shapePaint.color = secondaryColor
        shapePaint.alpha = 255
        canvas.drawCircle(cx, cy, dp(4.5f), shapePaint)

        if (showMeta) {
            val baseline =
                if (config.datePosition == ClockMakerDatePosition.TOP) cy - radius - dp(12f)
                else cy + radius + dp(20f)
            drawMeta(canvas, baseline, meta, dp(8f))
        }
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private fun lerp(a: Float, b: Float, t: Float): Float = a + (b - a) * t

    private fun blendColor(a: Int, b: Int, t: Float): Int {
        if (t <= 0f) return a
        if (t >= 1f) return b
        val inv = 1f - t
        return Color.argb(
            (Color.alpha(a) * inv + Color.alpha(b) * t).roundToInt(),
            (Color.red(a) * inv + Color.red(b) * t).roundToInt(),
            (Color.green(a) * inv + Color.green(b) * t).roundToInt(),
            (Color.blue(a) * inv + Color.blue(b) * t).roundToInt(),
        )
    }

    private fun shiftColorLightness(color: Int, factor: Float): Int {
        val hsv = FloatArray(3)
        Color.colorToHSV(color, hsv)
        hsv[2] = (hsv[2] * factor).coerceIn(0f, 1f)
        if (hsv[1] < 0.15f) hsv[1] = 0.25f
        return Color.HSVToColor(Color.alpha(color), hsv)
    }

    companion object {
        private const val AOD_MAX_WEIGHT = 400
        private val DEPTH_DECODE_EXECUTOR =
            Executors.newSingleThreadExecutor { r ->
                Thread(r, "ClockMakerDepth").apply { isDaemon = true }
            }
    }
}
