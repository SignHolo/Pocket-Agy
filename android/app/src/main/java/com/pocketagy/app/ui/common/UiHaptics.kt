package com.pocketagy.app.ui.common

import android.os.Build
import android.view.HapticFeedbackConstants
import android.view.View

enum class HapticCue {
    SEND,
    COPY,
    TICK,
    LONG_PRESS,
    ERROR,
}

/**
 * Tactile feedback cues calibrated for Android 8-15 (API 26-35) with graceful fallbacks.
 */
fun View.performPocketHaptic(cue: HapticCue) {
    val constant = when (cue) {
        HapticCue.SEND, HapticCue.COPY -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.CONFIRM
            } else {
                HapticFeedbackConstants.KEYBOARD_TAP
            }
        }

        HapticCue.TICK -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
                HapticFeedbackConstants.TEXT_HANDLE_MOVE
            } else {
                HapticFeedbackConstants.CLOCK_TICK
            }
        }

        HapticCue.LONG_PRESS -> HapticFeedbackConstants.LONG_PRESS

        HapticCue.ERROR -> {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                HapticFeedbackConstants.REJECT
            } else {
                HapticFeedbackConstants.LONG_PRESS
            }
        }
    }
    performHapticFeedback(constant)
}
