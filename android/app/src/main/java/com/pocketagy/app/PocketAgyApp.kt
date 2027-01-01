package com.pocketagy.app

import android.app.Application
import dagger.hilt.android.HiltAndroidApp

/**
 * Intentionally minimal [Application] entry point.
 *
 * Background Doze alarm wakeups (`AkagiMicroTaskService`) run inside this process without
 * instantiating `PocketAgyRepository`, `PocketAgyDatabase`, `BridgeWebSocket`, or UI caches.
 * The live foreground WS listener (`AkagiTimerEngine`) starts lazily in `MainActivity` and
 * `AgentMonitorService`.
 */
@HiltAndroidApp
class PocketAgyApp : Application()
