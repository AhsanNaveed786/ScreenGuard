package com.familyguard.child.data

import android.content.Context
import android.content.SharedPreferences
import android.os.SystemClock
import android.provider.Settings
import android.util.Base64
import androidx.security.crypto.EncryptedSharedPreferences
import androidx.security.crypto.MasterKey
import com.google.gson.Gson
import java.security.MessageDigest
import java.security.SecureRandom
import javax.crypto.SecretKeyFactory
import javax.crypto.spec.PBEKeySpec

object Store {
    val gson = Gson()
    @Volatile private var instance: SharedPreferences? = null

    fun sec(c: Context): SharedPreferences =
        instance
            ?: synchronized(this) {
                instance
                    ?: EncryptedSharedPreferences.create(
                            c.applicationContext,
                            "family",
                            MasterKey.Builder(c.applicationContext)
                                .setKeyScheme(MasterKey.KeyScheme.AES256_GCM)
                                .build(),
                            EncryptedSharedPreferences.PrefKeyEncryptionScheme.AES256_SIV,
                            EncryptedSharedPreferences.PrefValueEncryptionScheme.AES256_GCM,
                        )
                        .also { instance = it }
            }

    fun direct(c: Context) =
        c.createDeviceProtectedStorageContext()
            .getSharedPreferences("session", Context.MODE_PRIVATE)

    fun boot(c: Context) = Settings.Global.getInt(c.contentResolver, Settings.Global.BOOT_COUNT, -1)

    fun contact(c: Context) {
        direct(c)
            .edit()
            .putInt("boot", boot(c))
            .putLong("contact", SystemClock.elapsedRealtime())
            .apply()
    }

    fun expired(c: Context): Boolean {
        val d = direct(c)
        val elapsed = SystemClock.elapsedRealtime() - d.getLong("contact", -1)
        val interval = if (BuildFlags.shortDeadline(c)) 120000L else 7L * 86400000L
        return boot(c) < 0 ||
            boot(c) != d.getInt("boot", -2) ||
            !d.contains("contact") ||
            elapsed !in 0 until interval
    }

    fun rules(c: Context): List<Rule> =
        gson.fromJson(sec(c).getString("rules", "[]"), Array<Rule>::class.java).toList()
}

object BuildFlags {
    fun shortDeadline(c: Context) =
        com.familyguard.child.BuildConfig.DEBUG && Store.direct(c).getBoolean("short", false)
}

object Verifier {
    private fun enc(bytes: ByteArray) = Base64.encodeToString(bytes, Base64.NO_WRAP)

    private fun dec(s: String) = Base64.decode(s, Base64.NO_WRAP)

    fun digest(code: String) =
        MessageDigest.getInstance("SHA-256")
            .digest(code.trim().uppercase(java.util.Locale.ROOT).toByteArray(Charsets.US_ASCII))
            .joinToString("") { "%02x".format(it) }

    private fun derive(hex: String, salt: ByteArray): ByteArray {
        val spec = PBEKeySpec(hex.toCharArray(), salt, 120000, 256)
        return try {
            SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(spec).encoded
        } finally {
            spec.clearPassword()
        }
    }

    fun install(c: Context, hex: String, version: Int) {
        require(hex.matches(Regex("[0-9a-f]{64}")))
        val p = Store.sec(c)
        if (p.getInt("version", 0) == version && p.contains("verifier")) return
        val salt = ByteArray(16).also { SecureRandom().nextBytes(it) }
        check(
            p.edit()
                .putString("salt", enc(salt))
                .putString("verifier", enc(derive(hex, salt)))
                .putInt("version", version)
                .commit()
        )
    }

    @Synchronized
    fun checkCode(c: Context, code: String): Boolean {
        val p = Store.sec(c)
        val until = p.getLong("coolUntil", 0)
        val boot = Store.boot(c)
        val now = SystemClock.elapsedRealtime()
        if (until > 0 && p.getInt("coolBoot", -1) != boot) {
            p.edit()
                .putInt("coolBoot", boot)
                .putLong("coolUntil", now + p.getLong("delay", 900000))
                .commit()
            error("Cooldown restarted after reboot")
        }
        require(now >= p.getLong("coolUntil", 0)) { "Recovery cooldown is active" }
        val salt = p.getString("salt", null) ?: error("No recovery verifier installed")
        val good =
            MessageDigest.isEqual(
                derive(digest(code), dec(salt)),
                dec(p.getString("verifier", "")!!),
            )
        val edit = p.edit()
        if (good) edit.remove("attempts").remove("tier").remove("coolUntil")
        else {
            val attempts = p.getInt("attempts", 0) + 1
            if (attempts < 5) edit.putInt("attempts", attempts)
            else {
                val tier = p.getInt("tier", 0).coerceIn(0, 2)
                val delay = listOf(900000L, 3600000L, 21600000L)[tier]
                edit
                    .putInt("attempts", 0)
                    .putInt("tier", (tier + 1).coerceAtMost(2))
                    .putLong("delay", delay)
                    .putInt("coolBoot", boot)
                    .putLong("coolUntil", now + delay)
            }
        }
        check(edit.commit())
        return good
    }
}
