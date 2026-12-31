/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.ui

import android.view.View
import com.android.systemui.neoteric.nowbar.data.NowBarFootprint
import com.android.systemui.res.R
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.suspendCancellableCoroutine

/**
 * Makes both halves of the status bar end where NowBar begins.
 *
 * Icons then collapse into their usual overflow dot instead of ending up behind the capsule.
 */
class NowBarStatusBarSpacer(statusBar: View) {
    private val sides =
        listOf<View>(
            statusBar.requireViewById(R.id.status_bar_start_side_container),
            statusBar.requireViewById(R.id.status_bar_end_side_container),
        )

    suspend fun keepClear(footprint: Flow<NowBarFootprint?>) {
        footprint.collectLatest { current ->
            val onLayout =
                View.OnLayoutChangeListener { side, _, _, _, _, _, _, _, _ ->
                    // Changing the padding isn't allowed in the middle of a layout pass.
                    side.post { side.yieldTo(current) }
                }
            sides.forEach { it.yieldTo(current) }
            if (current == null) return@collectLatest
            sides.forEach { it.addOnLayoutChangeListener(onLayout) }
            try {
                suspendCancellableCoroutine<Unit> {}
            } finally {
                sides.forEach { it.removeOnLayoutChangeListener(onLayout) }
            }
        }
    }

    private fun View.yieldTo(footprint: NowBarFootprint?) {
        if (footprint == null) {
            setPadding(0, 0, 0, 0)
            return
        }
        val location = IntArray(2).also(::getLocationInWindow)
        val left = location[0]
        val right = left + width
        val isLeftOfNowBar = left + right < footprint.left + footprint.right
        val padding =
            (if (isLeftOfNowBar) right - footprint.left else footprint.right - left).coerceIn(
                0,
                width,
            )
        if (isLeftOfNowBar) setPadding(0, 0, padding, 0) else setPadding(padding, 0, 0, 0)
    }
}
