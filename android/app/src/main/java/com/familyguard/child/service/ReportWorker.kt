package com.familyguard.child.service

import android.content.Context
import android.content.pm.ServiceInfo
import android.os.Build
import androidx.work.*
import com.familyguard.child.data.*
import com.familyguard.child.util.Notices
import java.io.IOException
import retrofit2.HttpException

class ReportWorker(c: Context, params: WorkerParameters) : CoroutineWorker(c, params) {
    override suspend fun getForegroundInfo(): ForegroundInfo {
        val n = Notices.build(applicationContext, "Sending FamilyGuard activity")
        return if (Build.VERSION.SDK_INT >= 34)
            ForegroundInfo(23, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE)
        else ForegroundInfo(23, n)
    }

    override suspend fun doWork(): Result {
        val c = applicationContext
        val p = Store.sec(c)
        val token = p.getString("token", null) ?: return Result.success()
        val origin = p.getString("origin", null) ?: return Result.success()
        if (!origin.startsWith("https://")) return Result.success()
        val api = RetrofitClient.api(c, origin, token)
        try {
            repeat(20) {
                if (!p.getBoolean("enabled", false) || p.getString("token", null) != token)
                    return Result.success()
                val row = Journal.pending(c).firstOrNull() ?: return Result.success()
                if (row.kind != "blocked_call" || p.getBoolean("callReportConsent", false)) {
                    api.activity(row)
                }
                Journal.delivered(c, row.event_id)
            }
            return if (Journal.pending(c).isEmpty()) Result.success() else Result.retry()
        } catch (e: HttpException) {
            return if (e.code() == 401 || e.code() == 403) Result.success() else Result.retry()
        } catch (e: IOException) {
            return Result.retry()
        }
    }
}
