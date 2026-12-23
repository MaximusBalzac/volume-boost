package com.maximus.volumeboost

import android.Manifest
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.material3.TopAppBarDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.maximus.volumeboost.ui.theme.VolumeBoostTheme
import com.maximus.volumeboost.ui.theme.successColor
import com.maximus.volumeboost.ui.theme.warningColor
import kotlin.math.roundToInt

class MainActivity : ComponentActivity() {

    companion object {
        const val ACTION_BOOST_FAILED = "com.maximus.volumeboost.BOOST_FAILED"
        const val EXTRA_ERROR = "error"
    }

    private val viewModel: BoostViewModel by viewModels()

    private val failureReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val msg = intent?.getStringExtra(EXTRA_ERROR)
                ?: "Could not enable boost on this device"
            viewModel.onBoostFailed(msg)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        // Volume keys adjust music here even when nothing is playing.
        volumeControlStream = AudioManager.STREAM_MUSIC

        val filter = IntentFilter(ACTION_BOOST_FAILED)
        ContextCompat.registerReceiver(
            this,
            failureReceiver,
            filter,
            ContextCompat.RECEIVER_NOT_EXPORTED
        )

        setContent {
            VolumeBoostTheme {
                VolumeBoostApp(viewModel = viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onResume()
    }

    override fun onDestroy() {
        try {
            unregisterReceiver(failureReceiver)
        } catch (_: IllegalArgumentException) {
        }
        super.onDestroy()
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun VolumeBoostApp(viewModel: BoostViewModel) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val context = LocalContext.current
    val permissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        viewModel.checkNotificationPermission()
    }

    val batteryLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.StartActivityForResult()
    ) {
        viewModel.refreshBatteryNudge()
    }

    LaunchedEffect(state.needsNotificationPermission) {
        if (state.needsNotificationPermission && Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            permissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        }
    }

    LaunchedEffect(state.snackbar) {
        state.snackbar?.let { content ->
            val result = snackbarHostState.showSnackbar(
                message = content.text,
                actionLabel = if (content.undoVolumes != null) "Undo" else null,
                duration = if (content.undoVolumes != null) SnackbarDuration.Long
                else SnackbarDuration.Short
            )
            viewModel.clearSnackbar()
            if (result == SnackbarResult.ActionPerformed && content.undoVolumes != null) {
                viewModel.undoMaxVolumes(content.undoVolumes)
            }
        }
    }

    val sliderMax = if (state.softCap) BoostPreferences.SOFT_CAP_PERCENT else 100f
    val gainDb = LoudnessBoostController.levelToDb(state.boostLevel)
    val highGain = state.boostLevel > BoostPreferences.SOFT_CAP_PERCENT

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            painterResource(R.drawable.ic_speaker),
                            contentDescription = null,
                            modifier = Modifier.padding(end = 8.dp)
                        )
                        Text("Volume Boost", fontWeight = FontWeight.Bold)
                    }
                },
                colors = TopAppBarDefaults.topAppBarColors(
                    containerColor = MaterialTheme.colorScheme.surface,
                    titleContentColor = MaterialTheme.colorScheme.onSurface
                )
            )
        },
        snackbarHost = { SnackbarHost(snackbarHostState) },
        containerColor = MaterialTheme.colorScheme.background
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .padding(horizontal = 20.dp)
                .verticalScroll(rememberScrollState()),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Spacer(Modifier.height(12.dp))

            // Status + enable toggle
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(20.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            if (state.boostEnabled) "Active" else "Inactive",
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (state.boostEnabled) successColor
                            else MaterialTheme.colorScheme.onSurface
                        )
                        Text(
                            when {
                                !state.boostEnabled -> "Turn on to make audio louder"
                                state.boostLevel.roundToInt() == 0 ->
                                    "Level is 0%, so nothing is boosted"
                                else -> "Making audio louder"
                            },
                            style = MaterialTheme.typography.bodyMedium,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.boostEnabled,
                        onCheckedChange = { viewModel.setBoostEnabled(it) }
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // Boost level
            Text(
                "Boost level",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "${state.boostLevel.roundToInt()}%",
                fontSize = 52.sp,
                fontWeight = FontWeight.Bold,
                color = if (highGain) warningColor else MaterialTheme.colorScheme.primary,
                textAlign = TextAlign.Center,
                modifier = Modifier.fillMaxWidth()
            )
            Text(
                String.format("~%.1f dB  (%d mB)", gainDb, LoudnessBoostController.levelToMb(state.boostLevel)),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            if (highGain) {
                Spacer(Modifier.height(6.dp))
                Text(
                    "Strong gain — clipping/distortion more likely",
                    style = MaterialTheme.typography.bodySmall,
                    color = warningColor,
                    fontWeight = FontWeight.Medium
                )
            }
            Spacer(Modifier.height(8.dp))
            Slider(
                value = state.boostLevel.coerceAtMost(sliderMax),
                onValueChange = { viewModel.onBoostLevelChange(it) },
                onValueChangeFinished = {
                    viewModel.onBoostLevelChangeFinished(state.boostLevel)
                },
                valueRange = 0f..sliderMax,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(48.dp)
                    .semantics { contentDescription = "Boost level" }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text("0%", color = MaterialTheme.colorScheme.onSurfaceVariant)
                Text(
                    "${sliderMax.roundToInt()}%",
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            Spacer(Modifier.height(12.dp))

            // Quick presets
            Text(
                "Quick presets",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                val presets = listOf(
                    "Off" to 0f,
                    "Mild" to 25f,
                    "Medium" to 50f,
                    "Strong" to 75f,
                    "Max" to 100f
                )
                presets.forEach { (label, value) ->
                    FilterChip(
                        selected = state.boostLevel.roundToInt() == value.roundToInt(),
                        enabled = value <= sliderMax,
                        onClick = { viewModel.applyPreset(value) },
                        label = { Text(label) },
                        colors = FilterChipDefaults.filterChipColors(
                            selectedContainerColor = MaterialTheme.colorScheme.primary,
                            selectedLabelColor = MaterialTheme.colorScheme.onPrimary
                        )
                    )
                }
            }

            Spacer(Modifier.height(16.dp))

            // Soft cap toggle
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            "Soft cap (60%)",
                            style = MaterialTheme.typography.bodyLarge,
                            fontWeight = FontWeight.Medium
                        )
                        Text(
                            "Limit boost to safer levels — optional, off by default",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                    Switch(
                        checked = state.softCap,
                        onCheckedChange = { viewModel.setSoftCap(it) }
                    )
                }
            }

            Spacer(Modifier.height(20.dp))

            // Per-stream volumes
            Text(
                "Stream volumes",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.SemiBold,
                modifier = Modifier.fillMaxWidth()
            )
            Spacer(Modifier.height(8.dp))
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surface
                )
            ) {
                Column(modifier = Modifier.padding(16.dp)) {
                    state.streamVolumes.forEach { sv ->
                        StreamVolumeRow(
                            label = LoudnessBoostController.streamLabel(sv.stream),
                            current = sv.current,
                            max = sv.max,
                            fraction = sv.fraction,
                            onFractionChange = {
                                viewModel.setStreamVolumeFraction(sv.stream, it)
                            },
                            onStep = { delta ->
                                viewModel.adjustStreamVolume(sv.stream, delta)
                            }
                        )
                        Spacer(Modifier.height(10.dp))
                    }
                    Button(
                        onClick = { viewModel.maxVolumes() },
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(48.dp),
                        shape = RoundedCornerShape(12.dp),
                        colors = ButtonDefaults.buttonColors(
                            containerColor = MaterialTheme.colorScheme.primary
                        )
                    ) {
                        Icon(
                            painterResource(R.drawable.ic_speaker),
                            contentDescription = null,
                            modifier = Modifier.size(22.dp)
                        )
                        Spacer(Modifier.size(8.dp))
                        Text("Max all", fontWeight = FontWeight.SemiBold)
                    }
                }
            }

            // Battery nudge
            if (state.showBatteryNudge) {
                Spacer(Modifier.height(20.dp))
                Card(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    colors = CardDefaults.cardColors(
                        containerColor = MaterialTheme.colorScheme.surfaceVariant
                    )
                ) {
                    Column(modifier = Modifier.padding(16.dp)) {
                        Row(verticalAlignment = Alignment.Top) {
                            Icon(
                                painterResource(R.drawable.ic_battery_alert),
                                contentDescription = null,
                                tint = warningColor,
                                modifier = Modifier.size(22.dp)
                            )
                            Spacer(Modifier.size(10.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    "Allow unrestricted battery",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.SemiBold
                                )
                                Text(
                                    "Some phones kill the boost service after reboot or in the background. Exempt Volume Boost from battery optimization so it can stay on.",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                    lineHeight = 18.sp
                                )
                            }
                            IconButton(
                                onClick = { viewModel.dismissBatteryNudge() },
                                modifier = Modifier.size(32.dp)
                            ) {
                                Icon(Icons.Filled.Close, contentDescription = "Dismiss")
                            }
                        }
                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Button(
                                onClick = {
                                    val pkg = context.packageName
                                    val intent = Intent(
                                        Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS
                                    ).apply {
                                        data = Uri.parse("package:$pkg")
                                    }
                                    try {
                                        batteryLauncher.launch(intent)
                                    } catch (_: Exception) {
                                        val fallback = Intent(
                                            Settings.ACTION_APPLICATION_DETAILS_SETTINGS
                                        ).apply {
                                            data = Uri.parse("package:$pkg")
                                        }
                                        batteryLauncher.launch(fallback)
                                    }
                                },
                                shape = RoundedCornerShape(10.dp)
                            ) {
                                Text("Open settings")
                            }
                            TextButton(onClick = { viewModel.dismissBatteryNudge() }) {
                                Text("Not now")
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(20.dp))

            // Warning card
            Card(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(16.dp),
                colors = CardDefaults.cardColors(
                    containerColor = MaterialTheme.colorScheme.surfaceVariant
                )
            ) {
                Row(
                    modifier = Modifier.padding(16.dp),
                    verticalAlignment = Alignment.Top
                ) {
                    Icon(
                        Icons.Filled.Warning,
                        contentDescription = null,
                        tint = warningColor,
                        modifier = Modifier
                            .size(22.dp)
                            .padding(top = 2.dp)
                    )
                    Spacer(Modifier.size(12.dp))
                    Text(
                        "High boost can distort or clip audio. Without root, apps cannot exceed your speaker’s hardware maximum — this uses digital gain (LoudnessEnhancer) plus system volume streams. Add the Quick Settings tile for one-tap toggle.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        lineHeight = 18.sp
                    )
                }
            }

            Spacer(Modifier.height(28.dp))
            Text(
                "No ads · No tracking · Offline",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(4.dp))
            Text(
                "Volume Boost ${BuildConfig.VERSION_NAME}",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(24.dp))
        }
    }
}

@Composable
private fun StreamVolumeRow(
    label: String,
    current: Int,
    max: Int,
    fraction: Float,
    onFractionChange: (Float) -> Unit,
    onStep: (Int) -> Unit
) {
    Column(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                label,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.Medium
            )
            Text(
                "$current / $max",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier.fillMaxWidth()
        ) {
            IconButton(
                onClick = { onStep(-1) },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(painterResource(R.drawable.ic_remove), contentDescription = "Decrease $label")
            }
            Slider(
                value = fraction,
                onValueChange = onFractionChange,
                modifier = Modifier
                    .weight(1f)
                    .semantics { contentDescription = "$label volume" }
            )
            IconButton(
                onClick = { onStep(1) },
                modifier = Modifier.size(36.dp)
            ) {
                Icon(Icons.Filled.Add, contentDescription = "Increase $label")
            }
        }
    }
}
