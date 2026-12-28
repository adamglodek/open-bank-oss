// SPDX-License-Identifier: Apache-2.0
// Copyright (c) OpenBank contributors. Licensed under the Apache License, Version 2.0.
// See LICENSE in the repository root or https://www.apache.org/licenses/LICENSE-2.0 for details.

package com.openbank.analytics.application.port.out

import com.openbank.analytics.application.appevents.AppEventRow

/** Writes app usage events to `silver_app_events` (13 months, NOT bronze). */
interface AppEventSink {
    suspend fun write(row: AppEventRow)
}
