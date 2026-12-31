/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.domain

import android.app.ActivityOptions
import android.app.Notification
import android.app.NotificationManager.IMPORTANCE_DEFAULT
import android.app.PendingIntent
import android.content.Context
import android.content.pm.PackageManager.NameNotFoundException
import android.graphics.Color
import android.util.Log
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.neoteric.nowbar.shared.NowBarAction
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity.Rank
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import com.android.systemui.statusbar.NotificationClickNotifier
import com.android.systemui.statusbar.NotificationLockscreenUserManager
import com.android.systemui.statusbar.chips.ui.model.Chronometer
import com.android.systemui.statusbar.chips.ui.model.EventTime
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel
import com.android.systemui.statusbar.notification.collection.NotificationEntry
import com.android.systemui.statusbar.notification.collection.notifcollection.CommonNotifCollection
import com.android.systemui.statusbar.notification.collection.notifcollection.NotifCollectionListener
import com.android.systemui.statusbar.notification.collection.render.NotificationVisibilityProvider
import com.android.systemui.statusbar.notification.interruption.VisualInterruptionDecisionProvider
import com.android.systemui.statusbar.policy.SensitiveNotificationProtectionController
import com.android.systemui.util.time.SystemClock
import com.android.systemui.utils.coroutines.flow.conflatedCallbackFlow
import java.time.Instant
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map

/** Turns posted notifications into live activities and into glances. */
@SysUISingleton
class NowBarNotificationSource
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainDispatcher: CoroutineDispatcher,
    @Background private val bgDispatcher: CoroutineDispatcher,
    private val notifCollection: CommonNotifCollection,
    private val lockscreenUserManager: NotificationLockscreenUserManager,
    private val sensitiveContentController: SensitiveNotificationProtectionController,
    private val interruptionDecisionProvider: VisualInterruptionDecisionProvider,
    private val clickNotifier: NotificationClickNotifier,
    private val visibilityProvider: NotificationVisibilityProvider,
    private val activityStarter: ActivityStarter,
    private val systemClock: SystemClock,
) {
    /** What the background mapping needs, captured on the main thread. */
    private data class Post(
        val key: String,
        val notification: Notification,
        val uid: Int,
        val userId: Int,
        val packageName: String,
        val postTime: Long,
        val hideContent: Boolean,
        val entry: NotificationEntry,
    )

    /** Calls, promoted notifications, timers and determinate progress; oldest first. */
    val activities: Flow<List<NowBarActivity>> =
        conflatedCallbackFlow {
                val live = LinkedHashMap<String, Post>()
                fun publish() {
                    trySend(live.values.toList())
                }
                fun update(entry: NotificationEntry): Boolean =
                    if (entry.isPresentable() && rankOf(entry.sbn.notification) != null) {
                        live[entry.key] = entry.toPost()
                        true
                    } else {
                        live.remove(entry.key) != null
                    }

                val listener =
                    object : NotifCollectionListener {
                        override fun onEntryAdded(entry: NotificationEntry) {
                            if (update(entry)) publish()
                        }

                        override fun onEntryUpdated(entry: NotificationEntry) {
                            if (update(entry)) publish()
                        }

                        override fun onEntryRemoved(entry: NotificationEntry, reason: Int) {
                            if (live.remove(entry.key) != null) publish()
                        }
                    }
                // Sharing the screen changes what may be shown, without any notification changing.
                val sensitiveStateListener = Runnable {
                    live.values.map { it.entry }.forEach { update(it) }
                    publish()
                }
                notifCollection.addCollectionListener(listener)
                sensitiveContentController.registerSensitiveStateListener(sensitiveStateListener)
                notifCollection.allNotifs.sortedBy { it.sbn.postTime }.forEach { update(it) }
                publish()
                awaitClose {
                    notifCollection.removeCollectionListener(listener)
                    sensitiveContentController.unregisterSensitiveStateListener(
                        sensitiveStateListener
                    )
                }
            }
            // The notification collection is confined to the main thread.
            .flowOn(mainDispatcher)
            .map { posts -> posts.mapNotNull { post -> post.toLiveActivity() } }
            .distinctUntilChanged()
            .flowOn(bgDispatcher)

    /**
     * New notifications that alert the user but are not going to be shown as heads-up, so that
     * NowBar never repeats what is already on screen.
     */
    val glances: Flow<NowBarActivity> =
        callbackFlow {
                val listener =
                    object : NotifCollectionListener {
                        override fun onEntryAdded(entry: NotificationEntry) {
                            if (entry.deservesGlance()) trySend(entry.toPost())
                        }

                        override fun onEntryUpdated(entry: NotificationEntry) {
                            val alertsOnce =
                                entry.sbn.notification.flags and
                                    Notification.FLAG_ONLY_ALERT_ONCE != 0
                            if (!alertsOnce && entry.deservesGlance()) trySend(entry.toPost())
                        }
                    }
                notifCollection.addCollectionListener(listener)
                awaitClose { notifCollection.removeCollectionListener(listener) }
            }
            .flowOn(mainDispatcher)
            .map { post -> post.toActivity(Rank.Live) }
            .flowOn(bgDispatcher)

    private fun NotificationEntry.isPresentable(): Boolean {
        val userId = sbn.userId
        return lockscreenUserManager.isCurrentProfile(userId) &&
            !lockscreenUserManager.isLockscreenPublicMode(userId) &&
            !ranking.isSuspended &&
            !sbn.notification.isGroupSummary &&
            !sbn.notification.isMediaNotification
    }

    private fun NotificationEntry.deservesGlance(): Boolean =
        isPresentable() &&
            importance >= IMPORTANCE_DEFAULT &&
            !shouldSuppressPeek() &&
            !shouldSuppressStatusBar() &&
            !sbn.isOngoing &&
            !interruptionDecisionProvider.makeUnloggedHeadsUpDecision(this).shouldInterrupt

    private fun NotificationEntry.toPost() =
        Post(
            key = key,
            notification = sbn.notification,
            uid = sbn.uid,
            userId = sbn.userId,
            packageName = sbn.packageName,
            postTime = sbn.postTime,
            hideContent = sensitiveContentController.shouldProtectNotification(this),
            entry = this,
        )

    private fun Post.toLiveActivity(): NowBarActivity? = rankOf(notification)?.let { toActivity(it) }

    private fun Post.toActivity(rank: Rank): NowBarActivity {
        val extras = notification.extras
        val appName =
            extras.getCharSequence(Notification.EXTRA_SUBSTITUTE_APP_NAME)?.toString()
                ?: loadAppName(packageName, userId)
        val title = extras.getCharSequence(Notification.EXTRA_TITLE)?.toString()
        val text = extras.getCharSequence(Notification.EXTRA_TEXT)?.toString()
        return NowBarActivity(
            key = key,
            rank = rank,
            icon =
                notification.smallIcon?.loadDrawableAsUser(context, userId)?.let {
                    Icon.Loaded(it, contentDescription = null)
                },
            source = appName,
            title = title.takeUnless { hideContent || it.isNullOrBlank() } ?: appName,
            text = text.takeUnless { hideContent || it.isNullOrBlank() },
            metric = notification.chronometer(),
            level = notification.progress(),
            accent = notification.color.takeIf { it != Notification.COLOR_DEFAULT }?.opaque(),
            actions = if (hideContent) emptyList() else actions(),
            open = notification.contentIntent?.let { intent -> { open(intent) } },
            uid = uid,
        )
    }

    private fun Post.open(intent: PendingIntent) {
        clickNotifier.onNotificationClick(key, visibilityProvider.obtain(key, true))
        launch(intent)
    }

    private fun Post.actions(): List<NowBarAction> {
        if (notification.isStyle(Notification.CallStyle::class.java)) {
            return listOfNotNull(
                callAction(
                    Notification.EXTRA_DECLINE_INTENT,
                    R.string.now_bar_call_decline,
                    NowBarAction.Tone.Destructive,
                ),
                callAction(
                    Notification.EXTRA_ANSWER_INTENT,
                    R.string.now_bar_call_answer,
                    NowBarAction.Tone.Positive,
                ),
                callAction(
                    Notification.EXTRA_HANG_UP_INTENT,
                    R.string.now_bar_call_hang_up,
                    NowBarAction.Tone.Destructive,
                ),
            ) + customActions(limit = 1)
        }
        return customActions(limit = MAX_ACTIONS)
    }

    private fun Post.callAction(extra: String, label: Int, tone: NowBarAction.Tone) =
        notification.extras.getParcelable(extra, PendingIntent::class.java)?.let { intent ->
            NowBarAction(context.getString(label), tone = tone) { launch(intent) }
        }

    /** Actions that work with a single tap. Replying needs a keyboard and stays in the shade. */
    private fun Post.customActions(limit: Int): List<NowBarAction> =
        notification.actions
            .orEmpty()
            .withIndex()
            .filter { (_, action) ->
                action.actionIntent != null &&
                    action.remoteInputs.isNullOrEmpty() &&
                    !action.title.isNullOrBlank()
            }
            .take(limit)
            .map { (index, action) ->
                NowBarAction(action.title.toString()) {
                    clickNotifier.onNotificationActionClick(
                        key,
                        index,
                        action,
                        visibilityProvider.obtain(key, true),
                        /* generatedByAssistant= */ false,
                    )
                    launch(action.actionIntent)
                }
            }

    private fun launch(intent: PendingIntent) {
        if (intent.isActivity) {
            activityStarter.postStartActivityDismissingKeyguard(intent)
            return
        }
        try {
            intent.send(
                ActivityOptions.makeBasic()
                    .setPendingIntentBackgroundActivityStartMode(
                        ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOW_ALWAYS
                    )
                    .toBundle()
            )
        } catch (e: PendingIntent.CanceledException) {
            Log.w(TAG, "Intent was cancelled by its app", e)
        }
    }

    private fun loadAppName(packageName: String, userId: Int): String =
        try {
            val packageManager = context.packageManager
            packageManager
                .getApplicationInfoAsUser(packageName, /* flags= */ 0, userId)
                .loadLabel(packageManager)
                .toString()
        } catch (e: NameNotFoundException) {
            packageName
        }

    private fun Notification.chronometer(): OngoingActivityChipModel.Content? {
        if (!showsChronometer()) return null
        return OngoingActivityChipModel.Content.Timer(
            value =
                Chronometer.Running(
                    EventTime.ClockTime(Instant.ofEpochMilli(getWhen())),
                    isCountdown = extras.getBoolean(Notification.EXTRA_CHRONOMETER_COUNT_DOWN),
                ),
            timeSource = systemClock,
        )
    }

    companion object {
        private const val TAG = "NowBarNotifications"
        private const val MAX_ACTIONS = 3

        /** The rank [notification] has as a live activity, or null if it is not one. */
        fun rankOf(notification: Notification): Rank? {
            val isOngoing = notification.flags and Notification.FLAG_ONGOING_EVENT != 0
            return when {
                notification.isStyle(Notification.CallStyle::class.java) -> Rank.Call
                notification.isPromotedOngoing -> Rank.Live
                isOngoing && notification.showsChronometer() -> Rank.Live
                isOngoing && notification.progress() != null -> Rank.Task
                else -> null
            }
        }

        /** Completion in 0..1, or null if there is no determinate progress. */
        fun Notification.progress(): Float? {
            val max = extras.getInt(Notification.EXTRA_PROGRESS_MAX)
            if (max <= 0 || extras.getBoolean(Notification.EXTRA_PROGRESS_INDETERMINATE)) {
                return null
            }
            return (extras.getInt(Notification.EXTRA_PROGRESS).toFloat() / max).coerceIn(0f, 1f)
        }

        private fun Int.opaque() = this or Color.BLACK
    }
}
