/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.domain

import android.app.WallpaperColors
import android.content.Context
import android.content.pm.PackageManager.NameNotFoundException
import android.content.theming.ThemeStyle
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.drawable.AdaptiveIconDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon as AndroidIcon
import android.os.UserHandle
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.core.graphics.drawable.toBitmap
import com.android.internal.jank.InteractionJankMonitor
import com.android.settingslib.widget.AdaptiveIcon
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
import com.android.systemui.media.controls.ui.animation.backgroundFromScheme
import com.android.systemui.media.controls.ui.animation.onPrimaryFromScheme
import com.android.systemui.media.controls.ui.animation.primaryFromScheme
import com.android.systemui.media.controls.util.MediaControllerFactory
import com.android.systemui.media.dialog.MediaOutputDialogManager
import com.android.systemui.monet.ColorScheme
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.NowBarAppIcon
import com.android.systemui.neoteric.nowbar.shared.NowBarBackdrop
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
    private class Artwork(
        val icon: AndroidIcon,
        val bitmap: Bitmap?,
        val cover: ImageBitmap? = null,
        val backdrop: NowBarBackdrop? = null,
    )

    /** The session to show, or null. A paused session lingers so that it can be resumed. */
    val activity: Flow<NowBarActivity?> =
        flow {
                // Per-collection cache: play state changes far more often than the cover does.
                var artwork: Artwork? = null
                var appIcon: Pair<String, NowBarAppIcon?>? = null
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
                                Artwork(icon, previous.bitmap, previous.cover, previous.backdrop)
                            } else {
                                loaded
                            }
                    }
                    if (data != null && appIcon?.first != data.packageName) {
                        appIcon = data.packageName to loadAppIcon(data)
                    }
                    emit(data?.toActivity(artwork, appIcon?.second))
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

    private fun MediaData.toActivity(artwork: Artwork?, launcherIcon: NowBarAppIcon?): NowBarActivity {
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
                    appIcon = launcherIcon,
                    artwork = artwork?.cover,
                    backdrop = artwork?.backdrop,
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
                    extras =
                        listOfNotNull(buttons?.custom0, buttons?.custom1).map { it.toButton() },
                    controller = token?.let(mediaControllerFactory::create),
                    outputName = device?.name?.toString(),
                    outputIcon = device?.icon?.toSymbol(),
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

    /** A copy, as the shade draws the same icon in its own size. */
    private fun Drawable.toSymbol(): Drawable {
        // Some devices come on a colored disc.
        val symbol = (this as? AdaptiveIcon)?.getDrawable(1) ?: this
        return symbol.constantState?.newDrawable(context.resources) ?: symbol
    }

    private fun loadAppIcon(data: MediaData): NowBarAppIcon? {
        val packageManager = context.packageManager
        val size = (APP_ICON_SIZE_DP * context.resources.displayMetrics.density).toInt()
        val icon =
            try {
                packageManager
                    .getApplicationInfoAsUser(data.packageName, /* flags= */ 0, data.userId)
                    .loadIcon(packageManager)
            } catch (e: NameNotFoundException) {
                return null
            }
        val symbol = (icon as? AdaptiveIconDrawable)?.let { it.monochrome ?: it.foreground }
        if (symbol == null) {
            return NowBarAppIcon(icon.toBitmap(size, size).asImageBitmap(), isSymbol = false)
        }
        val bitmap = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
        // Layers extend beyond what an icon shows of them, by a quarter of its size on each side.
        val overhang = (size * AdaptiveIconDrawable.getExtraInsetFraction()).toInt()
        symbol.setBounds(-overhang, -overhang, size + overhang, size + overhang)
        symbol.draw(Canvas(bitmap))
        if (icon.monochrome == null) bitmap.keepOnlyShading()
        return NowBarAppIcon(bitmap.trimmed().asImageBitmap(), isSymbol = true)
    }

    /** Without the empty space around the picture, which differs from symbol to symbol. */
    private fun Bitmap.trimmed(): Bitmap {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        var left = width
        var top = height
        var right = -1
        var bottom = -1
        for (i in pixels.indices) {
            if (Color.alpha(pixels[i]) < 32) continue
            val x = i % width
            val y = i / width
            left = minOf(left, x)
            right = maxOf(right, x)
            top = minOf(top, y)
            bottom = maxOf(bottom, y)
        }
        if (right < left) return this
        return Bitmap.createBitmap(this, left, top, right - left + 1, bottom - top + 1)
    }

    /**
     * Turns differences in brightness into differences in opacity, so that a colorful picture is
     * still recognizable in a single color. Its predominant tone becomes the most opaque.
     */
    private fun Bitmap.keepOnlyShading() {
        val pixels = IntArray(width * height)
        getPixels(pixels, 0, width, 0, 0, width, height)
        val visible = pixels.filter { Color.alpha(it) > 127 }.map { Color.luminance(it) }
        if (visible.isEmpty()) return
        val darkest = visible.min()
        val range = visible.max() - darkest
        // Already a single tone.
        if (range < 0.1f) return
        val isMostlyLight = visible.average() - darkest > range / 2f
        for (i in pixels.indices) {
            val brightness = ((Color.luminance(pixels[i]) - darkest) / range).coerceIn(0f, 1f)
            val prominence = if (isMostlyLight) brightness else 1f - brightness
            val alpha = Color.alpha(pixels[i]) * (0.25f + 0.75f * prominence)
            pixels[i] = Color.argb(alpha.toInt(), 0, 0, 0)
        }
        setPixels(pixels, 0, width, 0, 0, width, height)
    }

    private fun loadArtwork(icon: AndroidIcon): Artwork {
        val density = context.resources.displayMetrics.density
        val size = (ARTWORK_SIZE_DP * density).toInt()
        val source =
            icon.loadDrawable(context)?.takeIf { it.intrinsicWidth > 0 && it.intrinsicHeight > 0 }
                ?: return Artwork(icon, bitmap = null)
        // Center-crop while decoding, so that the UI never scales a full-size cover.
        val pictureHeight = source.intrinsicHeight * (1f - 2f * source.letterboxFraction())
        fun crop(width: Int, height: Int): Bitmap {
            val scale = maxOf(width / source.intrinsicWidth.toFloat(), height / pictureHeight)
            val fullWidth = (source.intrinsicWidth * scale).toInt().coerceAtLeast(width)
            val fullHeight = (source.intrinsicHeight * scale).toInt().coerceAtLeast(height)
            return Bitmap.createBitmap(
                source.toBitmap(fullWidth, fullHeight, Bitmap.Config.ARGB_8888),
                (fullWidth - width) / 2,
                (fullHeight - height) / 2,
                width,
                height,
            )
        }
        val cover = crop(size, size)
        // The same colors as in the shade's media controls.
        val scheme =
            ColorScheme(
                WallpaperColors.fromBitmap(cover),
                /* darkTheme= */ false,
                ThemeStyle.CONTENT,
            )
        val backdrop =
            NowBarBackdrop(
                crop((BACKDROP_WIDTH_DP * density).toInt(), (BACKDROP_HEIGHT_DP * density).toInt())
                    .asImageBitmap(),
                scrim = backgroundFromScheme(scheme),
                primary = primaryFromScheme(scheme),
                onPrimary = onPrimaryFromScheme(scheme),
            )
        return Artwork(icon, cover, cover.asImageBitmap(), backdrop)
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
        /** Larger than shown, as trimming it leaves less. */
        const val APP_ICON_SIZE_DP = 48
        const val ARTWORK_SIZE_DP = 38
        /** Roughly the shape of the open panel; it sits under a scrim, so detail is wasted. */
        const val BACKDROP_WIDTH_DP = 320
        const val BACKDROP_HEIGHT_DP = 180
    }
}
