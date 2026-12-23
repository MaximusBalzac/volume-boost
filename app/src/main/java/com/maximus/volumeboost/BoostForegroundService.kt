package com.maximus.volumeboost

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

class BoostForegroundService : Service() {

    companion object {
        const val CHANNEL_ID = "volume_boost_channel"
        const val NOTIFICATION_ID = 1001
        const val ACTION_START = "com.maximus.volumeboost.START"
        const val ACTION_STOP = "com.maximus.volumeboost.STOP"
        const val ACTION_UPDATE_GAIN = "com.maximus.volumeboost.UPDATE_GAIN"
        const val EXTRA_LEVEL = "boost_level"
        /** Set on stops that come from the notification, where nobody else saves the state. */
        const val EXTRA_SAVE_OFF = "save_off"
        private const val TAG = "BoostService"

        @Volatile
        var isRunning: Boolean = false
            private set

        /** Outlives any one service instance, so a write is not lost when the service stops. */
        private val persistScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

        /** @return false if Android refused to start the service (e.g. background restrictions) */
        fun start(context: Context, level: Float): Boolean {
            val intent = Intent(context, BoostForegroundService::class.java).apply {
                action = ACTION_START
                putExtra(EXTRA_LEVEL, level)
            }
            return try {
                context.startForegroundService(intent)
                true
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Not allowed to start the boost service", e)
                false
            }
        }

        /** Stops boost. The caller is responsible for saving the "off" state. */
        fun stop(context: Context) {
            val intent = Intent(context, BoostForegroundService::class.java).apply {
                action = ACTION_STOP
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                // In the background with no running service: nothing to deliver the action to.
                context.stopService(intent)
            }
        }

        fun updateGain(context: Context, level: Float) {
            if (!isRunning) return
            val intent = Intent(context, BoostForegroundService::class.java).apply {
                action = ACTION_UPDATE_GAIN
                putExtra(EXTRA_LEVEL, level)
            }
            try {
                context.startService(intent)
            } catch (e: IllegalStateException) {
                Log.w(TAG, "Could not deliver gain update", e)
            }
        }
    }

    private lateinit var controller: LoudnessBoostController
    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var restoreJob: Job? = null
    private var notificationJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        controller = LoudnessBoostController(this)
        createNotificationChannel()
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        restoreJob?.cancel()
        return when (intent?.action) {
            ACTION_STOP -> {
                if (intent.getBooleanExtra(EXTRA_SAVE_OFF, false)) saveBoostOff()
                shutDown(startId)
            }
            ACTION_UPDATE_GAIN -> {
                if (!isRunning) return shutDown(startId)
                val level = intent.getFloatExtra(EXTRA_LEVEL, BoostPreferences.DEFAULT_LEVEL)
                controller.updateGain(level)
                scheduleNotificationUpdate(level)
                START_STICKY
            }
            ACTION_START -> {
                val level = intent.getFloatExtra(EXTRA_LEVEL, BoostPreferences.DEFAULT_LEVEL)
                // Must come before anything that can fail: a service started with
                // startForegroundService() that never goes foreground crashes the app.
                if (!goForeground(level)) {
                    return fail("Android did not allow boost to run in the background", startId)
                }
                applyBoost(level, startId)
            }
            else -> restoreAfterKill(startId)
        }
    }

    /** START_STICKY restart: there is no intent, so go back to the saved level. */
    private fun restoreAfterKill(startId: Int): Int {
        // Leave the saved state alone if refused; opening the app starts boost again.
        if (!goForeground(null)) return shutDown(startId)
        restoreJob = serviceScope.launch {
            val prefs = BoostPreferences(applicationContext)
            if (prefs.boostEnabled.first()) {
                val level = prefs.boostLevel.first()
                if (applyBoost(level, startId) == START_STICKY) scheduleNotificationUpdate(level)
            } else {
                shutDown(startId)
            }
        }
        return START_STICKY
    }

    private fun applyBoost(level: Float, startId: Int): Int {
        if (!controller.enable(level)) {
            return fail(controller.getLastError() ?: "Boost failed", startId)
        }
        isRunning = true
        return START_STICKY
    }

    private fun fail(message: String, startId: Int): Int {
        sendFailureBroadcast(message)
        saveBoostOff()
        return shutDown(startId)
    }

    private fun shutDown(startId: Int): Int {
        notificationJob?.cancel()
        controller.disable()
        isRunning = false
        stopForeground(STOP_FOREGROUND_REMOVE)
        // With the id, a start that is already queued behind this stop still wins.
        stopSelf(startId)
        return START_NOT_STICKY
    }

    private fun saveBoostOff() {
        val appContext = applicationContext
        persistScope.launch { BoostPreferences(appContext).setBoostEnabled(false) }
    }

    private fun goForeground(level: Float?): Boolean = try {
        ServiceCompat.startForeground(
            this,
            NOTIFICATION_ID,
            buildNotification(level),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK
            } else {
                0
            }
        )
        true
    } catch (e: RuntimeException) {
        Log.w(TAG, "startForeground refused", e)
        false
    }

    /** Debounced: Android drops rapid notification updates, which could lose the final level. */
    private fun scheduleNotificationUpdate(level: Float) {
        notificationJob?.cancel()
        notificationJob = serviceScope.launch {
            delay(300)
            getSystemService(NotificationManager::class.java)
                .notify(NOTIFICATION_ID, buildNotification(level))
        }
    }

    override fun onDestroy() {
        serviceScope.cancel()
        controller.disable()
        isRunning = false
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun createNotificationChannel() {
        val channel = NotificationChannel(
            CHANNEL_ID,
            getString(R.string.notification_channel_name),
            NotificationManager.IMPORTANCE_LOW
        ).apply {
            description = getString(R.string.notification_channel_desc)
            setShowBadge(false)
        }
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(channel)
    }

    private fun buildNotification(level: Float?): Notification {
        val openIntent = PendingIntent.getActivity(
            this,
            0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val stopIntent = PendingIntent.getService(
            this,
            1,
            Intent(this, BoostForegroundService::class.java).apply {
                action = ACTION_STOP
                putExtra(EXTRA_SAVE_OFF, true)
            },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val text = if (level == null) {
            getString(R.string.notification_text)
        } else {
            getString(R.string.notification_text_level, level.roundToInt())
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setContentTitle(getString(R.string.notification_title))
            .setContentText(text)
            .setSmallIcon(R.drawable.ic_speaker)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .setSilent(true)
            .addAction(0, getString(R.string.notification_turn_off), stopIntent)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .build()
    }

    private fun sendFailureBroadcast(message: String) {
        val intent = Intent(MainActivity.ACTION_BOOST_FAILED).apply {
            setPackage(packageName)
            putExtra(MainActivity.EXTRA_ERROR, message)
        }
        sendBroadcast(intent)
    }
}
