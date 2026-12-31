/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** Where a media session is in its current track. */
@Immutable
data class Playback(
    val positionMs: Long,
    val durationMs: Long,
    val canSeek: Boolean,
    private val controller: MediaController,
) {
    val fraction: Float
        get() = (positionMs.toFloat() / durationMs).coerceIn(0f, 1f)

    fun seekTo(fraction: Float) {
        controller.transportControls.seekTo((durationMs * fraction).toLong())
    }
}

/**
 * Follows the position of the media in [activity], or null if it is unknown.
 *
 * Refreshes every second while [isDetailed]. Otherwise only as often as a capsule [widthPx] wide can
 * visibly change, which for a typical song is every few seconds.
 */
@Composable
fun rememberPlayback(
    activity: NowBarActivity?,
    isDetailed: Boolean,
    widthPx: Float,
    dispatcher: CoroutineDispatcher,
): Playback? {
    val media = activity?.media
    val playback by
        produceState<Playback?>(
            initialValue = null,
            media?.controller?.sessionToken,
            activity?.title,
            media?.isPlaying,
            isDetailed,
        ) {
            val controller = media?.controller
            if (controller == null) {
                value = null
                return@produceState
            }
            while (true) {
                // Reading a session is a binder call.
                val current = withContext(dispatcher) { controller.readPlayback() }
                value = current
                if (current == null || media?.isPlaying != true) break
                delay(
                    if (isDetailed) 1_000L
                    else (current.durationMs * 2 / widthPx).toLong().coerceIn(1_000L, 15_000L)
                )
            }
        }
    return playback
}

private fun MediaController.readPlayback(): Playback? {
    val state = playbackState ?: return null
    val duration = metadata?.getLong(MediaMetadata.METADATA_KEY_DURATION) ?: 0L
    if (duration <= 0L || state.position < 0L) return null
    val sinceUpdate =
        if (state.state == PlaybackState.STATE_PLAYING && state.lastPositionUpdateTime > 0) {
            SystemClock.elapsedRealtime() - state.lastPositionUpdateTime
        } else {
            0L
        }
    val position = state.position + (sinceUpdate * state.playbackSpeed).toLong()
    return Playback(
        positionMs = position.coerceIn(0L, duration),
        durationMs = duration,
        canSeek = state.actions and PlaybackState.ACTION_SEEK_TO != 0L,
        controller = this,
    )
}
