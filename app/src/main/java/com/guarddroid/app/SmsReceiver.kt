package com.guarddroid.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent

/**
 * Manifest-registered SMS receiver. Uses goAsync() and delegates to
 * [SmsCommandDispatcher] for deduplication and background-safe execution.
 */
class SmsReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        SmsCommandDispatcher.handleSmsIntent(context, intent, goAsync())
    }
}
