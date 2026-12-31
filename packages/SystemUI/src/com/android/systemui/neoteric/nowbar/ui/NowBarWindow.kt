/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.annotation.SuppressLint
import android.content.Context
import android.content.res.Configuration
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.Region
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.WindowManager.LayoutParams as WindowParams
import android.widget.FrameLayout
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.ComposeView
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.android.compose.theme.PlatformTheme
import com.android.internal.policy.SystemBarUtils
import com.android.systemui.CoreStartable
import com.android.systemui.compose.ComposeInitializer
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Background
import com.android.systemui.neoteric.nowbar.data.NowBarFootprint
import com.android.systemui.neoteric.nowbar.data.NowBarRepository
import com.android.systemui.neoteric.nowbar.domain.NowBarContent
import com.android.systemui.neoteric.nowbar.domain.NowBarInteractor
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.window.domain.interactor.WindowRootViewBlurInteractor
import javax.inject.Inject
import kotlin.math.roundToInt
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** Keeps NowBar's window around for exactly as long as there is something in it. */
@SysUISingleton
class NowBarStartable
@Inject
constructor(
    @Application private val context: Context,
    @Application private val scope: CoroutineScope,
    @Background override val bgDispatcher: CoroutineDispatcher,
    private val windowManager: WindowManager,
    private val interactor: NowBarInteractor,
    private val repository: NowBarRepository,
    private val blurInteractor: WindowRootViewBlurInteractor,
) : CoreStartable, NowBarHost {

    override val outsideTouches = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val content: StateFlow<NowBarContent> by lazy {
        interactor.content.stateIn(scope, SharingStarted.Eagerly, NowBarContent())
    }
    private var window: NowBarWindowView? = null

    override fun start() {
        scope.launch { interactor.run() }
        scope.launch { content.collect { if (!it.isEmpty) attach() } }
    }

    private fun attach() {
        if (window != null) return
        val view = NowBarWindowView(context, windowManager, outsideTouches)
        view.setContent { metrics ->
            val content by content.collectAsStateWithLifecycle()
            val isBlurSupported by
                blurInteractor.isBlurCurrentlySupported.collectAsStateWithLifecycle()
            NowBar(content, metrics, isBlurSupported, host = this)
        }
        window = view
        windowManager.addView(view, view.params)
    }

    override fun onGone() {
        if (!content.value.isEmpty) return
        repository.footprint.value = null
        window?.let(windowManager::removeViewImmediate)
        window = null
        interactor.holdGlance(false)
    }

    override fun setTallWindow(isTall: Boolean) {
        window?.setTall(isTall)
    }

    override fun setTouchBounds(bounds: Rect) {
        window?.viewRootImpl?.setTouchableRegion(Region(bounds))
    }

    override fun onRestingBoundsChanged(left: Int, right: Int) {
        repository.footprint.value = NowBarFootprint(left, right)
    }

    override fun tuck(activity: NowBarActivity) = interactor.tuck(activity)

    override fun holdGlance(held: Boolean) = interactor.holdGlance(held)
}

/**
 * Sits above the status bar but below the shade, which covers NowBar like it does the status bar.
 *
 * The window is only as tall as the status bar while NowBar rests, to keep the layer that has to be
 * composited all day small.
 */
@SuppressLint("ViewConstructor")
class NowBarWindowView(
    context: Context,
    private val windowManager: WindowManager,
    private val outsideTouches: MutableSharedFlow<Unit>,
) : FrameLayout(context) {

    private var metrics by mutableStateOf<NowBarMetrics?>(null)
    private var isTall = false

    val params =
        WindowParams(
                WindowParams.MATCH_PARENT,
                restingHeight(),
                WindowParams.TYPE_STATUS_BAR_ADDITIONAL,
                WindowParams.FLAG_NOT_FOCUSABLE or
                    WindowParams.FLAG_NOT_TOUCH_MODAL or
                    WindowParams.FLAG_WATCH_OUTSIDE_TOUCH or
                    WindowParams.FLAG_LAYOUT_IN_SCREEN or
                    WindowParams.FLAG_HARDWARE_ACCELERATED,
                PixelFormat.TRANSLUCENT,
            )
            .apply {
                title = "NowBar"
                gravity = Gravity.TOP
                fitInsetsTypes = 0
                layoutInDisplayCutoutMode = WindowParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_ALWAYS
                privateFlags =
                    privateFlags or
                        WindowParams.PRIVATE_FLAG_TRUSTED_OVERLAY or
                        WindowParams.SYSTEM_FLAG_SHOW_FOR_ALL_USERS or
                        WindowParams.PRIVATE_FLAG_NO_MOVE_ANIMATION
            }

    fun setContent(content: @Composable (NowBarMetrics) -> Unit) {
        addView(
            ComposeView(context).apply {
                setContent { PlatformTheme { metrics?.let { content(it) } } }
            },
            LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT),
        )
    }

    fun setTall(tall: Boolean) {
        if (isTall == tall) return
        isTall = tall
        updateHeight()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ComposeInitializer.onAttachedToWindow(this)
        metrics = measureDisplay(rootWindowInsets)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        ComposeInitializer.onDetachedFromWindow(this)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        metrics = measureDisplay(insets)
        return insets
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        metrics = measureDisplay(rootWindowInsets)
        updateHeight()
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            outsideTouches.tryEmit(Unit)
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    private fun updateHeight() {
        val height = if (isTall) dp(TALL_WINDOW_DP).toInt() else restingHeight()
        if (params.height != height) {
            params.height = height
            if (isAttachedToWindow) windowManager.updateViewLayout(this, params)
        }
    }

    private fun restingHeight(): Int =
        SystemBarUtils.getStatusBarHeight(context) + dp(LiquidGlass.SHADOW_DP).toInt()

    private fun measureDisplay(insets: WindowInsets?): NowBarMetrics {
        val width = windowManager.currentWindowMetrics.bounds.width()
        val statusBarHeight = SystemBarUtils.getStatusBarHeight(context)
        val cutout =
            insets?.displayCutout?.boundingRectTop?.takeIf {
                // A camera in the corner is the status bar's business, not ours.
                !it.isEmpty && it.exactCenterX() in width * 0.25f..width * 0.75f
            }
        val rowHeight = (statusBarHeight - dp(4f)).coerceIn(dp(22f), dp(32f))
        val clearance = cutout?.let { it.width() + dp(8f).toInt() } ?: 0
        val maxCompactWidth =
            (width * 0.44f)
                .coerceAtMost(dp(220f))
                // A wide notch still needs room for content on both sides.
                .coerceAtLeast(clearance + dp(96f))
                .roundToInt()
        return NowBarMetrics(
            windowWidth = width,
            centerX = cutout?.exactCenterX() ?: (width / 2f),
            top = ((statusBarHeight - rowHeight) / 2f).coerceAtLeast(0f),
            rowHeight = rowHeight,
            cutoutWidth = clearance,
            maxCompactWidth = maxCompactWidth,
            expandedWidth = (width - dp(20f)).coerceAtMost(dp(400f)).roundToInt(),
            expandedRadius = dp(32f),
            beadGap = dp(5f),
            density = resources.displayMetrics.density,
            isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL,
        )
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private companion object {
        /** Fits the tallest expanded layout at the largest font size, including overshoot. */
        const val TALL_WINDOW_DP = 380f
    }
}
