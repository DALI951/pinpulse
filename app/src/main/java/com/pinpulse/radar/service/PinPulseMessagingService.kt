package com.pinpulse.radar.service

import android.content.Context
import android.os.PowerManager
import android.util.Log
import com.google.firebase.messaging.FirebaseMessagingService
import com.google.firebase.messaging.RemoteMessage
import com.pinpulse.radar.data.AppPreferences
import com.pinpulse.radar.data.FirestoreAccountRepository
import com.pinpulse.radar.data.RealtimeService

/**
 * High-priority FCM Data Push receiver for PinPulse Milestone 2 (Doze-friendly wake relay).
 *
 * Wakes the device cleanly out of Android Doze sleep when a friend rings, stops a siren,
 * triggers SOS, or opens the radar map to watch this device — eliminating the need for a
 * 24/7 awake MQTT socket when FCM wake relay is enabled.
 */
class PinPulseMessagingService : FirebaseMessagingService() {

    companion object {
        private const val TAG = "PinPulseMessagingSvc"
        private const val FCM_WAKELOCK_MS = 8_000L
    }

    override fun onNewToken(token: String) {
        super.onNewToken(token)
        val clean = token.trim()
        if (clean.isBlank()) return
        Log.d(TAG, "Refreshed FCM registration token (len=${clean.length})")
        val prefs = AppPreferences(applicationContext)
        prefs.setFcmToken(clean)
        if (prefs.loadCurrentUser() != null) {
            FirestoreAccountRepository.saveAccountBackup(applicationContext)
        }
    }

    override fun onMessageReceived(message: RemoteMessage) {
        super.onMessageReceived(message)
        val data = message.data
        if (data.isEmpty()) return

        val type = data["type"]?.trim()?.uppercase().orEmpty()
        if (type.isBlank()) return

        val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
        val wakeLock = try {
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PinPulse::FcmWakeLock")?.apply {
                setReferenceCounted(false)
                acquire(FCM_WAKELOCK_MS)
            }
        } catch (_: Throwable) {
            null
        }

        try {
            val prefs = AppPreferences(applicationContext)
            val me = prefs.loadCurrentUser()
            if (me == null) {
                Log.d(TAG, "Ignoring FCM wake ($type): no signed-in user")
                return
            }

            val ringId = data["ringId"]?.trim().orEmpty()
            val callerId = data["callerId"]?.trim().orEmpty()
            val callerName = data["callerName"]?.trim()?.ifBlank { "A friend" } ?: "A friend"
            val callerCode = data["callerCode"]?.trim().orEmpty()
            val callerEmail = data["callerEmail"]?.trim().orEmpty()
            val alertMessage = data["message"]?.trim().orEmpty()
            val adminOverride = data["adminOverride"].equals("true", ignoreCase = true)
            val timestamp = data["timestamp"]?.toLongOrNull() ?: System.currentTimeMillis()

            val realtime = RealtimeService.getInstance(applicationContext)

            when (type) {
                "RING_PHONE" -> {
                    Log.i(TAG, "FCM high-priority RING_PHONE received from $callerName (ringId=$ringId)")
                    realtime.handleExternalRingPush(
                        ringId = ringId,
                        callerId = callerId,
                        callerName = callerName,
                        callerCode = callerCode,
                        callerEmail = callerEmail,
                        timestamp = timestamp,
                        isAdminOverride = adminOverride
                    )
                    realtime.wakeForLiveSession(90_000L)
                }
                "STOP_RING", "STOP_SIREN" -> {
                    Log.i(TAG, "FCM high-priority STOP_RING received from $callerName (ringId=$ringId)")
                    realtime.handleExternalStopPush(
                        ringId = ringId,
                        callerName = callerName
                    )
                }
                "SOS_EMERGENCY" -> {
                    Log.i(TAG, "FCM high-priority SOS_EMERGENCY received from $callerName (id=$ringId)")
                    realtime.handleExternalSosPush(
                        alertId = ringId,
                        senderId = callerId,
                        senderName = callerName,
                        senderCode = callerCode,
                        senderEmail = callerEmail,
                        message = alertMessage.ifBlank { "🆘 SOS EMERGENCY from $callerName!" },
                        timestamp = timestamp
                    )
                    realtime.wakeForLiveSession(120_000L)
                    LocationTrackingService.start(applicationContext)
                }
                "WATCH_PING" -> {
                    Log.d(TAG, "FCM WATCH_PING received from $callerName — waking live radar for 90s")
                    realtime.wakeForLiveSession(90_000L)
                    LocationTrackingService.start(applicationContext)
                    LocationTrackingService.onViewerWatching()
                }
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Error handling FCM data message ($type): ${t.message}")
        } finally {
            try {
                if (wakeLock?.isHeld == true) wakeLock.release()
            } catch (_: Throwable) {}
        }
    }
}
