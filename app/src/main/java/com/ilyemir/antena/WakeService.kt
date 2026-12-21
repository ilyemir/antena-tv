package com.ilyemir.antena

import android.accessibilityservice.AccessibilityService
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import androidx.core.content.ContextCompat

/**
 * Sıfır olaylı (0% CPU) uyanma ve açılış servisi.
 *
 * Hiçbir arayüz içeriğini okumaz veya tuşları yakalamaz. Yalnızca Android 14
 * arka plan Activity başlatma (BAL) izniyle televizyon/kutu her uyandığında
 * (`ACTION_SCREEN_ON`) ve soğuk açılışta Antena'yı öne getirir.
 */
class WakeService : AccessibilityService() {

    private val handler = Handler(Looper.getMainLooper())
    private var receiverRegistered = false
    private var lastScreenOffMs = 0L
    private var lastLaunchMs = 0L

    private val launchRunnable = Runnable {
        launchAntena("screen_on")
    }

    private val bootLaunchRunnable = Runnable {
        launchAntena("boot")
    }

    private val screenReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context, intent: Intent) {
            when (intent.action) {
                Intent.ACTION_SCREEN_OFF -> {
                    lastScreenOffMs = SystemClock.elapsedRealtime()
                    handler.removeCallbacks(launchRunnable)
                }
                Intent.ACTION_SCREEN_ON -> {
                    val now = SystemClock.elapsedRealtime()
                    if (now - lastLaunchMs < DEBOUNCE_MS) return
                    Log.i(TAG, "Screen ON -> scheduling Antena launch (offAgo=${now - lastScreenOffMs}ms)")
                    handler.removeCallbacks(launchRunnable)
                    handler.postDelayed(launchRunnable, WAKE_DELAY_MS)
                }
            }
        }
    }

    override fun onServiceConnected() {
        super.onServiceConnected()
        if (!receiverRegistered) {
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            ContextCompat.registerReceiver(
                this,
                screenReceiver,
                filter,
                ContextCompat.RECEIVER_NOT_EXPORTED,
            )
            receiverRegistered = true
        }
        Log.i(TAG, "WakeService connected (uptime=${SystemClock.elapsedRealtime()}ms)")

        if (!bootLaunched && SystemClock.elapsedRealtime() < BOOT_WINDOW_MS) {
            bootLaunched = true
            handler.postDelayed(bootLaunchRunnable, BOOT_DELAY_MS)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // Bilerek boş: 0% CPU, arayüz olayı dinlenmez.
    }

    override fun onInterrupt() {
        // No-op.
    }

    override fun onDestroy() {
        handler.removeCallbacksAndMessages(null)
        if (receiverRegistered) {
            runCatching { unregisterReceiver(screenReceiver) }
            receiverRegistered = false
        }
        super.onDestroy()
    }

    private fun launchAntena(reason: String) {
        val now = SystemClock.elapsedRealtime()
        if (now - lastLaunchMs < DEBOUNCE_MS) return
        lastLaunchMs = now

        val intent = Intent(this, MainActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP,
            )
        }
        runCatching {
            startActivity(intent)
            Log.i(TAG, "Launched MainActivity ($reason)")
        }.onFailure { err ->
            Log.e(TAG, "Failed to launch MainActivity ($reason): ${err.message}")
        }
    }

    companion object {
        private const val TAG = "AntenaWake"
        private const val DEBOUNCE_MS = 1_500L
        private const val WAKE_DELAY_MS = 250L
        private const val BOOT_WINDOW_MS = 120_000L
        private const val BOOT_DELAY_MS = 1_500L
        @Volatile
        private var bootLaunched = false
    }
}
