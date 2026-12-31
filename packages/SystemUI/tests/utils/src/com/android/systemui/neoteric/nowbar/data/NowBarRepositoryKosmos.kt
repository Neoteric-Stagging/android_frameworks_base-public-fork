/*
 * Copyright (C) 2026 Neoteric OS
 * SPDX-License-Identifier: Apache-2.0
 */

package com.android.systemui.neoteric.nowbar.data

import com.android.systemui.kosmos.Kosmos
import com.android.systemui.shared.settings.data.repository.systemSettingsRepository

val Kosmos.nowBarRepository by Kosmos.Fixture { NowBarRepository(systemSettingsRepository) }
