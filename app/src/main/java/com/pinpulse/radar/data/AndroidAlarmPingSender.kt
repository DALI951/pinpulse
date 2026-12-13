package com.pinpulse.radar.data

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import org.eclipse.paho.client.mqttv3.IMqttActionListener
import org.eclipse.paho.client.mqttv3.IMqttToken
import org.eclipse.paho.client.mqttv3.MqttPingSender
import org.eclipse.paho.client.mqttv3.internal.ClientComms

/**
 * Doze-compatible Android AlarmManager-backed [MqttPingSender] for Paho MQTT.
 *
 * Replaces Paho's default `TimerPingSender` (`java.util.Timer`), which freezes during
 * Android Doze and causes TCP drops + reconnect storms. Holds ZERO wake locks between
 * pings, acquiring only a brief 4-second wake lock for the 2-byte PINGREQ/PINGRESP
 * exchange so the CPU sleeps 99.9% of the time while incoming rings stay instant (<1s).
 */
class AndroidAlarmPingSender(context: Context) : MqttPingSender {

    companion object {
        private const val TAG = "AndroidAlarmPingSender"
        private const val PING_WAKELOCK_MS = 4_000L
    }

    private val appContext = context.applicationContext
    private val alarmAction = "${appContext.packageName}.MQTT_PING_${System.identityHashCode(this)}"
    private val requestCode = (System.identityHashCode(this) and 0x7FFF) + 20_000

    @Volatile
    private var comms: ClientComms? = null

    @Volatile
    private var hasStarted = false

    private var pendingIntent: PendingIntent? = null
    private var alarmReceiver: BroadcastReceiver? = null

    override fun init(comms: ClientComms?) {
        this.comms = comms
    }

    override fun start() {
        val c = comms ?: return
        if (hasStarted) return
        hasStarted = true

        val receiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context?, intent: Intent?) {
                val activeComms = comms ?: return
                val pm = appContext.getSystemService(Context.POWER_SERVICE) as? PowerManager
                val wl = try {
                    pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PinPulse::MqttPingWakeLock")?.apply {
                        setReferenceCounted(false)
                        acquire(PING_WAKELOCK_MS)
                    }
                } catch (_: Throwable) {
                    null
                }

                fun releaseSafely() {
                    try {
                        if (wl?.isHeld == true) wl.release()
                    } catch (_: Throwable) {}
                }

                try {
                    val token = activeComms.checkForActivity(object : IMqttActionListener {
                        override fun onSuccess(asyncActionToken: IMqttToken?) {
                            releaseSafely()
                        }

                        override fun onFailure(asyncActionToken: IMqttToken?, exception: Throwable?) {
                            Log.d(TAG, "MQTT ping failed: ${exception?.message}")
                            releaseSafely()
                        }
                    })
                    if (token == null) {
                        releaseSafely()
                    }
                } catch (t: Throwable) {
                    Log.w(TAG, "MQTT ping exception: ${t.message}")
                    releaseSafely()
                }
            }
        }

        alarmReceiver = receiver
        val filter = IntentFilter(alarmAction)
        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appContext.registerReceiver(receiver, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                appContext.registerReceiver(receiver, filter)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Could not register MQTT ping receiver: ${t.message}")
            hasStarted = false
            return
        }

        val intent = Intent(alarmAction).apply {
            setPackage(appContext.packageName)
        }
        pendingIntent = PendingIntent.getBroadcast(
            appContext,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        schedule(c.keepAlive)
    }

    override fun stop() {
        if (!hasStarted) return
        hasStarted = false

        try {
            val pi = pendingIntent
            if (pi != null) {
                val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager
                am?.cancel(pi)
            }
        } catch (_: Throwable) {}
        pendingIntent = null

        val receiver = alarmReceiver
        alarmReceiver = null
        if (receiver != null) {
            try {
                appContext.unregisterReceiver(receiver)
            } catch (_: Throwable) {}
        }
    }

    override fun schedule(delayInMilliseconds: Long) {
        if (!hasStarted) return
        val pi = pendingIntent ?: return
        val am = appContext.getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val triggerAt = SystemClock.elapsedRealtime() + delayInMilliseconds.coerceAtLeast(15_000L)

        try {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                if (am.canScheduleExactAlarms()) {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                } else {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                }
            } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
                try {
                    am.setExactAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                } catch (_: SecurityException) {
                    am.setAndAllowWhileIdle(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
                }
            } else {
                am.setExact(AlarmManager.ELAPSED_REALTIME_WAKEUP, triggerAt, pi)
            }
        } catch (t: Throwable) {
            Log.w(TAG, "Failed to schedule MQTT ping alarm: ${t.message}")
        }
    }
}
