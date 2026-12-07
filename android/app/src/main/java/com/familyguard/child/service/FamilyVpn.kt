package com.familyguard.child.service

import android.content.Intent
import android.net.VpnService
import android.os.ParcelFileDescriptor
import com.familyguard.child.util.Notices

class FamilyVpn : FamilyGuardVpnService()

open class FamilyGuardVpnService : VpnService() {
    companion object {
        @Volatile
        var active = false
            private set
    }

    @Volatile private var tun: ParcelFileDescriptor? = null

    private fun discardPackets(tunnel: ParcelFileDescriptor) {
        // The reader owns a duplicate. Polling times out so stop/revoke can finish it.
        val reader = ParcelFileDescriptor.dup(tunnel.fileDescriptor)
        kotlin.concurrent.thread(name = "FamilyGuard VPN", isDaemon = true) {
            try {
                ParcelFileDescriptor.AutoCloseInputStream(reader).use { stream ->
                    val slot =
                        android.system.StructPollfd().apply {
                            fd = reader.fileDescriptor
                            events = android.system.OsConstants.POLLIN.toShort()
                        }
                    val packet = ByteArray(65535)
                    while (tun === tunnel) {
                        if (
                            android.system.Os.poll(arrayOf(slot), 250) > 0 &&
                                stream.read(packet) < 0
                        )
                            break
                    }
                }
            } catch (_: Exception) {
                // The descriptor may be revoked while a read is in progress.
            } finally {
                android.os.Handler(mainLooper).post { if (tun === tunnel) stopSelf() }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(Notices.VPN, Notices.build(this, "Internet blocked by parent"))
        if (
            !com.familyguard.child.data.Store.sec(this).getBoolean("enabled", false) ||
                !com.familyguard.child.data.Store.sec(this).getBoolean("vpnRequested", false)
        ) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (tun != null) return START_NOT_STICKY
        try {
            val builder =
                Builder()
                    .setSession("FamilyGuard internet pause")
                    .addAddress("10.85.0.1", 32)
                    .addRoute("0.0.0.0", 0)
                    .addAddress("fd85::1", 128)
                    .addRoute("::", 0)
            builder.addDisallowedApplication(packageName)
            try {
                builder.addDisallowedApplication("com.google.android.gms")
            } catch (_: android.content.pm.PackageManager.NameNotFoundException) {}
            tun = builder.establish()
            active = tun != null
            tun?.let(::discardPackets) ?: stopSelf()
        } catch (_: Exception) {
            stopSelf()
        }
        return START_NOT_STICKY
    }

    override fun onRevoke() {
        com.familyguard.child.data.Store.sec(this).edit().putBoolean("vpnRequested", false).commit()
        stopSelf()
    }

    override fun onDestroy() {
        active = false
        tun?.close()
        tun = null
        super.onDestroy()
    }
}
