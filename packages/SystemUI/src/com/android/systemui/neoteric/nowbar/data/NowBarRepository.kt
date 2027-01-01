/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.data

import android.provider.Settings
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.shared.settings.data.repository.SystemSettingsRepository
import javax.inject.Inject
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine

/** Horizontal span of the resting capsule on the default display, in absolute pixels. */
data class NowBarFootprint(
    val left: Int,
    val right: Int,
    /** Whether the open panel currently takes the place of the whole status bar. */
    val isCoveringStatusBar: Boolean = false,
)

data class NowBarLayout(
    /** Fills a phone up to the margins; the window limits it to what fits. */
    val widthDp: Int = 420,
    val horizontalOffsetDp: Int = 0,
    val verticalOffsetDp: Int = 0,
)

/**
 * NowBar's user settings, plus the state it shares with the rest of the status bar.
 *
 * Deliberately has no dependency on the status bar, so that the status bar can depend on it.
 */
@SysUISingleton
class NowBarRepository @Inject constructor(settings: SystemSettingsRepository) {

    val isEnabled: Flow<Boolean> = settings.boolSetting(Settings.System.NOW_BAR_ENABLED, true)

    val isMediaEnabled: Flow<Boolean> = settings.boolSetting(Settings.System.NOW_BAR_MEDIA, true)

    /** The ticker presents the same notifications, so it wins if the user turned it on. */
    val areNotificationGlancesEnabled: Flow<Boolean> =
        combine(
            settings.boolSetting(Settings.System.NOW_BAR_NOTIFICATIONS, true),
            settings.boolSetting(Settings.System.STATUS_BAR_SHOW_TICKER, false),
        ) { glances, ticker ->
            glances && !ticker
        }

    val areSystemEventsEnabled: Flow<Boolean> =
        settings.boolSetting(Settings.System.NOW_BAR_SYSTEM_EVENTS, true)

    val layout: Flow<NowBarLayout> =
        combine(
            settings.intSetting(Settings.System.NOW_BAR_WIDTH, NowBarLayout().widthDp),
            settings.intSetting(Settings.System.NOW_BAR_HORIZONTAL_OFFSET),
            settings.intSetting(Settings.System.NOW_BAR_VERTICAL_OFFSET),
        ) { width, horizontal, vertical ->
            NowBarLayout(
                width.coerceIn(200, 480),
                horizontal.coerceIn(-80, 80),
                vertical.coerceIn(-24, 160),
            )
        }

    /**
     * True while NowBar presents ongoing activities on the default display, in which case the status
     * bar must not show its own chips for them.
     */
    val ownsOngoingActivities = MutableStateFlow(false)

    /** True while NowBar announces charging, in which case the stock battery chip is redundant. */
    val announcesCharging = MutableStateFlow(false)

    /** Space the status bar has to keep clear for the resting capsule, or null if there is none. */
    val footprint = MutableStateFlow<NowBarFootprint?>(null)
}
