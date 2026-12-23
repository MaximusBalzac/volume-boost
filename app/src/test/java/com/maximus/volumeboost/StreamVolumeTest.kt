package com.maximus.volumeboost

import android.app.Application
import android.media.AudioManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class StreamVolumeTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val am = app.getSystemService(AudioManager::class.java)
    private val controller = LoudnessBoostController(app)

    @Test
    fun undoRestoresEveryStreamChangedByMaxAll() {
        val streams = LoudnessBoostController.CONTROLLABLE_STREAMS.toList() + AudioManager.STREAM_SYSTEM
        streams.forEach { am.setStreamVolume(it, 3, 0) }

        val result = controller.maxAllVolumes()
        assertTrue(result.allAllowed)
        streams.forEach { assertEquals(am.getStreamMaxVolume(it), am.getStreamVolume(it)) }

        controller.restoreVolumes(result.previous)
        streams.forEach { assertEquals(3, am.getStreamVolume(it)) }
    }

    @Test
    fun volumeIsClampedToStreamRange() {
        controller.setStreamVolume(AudioManager.STREAM_MUSIC, 999)
        assertEquals(
            am.getStreamMaxVolume(AudioManager.STREAM_MUSIC),
            am.getStreamVolume(AudioManager.STREAM_MUSIC)
        )
    }
}
