package com.maximus.volumeboost

import android.content.Context
import android.media.AudioManager
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log

/**
 * Applies digital gain via [LoudnessEnhancer] and can max / adjust system volume streams.
 * Without root, Android cannot exceed the hardware maximum — digital gain
 * amplifies the signal (which can clip/distort) but cannot push the speaker
 * beyond its physical limit.
 */
class LoudnessBoostController(private val context: Context) {

    companion object {
        private const val TAG = "LoudnessBoost"
        /** Max targetGain in millibels (~25 dB) — same ballpark as commercial boosters. */
        const val MAX_GAIN_MB = 2500
        const val AUDIO_SESSION_GLOBAL = 0

        val CONTROLLABLE_STREAMS = intArrayOf(
            AudioManager.STREAM_MUSIC,
            AudioManager.STREAM_RING,
            AudioManager.STREAM_ALARM,
            AudioManager.STREAM_NOTIFICATION
        )

        private val MAX_ALL_STREAMS =
            CONTROLLABLE_STREAMS.toList() + AudioManager.STREAM_SYSTEM

        fun streamLabel(stream: Int): String = when (stream) {
            AudioManager.STREAM_MUSIC -> "Music"
            AudioManager.STREAM_RING -> "Ring"
            AudioManager.STREAM_ALARM -> "Alarm"
            AudioManager.STREAM_NOTIFICATION -> "Notification"
            else -> "Stream $stream"
        }

        /** Convert 0–100% boost level to approximate dB (max ~25 dB). */
        fun levelToDb(levelPercent: Float): Float =
            (levelPercent.coerceIn(0f, 100f) / 100f) * BoostPreferences.MAX_GAIN_DB

        fun levelToMb(levelPercent: Float): Int =
            ((levelPercent.coerceIn(0f, 100f) / 100f) * MAX_GAIN_MB).toInt()
    }

    private var enhancer: LoudnessEnhancer? = null
    private var lastError: String? = null

    fun getLastError(): String? = lastError

    /**
     * Enable boost at [levelPercent] 0–100 mapped to 0–[MAX_GAIN_MB] mB.
     * @return true if enhancer attached successfully
     */
    fun enable(levelPercent: Float): Boolean {
        lastError = null
        val gainMb = levelToMb(levelPercent)
        return try {
            if (enhancer == null) {
                enhancer = LoudnessEnhancer(AUDIO_SESSION_GLOBAL)
            }
            enhancer?.setTargetGain(gainMb)
            enhancer?.enabled = true
            Log.i(TAG, "Boost enabled at ${gainMb}mB (session $AUDIO_SESSION_GLOBAL)")
            true
        } catch (e: UnsupportedOperationException) {
            lastError = "This device does not support global LoudnessEnhancer."
            Log.w(TAG, "UnsupportedOperationException", e)
            releaseQuietly()
            false
        } catch (e: RuntimeException) {
            lastError = "Could not attach boost: ${e.message ?: "unknown error"}"
            Log.w(TAG, "Failed to enable LoudnessEnhancer", e)
            releaseQuietly()
            false
        }
    }

    fun updateGain(levelPercent: Float) {
        if (enhancer == null) return
        val gainMb = levelToMb(levelPercent)
        try {
            enhancer?.setTargetGain(gainMb)
        } catch (e: RuntimeException) {
            lastError = "Failed to update gain: ${e.message}"
            Log.w(TAG, "updateGain failed", e)
        }
    }

    fun disable() {
        try {
            enhancer?.enabled = false
        } catch (_: RuntimeException) {
        }
        releaseQuietly()
        Log.i(TAG, "Boost disabled")
    }

    data class StreamVolume(
        val stream: Int,
        val current: Int,
        val max: Int
    ) {
        val fraction: Float get() = if (max > 0) current.toFloat() / max else 0f
    }

    fun getStreamVolumes(): List<StreamVolume> {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return CONTROLLABLE_STREAMS.toList().mapNotNull { stream ->
            try {
                StreamVolume(
                    stream = stream,
                    current = am.getStreamVolume(stream),
                    max = am.getStreamMaxVolume(stream)
                )
            } catch (e: IllegalArgumentException) {
                Log.w(TAG, "Invalid stream $stream", e)
                null
            }
        }
    }

    /** @return false if Android refused the change (e.g. Do Not Disturb is on) */
    fun setStreamVolume(stream: Int, volume: Int): Boolean {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return try {
            val min = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                am.getStreamMinVolume(stream)
            } else {
                0
            }
            am.setStreamVolume(stream, volume.coerceIn(min, am.getStreamMaxVolume(stream)), 0)
            true
        } catch (e: SecurityException) {
            Log.w(TAG, "Cannot set stream $stream", e)
            false
        } catch (e: IllegalArgumentException) {
            Log.w(TAG, "Invalid stream $stream", e)
            false
        }
    }

    /**
     * Max every stream in [MAX_ALL_STREAMS].
     * @return the volumes from before, for [restoreVolumes], and whether every change was allowed
     */
    fun maxAllVolumes(): MaxAllResult {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        val previous = MAX_ALL_STREAMS.associateWith { am.getStreamVolume(it) }
        val allowed = MAX_ALL_STREAMS.map { setStreamVolume(it, am.getStreamMaxVolume(it)) }
        return MaxAllResult(previous, allowed.all { it })
    }

    fun restoreVolumes(volumes: Map<Int, Int>) {
        volumes.forEach { (stream, volume) -> setStreamVolume(stream, volume) }
    }

    data class MaxAllResult(val previous: Map<Int, Int>, val allAllowed: Boolean)

    private fun releaseQuietly() {
        try {
            enhancer?.release()
        } catch (_: RuntimeException) {
        }
        enhancer = null
    }
}
