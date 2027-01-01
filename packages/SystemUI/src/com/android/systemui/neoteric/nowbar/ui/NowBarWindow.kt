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
import com.android.systemui.haptics.slider.compose.ui.SliderHapticsViewModel
import com.android.systemui.neoteric.nowbar.data.NowBarFootprint
import com.android.systemui.neoteric.nowbar.data.NowBarLayout
import com.android.systemui.neoteric.nowbar.data.NowBarRepository
import com.android.systemui.neoteric.nowbar.domain.NowBarContent
import com.android.systemui.neoteric.nowbar.domain.NowBarInteractor
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.statusbar.policy.KeyguardStateController
import com.android.systemui.window.domain.interactor.WindowRootViewBlurInteractor
import javax.inject.Inject
import kotlin.math.abs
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
    private val sliderHapticsFactory: SliderHapticsViewModel.Factory,
    private val keyguardStateController: KeyguardStateController,
    private val blurInteractor: WindowRootViewBlurInteractor,
) : CoreStartable, NowBarHost {

    override val outsideTouches = MutableSharedFlow<Unit>(extraBufferCapacity = 1)

    private val content: StateFlow<NowBarContent> by lazy {
        interactor.content.stateIn(scope, SharingStarted.Eagerly, NowBarContent())
    }
    private var window: NowBarWindowView? = null
    private var barLayout = NowBarLayout()

    override fun start() {
        keyguardStateController.addCallback(
            object : KeyguardStateController.Callback {
                override fun onKeyguardShowingChanged() {
                    // This window contains unredacted activity content; don't animate it over keyguard.
                    if (keyguardStateController.isShowing) detach()
                }
            }
        )
        scope.launch { interactor.run() }
        scope.launch {
            repository.layout.collect {
                barLayout = it
                window?.setBarLayout(it)
            }
        }
        scope.launch { content.collect { if (!it.isEmpty) attach() } }
    }

    private fun attach() {
        if (window != null || keyguardStateController.isShowing) return
        val view = NowBarWindowView(context, windowManager, outsideTouches, barLayout)
        view.setContent { metrics ->
            val content by content.collectAsStateWithLifecycle()
            val isBlurSupported by
                blurInteractor.isBlurCurrentlySupported.collectAsStateWithLifecycle()
            NowBar(
                content,
                metrics,
                isBlurSupported,
                host = this,
                sliderHapticsFactory = sliderHapticsFactory,
            )
        }
        window = view
        windowManager.addView(view, view.params)
    }

    override fun onGone() {
        if (content.value.isEmpty) detach()
    }

    private fun detach() {
        val view = window ?: return
        window = null
        repository.footprint.value = null
        windowManager.removeViewImmediate(view)
        interactor.holdGlance(false)
    }

    override fun setTallWindow(isTall: Boolean) {
        window?.setTall(isTall)
    }

    override fun setTouchBounds(bounds: Rect) {
        window?.viewRootImpl?.setTouchableRegion(Region(bounds))
    }

    override fun onRestingBoundsChanged(footprint: NowBarFootprint?) {
        repository.footprint.value = footprint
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
    private var barLayout: NowBarLayout,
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

    fun setBarLayout(layout: NowBarLayout) {
        if (barLayout == layout) return
        barLayout = layout
        updateMetrics(rootWindowInsets)
    }

    fun setTall(tall: Boolean) {
        if (isTall == tall) return
        isTall = tall
        updateHeight()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        ComposeInitializer.onAttachedToWindow(this)
        updateMetrics(rootWindowInsets)
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        ComposeInitializer.onDetachedFromWindow(this)
    }

    override fun onApplyWindowInsets(insets: WindowInsets): WindowInsets {
        updateMetrics(insets)
        return insets
    }

    override fun onConfigurationChanged(newConfig: Configuration) {
        super.onConfigurationChanged(newConfig)
        updateMetrics(rootWindowInsets)
    }

    override fun dispatchTouchEvent(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_OUTSIDE) {
            outsideTouches.tryEmit(Unit)
            return true
        }
        return super.dispatchTouchEvent(event)
    }

    private fun updateMetrics(insets: WindowInsets?) {
        metrics = measureDisplay(insets)
        updateHeight()
    }

    private fun updateHeight() {
        val current = metrics
        val requiredHeight =
            when {
                current == null -> restingHeight()
                isTall -> (current.top + dp(TALL_WINDOW_DP)).roundToInt()
                else ->
                    maxOf(
                        restingHeight(),
                        (current.top + current.rowHeight).roundToInt() + capsuleOutset(),
                    )
            }
        val height = requiredHeight.coerceAtMost(windowManager.currentWindowMetrics.bounds.height())
        if (params.height != height) {
            params.height = height
            if (isAttachedToWindow) windowManager.updateViewLayout(this, params)
        }
    }

    private fun restingHeight(): Int =
        SystemBarUtils.getStatusBarHeight(context) + capsuleOutset()

    private fun capsuleOutset(): Int = dp(6f).roundToInt()

    private fun measureDisplay(insets: WindowInsets?): NowBarMetrics {
        val bounds = windowManager.currentWindowMetrics.bounds
        val width = bounds.width()
        val statusBarHeight = SystemBarUtils.getStatusBarHeight(context)
        val cutout =
            insets?.displayCutout?.boundingRectTop?.takeIf {
                // A camera in the corner is the status bar's business, not ours.
                !it.isEmpty && it.exactCenterX() in width * 0.25f..width * 0.75f
            }
        val rowHeight = (statusBarHeight - dp(4f)).coerceIn(dp(22f), dp(34f))
        val defaultTop = ((statusBarHeight - rowHeight) / 2f).coerceAtLeast(0f)
        val maxTop = (bounds.height() - dp(TALL_WINDOW_DP)).coerceAtLeast(defaultTop)
        val top = (defaultTop + dp(barLayout.verticalOffsetDp.toFloat())).coerceIn(0f, maxTop)
        val activeCutout = cutout?.takeIf { top < it.bottom && top + rowHeight > it.top }
        val anchor = cutout?.exactCenterX() ?: (width / 2f)
        val margin = dp(10f).coerceAtMost(width / 4f)
        val beadGap = dp(5f)
        val beadSpace = (rowHeight + beadGap).coerceAtMost((width - 2f * margin) / 4f)
        val minContentWidth = dp(96f)
        val cutoutClearance = activeCutout?.let { it.width() + dp(8f) } ?: 0f
        val centerInset = (margin + beadSpace + minContentWidth / 2f).coerceAtMost(width / 2f)
        val safeAnchor = anchor.coerceIn(centerInset, width - centerInset)
        val maxCutoutOffset =
            ((2f * (minOf(safeAnchor, width - safeAnchor) - margin - beadSpace) -
                    cutoutClearance -
                    minContentWidth) / 4f)
                .coerceAtLeast(0f)
        val requestedOffset = dp(barLayout.horizontalOffsetDp.toFloat())
        val offset =
            if (activeCutout == null) requestedOffset
            else requestedOffset.coerceIn(-maxCutoutOffset, maxCutoutOffset)
        val centerX = (safeAnchor + offset).coerceIn(centerInset, width - centerInset)
        val clearance =
            activeCutout?.let { cutoutClearance + 2f * abs(centerX - it.exactCenterX()) } ?: 0f
        val availableWidth = 2f * (minOf(centerX, width - centerX) - margin)
        fun compactWidth(fraction: Float, limit: Float) =
            (width * fraction)
                .coerceAtMost(dp(limit))
                .coerceAtLeast(clearance + minContentWidth)
                .coerceAtMost(availableWidth - 2f * beadSpace)
                .roundToInt()
                .coerceAtLeast(1)
        return NowBarMetrics(
            windowWidth = width,
            horizontalMargin = margin,
            centerX = centerX,
            top = top,
            statusBarHeight = statusBarHeight,
            rowHeight = rowHeight,
            secondLineHeight = dp(8f) + dp(18f) * resources.configuration.fontScale,
            cutoutWidth = clearance.roundToInt(),
            maxCompactWidth = compactWidth(0.44f, 220f),
            maxTitledWidth = compactWidth(0.62f, 300f),
            expandedWidth =
                minOf(dp(barLayout.widthDp.toFloat()), availableWidth)
                    .roundToInt()
                    .coerceAtLeast(1),
            expandedRadius = dp(32f),
            cameraInset = activeCutout?.let { it.bottom - top } ?: 0f,
            beadGap = beadGap,
            density = resources.displayMetrics.density,
            isRtl = layoutDirection == View.LAYOUT_DIRECTION_RTL,
        )
    }

    private fun dp(value: Float): Float = value * resources.displayMetrics.density

    private companion object {
        /** Fits the tallest panel at the largest font size, and its overshoot. */
        const val TALL_WINDOW_DP = 440f
    }
}
