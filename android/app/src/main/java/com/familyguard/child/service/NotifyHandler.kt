package com.familyguard.child.service

import android.app.NotificationManager
import android.content.Context
import com.familyguard.child.data.Command
import com.familyguard.child.data.Journal
import com.familyguard.child.util.Notices

object NotifyHandler {
    fun show(c: Context, cmd: Command) {

        check(Notices.allowed(c)) { "Notifications disabled" }
        val n = Notices.build(c, cmd.payload.get("message").asString, false)
        val nm = c.getSystemService(NotificationManager::class.java)!!
        check(
            (nm.getNotificationChannel("parent_messages")?.importance
                ?: NotificationManager.IMPORTANCE_NONE) != NotificationManager.IMPORTANCE_NONE
        )
        nm.notify("parent", cmd.id, n)
        Journal.notification(c, cmd.id, cmd.payload.get("message").asString)
    }
}
