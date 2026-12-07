package com.familyguard.child.service

import android.app.Service
import android.content.*
import android.os.IBinder
import android.os.UserManager
import androidx.work.*
import com.familyguard.child.data.Store
import com.familyguard.child.util.Notices
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.*

class Monitor : ControlForegroundService()

open class ControlForegroundService : Service() {
    companion object {
        @Volatile
        var running = false
            private set
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        startForeground(
            Notices.SERVICE,
            Notices.build(this, "Supervision active · Tap for status and local release"),
        )
        if (!Store.sec(this).getBoolean("enabled", false) || !Notices.allowed(this)) {
            if (Store.sec(this).contains("token")) Management.recover(this, "local_release")
            stopSelf()
            return
        }
        running = true
        Jobs.schedule(this)
        if (com.familyguard.child.data.Journal.pending(this).isNotEmpty()) Jobs.report(this)
        scope.launch {
            var retryMs = 30000L
            while (isActive) {
                try {
                    Sync.once(this@ControlForegroundService)
                    retryMs = 30000L
                    Store.sec(this@ControlForegroundService).edit().remove("error").apply()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    if (e is retrofit2.HttpException && e.code() == 401) {
                        Management.releaseControls(this@ControlForegroundService)
                        Store.sec(this@ControlForegroundService)
                            .edit()
                            .putBoolean("enabled", false)
                            .commit()
                        stopSelf()
                        break
                    }
                    retryMs = (retryMs * 2).coerceAtMost(300000L)
                    Store.sec(this@ControlForegroundService)
                        .edit()
                        .putString("error", e.javaClass.simpleName)
                        .apply()
                }
                delay(retryMs)
            }
        }
        scope.launch {
            while (isActive) {
                val active =
                    Management.state(this@ControlForegroundService).let {
                        it.lock_state ||
                            it.internet_blocked ||
                            it.block_add_user ||
                            it.uninstall_protected ||
                            it.call_mode != "off"
                    }
                if (!Notices.allowed(this@ControlForegroundService)) {
                    Management.recover(this@ControlForegroundService, "local_release")
                    stopSelf()
                    break
                }
                if (active && Store.expired(this@ControlForegroundService))
                    Management.recover(this@ControlForegroundService, "deadline")
                delay(1000)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, id: Int) = START_STICKY

    override fun onDestroy() {
        running = false
        scope.cancel()
        super.onDestroy()
    }
}

object Jobs {
    private fun constraints() =
        Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build()

    fun schedule(c: Context) {
        val work =
            PeriodicWorkRequestBuilder<PollWorker>(15, TimeUnit.MINUTES)
                .setConstraints(constraints())
                .build()
        WorkManager.getInstance(c)
            .enqueueUniquePeriodicWork("family-periodic", ExistingPeriodicWorkPolicy.KEEP, work)
    }

    fun report(c: Context) {
        val work =
            OneTimeWorkRequestBuilder<ReportWorker>()
                .setConstraints(constraints())
                .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 10, TimeUnit.SECONDS)
                .setExpedited(OutOfQuotaPolicy.RUN_AS_NON_EXPEDITED_WORK_REQUEST)
                .build()
        WorkManager.getInstance(c)
            .enqueueUniqueWork("family-reports", ExistingWorkPolicy.APPEND_OR_REPLACE, work)
    }

    fun wake(c: Context) {
        val work = OneTimeWorkRequestBuilder<PollWorker>().setConstraints(constraints()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("family-push", ExistingWorkPolicy.KEEP, work)
    }
}

class PollWorker(c: Context, p: WorkerParameters) : CoroutineWorker(c, p) {
    override suspend fun doWork(): Result {
        if (!ControlForegroundService.running) return Result.success()
        return try {
            Sync.once(applicationContext)
            Result.success()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            Result.retry()
        }
    }
}

class Push : FirebaseMessagingService() {
    override fun onMessageReceived(m: RemoteMessage) {
        if (m.data["event"] == "sync") Jobs.wake(this)
    }

    override fun onNewToken(token: String) {
        Store.sec(this).edit().putString("fcm", token).apply()
        Jobs.wake(this)
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, i: Intent) {
        val dp = Store.direct(c)
        if (
            i.action != Intent.ACTION_LOCKED_BOOT_COMPLETED &&
                i.action != Intent.ACTION_BOOT_COMPLETED
        )
            return
        val d = Management.dpm(c)
        val a = Management.admin(c)
        if (Store.expired(c)) {
            val hadSession =
                dp.getBoolean("lock", false) ||
                    (Management.owner(c) &&
                        (d.isUninstallBlocked(a, c.packageName) ||
                            d.getUserRestrictions(a).getBoolean(UserManager.DISALLOW_ADD_USER)))
            if (hadSession) Management.queueRecovery(c, "deadline")
            val cleanup = runCatching {
                Management.exitKiosk(c)
                if (Management.owner(c)) d.setUninstallBlocked(a, c.packageName, false)
            }
            if (cleanup.isFailure)
                dp.edit()
                    .putString("bootEvent", java.util.UUID.randomUUID().toString())
                    .putString("bootReason", "policy cleanup incomplete")
                    .commit()
            dp.edit()
                .putString(
                    "bootStatus",
                    if (cleanup.isSuccess) "Boot checked · session released"
                    else "Restoration failed · open local release",
                )
                .commit()
        }
        if (i.action == Intent.ACTION_BOOT_COMPLETED && Store.sec(c).getBoolean("enabled", false)) {
            if (dp.contains("event")) Store.sec(c).edit().putString("mode", "off").commit()
            runCatching { c.startForegroundService(Intent(c, Monitor::class.java)) }
                .onFailure {
                    dp.edit()
                        .putString("bootEvent", java.util.UUID.randomUUID().toString())
                        .putString("bootReason", "monitor restart unavailable")
                        .putString("bootStatus", "Monitor restart unavailable · open FamilyGuard")
                        .apply()
                }
        }
    }
}
