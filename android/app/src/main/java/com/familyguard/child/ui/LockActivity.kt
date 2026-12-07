package com.familyguard.child.ui

import android.content.Intent
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.telecom.TelecomManager
import android.view.WindowManager
import androidx.lifecycle.lifecycleScope
import com.familyguard.child.data.*
import com.familyguard.child.service.*
import kotlinx.coroutines.*

class LockActivity : Screen() {
    companion object {
        var current: LockActivity? = null
            private set
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        current = this
        if (
            !Store.direct(this).getBoolean("lock", false) ||
                Store.expired(this) ||
                !Management.owner(this)
        ) {
            Management.exitKiosk(this)
            return
        }
        if (Build.VERSION.SDK_INT >= 27) setShowWhenLocked(true)
        else
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        layout("Locked by parent")
        label("Parent account · " + Store.sec(this).getString("parent", "Paired parent"))
        val status = label(connection())
        lifecycleScope.launch {
            while (isActive) {
                status.text = connection()
                delay(2000)
            }
        }
        button("Emergency call") {
            val dial =
                if (Build.VERSION.SDK_INT >= 29)
                    getSystemService(TelecomManager::class.java)!!
                        .createLaunchEmergencyDialerIntent(null)
                else Intent(Intent.ACTION_DIAL, Uri.parse("tel:"))
            endLocally("local_release")
            startActivity(dial)
        }
        button("Request unlock") {
            RetrofitClient.api(this).requestUnlock()
            Store.contact(this)
            msg("Request sent to the parent dashboard")
        }
        val code = field("Offline recovery code")
        button("Recover offline") {
            val input = code.text.toString()
            require(
                withContext(Dispatchers.Default) { Verifier.checkCode(this@LockActivity, input) }
            ) {
                "Incorrect recovery code"
            }
            endLocally("offline_code")
            startActivity(Intent(this, MainActivity::class.java).putExtra("recovery", true))
        }
        button("End session on this phone") { endLocally("local_release") }
    }

    override fun onResume() {
        super.onResume()
        if (!isFinishing && Store.expired(this)) {
            endLocally("deadline")
            return
        }
        if (
            !isFinishing && Store.direct(this).getBoolean("lock", false) && !Management.locked(this)
        ) {
            if (Management.owner(this) && Management.dpm(this).isLockTaskPermitted(packageName)) {
                runCatching { startLockTask() }.onFailure { Management.exitKiosk(this) }
            } else Management.exitKiosk(this)
        }
    }

    fun leave() {
        if (Management.locked(this)) runCatching { stopLockTask() }
        finishAndRemoveTask()
    }

    override fun onDestroy() {
        if (current === this) current = null
        super.onDestroy()
    }
}
