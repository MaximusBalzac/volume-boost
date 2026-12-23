package com.maximus.volumeboost

import android.app.Application
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.android.controller.ServiceController
import org.robolectric.annotation.Config
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import android.media.audiofx.AudioEffect
import android.media.audiofx.LoudnessEnhancer
import java.util.concurrent.TimeUnit

/** Stands in for the audio effect, which has no implementation off-device. */
@Implements(LoudnessEnhancer::class)
class FakeLoudnessEnhancer : FakeAudioEffect() {
    @Implementation
    fun __constructor__(audioSession: Int) {
        onAttach()
        if (unsupported) throw UnsupportedOperationException("no effect")
    }

    @Implementation
    fun setTargetGain(gainmB: Int) {
        gain = gainmB
    }

    companion object {
        var unsupported = false
        var onAttach: () -> Unit = {}
        var gain: Int? = null
    }
}

@Implements(AudioEffect::class)
open class FakeAudioEffect {
    @Implementation
    fun setEnabled(enabled: Boolean): Int = 0

    @Implementation
    fun release() = Unit
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], shadows = [FakeLoudnessEnhancer::class, FakeAudioEffect::class])
class BoostForegroundServiceTest {
    private val app: Application = ApplicationProvider.getApplicationContext()
    private val prefs = BoostPreferences(app)
    private lateinit var service: ServiceController<BoostForegroundService>

    @Before
    fun setUp() {
        FakeLoudnessEnhancer.unsupported = false
        FakeLoudnessEnhancer.onAttach = {}
        FakeLoudnessEnhancer.gain = null
        service = Robolectric.buildService(BoostForegroundService::class.java).create()
    }

    @After
    fun tearDown() {
        service.destroy()
    }

    private fun send(action: String?, startId: Int, level: Float? = null, saveOff: Boolean = false): Int {
        val intent = action?.let {
            Intent(it).apply {
                level?.let { l -> putExtra(BoostForegroundService.EXTRA_LEVEL, l) }
                putExtra(BoostForegroundService.EXTRA_SAVE_OFF, saveOff)
            }
        }
        return service.get().onStartCommand(intent, 0, startId)
    }

    private fun waitUntil(what: String, condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (!condition()) {
            assertTrue("Timed out waiting for: $what", System.nanoTime() < deadline)
            shadowOf(Looper.getMainLooper()).idle()
            Thread.sleep(10)
        }
    }

    private fun savedEnabled() = runBlocking { prefs.boostEnabled.first() }

    @Test
    fun startAppliesRequestedLevel() {
        send(BoostForegroundService.ACTION_START, 1, level = 40f)
        assertEquals(1000, FakeLoudnessEnhancer.gain)
        assertTrue(BoostForegroundService.isRunning)
    }

    @Test
    fun unsupportedDeviceStillGoesForegroundBeforeStopping() {
        runBlocking { prefs.setBoostEnabled(true) }
        FakeLoudnessEnhancer.unsupported = true
        var foregroundAtAttach: Notification? = null
        FakeLoudnessEnhancer.onAttach = {
            foregroundAtAttach = shadowOf(service.get()).lastForegroundNotification
        }
        send(BoostForegroundService.ACTION_START, 1, level = 40f)

        assertNotNull("startForeground() must come first", foregroundAtAttach)
        assertTrue(shadowOf(service.get()).isStoppedBySelf)
        assertFalse(BoostForegroundService.isRunning)
        waitUntil("enabled saved as off") { !savedEnabled() }
    }

    @Test
    fun restartAfterKillUsesSavedLevel() {
        runBlocking {
            prefs.setBoostLevel(20f)
            prefs.setBoostEnabled(true)
        }
        send(null, 1)
        waitUntil("boost restored") { BoostForegroundService.isRunning }
        assertEquals(500, FakeLoudnessEnhancer.gain)
    }

    @Test
    fun notificationTurnOffIsSavedEvenThoughServiceIsDestroyed() {
        runBlocking { prefs.setBoostEnabled(true) }
        send(BoostForegroundService.ACTION_START, 1, level = 40f)
        send(BoostForegroundService.ACTION_STOP, 2, saveOff = true)
        service.get().onDestroy()
        waitUntil("enabled saved as off") { !savedEnabled() }
    }

    @Test
    fun gainUpdateReachesNotification() {
        send(BoostForegroundService.ACTION_START, 1, level = 40f)
        send(BoostForegroundService.ACTION_UPDATE_GAIN, 2, level = 30f)
        assertEquals(750, FakeLoudnessEnhancer.gain)
        shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)

        val nm = app.getSystemService(NotificationManager::class.java)
        val posted = shadowOf(nm).getNotification(BoostForegroundService.NOTIFICATION_ID)
        assertEquals("Boost at 30%", posted.extras.getString(Notification.EXTRA_TEXT))
    }
}
