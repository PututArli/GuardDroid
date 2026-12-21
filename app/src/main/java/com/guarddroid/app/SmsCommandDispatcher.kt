package com.guarddroid.app

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.PowerManager
import android.provider.Telephony
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * Unified, deduplicated SMS command dispatcher invoked by BOTH the manifest
 * [SmsReceiver] and [WatchdogService]'s dynamic SMS receiver.
 *
 * If Android 12-16 or an OEM battery saver blocks background Foreground Service
 * startup, automatically falls back to direct WakeLock + goAsync() execution so
 * incoming SMS commands still run and reply immediately without opening the UI.
 */
object SmsCommandDispatcher {

    private const val TAG = "SmsDispatcher"
    private const val DEDUP_WINDOW_MS = 4_000L

    private val fallbackScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    @Volatile private var lastKey: String = ""
    @Volatile private var lastKeyAt: Long = 0L

    fun handleSmsIntent(
        context: Context,
        intent: Intent,
        pendingResult: BroadcastReceiver.PendingResult? = null,
    ) {
        if (intent.action != Telephony.Sms.Intents.SMS_RECEIVED_ACTION) {
            pendingResult?.finish()
            return
        }

        val appCtx = context.applicationContext
        val prefs = Prefs(appCtx)
        val code = prefs.secretCode.trim()
        if (code.length < CommandRouter.MIN_CODE_LEN) {
            pendingResult?.finish()
            return
        }

        val bySender = HashMap<String, StringBuilder>()
        val firstTsBySender = HashMap<String, Long>()
        val messages = runCatching { Telephony.Sms.Intents.getMessagesFromIntent(intent) }
            .getOrNull()
            .orEmpty()
        for (sms in messages) {
            val from = sms.originatingAddress ?: continue
            bySender.getOrPut(from) { StringBuilder() }.append(sms.messageBody)
            firstTsBySender.putIfAbsent(from, sms.timestampMillis)
        }

        for ((sender, bodyBuf) in bySender) {
            val text = bodyBuf.toString()
            val smsTs = firstTsBySender[sender] ?: 0L
            val command = CommandRouter.parse(text, code)
            if (command == Command.NONE) continue

            if (isDuplicate(sender, smsTs, text)) {
                Log.d(TAG, "Duplicate SMS broadcast ignored for $command")
                pendingResult?.finish()
                return
            }

            if (!Authorizer.isAuthorized(prefs, sender, text)) {
                Log.w(TAG, "Unauthorized sender for $command; ignoring")
                val hint = if (prefs.pinEnabled) {
                    "Ditolak ($command): nomor tak dikenal tanpa PIN yang benar"
                } else {
                    "Ditolak ($command): nomor tidak ada di Kontak Darurat"
                }
                EventLog.append(appCtx, "DENIED", hint)
                pendingResult?.finish()
                return
            }

            Log.i(TAG, "Command $command authorized; dispatching")
            EventLog.append(appCtx, "SMS_IN", "Menerima perintah $command (memproses...)")

            // Immediately wake CPU out of Doze so service startup & execution run at full speed.
            val burstWl = acquireWakeLock(appCtx, 8_000L)
            val startedFgs = LocateService.start(
                appCtx,
                replyTo = sender,
                command = command,
                triggerBody = text,
            )

            if (startedFgs) {
                pendingResult?.finish()
            } else {
                // FGS blocked by OEM/Android background restriction: execute directly!
                Log.w(TAG, "FGS blocked in background; executing $command directly via fallback coroutine")
                fallbackScope.launch {
                    val wl = acquireWakeLock(appCtx, 60_000L)
                    try {
                        LocateService.executeDirect(appCtx, command, sender, "", text, prefs)
                    } catch (e: Exception) {
                        Log.e(TAG, "Direct fallback failed for $command", e)
                        EventLog.append(appCtx, "ERROR", "Fallback $command gagal: ${e.message}")
                    } finally {
                        runCatching { if (wl?.isHeld == true) wl.release() }
                        runCatching { if (burstWl?.isHeld == true) burstWl.release() }
                        runCatching { pendingResult?.finish() }
                    }
                }
            }
            return
        }

        pendingResult?.finish()
    }

    @Synchronized
    private fun isDuplicate(sender: String, smsTimestampMs: Long, body: String): Boolean {
        val now = System.currentTimeMillis()
        // Include SMSC PDU timestamp so manifest SmsReceiver + WatchdogService dynamic receiver
        // deduplicate the SAME SMS, while a 2nd identical SMS sent even 1s later always runs!
        val key = "${sender.filter(Char::isDigit).takeLast(9)}|$smsTimestampMs|${body.trim()}"
        if (key == lastKey && now - lastKeyAt < DEDUP_WINDOW_MS) {
            return true
        }
        lastKey = key
        lastKeyAt = now
        return false
    }

    private fun acquireWakeLock(context: Context, durationMs: Long): PowerManager.WakeLock? = runCatching {
        val pm = context.getSystemService(PowerManager::class.java)
        pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "${context.packageName}:SmsBurstWL")?.apply {
            setReferenceCounted(false)
            acquire(durationMs)
        }
    }.getOrNull()
}
