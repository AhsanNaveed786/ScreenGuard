package com.familyguard.child.service

import android.app.role.RoleManager
import android.content.Context
import android.content.Intent
import android.net.VpnService
import android.os.BatteryManager
import android.os.Build
import android.os.UserManager
import com.familyguard.child.data.*
import com.familyguard.child.util.Notices
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

object CommandExecutor {
    suspend fun execute(c: Context, cmd: Command) {
        val d = Management.dpm(c)
        val a = Management.admin(c)
        when (cmd.type) {
            "LOCK" -> Management.lock(c)
            "UNLOCK" -> {
                Management.exitKiosk(c)
                check(!Management.locked(c)) { "Android is still leaving Lock Task" }
            }
            "RELEASE_DEVICE_OWNER" -> Management.releaseOwner(c)
            "UNINSTALL_BLOCK",
            "UNINSTALL_ALLOW" -> {
                val blocked = cmd.type == "UNINSTALL_BLOCK"
                if (blocked || Management.owner(c)) {
                    require(Management.owner(c)) { "Device Owner required" }
                    d.setUninstallBlocked(a, c.packageName, blocked)
                    check(d.isUninstallBlocked(a, c.packageName) == blocked)
                }
            }
            "INTERNET_BLOCK",
            "INTERNET_UNBLOCK" -> {
                val block = cmd.type == "INTERNET_BLOCK"
                try {
                    if (block) {
                        require(VpnService.prepare(c) == null) { "Approve VPN in setup" }
                        check(Store.sec(c).edit().putBoolean("vpnRequested", true).commit())
                        c.startForegroundService(Intent(c, FamilyVpn::class.java))
                    } else {
                        check(Store.sec(c).edit().putBoolean("vpnRequested", false).commit())
                        c.stopService(Intent(c, FamilyVpn::class.java))
                    }
                    check(
                        withTimeoutOrNull(4000) {
                            while (FamilyGuardVpnService.active != block) delay(80)
                            true
                        } == true
                    ) {
                        "VPN state unconfirmed"
                    }
                } catch (e: Exception) {
                    if (block) {
                        Store.sec(c).edit().remove("vpnRequested").commit()
                        c.stopService(Intent(c, FamilyVpn::class.java))
                    }
                    throw e
                }
            }
            "NOTIFY" -> NotifyHandler.show(c, cmd)
            "CALL_MODE" -> {
                val mode = cmd.payload.get("mode").asString
                if (mode != "off")
                    require(
                        Build.VERSION.SDK_INT >= 29 &&
                            c.getSystemService(RoleManager::class.java)!!.isRoleHeld(
                                RoleManager.ROLE_CALL_SCREENING
                            )
                    ) {
                        "Call screening role required (Android 10+)"
                    }
                check(Store.sec(c).edit().putString("mode", mode).commit())
            }
            "SET_RESTRICTIONS" -> {
                require(
                    !cmd.payload.get("block_safe_boot").asBoolean &&
                        !cmd.payload.get("block_factory_reset").asBoolean &&
                        cmd.payload.get("block_debugging")?.asBoolean != true
                ) {
                    "System recovery routes stay available"
                }
                require(Management.owner(c)) { "Device Owner required" }
                if (cmd.payload.get("block_add_user").asBoolean)
                    d.addUserRestriction(a, UserManager.DISALLOW_ADD_USER)
                else d.clearUserRestriction(a, UserManager.DISALLOW_ADD_USER)
            }
            else -> error("Unsupported command")
        }
    }
}

object Sync {
    private val mutex = Mutex()
    private var heartbeatAt: Long? = null

    suspend fun awaitIdle() {
        mutex.withLock {}
    }

    suspend fun once(context: Context) =
        withContext(Dispatchers.Main.immediate) {
            val c = context.applicationContext
            mutex.withLock {
                val p = Store.sec(c)
                val direct = Store.direct(c)
                if (!p.getBoolean("enabled", false) || !p.contains("token") || !Notices.allowed(c))
                    return@withLock
                val api = RetrofitClient.api(c)
                fun live() = p.getBoolean("enabled", false) && !direct.contains("event")
                fun guard() {
                    if (
                        (direct.getBoolean("lock", false) ||
                            FamilyGuardVpnService.active ||
                            Management.state(c).let {
                                it.block_add_user || it.uninstall_protected || it.call_mode != "off"
                            }) && Store.expired(c)
                    )
                        Management.recover(c, "deadline")
                }
                guard()
                direct.getString("bootEvent", null)?.let { id ->
                    api.bootReport(
                        mapOf(
                            "event_id" to id,
                            "reason" to
                                direct.getString("bootReason", "policy cleanup incomplete")!!,
                        )
                    )
                    Store.contact(c)
                    if (id == direct.getString("bootEvent", null))
                        direct.edit().remove("bootEvent").remove("bootReason").commit()
                }
                direct.getString("event", null)?.let { id ->
                    Management.releaseControls(c)
                    api.recovered(
                        Recovery(
                            id,
                            direct.getString("reason", "local_release")!!,
                            Management.state(c),
                        )
                    )
                    Store.contact(c)
                    if (id == direct.getString("event", null))
                        direct.edit().remove("event").remove("reason").commit()
                    p.edit().remove("ack").remove("ackId").commit()
                }
                val policy = api.policy()
                guard()
                Store.contact(c)
                policy.recovery_verifier_hash?.let {
                    withContext(Dispatchers.Default) {
                        Verifier.install(c, it, policy.recovery_version)
                    }
                }
                p.edit().putString("rules", Store.gson.toJson(policy.rules)).apply()
                val elapsed = android.os.SystemClock.elapsedRealtime()
                if (heartbeatAt == null || elapsed - heartbeatAt!! >= 60000L) {
                    val battery =
                        c.getSystemService(BatteryManager::class.java)!!.getIntProperty(
                            BatteryManager.BATTERY_PROPERTY_CAPACITY
                        )
                    api.heartbeat(
                        Heartbeat(
                            battery.coerceIn(0, 100),
                            true,
                            Management.state(c),
                            p.getInt("version", 0),
                            p.getString("fcm", null),
                        )
                    )
                    Store.contact(c)
                    heartbeatAt = elapsed
                }
                repeat(8) {
                    if (!live()) return@withLock
                    val cmd =
                        api.pending().firstOrNull().also { Store.contact(c) }
                            ?: run {
                                if (
                                    live() &&
                                        !FamilyGuardVpnService.active &&
                                        p.getBoolean("vpnRequested", false)
                                ) {
                                    if (VpnService.prepare(c) == null)
                                        c.startForegroundService(Intent(c, FamilyVpn::class.java))
                                    else p.edit().remove("vpnRequested").commit()
                                }
                                return@withLock
                            }
                    if (!live()) return@withLock
                    val saved = p.getString("ack", null)
                    val ack =
                        if (saved != null && p.getInt("ackId", -1) == cmd.id)
                            Store.gson.fromJson(saved, Ack::class.java)
                        else {
                            val failure =
                                try {
                                    CommandExecutor.execute(c, cmd)
                                    null
                                } catch (e: CancellationException) {
                                    throw e
                                } catch (e: Exception) {
                                    e.message ?: e.javaClass.simpleName
                                }
                            Ack(
                                    if (failure == null) "done" else "failed",
                                    failure.orEmpty().take(500),
                                    Management.state(c),
                                )
                                .also {
                                    if (live())
                                        check(
                                            p.edit()
                                                .putString("ack", Store.gson.toJson(it))
                                                .putInt("ackId", cmd.id)
                                                .commit()
                                        )
                                }
                        }
                    if (!live()) return@withLock
                    api.result(cmd.id, ack)
                    Store.contact(c)
                    p.edit().remove("ack").remove("ackId").commit()
                }
            }
        }
}
