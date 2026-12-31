/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.domain

import android.content.Context
import android.view.Display.DEFAULT_DISPLAY
import com.android.app.displaylib.PerDisplayRepository
import com.android.systemui.activity.data.repository.ActivityManagerRepository
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.desktop.domain.interactor.DesktopInteractor
import com.android.systemui.display.dagger.SystemUIDisplaySubcomponent
import com.android.systemui.keyguard.domain.interactor.KeyguardInteractor
import com.android.systemui.log.LogBuffer
import com.android.systemui.log.core.Logger
import com.android.systemui.neoteric.nowbar.data.NowBarRepository
import com.android.systemui.neoteric.nowbar.shared.NowBarAction
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity.Rank
import com.android.systemui.neoteric.nowbar.shared.rankActivities
import com.android.systemui.res.R
import com.android.systemui.statusbar.chips.StatusBarChipsLog
import com.android.systemui.statusbar.chips.casttootherdevice.ui.viewmodel.CastToOtherDeviceChipViewModel
import com.android.systemui.statusbar.chips.screenrecord.ui.viewmodel.ScreenRecordChipViewModel
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel
import com.android.systemui.statusbar.notification.domain.interactor.HeadsUpNotificationInteractor
import javax.inject.Inject
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/** What NowBar has to show. Empty means that there should be no NowBar at all. */
data class NowBarContent(
    val activities: List<NowBarActivity> = emptyList(),
    /** Short-lived announcement that takes precedence over [activities]. */
    val glance: NowBarActivity? = null,
) {
    val isEmpty: Boolean
        get() = activities.isEmpty() && glance == null
}

/** Decides what NowBar shows and when it may be on screen. */
@SysUISingleton
class NowBarInteractor
@Inject
constructor(
    @Application private val context: Context,
    private val repository: NowBarRepository,
    private val notificationSource: NowBarNotificationSource,
    private val mediaSource: NowBarMediaSource,
    private val systemSource: NowBarSystemSource,
    private val activityManagerRepository: ActivityManagerRepository,
    private val displaySubcomponents: PerDisplayRepository<SystemUIDisplaySubcomponent>,
    private val keyguardInteractor: KeyguardInteractor,
    private val desktopInteractor: DesktopInteractor,
    private val headsUpInteractor: HeadsUpNotificationInteractor,
    @StatusBarChipsLog logBuffer: LogBuffer,
) {
    private val logger = Logger(logBuffer, "NowBar")

    private val tucked = MutableStateFlow<Set<String>>(emptySet())
    private val glance = MutableStateFlow<NowBarActivity?>(null)
    private val isGlanceHeld = MutableStateFlow(false)

    private val _content = MutableStateFlow(NowBarContent())
    val content: Flow<NowBarContent> = _content

    /** Runs NowBar for as long as it is enabled. Never returns. */
    suspend fun run() {
        repository.isEnabled.collectLatest { isEnabled ->
            if (isEnabled) {
                try {
                    runWhileEnabled()
                } finally {
                    glance.value = null
                    _content.value = NowBarContent()
                    repository.ownsOngoingActivities.value = false
                    repository.announcesCharging.value = false
                    repository.footprint.value = null
                }
            }
        }
    }

    private suspend fun runWhileEnabled() {
        val display = displaySubcomponents[DEFAULT_DISPLAY] ?: return
        val ownsStatusBar = ownsStatusBar(display)
        val isOnScreen = combine(ownsStatusBar, isUnobstructed(display)) { owns, clear -> owns && clear }
        coroutineScope {
            launch { ownsStatusBar.collect { repository.ownsOngoingActivities.value = it } }
            launch {
                combine(isOnScreen, repository.areSystemEventsEnabled) { onScreen, enabled ->
                        onScreen && enabled
                    }
                    .collect { repository.announcesCharging.value = it }
            }
            launch {
                combine(isOnScreen, activities(display), glance) { onScreen, activities, glance ->
                        if (onScreen) NowBarContent(activities, glance) else NowBarContent()
                    }
                    .distinctUntilChanged()
                    .collect { _content.value = it }
            }
            launch {
                isOnScreen
                    .distinctUntilChanged()
                    .flatMapLatest { if (it) glanceEvents() else emptyFlow() }
                    .collect { glance.value = it }
            }
            launch {
                // A glance leaves by itself, but never while the user is busy with it.
                glance.collectLatest { current ->
                    if (current != null) {
                        delay(GLANCE_DURATION_MS)
                        isGlanceHeld.first { held -> !held }
                        glance.value = null
                    }
                }
            }
            launch {
                isOnScreen.collect { onScreen -> if (!onScreen) glance.value = null }
            }
        }
    }

    /** Puts an activity away until it ends. */
    fun tuck(activity: NowBarActivity) {
        if (glance.value?.key == activity.key) {
            glance.value = null
        } else if (activity.canBeTucked) {
            tucked.update { it + activity.key }
        }
    }

    /** Keeps the current glance around while the user interacts with it. */
    fun holdGlance(held: Boolean) {
        isGlanceHeld.value = held
    }

    /** Whether NowBar, rather than the status bar's own chips, presents ongoing activities. */
    private fun ownsStatusBar(display: SystemUIDisplaySubcomponent): Flow<Boolean> =
        combine(
                // Content is unredacted, so NowBar stays away from anything shown over keyguard.
                @Suppress("DEPRECATION") keyguardInteractor.isKeyguardShowing,
                desktopInteractor.useDesktopStatusBar,
                display.disableFlagsInteractor.disableFlags,
            ) { isKeyguardShowing, isDesktop, disableFlags ->
                !isKeyguardShowing && !isDesktop && disableFlags.areNotificationIconsEnabled
            }
            .distinctUntilChanged()

    private fun isUnobstructed(display: SystemUIDisplaySubcomponent): Flow<Boolean> =
        combine(
                display.statusBarVisibilityInteractor.shouldHomeStatusBarBeVisible,
                headsUpInteractor.hasPinnedRows.onStart { emit(false) },
                display.statusBarModeRepo.isInFullscreenMode,
                display.statusBarModeRepo.isTransientShown,
            ) { isStatusBarVisible, hasHeadsUp, isFullscreen, isTransientShown ->
                isStatusBarVisible && !hasHeadsUp && (!isFullscreen || isTransientShown)
            }
            .distinctUntilChanged()

    private fun activities(display: SystemUIDisplaySubcomponent): Flow<List<NowBarActivity>> {
        val chips = display.ongoingActivityChipsViewModel.rankedChips
        val notifications =
            combine(notificationSource.activities, chips) { activities, chips ->
                val metrics = chips.associate { it.notificationKey to it.content }
                // The chip pipeline already resolved the short form of promoted notifications.
                activities.map { activity ->
                    val metric =
                        metrics[activity.key].takeUnless {
                            it is OngoingActivityChipModel.Content.IconOnly
                        }
                    if (metric != null) activity.copy(metric = metric) else activity
                }
            }
        val media =
            repository.isMediaEnabled.flatMapLatest { if (it) mediaSource.activity else flowOf(null) }
        val flashlight =
            repository.areSystemEventsEnabled.flatMapLatest {
                if (it) systemSource.flashlight else flowOf(null)
            }
        val all =
            combine(
                chips.map { chips -> chips.mapNotNull { it.toCaptureActivity() } },
                notifications,
                media.onStart { emit(null) },
                flashlight.onStart { emit(null) },
            ) { captures, notifications, media, flashlight ->
                captures + notifications + listOfNotNull(media, flashlight)
            }
        val visibleUids =
            all.map { activities -> activities.mapNotNull { it.uid }.toSet() }
                .distinctUntilChanged()
                .flatMapLatest { uids -> visibleUids(uids) }
        return combine(all, visibleUids, tucked) { activities, visible, tuckedKeys ->
                val ended = tuckedKeys - activities.map { it.key }.toSet()
                if (ended.isNotEmpty()) tucked.update { it - ended }
                rankActivities(activities, visible, tuckedKeys)
            }
            .distinctUntilChanged()
    }

    private fun visibleUids(uids: Set<Int>): Flow<Set<Int>> {
        if (uids.isEmpty()) return flowOf(emptySet())
        val flows =
            uids.map { uid ->
                activityManagerRepository
                    .createIsAppVisibleFlow(uid, logger, "NowBar[$uid]")
                    .map { isVisible -> if (isVisible) uid else null }
            }
        return combine(flows) { it.filterNotNull().toSet() }
    }

    private fun glanceEvents(): Flow<NowBarActivity> =
        merge(
            repository.areNotificationGlancesEnabled.flatMapLatest {
                if (it) notificationSource.glances else emptyFlow()
            },
            repository.areSystemEventsEnabled.flatMapLatest {
                if (it) systemSource.glances else emptyFlow()
            },
        )

    /** Recording, sharing and casting have no notification; their chip is the only source. */
    private fun OngoingActivityChipModel.Active.toCaptureActivity(): NowBarActivity? {
        if (notificationKey != null || isHidden) return null
        val title =
            context.getString(
                when {
                    key == ScreenRecordChipViewModel.KEY -> R.string.now_bar_recording
                    key == CastToOtherDeviceChipViewModel.KEY -> R.string.now_bar_casting
                    else -> R.string.now_bar_sharing
                }
            )
        val behavior = clickBehavior
        return NowBarActivity(
            key = key,
            rank = Rank.Capture,
            icon = (icon as? OngoingActivityChipModel.ChipIcon.SingleColorIcon)?.impl,
            source = title,
            title = title,
            metric = content.takeUnless { it is OngoingActivityChipModel.Content.IconOnly },
            accent = context.getColor(R.color.now_bar_capture),
            actions =
                if (behavior is OngoingActivityChipModel.ClickBehavior.ExpandAction) {
                    listOf(
                        NowBarAction(
                            context.getString(R.string.now_bar_stop),
                            tone = NowBarAction.Tone.Destructive,
                            perform = behavior.onClick,
                        )
                    )
                } else {
                    emptyList()
                },
            canBeTucked = !isImportantForPrivacy,
        )
    }

    private companion object {
        const val GLANCE_DURATION_MS = 4_000L
    }
}
