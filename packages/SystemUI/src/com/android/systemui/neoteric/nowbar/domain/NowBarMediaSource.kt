/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.domain

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon as AndroidIcon
import android.os.UserHandle
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.android.internal.jank.InteractionJankMonitor
import com.android.systemui.animation.DialogCuj
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.media.controls.domain.pipeline.MediaDataManager
import com.android.systemui.media.controls.domain.pipeline.getNotificationActions
import com.android.systemui.media.controls.shared.model.MediaAction
import com.android.systemui.media.controls.shared.model.MediaData
import com.android.systemui.media.controls.util.MediaControllerFactory
import com.android.systemui.media.dialog.MediaOutputDialogManager
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.NowBarMedia
import com.android.systemui.neoteric.nowbar.shared.NowBarMediaButton
import com.android.systemui.neoteric.nowbar.shared.NowBarMediaButton.Symbol
import com.android.systemui.plugins.ActivityStarter
import com.android.systemui.res.R
import com.android.systemui.utils.coroutines.flow.conflatedCallbackFlow
import javax.inject.Inject
import kotlin.math.abs
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.transformLatest

/** Presents the current media session, reusing the pipeline behind the shade's media controls. */
@SysUISingleton
class NowBarMediaSource
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainDispatcher: CoroutineDispatcher,
    @Background private val bgDispatcher: CoroutineDispatcher,
    private val mediaDataManager: MediaDataManager,
    private val mediaControllerFactory: MediaControllerFactory,
    private val mediaOutputDialogManager: MediaOutputDialogManager,
    private val activityStarter: ActivityStarter,
) {
    private class Artwork(val icon: AndroidIcon, val bitmap: Bitmap?)

    /** The session to show, or null. A paused session lingers so that it can be resumed. */
    val activity: Flow<NowBarActivity?> =
        flow {
                // Per-collection cache: play state changes far more often than the cover does.
                var artwork: Artwork? = null
                currentSession().flowOn(mainDispatcher).collect { data ->
                    val icon = data?.artwork
                    if (icon == null) {
                        artwork = null
                    } else if (artwork?.icon?.sameAs(icon) != true) {
                        val loaded = loadArtwork(icon)
                        val previous = artwork
                        // Many players post the same cover anew whenever anything changes.
                        artwork =
                            if (previous?.bitmap != null && previous.bitmap.sameAs(loaded.bitmap)) {
                                Artwork(icon, previous.bitmap)
                            } else {
                                loaded
                            }
                    }
                    emit(data?.toActivity(artwork))
                }
            }
            .transformLatest { activity ->
                emit(activity)
                if (activity?.media?.isPlaying == false) {
                    delay(PAUSED_LINGER_MS)
                    emit(null)
                }
            }
            .distinctUntilChanged()
            .flowOn(bgDispatcher)

    private fun currentSession(): Flow<MediaData?> = conflatedCallbackFlow {
        val sessions = LinkedHashMap<String, MediaData>()
        // Only sessions seen playing qualify, so that resumable players don't pop up on boot.
        val played = mutableSetOf<String>()
        fun publish() {
            val candidates = sessions.filterKeys { it in played }.values
            trySend(candidates.lastOrNull { it.isPlaying == true } ?: candidates.lastOrNull())
        }

        val listener =
            object : MediaDataManager.Listener {
                override fun onMediaDataLoaded(
                    key: String,
                    oldKey: String?,
                    data: MediaData,
                    immediately: Boolean,
                ) {
                    if (oldKey != null && oldKey != key) {
                        sessions.remove(oldKey)
                        if (played.remove(oldKey)) played += key
                    }
                    if (data.active && !data.resumption) {
                        sessions[key] = data
                        if (data.isPlaying == true) played += key
                    } else {
                        sessions.remove(key)
                        played.remove(key)
                    }
                    publish()
                }

                override fun onMediaDataRemoved(key: String, userInitiated: Boolean) {
                    sessions.remove(key)
                    played.remove(key)
                    publish()
                }
            }
        mediaDataManager.addListener(listener)
        publish()
        awaitClose { mediaDataManager.removeListener(listener) }
    }

    private fun MediaData.toActivity(artwork: Artwork?): NowBarActivity {
        val buttons = semanticActions
        val notificationActions by
            lazy(LazyThreadSafetyMode.NONE) { getNotificationActions(actions, activityStarter) }
        // Apps without a playback state only offer notification actions, in the order
        // previous, play/pause, next by convention.
        val compact =
            if (buttons == null) {
                actionsToShowInCompact.mapNotNull { notificationActions.getOrNull(it) }
            } else {
                emptyList()
            }
        val hasTransport = compact.size == 3
        return NowBarActivity(
            key = "media:${instanceId.id}",
            rank = NowBarActivity.Rank.Media,
            icon =
                appIcon?.loadDrawableAsUser(context, userId)?.let {
                    Icon.Loaded(it, contentDescription = null)
                },
            source = app.orEmpty(),
            title = song?.toString().orEmpty().ifBlank { app.orEmpty() },
            text = artist?.toString()?.takeIf { it.isNotBlank() },
            media =
                NowBarMedia(
                    artwork = artwork?.bitmap?.asImageBitmap(),
                    isPlaying = isPlaying == true,
                    previous =
                        (buttons?.prevOrCustom ?: compact.firstOrNull().takeIf { hasTransport })
                            ?.toButton(),
                    playPause =
                        (buttons?.playOrPause
                                ?: if (hasTransport) compact[1] else compact.firstOrNull())
                            ?.toButton(),
                    next =
                        (buttons?.nextOrCustom ?: compact.lastOrNull().takeIf { hasTransport })
                            ?.toButton(),
                    extra = buttons?.custom0?.toButton(),
                    controller = token?.let(mediaControllerFactory::create),
                    outputName = device?.name?.toString(),
                    openOutputSwitcher = { expandable ->
                        mediaOutputDialogManager.createAndShowWithController(
                            packageName,
                            aboveStatusBar = true,
                            controller =
                                expandable.dialogTransitionController(
                                    DialogCuj(
                                        InteractionJankMonitor.CUJ_SHADE_DIALOG_OPEN,
                                        MediaOutputDialogManager.INTERACTION_JANK_TAG,
                                    )
                                ),
                            userHandle = UserHandle.getUserHandleForUid(appUid),
                            token = token,
                        )
                    },
                ),
            open =
                clickIntent?.let { intent ->
                    { activityStarter.postStartActivityDismissingKeyguard(intent) }
                },
            uid = appUid,
        )
    }

    /**
     * Any slot can hold an app's own action, which has to keep its icon. Standard actions are the
     * ones the media pipeline labeled itself.
     */
    private fun MediaAction.toButton(): NowBarMediaButton =
        NowBarMediaButton(
            this,
            when (contentDescription?.toString()) {
                context.getString(R.string.controls_media_button_prev) -> Symbol.Previous
                context.getString(R.string.controls_media_button_next) -> Symbol.Next
                context.getString(R.string.controls_media_button_play),
                context.getString(R.string.controls_media_button_pause) -> Symbol.PlayPause
                else -> null
            },
        )

    private fun loadArtwork(icon: AndroidIcon): Artwork {
        val size = (ARTWORK_SIZE_DP * context.resources.displayMetrics.density).toInt()
        val source =
            icon.loadDrawable(context)?.takeIf { it.intrinsicWidth > 0 && it.intrinsicHeight > 0 }
                ?: return Artwork(icon, bitmap = null)
        // Center-crop while decoding, so that the UI never scales a full-size cover.
        val pictureHeight = source.intrinsicHeight * (1f - 2f * source.letterboxFraction())
        val scale = size / minOf(source.intrinsicWidth.toFloat(), pictureHeight)
        val width = (source.intrinsicWidth * scale).toInt().coerceAtLeast(size)
        val height = (source.intrinsicHeight * scale).toInt().coerceAtLeast(size)
        val scaled = source.toBitmap(width, height, Bitmap.Config.ARGB_8888)
        val cover =
            Bitmap.createBitmap(scaled, (width - size) / 2, (height - size) / 2, size, size)
        return Artwork(icon, cover)
    }

    /**
     * Height of each of the black bars above and below the picture, relative to the whole.
     *
     * Players that use video thumbnails as covers often pass them on with the bars baked in.
     */
    private fun Drawable.letterboxFraction(): Float {
        val width = LETTERBOX_PROBE_WIDTH
        val height = width * intrinsicHeight / intrinsicWidth
        if (height !in 8..width * 2) return 0f
        val probe = toBitmap(width, height, Bitmap.Config.ARGB_8888)
        val row = IntArray(width)
        fun isBlack(y: Int): Boolean {
            probe.getPixels(row, 0, width, 0, y, width, 1)
            return row.all { maxOf(Color.red(it), Color.green(it), Color.blue(it)) < 12 }
        }
        val limit = height * 3 / 10
        val above = (0 until limit).takeWhile { isBlack(it) }.size
        val below = (0 until limit).takeWhile { isBlack(height - 1 - it) }.size
        // A cover that is merely dark at one end, or nearly everywhere, has no bars.
        if (minOf(above, below) < 2 || abs(above - below) > 1 || maxOf(above, below) == limit) {
            return 0f
        }
        // The row next to the picture blends into it.
        return (maxOf(above, below) + 1f) / height
    }

    private companion object {
        const val LETTERBOX_PROBE_WIDTH = 64
        const val PAUSED_LINGER_MS = 30_000L
        const val ARTWORK_SIZE_DP = 60
    }
}
