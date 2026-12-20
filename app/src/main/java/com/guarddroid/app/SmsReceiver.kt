package com.guarddroid.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.provider.Telephony
import android.util.Log

/**
 * Listens for every incoming SMS, verifies secret code + sender authorization,
 * and delegates execution to [LocateService].
 */
class SmsReceiver : BroadcastReceiver() {

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) return

        val prefs = Prefs(context)
        val code = prefs.secretCode.trim()
        if (code.length < CommandRouter.MIN_CODE_LEN) return

        val bySender = HashMap<String, StringBuilder>()
        for (sms in Telephony.Sms.Intents.getMessagesFromIntent(intent)) {
            val from = sms.originatingAddress ?: continue
            bySender.getOrPut(from) { StringBuilder() }.append(sms.messageBody)
        }

        for ((sender, body) in bySender) {
            val text = body.toString()
            val command = CommandRouter.parse(text, code)
            if (command != Command.NONE) {
                if (!Authorizer.isAuthorized(prefs, sender, text)) {
                    Log.w(TAG, "Unauthorized sender for $command; ignoring")
                    EventLog.append(context, "DENIED", "Blocked unauthorized $command attempt")
                    return
                }
                Log.i(TAG, "Command $command received")
                LocateService.start(
                    context,
                    replyTo = sender,
                    command = command,
                    triggerBody = text,
                )
                return
            }
        }
    }

    companion object {
        private const val TAG = "SmsReceiver"
    }
}
