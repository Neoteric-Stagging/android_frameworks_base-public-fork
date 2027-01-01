/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.domain

import android.content.Context
import android.media.AudioManager
import androidx.annotation.DrawableRes
import androidx.annotation.StringRes
import androidx.lifecycle.asFlow
import com.android.settingslib.bluetooth.CachedBluetoothDevice
import com.android.systemui.common.shared.model.Icon
import com.android.systemui.dagger.SysUISingleton
import com.android.systemui.dagger.qualifiers.Application
import com.android.systemui.dagger.qualifiers.Main
import com.android.systemui.flashlight.domain.interactor.FlashlightInteractor
import com.android.systemui.flashlight.flags.FlashlightStrength
import com.android.systemui.flashlight.shared.model.FlashlightModel
import com.android.systemui.neoteric.nowbar.shared.NowBarAction
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity
import com.android.systemui.neoteric.nowbar.shared.NowBarActivity.Rank
import com.android.systemui.neoteric.nowbar.shared.NowBarTorchStrength
import com.android.systemui.res.R
import com.android.systemui.statusbar.chips.ui.model.OngoingActivityChipModel.Content
import com.android.systemui.statusbar.policy.BatteryController
import com.android.systemui.statusbar.policy.BluetoothController
import com.android.systemui.statusbar.policy.FlashlightController
import com.android.systemui.util.RingerModeTracker
import com.android.systemui.utils.coroutines.flow.conflatedCallbackFlow
import dagger.Lazy
import java.text.NumberFormat
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge

/** Device state worth a glance, and hardware worth remembering to turn off. */
@SysUISingleton
class NowBarSystemSource
@Inject
constructor(
    @Application private val context: Context,
    @Main private val mainDispatcher: CoroutineDispatcher,
    private val batteryController: BatteryController,
    private val bluetoothController: BluetoothController,
    private val flashlightController: FlashlightController,
    private val flashlightInteractor: Lazy<FlashlightInteractor>,
    private val ringerModeTracker: RingerModeTracker,
) {
    val flashlight: Flow<NowBarActivity?>
        get() =
            if (FlashlightStrength.isEnabled) {
                flashlightInteractor.get().state.map { state ->
                    if (state is FlashlightModel.Available && state.enabled) {
                        flashlightActivity(state as? FlashlightModel.Available.Level)
                    } else {
                        null
                    }
                }
            } else {
                legacyFlashlight
            }

    private val legacyFlashlight: Flow<NowBarActivity?> =
        conflatedCallbackFlow {
                val listener =
                    object : FlashlightController.FlashlightListener {
                        override fun onFlashlightChanged(enabled: Boolean) {
                            trySend(enabled)
                        }

                        override fun onFlashlightError() {
                            trySend(false)
                        }

                        override fun onFlashlightAvailabilityChanged(available: Boolean) {
                            trySend(available && flashlightController.isEnabled)
                        }
                    }
                flashlightController.addCallback(listener)
                trySend(flashlightController.isEnabled)
                awaitClose { flashlightController.removeCallback(listener) }
            }
            .distinctUntilChanged()
            .map { isOn -> if (isOn) flashlightActivity() else null }

    private val charging: Flow<NowBarActivity> = callbackFlow {
        val listener =
            object : BatteryController.BatteryStateChangeCallback {
                var wasPluggedIn = batteryController.isPluggedIn

                override fun onBatteryLevelChanged(
                    level: Int,
                    pluggedIn: Boolean,
                    charging: Boolean,
                ) {
                    if (pluggedIn && !wasPluggedIn) {
                        trySend(
                            glance(
                                key = "charging",
                                icon = R.drawable.ic_now_bar_bolt,
                                title = R.string.now_bar_charging,
                                level = level,
                                accent = R.color.now_bar_charging,
                            )
                        )
                    }
                    wasPluggedIn = pluggedIn
                }
            }
        batteryController.addCallback(listener)
        awaitClose { batteryController.removeCallback(listener) }
    }

    private val ringer: Flow<NowBarActivity> =
        ringerModeTracker.ringerModeInternal
            .asFlow()
            .distinctUntilChanged()
            // The first value is the current mode, not a change.
            .drop(1)
            .map { mode ->
                when (mode) {
                    AudioManager.RINGER_MODE_SILENT ->
                        glance(
                            "ringer",
                            R.drawable.ic_volume_ringer_mute,
                            R.string.volume_ringer_status_silent,
                        )
                    AudioManager.RINGER_MODE_VIBRATE ->
                        glance(
                            "ringer",
                            R.drawable.ic_volume_ringer_vibrate,
                            R.string.volume_ringer_status_vibrate,
                        )
                    else ->
                        glance(
                            "ringer",
                            R.drawable.ic_volume_ringer,
                            R.string.volume_ringer_status_normal,
                        )
                }
            }
            .flowOn(mainDispatcher)

    private val bluetooth: Flow<NowBarActivity> = callbackFlow {
        fun connected(): Map<String, CachedBluetoothDevice> =
            bluetoothController.connectedDevices.associateBy { it.address }

        var known = connected().keys
        val callback =
            object : BluetoothController.Callback {
                override fun onBluetoothStateChange(enabled: Boolean) {}

                override fun onBluetoothDevicesChanged() {
                    val current = connected()
                    current
                        .filterKeys { it !in known }
                        .values
                        .firstOrNull()
                        ?.let { trySend(deviceGlance(it)) }
                    known = current.keys
                }
            }
        bluetoothController.addCallback(callback)
        awaitClose { bluetoothController.removeCallback(callback) }
    }

    val glances: Flow<NowBarActivity> = merge(charging, ringer, bluetooth)

    private fun flashlightActivity(level: FlashlightModel.Available.Level? = null): NowBarActivity {
        val label = context.getString(R.string.quick_settings_flashlight_label)
        return NowBarActivity(
            key = "flashlight",
            rank = Rank.Tool,
            icon = Icon.Resource(R.drawable.vd_flashlight_on, contentDescription = null),
            source = label,
            title = label,
            accent = context.getColor(R.color.now_bar_flashlight),
            torchStrength =
                level?.let {
                    val interactor = flashlightInteractor.get()
                    it.toNowBarStrength(
                        preview = { target -> if (target > 0) interactor.setTemporaryLevel(target) },
                        commit = { target ->
                            if (target == 0) {
                                interactor.setEnabled(false)
                            } else {
                                interactor.setLevel(target)
                            }
                        },
                    )
                },
            actions =
                listOf(
                    NowBarAction(context.getString(R.string.now_bar_turn_off)) {
                        if (FlashlightStrength.isEnabled) {
                            flashlightInteractor.get().setEnabled(false)
                        } else {
                            flashlightController.setFlashlight(false)
                        }
                    }
                ),
        )
    }

    private fun deviceGlance(device: CachedBluetoothDevice): NowBarActivity {
        val battery = device.batteryLevel.takeIf { it in 0..100 }
        return NowBarActivity(
            key = "bluetooth:${device.address}",
            rank = Rank.Live,
            icon = Icon.Resource(R.drawable.ic_bluetooth_connected, contentDescription = null),
            source = context.getString(R.string.quick_settings_bluetooth_label),
            title = device.name,
            metric = battery?.let { Content.Text(percent(it)) },
            level = battery?.let { it / 100f },
        )
    }

    private fun glance(
        key: String,
        @DrawableRes icon: Int,
        @StringRes title: Int,
        level: Int? = null,
        accent: Int? = null,
    ): NowBarActivity {
        val label = context.getString(title)
        return NowBarActivity(
            key = key,
            rank = Rank.Live,
            icon = Icon.Resource(icon, contentDescription = null),
            source = label,
            title = label,
            metric = level?.let { Content.Text(percent(it)) },
            level = level?.let { it / 100f },
            accent = accent?.let(context::getColor),
        )
    }

    private fun percent(value: Int): String =
        NumberFormat.getPercentInstance().format(value / 100.0)
}

internal fun FlashlightModel.Available.Level.toNowBarStrength(
    preview: (Int) -> Unit,
    commit: (Int) -> Unit,
): NowBarTorchStrength? =
    if (enabled && max > 1) {
        NowBarTorchStrength(level.coerceIn(1, max), max, preview, commit)
    } else {
        null
    }
