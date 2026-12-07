package com.familyguard.child.service

import android.app.ActivityManager
import android.app.admin.DevicePolicyManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.UserManager
import com.familyguard.child.AdminReceiver
import com.familyguard.child.data.*
import com.familyguard.child.ui.LockActivity
import java.util.UUID
import kotlinx.coroutines.delay
import kotlinx.coroutines.withTimeoutOrNull

object Management {
    fun admin(c: Context) = ComponentName(c, AdminReceiver::class.java)

    fun dpm(c: Context) = c.getSystemService(DevicePolicyManager::class.java)!!

    fun owner(c: Context) = dpm(c).isDeviceOwnerApp(c.packageName)

    fun locked(c: Context) =
        c.getSystemService(ActivityManager::class.java)!!.lockTaskModeState ==
            ActivityManager.LOCK_TASK_MODE_LOCKED

    fun state(c: Context): State {
        val d = dpm(c)
        val a = admin(c)
        val own = owner(c)
        val r = if (own) d.getUserRestrictions(a) else android.os.Bundle()
        return State(
            locked(c),
            FamilyGuardVpnService.active,
            Store.sec(c).getString("mode", "off")!!,
            own && d.isUninstallBlocked(a, c.packageName),
            own,
            r.getBoolean(UserManager.DISALLOW_SAFE_BOOT),
            r.getBoolean(UserManager.DISALLOW_FACTORY_RESET),
            r.getBoolean(UserManager.DISALLOW_ADD_USER),
        )
    }

    fun exitKiosk(c: Context) {
        val direct = Store.direct(c)
        check(direct.edit().putBoolean("lock", false).commit())
        LockActivity.current?.leave()
        if (owner(c)) {
            val d = dpm(c)
            val a = admin(c)
            d.setLockTaskPackages(a, emptyArray())
            d.clearUserRestriction(a, UserManager.DISALLOW_ADD_USER)
        }
    }

    fun releaseControls(c: Context) {
        exitKiosk(c)
        Store.sec(c).edit().putBoolean("vpnRequested", false).commit()
        c.stopService(Intent(c, FamilyVpn::class.java))
        if (owner(c)) dpm(c).setUninstallBlocked(admin(c), c.packageName, false)
        Store.sec(c).edit().putString("mode", "off").commit()
    }

    @Suppress("DEPRECATION")
    fun releaseOwner(c: Context) {
        val wasOwner = owner(c)
        releaseControls(c)
        val d = dpm(c)
        if (owner(c)) d.clearDeviceOwnerApp(c.packageName)
        if (!owner(c) && d.isAdminActive(admin(c))) d.removeActiveAdmin(admin(c))
        check(!owner(c)) { "Android still reports device ownership" }
        if (wasOwner) check(Store.sec(c).edit().putBoolean("releaseVerified", true).commit())
    }

    fun queueRecovery(c: Context, reason: String) {
        val p = Store.direct(c)
        if (!p.contains("event"))
            check(
                p.edit()
                    .putString("event", UUID.randomUUID().toString())
                    .putString("reason", reason)
                    .commit()
            )
    }

    fun recover(c: Context, reason: String) {
        queueRecovery(c, reason)
        releaseControls(c)
        Store.sec(c).edit().remove("ack").remove("ackId").commit()
    }

    suspend fun lock(c: Context) {
        require(owner(c)) { "Device Owner required" }
        require(Store.sec(c).getBoolean("releaseVerified", false)) {
            "Verify owner release once, then reprovision before kiosk testing"
        }
        require(Store.sec(c).getInt("version", 0) > 0) { "Offline code required" }
        val d = dpm(c)
        val a = admin(c)
        if (locked(c) && Store.direct(c).getBoolean("lock", false)) return
        try {
            check(Store.direct(c).edit().putBoolean("lock", true).commit())
            d.setLockTaskPackages(a, arrayOf(c.packageName))
            if (Build.VERSION.SDK_INT >= 28)
                d.setLockTaskFeatures(a, DevicePolicyManager.LOCK_TASK_FEATURE_KEYGUARD)
            c.startActivity(
                Intent(c, LockActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
            check(
                withTimeoutOrNull(6000) {
                    while (!locked(c)) delay(100)
                    true
                } == true
            ) {
                "Android did not enter managed Lock Task"
            }
            require(Store.direct(c).getBoolean("lock", false)) { "Session ended locally" }
            d.lockNow()
        } catch (e: Exception) {
            exitKiosk(c)
            throw e
        }
    }
}
