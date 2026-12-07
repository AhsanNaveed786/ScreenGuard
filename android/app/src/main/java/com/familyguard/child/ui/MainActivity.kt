package com.familyguard.child.ui

import android.Manifest
import android.app.AlertDialog
import android.app.role.RoleManager
import android.content.Intent
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.result.contract.ActivityResultContracts
import androidx.lifecycle.lifecycleScope
import com.familyguard.child.BuildConfig
import com.familyguard.child.data.*
import com.familyguard.child.service.*
import com.familyguard.child.util.Notices
import com.google.firebase.messaging.FirebaseMessaging
import com.google.mlkit.vision.codescanner.GmsBarcodeScanning
import kotlinx.coroutines.*
import kotlinx.coroutines.tasks.await

class MainActivity : Screen() {
    private val p by lazy { Store.sec(this) }
    private var page = "pair"
    private var step = 0
    private var statusJob: Job? = null
    private val permission =
        registerForActivityResult(ActivityResultContracts.RequestPermission()) { wizard() }
    private val system =
        registerForActivityResult(ActivityResultContracts.StartActivityForResult()) { wizard() }

    override fun onCreate(saved: Bundle?) {
        super.onCreate(saved)
        if (p.contains("token") && intent.getBooleanExtra("recovery", false)) recoveryPage()
        else if (p.contains("token")) {
            if (p.getBoolean("enabled", false)) {
                if (Notices.allowed(this)) startForegroundService(Intent(this, Monitor::class.java))
                home()
            } else wizard()
        } else pair()
    }

    private fun pair() {
        page = "pair"
        layout("Pair this phone")
        label(
            "A parent can send controls and messages. During supervision, the parent sees device status and admin removal requests. You can review activity and end supervision here."
        )
        val url = field("Backend HTTPS address").apply { setText(BuildConfig.BACKEND_ORIGIN) }
        val phone = field("Phone name").apply { setText(Build.MODEL) }
        val parentName = field("Parent name (optional)")
        val code =
            field("Six-digit pairing code").apply {
                inputType = android.text.InputType.TYPE_CLASS_NUMBER
            }
        button("Scan pairing QR") {
            val raw =
                GmsBarcodeScanning.getClient(this).startScan().await().rawValue.orEmpty().trim()
            require(raw.matches(Regex("[0-9]{6}"))) { "QR must contain just the six digits" }
            code.setText(raw)
        }
        button("Pair with parent") {
            val origin = RetrofitClient.normalize(url.text.toString())
            require(code.text.toString().matches(Regex("[0-9]{6}")) && phone.text.isNotBlank()) {
                "Enter phone name and six digits"
            }
            val claim =
                RetrofitClient.api(this, origin, "")
                    .claim(Claim(code.text.toString(), phone.text.toString().trim()))
            check(
                p.edit()
                    .putString("origin", origin)
                    .putString("token", claim.device_token)
                    .putString(
                        "parent",
                        parentName.text.toString().trim().ifBlank {
                            claim.parent_label ?: "Paired parent"
                        },
                    )
                    .commit()
            )
            claim.recovery_code?.let {
                withContext(Dispatchers.Default) {
                    Verifier.install(this@MainActivity, Verifier.digest(it), claim.recovery_version)
                }
            }
            wizard()
        }
    }

    private fun wizard() {
        page = "wizard"
        layout("Setup · ${step+1} of 4")
        when (step) {
            0 -> {
                label("Notifications show when supervision runs. Enable them before starting.")
                button("Enable notifications") {
                    if (Build.VERSION.SDK_INT >= 33)
                        permission.launch(Manifest.permission.POST_NOTIFICATIONS)
                    else
                        system.launch(
                            Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS)
                                .putExtra(Settings.EXTRA_APP_PACKAGE, packageName)
                        )
                }
            }
            1 -> {
                label(
                    "Optional VPN permission lets the parent pause internet. FamilyGuard keeps its own connection for unlock."
                )
                button("Review VPN request") {
                    val intent = VpnService.prepare(this)
                    if (intent == null) msg("VPN already approved") else system.launch(intent)
                }
            }
            2 -> {
                label(
                    "Optional call screening uses the parent’s rules. You can share the number and time of rejected calls with the paired parent. Allowed calls and contacts are never logged."
                )
                val share =
                    android.widget.CheckBox(this).apply {
                        text = "Log and share rejected numbers and times"
                        isChecked = p.getBoolean("callReportConsent", false)
                        setOnCheckedChangeListener { _, checked ->
                            Journal.setCallConsent(this@MainActivity, checked)
                        }
                    }
                panel.addView(share)
                button("Choose call screening app") {
                    require(Build.VERSION.SDK_INT >= 29) {
                        "This setup requires Android 10 or newer"
                    }
                    val roles = getSystemService(RoleManager::class.java)!!
                    require(roles.isRoleAvailable(RoleManager.ROLE_CALL_SCREENING)) {
                        "Role unavailable on this phone"
                    }
                    system.launch(roles.createRequestRoleIntent(RoleManager.ROLE_CALL_SCREENING))
                }
            }
            3 -> {
                label(
                    "Managed kiosk and uninstall protection require Device Owner on a dedicated test phone. See the included setup guide."
                )
                label(
                    if (Management.owner(this)) "Device Owner active" else "Device Owner inactive"
                )
                button("Open security settings") {
                    system.launch(Intent(Settings.ACTION_SECURITY_SETTINGS))
                }
            }
        }
        button(if (step == 3) "Start visible supervision" else "Next") {
            if (step < 3) {
                step++
                wizard()
            } else {
                require(Notices.allowed(this)) {
                    "Allow FamilyGuard notifications in Settings first"
                }
                p.edit().putBoolean("enabled", true).commit()
                startForegroundService(Intent(this, Monitor::class.java))
                lifecycleScope.launch {
                    runCatching {
                            FirebaseMessaging.getInstance()
                                .apply { isAutoInitEnabled = true }
                                .token
                                .await()
                        }
                        .getOrNull()
                        ?.let { p.edit().putString("fcm", it).apply() }
                }
                home()
            }
        }
        if (step > 0)
            button("Back") {
                step--
                wizard()
            }
    }

    private fun home() {
        page = "home"
        layout("FamilyGuard")
        label("Parent account · " + p.getString("parent", "Paired parent"))
        val status = label("")
        val active = label("")
        statusJob?.cancel()
        statusJob =
            lifecycleScope.launch {
                while (page == "home") {
                    val s = Management.state(this@MainActivity)
                    status.text =
                        connection() +
                            "\n" +
                            (if (ControlForegroundService.running) "Supervision running"
                            else "Supervision stopped") +
                            "\n" +
                            Store.direct(this@MainActivity).getString("bootStatus", "").orEmpty()
                    active.text =
                        "Device Owner: ${s.device_owner_active}\nKiosk: ${s.lock_state}\nInternet paused: ${s.internet_blocked}\nUninstall protected: ${s.uninstall_protected}\nAdding users blocked: ${s.block_add_user}\nCall mode: ${s.call_mode}\n" +
                            Store.rules(this@MainActivity).joinToString("\n") {
                                "${it.rule_type}  ${it.phone_number}"
                            }
                    delay(1500)
                }
            }
        button("Permission setup") {
            step = 0
            wizard()
        }
        button("Sync now") {
            require(ControlForegroundService.running) { "Start supervision first" }
            Sync.once(this)
            msg("Synced")
        }
        button("Activity history") {
            page = "activity"
            layout("Activity history")
            label(
                "Queued reports: " +
                    Journal.pending(this).size +
                    " · Reports displaced by queue limit: " +
                    p.getInt("overflow", 0)
            )
            val rows = Journal.history(this)
            if (rows.isEmpty()) label("No activity recorded.")
            rows.asReversed().forEach { label(it.time + "  " + it.text) }
            button("Home") { home() }
        }
        button("Battery settings") {
            val power = getSystemService(android.os.PowerManager::class.java)!!
            if (power.isIgnoringBatteryOptimizations(packageName)) msg("Exemption already active")
            else {
                val request =
                    Intent(
                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS,
                        android.net.Uri.parse("package:" + packageName),
                    )
                runCatching { startActivity(request) }
                    .onFailure {
                        startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                    }
            }
        }
        button("Recovery options") { recoveryPage() }
        button("Stop supervision on this phone") {
            p.edit().putBoolean("enabled", false).commit()
            endLocally("local_release")
            stopService(Intent(this, Monitor::class.java))
            msg("Supervision stopped. Recovery report is queued for the next sync.")
        }
        if (BuildConfig.DEBUG)
            button("Toggle two-minute outage test") {
                val dp = Store.direct(this)
                val short = !dp.getBoolean("short", false)
                dp.edit().putBoolean("short", short).commit()
                msg(if (short) "Two-minute test enabled" else "Seven-day deadline enabled")
            }
        button("Pair with a different server") {
            AlertDialog.Builder(this)
                .setMessage(
                    "Release management, forget this pairing and enter a new code? The parent can unlink the old record."
                )
                .setNegativeButton("Cancel", null)
                .setPositiveButton("Release and re-pair") { _, _ ->
                    lifecycleScope.launch {
                        runCatching {
                                p.edit().putBoolean("enabled", false).commit()
                                stopService(Intent(this@MainActivity, Monitor::class.java))
                                Sync.awaitIdle()
                                Management.releaseOwner(this@MainActivity)
                                val legacyHttp = p.getString("origin", "")!!.startsWith("http://")
                                val oldApi =
                                    if (legacyHttp) null else RetrofitClient.api(this@MainActivity)
                                Management.queueRecovery(this@MainActivity, "local_release")
                                val direct = Store.direct(this@MainActivity)
                                try {
                                    oldApi?.recovered(
                                        Recovery(
                                            direct.getString("event", "")!!,
                                            "local_release",
                                            Management.state(this@MainActivity),
                                        )
                                    )
                                } catch (e: retrofit2.HttpException) {
                                    if (e.code() != 401) throw e
                                }
                                p.edit().clear().commit()
                                direct.edit().clear().commit()
                                pair()
                            }
                            .onFailure {
                                msg("Old server could not confirm release. Reconnect and retry.")
                            }
                    }
                }
                .show()
        }
    }

    private fun recoveryPage() {
        page = "recovery"
        layout("Local recovery")
        val code = field("Offline recovery code")
        button("Verify offline") {
            val value = code.text.toString()
            require(
                withContext(Dispatchers.Default) { Verifier.checkCode(this@MainActivity, value) }
            ) {
                "Incorrect recovery code"
            }
            endLocally("offline_code")
            msg("Session released")
            home()
        }
        button("Release Device Owner locally") {
            endLocally("local_release")
            Management.releaseOwner(this)
            msg("Owner released")
            home()
        }
        button("Uninstall FamilyGuard") {
            require(!Management.owner(this)) { "Release Device Owner first" }
            uninstall()
        }
        button("Home") { home() }
    }
}
