package com.maximus.volumeboost

import android.app.Application
import android.content.pm.PackageManager
import android.database.ContentObserver
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/** [undoVolumes] holds stream volumes to go back to; when set, the snackbar offers Undo. */
data class SnackbarContent(val text: String, val undoVolumes: Map<Int, Int>? = null)

data class BoostUiState(
    val boostLevel: Float = BoostPreferences.DEFAULT_LEVEL,
    val boostEnabled: Boolean = false,
    val softCap: Boolean = false,
    val snackbar: SnackbarContent? = null,
    val needsNotificationPermission: Boolean = false,
    val showBatteryNudge: Boolean = false,
    val streamVolumes: List<LoudnessBoostController.StreamVolume> = emptyList()
)

class BoostViewModel(application: Application) : AndroidViewModel(application) {
    private val prefs = BoostPreferences(application)
    private val controller = LoudnessBoostController(application)

    private val _uiState = MutableStateFlow(BoostUiState())
    val uiState: StateFlow<BoostUiState> = _uiState.asStateFlow()

    /** Keeps the stream sliders in step with the volume keys and other apps. */
    private val volumeObserver = object : ContentObserver(Handler(Looper.getMainLooper())) {
        override fun onChange(selfChange: Boolean) = refreshStreamVolumes()
    }

    init {
        application.contentResolver.registerContentObserver(
            Settings.System.CONTENT_URI, true, volumeObserver
        )
        viewModelScope.launch {
            prefs.boostLevel.collect { level ->
                _uiState.value = _uiState.value.copy(boostLevel = level)
            }
        }
        viewModelScope.launch {
            prefs.boostEnabled.collect { enabled ->
                _uiState.value = _uiState.value.copy(boostEnabled = enabled)
            }
        }
        viewModelScope.launch {
            prefs.softCap.collect { cap ->
                _uiState.value = _uiState.value.copy(softCap = cap)
                if (cap && _uiState.value.boostLevel > BoostPreferences.SOFT_CAP_PERCENT) {
                    applyLevel(BoostPreferences.SOFT_CAP_PERCENT, persist = true)
                }
            }
        }
        checkNotificationPermission()
        refreshStreamVolumes()
        refreshBatteryNudge()
        viewModelScope.launch {
            // Read the saved values: the UI state may still hold its defaults here.
            val enabled = prefs.boostEnabled.first()
            val level = prefs.boostLevel.first()
            if (enabled && !BoostForegroundService.isRunning) startBoost(level)
        }
    }

    override fun onCleared() {
        getApplication<Application>().contentResolver.unregisterContentObserver(volumeObserver)
        super.onCleared()
    }

    private fun startBoost(level: Float) {
        if (!BoostForegroundService.start(getApplication(), level)) {
            onBoostFailed("Android did not allow boost to start")
        }
    }

    fun checkNotificationPermission() {
        val needs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                getApplication(),
                android.Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        } else {
            false
        }
        _uiState.value = _uiState.value.copy(needsNotificationPermission = needs)
    }

    fun refreshBatteryNudge() {
        viewModelScope.launch {
            val dismissed = prefs.batteryNudgeDismissed.first()
            val app = getApplication<Application>()
            val pm = app.getSystemService(PowerManager::class.java)
            val ignoring = pm?.isIgnoringBatteryOptimizations(app.packageName) == true
            _uiState.value = _uiState.value.copy(showBatteryNudge = !ignoring && !dismissed)
        }
    }

    fun onBoostLevelChange(level: Float) {
        val capped = effectiveMax(level)
        _uiState.value = _uiState.value.copy(boostLevel = capped)
        if (_uiState.value.boostEnabled) {
            BoostForegroundService.updateGain(getApplication(), capped)
        }
    }

    fun onBoostLevelChangeFinished(level: Float) {
        val capped = effectiveMax(level)
        _uiState.value = _uiState.value.copy(boostLevel = capped)
        viewModelScope.launch {
            prefs.setBoostLevel(capped)
        }
        if (_uiState.value.boostEnabled) {
            BoostForegroundService.updateGain(getApplication(), capped)
        }
    }

    fun applyPreset(percent: Float) {
        applyLevel(effectiveMax(percent), persist = true)
    }

    private fun applyLevel(level: Float, persist: Boolean) {
        val capped = effectiveMax(level)
        _uiState.value = _uiState.value.copy(boostLevel = capped)
        if (persist) {
            viewModelScope.launch { prefs.setBoostLevel(capped) }
        }
        if (_uiState.value.boostEnabled) {
            BoostForegroundService.updateGain(getApplication(), capped)
        }
    }

    private fun effectiveMax(level: Float): Float {
        val max = if (_uiState.value.softCap) BoostPreferences.SOFT_CAP_PERCENT else 100f
        return level.coerceIn(0f, max)
    }

    fun setBoostEnabled(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setBoostEnabled(enabled)
        }
        val app = getApplication<Application>()
        if (enabled) {
            _uiState.value = _uiState.value.copy(boostEnabled = true)
            startBoost(_uiState.value.boostLevel)
        } else {
            BoostForegroundService.stop(app)
            _uiState.value = _uiState.value.copy(boostEnabled = false)
        }
    }

    fun setSoftCap(enabled: Boolean) {
        viewModelScope.launch {
            prefs.setSoftCap(enabled)
        }
        _uiState.value = _uiState.value.copy(softCap = enabled)
        if (enabled && _uiState.value.boostLevel > BoostPreferences.SOFT_CAP_PERCENT) {
            applyLevel(BoostPreferences.SOFT_CAP_PERCENT, persist = true)
        }
    }

    fun maxVolumes() {
        val result = controller.maxAllVolumes()
        refreshStreamVolumes()
        _uiState.value = _uiState.value.copy(
            snackbar = SnackbarContent(
                text = if (result.allAllowed) {
                    "All volume streams set to maximum"
                } else {
                    "Some volumes were blocked, possibly by Do Not Disturb"
                },
                undoVolumes = result.previous
            )
        )
    }

    fun undoMaxVolumes(previous: Map<Int, Int>) {
        controller.restoreVolumes(previous)
        refreshStreamVolumes()
    }

    fun refreshStreamVolumes() {
        _uiState.value = _uiState.value.copy(streamVolumes = controller.getStreamVolumes())
    }

    fun setStreamVolumeFraction(stream: Int, fraction: Float) {
        val sv = _uiState.value.streamVolumes.find { it.stream == stream } ?: return
        setStreamVolume(stream, (fraction * sv.max).roundToInt())
    }

    fun adjustStreamVolume(stream: Int, delta: Int) {
        val current = _uiState.value.streamVolumes.find { it.stream == stream } ?: return
        setStreamVolume(stream, current.current + delta)
    }

    private fun setStreamVolume(stream: Int, volume: Int) {
        if (!controller.setStreamVolume(stream, volume)) {
            val label = LoudnessBoostController.streamLabel(stream)
            showSnackbar("$label volume was blocked, possibly by Do Not Disturb")
        }
        refreshStreamVolumes()
    }

    fun dismissBatteryNudge() {
        viewModelScope.launch {
            prefs.setBatteryNudgeDismissed(true)
        }
        _uiState.value = _uiState.value.copy(showBatteryNudge = false)
    }

    fun onResume() {
        refreshStreamVolumes()
        refreshBatteryNudge()
    }

    fun showSnackbar(message: String) {
        _uiState.value = _uiState.value.copy(snackbar = SnackbarContent(message))
    }

    fun clearSnackbar() {
        _uiState.value = _uiState.value.copy(snackbar = null)
    }

    fun onBoostFailed(message: String) {
        viewModelScope.launch {
            prefs.setBoostEnabled(false)
        }
        _uiState.value = _uiState.value.copy(
            boostEnabled = false,
            snackbar = SnackbarContent(message)
        )
    }
}
