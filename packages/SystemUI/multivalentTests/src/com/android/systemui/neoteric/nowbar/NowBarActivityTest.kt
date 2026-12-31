/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar

import android.app.Notification
import android.app.PendingIntent
import android.app.Person
import android.content.Intent
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SmallTest
import com.android.systemui.SysuiTestCase
import com.android.systemui.neoteric.nowbar.domain.NowBarNotificationSource.Companion.progress
import com.android.systemui.neoteric.nowbar.domain.NowBarNotificationSource.Companion.rankOf
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity.Rank
import com.android.systemui.neoteric.nowbar.shared.rankActivities
import com.android.systemui.neoteric.nowbar.shared.resolveSelection
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith

@SmallTest
@RunWith(AndroidJUnit4::class)
class NowBarActivityTest : SysuiTestCase() {

    private val recording = activity("recording", Rank.Capture, canBeTucked = false)
    private val call = activity("call", Rank.Call, uid = 1)
    private val timer = activity("timer", Rank.Live, uid = 2)
    private val ride = activity("ride", Rank.Live, uid = 3)
    private val music = activity("music", Rank.Media, uid = 4)

    @Test
    fun ranking_isByImportanceThenArrival() {
        val ranked = rank(music, timer, ride, call, recording)
        assertThat(ranked).containsExactly(recording, call, timer, ride, music).inOrder()
    }

    @Test
    fun ranking_hidesActivityWhileItsAppIsVisible() {
        assertThat(rankActivities(listOf(call, music), setOf(1), emptySet())).containsExactly(music)
    }

    @Test
    fun ranking_keepsPrivacyIndicatorsThatWereTucked() {
        val tucked = setOf(recording.key, music.key)
        assertThat(rankActivities(listOf(recording, music), emptySet(), tucked))
            .containsExactly(recording)
    }

    @Test
    fun selection_withoutChoice_isMostImportant() {
        assertThat(resolveSelection(rank(music, call), null, null)).isEqualTo(call)
        assertThat(resolveSelection(emptyList(), "music", "call")).isNull()
    }

    @Test
    fun selection_survivesUnrelatedActivityEndingOrStartingBelow() {
        assertThat(resolveSelection(rank(music, timer), "music", timer.key)).isEqualTo(music)
        assertThat(resolveSelection(rank(music, timer, ride), "timer", timer.key)).isEqualTo(timer)
    }

    @Test
    fun selection_yieldsToMoreImportantActivityThatStartsLater() {
        assertThat(resolveSelection(rank(music, timer, call), "music", timer.key)).isEqualTo(call)
    }

    @Test
    fun selection_fallsBackWhenChosenActivityEnds() {
        assertThat(resolveSelection(rank(timer), "music", timer.key)).isEqualTo(timer)
    }

    @Test
    fun notificationsWithoutDeterminateOngoingWork_areNotLiveActivities() {
        assertThat(rankOf(builder().build())).isNull()
        assertThat(rankOf(builder().setOngoing(true).build())).isNull()
        assertThat(rankOf(builder().setProgress(100, 40, false).build())).isNull()
        assertThat(rankOf(builder().setOngoing(true).setProgress(0, 0, true).build())).isNull()
    }

    @Test
    fun ongoingWork_isRankedByKind() {
        val download = builder().setOngoing(true).setProgress(100, 40, false).build()
        val stopwatch = builder().setOngoing(true).setUsesChronometer(true).build()
        val hangUp =
            PendingIntent.getBroadcast(mContext, 0, Intent("x"), PendingIntent.FLAG_IMMUTABLE)
        val person = Person.Builder().setName("Ada").build()
        val ongoingCall =
            builder().setStyle(Notification.CallStyle.forOngoingCall(person, hangUp)).build()

        assertThat(rankOf(download)).isEqualTo(Rank.Task)
        assertThat(rankOf(stopwatch)).isEqualTo(Rank.Live)
        assertThat(rankOf(ongoingCall)).isEqualTo(Rank.Call)
    }

    @Test
    fun progress_staysInRangeWhenAppOvershoots() {
        assertThat(builder().setProgress(50, 20, false).build().progress()).isEqualTo(0.4f)
        assertThat(builder().setProgress(50, 80, false).build().progress()).isEqualTo(1f)
        assertThat(builder().setProgress(50, -5, false).build().progress()).isEqualTo(0f)
    }

    private fun rank(vararg activities: NowBarActivity) =
        rankActivities(activities.toList(), emptySet(), emptySet())

    private fun builder() =
        Notification.Builder(mContext, "channel").setSmallIcon(android.R.drawable.star_on)

    private fun activity(key: String, rank: Rank, uid: Int? = null, canBeTucked: Boolean = true) =
        NowBarActivity(
            key = key,
            rank = rank,
            icon = null,
            source = key,
            title = key,
            uid = uid,
            canBeTucked = canBeTucked,
        )
}
