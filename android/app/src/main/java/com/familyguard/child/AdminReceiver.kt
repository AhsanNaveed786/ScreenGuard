package com.familyguard.child

import android.app.admin.DeviceAdminReceiver
import android.content.Context
import android.content.Intent
import com.familyguard.child.data.Journal

class AdminReceiver : DeviceAdminReceiver() {
    override fun onDisableRequested(context: Context, intent: Intent): CharSequence {
        Journal.report(context, "admin_removal_requested")
        return "Removing FamilyGuard admin access stops managed controls. During supervision, this request is reported to your paired parent."
    }
}
