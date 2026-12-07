package com.familyguard.child.data

import android.content.Context
import com.familyguard.child.service.Jobs
import java.time.Instant
import java.util.UUID

data class ActivityReport(
    val event_id: String,
    val kind: String,
    val occurred_at: String,
    val number: String?,
)

data class LocalEntry(val id: String, val text: String, val time: String)

object Journal {
    @Synchronized
    fun history(c: Context): List<LocalEntry> =
        Store.gson
            .fromJson(Store.sec(c).getString("history", "[]"), Array<LocalEntry>::class.java)
            .toList()

    @Synchronized
    fun pending(c: Context): List<ActivityReport> =
        Store.gson
            .fromJson(Store.sec(c).getString("outbox", "[]"), Array<ActivityReport>::class.java)
            .toList()

    @Synchronized
    fun notification(c: Context, id: Int, message: String) {
        val entries = history(c)
        val key = "notification:$id"
        if (entries.any { it.id == key }) return
        val row = LocalEntry(key, "Parent message: $message", Instant.now().toString())
        check(
            Store.sec(c)
                .edit()
                .putString("history", Store.gson.toJson((entries + row).takeLast(200)))
                .commit()
        )
    }

    @Synchronized
    fun report(c: Context, kind: String, number: String? = null) {
        val p = Store.sec(c)
        if (!p.contains("token") || !p.getBoolean("enabled", false)) return
        if (kind == "blocked_call" && !p.getBoolean("callReportConsent", false)) return
        val row =
            ActivityReport(UUID.randomUUID().toString(), kind, Instant.now().toString(), number)
        val message =
            if (number == null) "Device admin removal requested" else "Blocked call: $number"
        val queue = pending(c) + row
        val edit = p.edit()
        if (queue.size > 500) edit.putInt("overflow", p.getInt("overflow", 0) + 1)
        check(
            edit
                .putString("outbox", Store.gson.toJson(queue.takeLast(500)))
                .putString(
                    "history",
                    Store.gson.toJson(
                        (history(c) + LocalEntry(row.event_id, message, row.occurred_at)).takeLast(
                            200
                        )
                    ),
                )
                .commit()
        )
        Jobs.report(c)
    }

    @Synchronized
    fun delivered(c: Context, id: String) {
        val rest = pending(c).filterNot { it.event_id == id }
        check(Store.sec(c).edit().putString("outbox", Store.gson.toJson(rest)).commit())
    }

    @Synchronized
    fun setCallConsent(c: Context, yes: Boolean) {
        val edit = Store.sec(c).edit().putBoolean("callReportConsent", yes)
        if (!yes)
            edit.putString(
                "outbox",
                Store.gson.toJson(pending(c).filterNot { it.kind == "blocked_call" }),
            )
        check(edit.commit())
    }
}
