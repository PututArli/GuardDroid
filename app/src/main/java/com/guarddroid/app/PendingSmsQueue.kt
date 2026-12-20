package com.guarddroid.app

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Persistent queue for SMS alerts that failed while the phone was offline,
 * in Airplane Mode, or without cellular reception. Automatically drained
 * when the phone reboots or leaves Airplane Mode.
 */
object PendingSmsQueue {

    private const val PREF_NAME = "guarddroid_pending_sms"
    private const val KEY_QUEUE = "queue_json"
    private const val MAX_ITEMS = 5
    private const val MAX_AGE_MS = 48 * 60 * 60 * 1000L

    data class PendingItem(
        val replyTo: String,
        val command: String,
        val prefix: String,
        val createdAt: Long,
    )

    @Synchronized
    fun enqueue(
        context: Context,
        replyTo: String,
        command: Command,
        prefix: String = "",
        scheduleWorker: Boolean = true,
    ) {
        if (replyTo.isBlank()) return
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val now = System.currentTimeMillis()
        val existing = loadInternal(sp, now)
            .filterNot { it.replyTo == replyTo && it.command == command.name }
            .takeLast(MAX_ITEMS - 1)

        val updated = existing + PendingItem(
            replyTo = replyTo,
            command = command.name,
            prefix = prefix,
            createdAt = now,
        )
        saveInternal(sp, updated)
        if (scheduleWorker) {
            PendingSmsWorker.schedule(context)
        }
    }

    @Synchronized
    fun popAll(context: Context): List<PendingItem> {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        val items = loadInternal(sp, System.currentTimeMillis())
        sp.edit().remove(KEY_QUEUE).apply()
        return items
    }

    @Synchronized
    fun count(context: Context): Int {
        val sp = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
        return loadInternal(sp, System.currentTimeMillis()).size
    }

    private fun loadInternal(
        sp: android.content.SharedPreferences,
        now: Long,
    ): List<PendingItem> {
        val arr = runCatching { JSONArray(sp.getString(KEY_QUEUE, "[]")) }
            .getOrElse { return emptyList() }
        val out = ArrayList<PendingItem>(arr.length())
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val ts = o.optLong("ts", 0L)
            if (now - ts > MAX_AGE_MS) continue
            val to = o.optString("to", "")
            if (to.isBlank()) continue
            out.add(
                PendingItem(
                    replyTo = to,
                    command = o.optString("cmd", Command.LOCATE.name),
                    prefix = o.optString("prefix", ""),
                    createdAt = ts,
                )
            )
        }
        return out
    }

    private fun saveInternal(sp: android.content.SharedPreferences, items: List<PendingItem>) {
        val arr = JSONArray()
        for (item in items) {
            arr.put(
                JSONObject()
                    .put("to", item.replyTo)
                    .put("cmd", item.command)
                    .put("prefix", item.prefix)
                    .put("ts", item.createdAt)
            )
        }
        sp.edit().putString(KEY_QUEUE, arr.toString()).apply()
    }
}
