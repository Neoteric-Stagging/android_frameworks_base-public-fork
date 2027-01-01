/*
 * SPDX-FileCopyrightText: Ghosuto (Lunaris AOSP)
 * SPDX-FileCopyrightText: Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.shared.clocks.maker

import android.content.Context
import android.content.res.Resources
import android.icu.util.TimeZone
import com.android.systemui.customization.R
import com.android.systemui.customization.clocks.view.DefaultClockFaceLayout
import com.android.systemui.plugins.keyguard.VRect
import com.android.systemui.plugins.keyguard.data.model.AlarmData
import com.android.systemui.plugins.keyguard.data.model.WeatherData
import com.android.systemui.plugins.keyguard.data.model.ZenData
import com.android.systemui.plugins.keyguard.ui.clocks.ClockAnimations
import com.android.systemui.plugins.keyguard.ui.clocks.ClockAxisStyle
import com.android.systemui.plugins.keyguard.ui.clocks.ClockConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockController
import com.android.systemui.plugins.keyguard.ui.clocks.ClockEventListeners
import com.android.systemui.plugins.keyguard.ui.clocks.ClockEvents
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceConfig
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceController
import com.android.systemui.plugins.keyguard.ui.clocks.ClockFaceEvents
import com.android.systemui.plugins.keyguard.ui.clocks.ClockPositionAnimationArgs
import com.android.systemui.plugins.keyguard.ui.clocks.ClockSettings
import com.android.systemui.plugins.keyguard.ui.clocks.ClockViewIds
import com.android.systemui.plugins.keyguard.ui.clocks.ThemeConfig
import com.android.systemui.plugins.keyguard.ui.clocks.TimeFormatKind
import java.io.PrintWriter
import java.util.Locale

/** [ClockController] implementation for Neoteric's Clock Maker clock. */
class ClockMakerController(
    context: Context,
    private val resources: Resources,
    settings: ClockSettings,
) : ClockController {

    private var currentConfig: ClockMakerConfig = ClockMakerConfig.fromSettings(settings)

    override val smallClock =
        ClockMakerFaceController(context, isLargeClock = false, settings, currentConfig)

    override val largeClock =
        ClockMakerFaceController(context, isLargeClock = true, settings, currentConfig)

    override val config: ClockConfig by lazy {
        ClockConfig(
            id = CLOCK_MAKER_ID,
            name = resources.getString(R.string.clock_maker_name),
            description = resources.getString(R.string.clock_maker_description),
        )
    }

    override val events =
        object : ClockEvents {
            override fun onTimeZoneChanged(timeZone: TimeZone) {
                smallClock.view.timeZone = timeZone
                largeClock.view.timeZone = timeZone
            }

            override fun onTimeFormatChanged(formatKind: TimeFormatKind) {
                smallClock.view.formatKind = formatKind
                largeClock.view.formatKind = formatKind
            }

            override fun onLocaleChanged(locale: Locale) {
                smallClock.view.locale = locale
                largeClock.view.locale = locale
            }

            override fun onWeatherDataChanged(data: WeatherData) {
                smallClock.view.setWeatherData(data)
                largeClock.view.setWeatherData(data)
            }

            override fun onAlarmDataChanged(data: AlarmData) {
                smallClock.view.setAlarmData(data)
                largeClock.view.setAlarmData(data)
            }

            override fun onZenDataChanged(data: ZenData) {}
        }

    override val eventListeners = ClockEventListeners()

    fun updateConfig(newConfig: ClockMakerConfig) {
        currentConfig = newConfig.clamped()
        smallClock.view.config = currentConfig
        largeClock.view.config = currentConfig
    }

    fun setHasNotifications(present: Boolean, animate: Boolean = true) {
        largeClock.view.setHasNotifications(present, animate)
    }

    fun setHasMedia(active: Boolean) {
        largeClock.view.setHasMedia(active)
    }

    override fun initialize(isDarkTheme: Boolean, dozeFraction: Float, foldFraction: Float) {
        smallClock.initialize(isDarkTheme, dozeFraction)
        largeClock.initialize(isDarkTheme, dozeFraction)
    }

    override fun dump(pw: PrintWriter) {
        pw.println("ClockMakerController:")
        pw.println("  config = $currentConfig")
    }

    class ClockMakerFaceController(
        private val context: Context,
        private val isLargeClock: Boolean,
        settings: ClockSettings,
        initialConfig: ClockMakerConfig,
    ) : ClockFaceController {

        override val view =
            ClockMakerView(context, isLargeClock, initialConfig).apply {
                id =
                    if (isLargeClock) ClockViewIds.LOCKSCREEN_CLOCK_VIEW_LARGE
                    else ClockViewIds.LOCKSCREEN_CLOCK_VIEW_SMALL
            }

        override val layout = DefaultClockFaceLayout(view)

        override val config: ClockFaceConfig
            get() {
                val cfg = view.config
                val showsOwnInfo =
                    cfg.hideSmartspace ||
                        cfg.datePosition != ClockMakerDatePosition.NONE ||
                        cfg.showWeather ||
                        cfg.showQuickLook
                return ClockFaceConfig(hasCustomWeatherDataDisplay = isLargeClock && showsOwnInfo)
            }

        override var theme = ThemeConfig(isDarkTheme = true, seedColor = settings.seedColor)

        fun initialize(isDarkTheme: Boolean, dozeFraction: Float) {
            events.onThemeChanged(theme.copy(isDarkTheme = isDarkTheme))
            animations.doze(dozeFraction)
            events.onTimeTick()
        }

        override val events =
            object : ClockFaceEvents {
                override fun onTimeTick() {
                    view.refreshTime()
                }

                override fun onThemeChanged(theme: ThemeConfig) {
                    this@ClockMakerFaceController.theme = theme
                    view.lockscreenColor = theme.getDefaultColor(context)
                    view.aodColor = theme.getAodColor(context)
                }

                override fun onFontSettingChanged(fontSizePx: Float) {
                    view.setFontSizePx(fontSizePx)
                }

                override fun onTargetRegionChanged(targetRegion: VRect) {}

                override fun onSecondaryDisplayChanged(onSecondaryDisplay: Boolean) {}
            }

        override val animations =
            object : ClockAnimations {
                override fun enter() {
                    view.refreshTime()
                }

                override fun doze(fraction: Float) {
                    view.dozeFraction = fraction
                }

                override fun fold(fraction: Float) {
                    view.refreshTime()
                }

                override fun charge() {}

                override fun onPickerCarouselSwiping(swipingFraction: Float) {}

                override fun onPositionAnimated(anim: ClockPositionAnimationArgs) {}

                override fun onFidgetTap(x: Float, y: Float) {}

                override fun onFontAxesChanged(style: ClockAxisStyle) {}
            }
    }
}
