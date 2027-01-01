/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.PlaybackState
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.produceState
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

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

/** Follows the current track while its panel is on screen: every second, and whenever it jumps. */
@Composable
fun rememberPlayback(activity: NowBarActivity, dispatcher: CoroutineDispatcher): Playback? {
    val media = activity.media
    val playback by
        produceState<Playback?>(
            initialValue = null,
            media?.controller?.sessionToken,
            activity.title,
            media?.isPlaying,
        ) {
            val controller = media?.controller
            if (controller == null) {
                value = null
                return@produceState
            }
            val changes = Channel<Unit>(Channel.CONFLATED)
            val callback =
                object : MediaController.Callback() {
                    override fun onPlaybackStateChanged(state: PlaybackState?) {
                        changes.trySend(Unit)
                    }

                    override fun onMetadataChanged(metadata: MediaMetadata?) {
                        changes.trySend(Unit)
                    }
                }
            try {
                // Everything about a session is a binder call.
                withContext(dispatcher) {
                    controller.registerCallback(callback, Handler(Looper.getMainLooper()))
                }
                while (true) {
                    value = withContext(dispatcher) { controller.readPlayback() }
                    if (media.isPlaying) {
                        withTimeoutOrNull(1_000L) { changes.receive() }
                    } else {
                        changes.receive()
                    }
                }
            } finally {
                withContext(NonCancellable + dispatcher) { controller.unregisterCallback(callback) }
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
