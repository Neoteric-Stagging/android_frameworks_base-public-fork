/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.shared

import android.media.session.MediaController
import androidx.annotation.ColorInt
import androidx.compose.ui.graphics.ImageBitmap
import com.android.systemui.animation.Expandable
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.media.controls.shared.model.MediaAction
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel

/** One thing that is happening right now, whatever part of the system it came from. */
data class NowBarActivity(
    val key: String,
    val rank: Rank,
    /** Single-color glyph identifying the activity. */
    val icon: Icon?,
    /** Who is behind the activity, usually an app name. */
    val source: String,
    val title: String,
    val text: String? = null,
    /** Live value such as a timer. Shares its type with the status bar chips it may come from. */
    val metric: OngoingActivityChipModel.Content? = null,
    /** Completion in 0..1; rendered as the level of the liquid inside the capsule. */
    val level: Float? = null,
    @ColorInt val accent: Int? = null,
    val media: NowBarMedia? = null,
    val actions: List<NowBarAction> = emptyList(),
    val open: (() -> Unit)? = null,
    /** Uid of the owning app. The activity is not shown while that app is on screen. */
    val uid: Int? = null,
    /** False for activities that must stay visible for privacy reasons. */
    val canBeTucked: Boolean = true,
) {
    /** Lower ordinal means more important. */
    enum class Rank {
        /** The screen is being recorded, shared or cast. */
        Capture,
        Call,
        /** Promoted notifications and running timers. */
        Live,
        Media,
        /** Determinate background work, like a download. */
        Task,
        /** Hardware the user left on. */
        Tool,
    }
}

data class NowBarAction(
    val label: String,
    val tone: Tone = Tone.Neutral,
    val perform: (Expandable) -> Unit,
) {
    enum class Tone {
        Neutral,
        Positive,
        Destructive,
    }
}

data class NowBarMedia(
    val artwork: ImageBitmap?,
    val isPlaying: Boolean,
    val previous: MediaAction?,
    val playPause: MediaAction?,
    val next: MediaAction?,
    val extra: MediaAction?,
    /** Null when the session is gone or doesn't expose playback. */
    val controller: MediaController?,
    val outputName: String?,
    val openOutputSwitcher: (Expandable) -> Unit,
)

/**
 * Merges activities from all sources into display order.
 *
 * Order within a rank follows the input, which keeps activities from trading places when one of
 * them updates. [tucked] activities were put away by the user, unless they are not allowed to be.
 */
fun rankActivities(
    activities: List<NowBarActivity>,
    visibleUids: Set<Int>,
    tucked: Set<String>,
): List<NowBarActivity> =
    activities
        .filter { it.uid == null || it.uid !in visibleUids }
        .filter { !it.canBeTucked || it.key !in tucked }
        .distinctBy { it.key }
        .sortedBy { it.rank }

/**
 * Which activity to present, given that the user may have switched to [selectedKey].
 *
 * The user's choice holds until it disappears or something starts that ranks above everything that
 * was there when they made it.
 */
fun resolveSelection(
    activities: List<NowBarActivity>,
    selectedKey: String?,
    topKeyWhenSelected: String?,
): NowBarActivity? {
    val top = activities.firstOrNull() ?: return null
    val selected = activities.firstOrNull { it.key == selectedKey } ?: return top
    val interrupted = top.key != topKeyWhenSelected && top.rank < selected.rank
    return if (interrupted) top else selected
}
