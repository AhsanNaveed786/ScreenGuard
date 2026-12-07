package com.familyguard.child.ui

import android.content.Intent
import android.graphics.Typeface
import android.net.Uri
import android.widget.*
import androidx.activity.ComponentActivity
import androidx.lifecycle.lifecycleScope
import com.familyguard.child.data.Store
import com.familyguard.child.service.Jobs
import com.familyguard.child.service.Management
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

abstract class Screen : ComponentActivity() {
    lateinit var panel: LinearLayout

    fun layout(title: String) {
        val scroll = ScrollView(this)
        panel =
            LinearLayout(this).apply {
                orientation = LinearLayout.VERTICAL
                setPadding(32, 48, 32, 40)
            }
        scroll.addView(panel)
        setContentView(scroll)
        label(title).apply {
            textSize = 26f
            setTypeface(typeface, Typeface.BOLD)
        }
    }

    fun label(s: String) =
        TextView(this).also {
            it.text = s
            it.textSize = 17f
            it.setPadding(0, 10, 0, 10)
            panel.addView(it)
        }

    fun field(h: String) =
        EditText(this).also {
            it.hint = h
            it.setSingleLine(true)
            panel.addView(it)
        }

    fun button(s: String, action: suspend () -> Unit) =
        Button(this).also { b ->
            b.text = s
            panel.addView(b)
            b.setOnClickListener {
                b.isEnabled = false
                lifecycleScope.launch {
                    try {
                        action()
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        msg(e.message ?: "Action unavailable")
                    } finally {
                        b.isEnabled = true
                    }
                }
            }
        }

    fun msg(s: String) {
        Toast.makeText(this, s, Toast.LENGTH_LONG).show()
    }

    fun connection(): String {
        val dp = Store.direct(this)
        val age = (android.os.SystemClock.elapsedRealtime() - dp.getLong("contact", -1)) / 1000
        return if (
            dp.contains("contact") && dp.getInt("boot", -1) == Store.boot(this) && age in 0..119
        )
            "Last authenticated contact: ${age}s ago"
        else "Offline or waiting for backend"
    }

    fun endLocally(reason: String) {
        Management.recover(this, reason)
        Jobs.wake(this)
    }

    fun uninstall() {
        startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:" + packageName)))
    }
}
