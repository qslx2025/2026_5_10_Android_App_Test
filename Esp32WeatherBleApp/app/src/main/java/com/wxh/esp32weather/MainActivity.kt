package com.wxh.esp32weather

import android.Manifest
import android.bluetooth.BluetoothAdapter
import android.content.Intent
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.weight
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SmallTopAppBar
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.wxh.esp32weather.ui.theme.Esp32WeatherBleAppTheme

class MainActivity : ComponentActivity() {
    private val viewModel: BleWeatherViewModel by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        setContent {
            Esp32WeatherBleAppTheme {
                val uiState by viewModel.uiState.collectAsStateWithLifecycle()
                val permissionLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.RequestMultiplePermissions()
                ) {
                    viewModel.refreshEnvironment()
                }
                val bluetoothLauncher = rememberLauncherForActivityResult(
                    contract = ActivityResultContracts.StartActivityForResult()
                ) {
                    viewModel.refreshEnvironment()
                }

                LaunchedEffect(Unit) {
                    viewModel.refreshEnvironment()
                }

                WeatherAppScreen(
                    state = uiState,
                    onRequestPermissions = {
                        permissionLauncher.launch(requiredPermissions())
                    },
                    onRequestBluetooth = {
                        bluetoothLauncher.launch(Intent(BluetoothAdapter.ACTION_REQUEST_ENABLE))
                    },
                    onStartScan = viewModel::startScan,
                    onStopScan = viewModel::stopScan,
                    onConnect = viewModel::connect,
                    onDisconnect = viewModel::disconnect,
                    onRefreshWeather = viewModel::refreshWeather,
                    onRequestWeather = viewModel::requestWeather,
                    onPing = viewModel::ping
                )
            }
        }
    }
}

private fun requiredPermissions(): Array<String> {
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        arrayOf(
            Manifest.permission.BLUETOOTH_SCAN,
            Manifest.permission.BLUETOOTH_CONNECT
        )
    } else {
        arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WeatherAppScreen(
    state: BleWeatherUiState,
    onRequestPermissions: () -> Unit,
    onRequestBluetooth: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onConnect: (DiscoveredBleDevice) -> Unit,
    onDisconnect: () -> Unit,
    onRefreshWeather: () -> Unit,
    onRequestWeather: () -> Unit,
    onPing: () -> Unit
) {
    Scaffold(
        topBar = {
            SmallTopAppBar(
                title = {
                    Text("ESP32 Weather BLE")
                }
            )
        }
    ) { innerPadding ->
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
                .padding(innerPadding)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                StatusPanel(
                    bluetoothEnabled = state.bluetoothEnabled,
                    permissionsGranted = state.permissionsGranted,
                    connectionState = state.connectionState,
                    authorized = state.isAuthorized,
                    connectedName = state.connectedDevice?.name ?: "None"
                )
            }

            item {
                ActionPanel(
                    state = state,
                    onRequestPermissions = onRequestPermissions,
                    onRequestBluetooth = onRequestBluetooth,
                    onStartScan = onStartScan,
                    onStopScan = onStopScan,
                    onDisconnect = onDisconnect,
                    onRefreshWeather = onRefreshWeather,
                    onRequestWeather = onRequestWeather,
                    onPing = onPing
                )
            }

            item {
                WeatherPanel(state.weather, state.errorMessage)
            }

            item {
                Text(
                    text = "Nearby Devices",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            if (state.discoveredDevices.isEmpty()) {
                item {
                    PanelContainer {
                        Text("No device yet. Start scan and look for esp32_TQ.")
                    }
                }
            } else {
                items(state.discoveredDevices, key = { it.address }) { device ->
                    DeviceRow(
                        device = device,
                        connectedAddress = state.connectedDevice?.address,
                        onConnect = onConnect
                    )
                }
            }

            item {
                Text(
                    text = "BLE Log",
                    style = MaterialTheme.typography.titleMedium
                )
            }

            item {
                LogPanel(state.logs)
            }
        }
    }
}

@Composable
private fun StatusPanel(
    bluetoothEnabled: Boolean,
    permissionsGranted: Boolean,
    connectionState: String,
    authorized: Boolean,
    connectedName: String
) {
    PanelContainer {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Device: $connectedName", style = MaterialTheme.typography.titleMedium)
            Text("Bluetooth: ${if (bluetoothEnabled) "On" else "Off"}")
            Text("Permission: ${if (permissionsGranted) "Granted" else "Missing"}")
            Text("State: $connectionState")
            Text("Auth: ${if (authorized) "OK" else "Pending"}")
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ActionPanel(
    state: BleWeatherUiState,
    onRequestPermissions: () -> Unit,
    onRequestBluetooth: () -> Unit,
    onStartScan: () -> Unit,
    onStopScan: () -> Unit,
    onDisconnect: () -> Unit,
    onRefreshWeather: () -> Unit,
    onRequestWeather: () -> Unit,
    onPing: () -> Unit
) {
    PanelContainer {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Controls", style = MaterialTheme.typography.titleMedium)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                if (!state.permissionsGranted) {
                    Button(onClick = onRequestPermissions) {
                        Text("Grant Permission")
                    }
                }

                if (!state.bluetoothEnabled) {
                    Button(onClick = onRequestBluetooth) {
                        Text("Enable Bluetooth")
                    }
                }

                Button(
                    onClick = onStartScan,
                    enabled = state.permissionsGranted && state.bluetoothEnabled && !state.isScanning
                ) {
                    Text("Start Scan")
                }

                OutlinedButton(
                    onClick = onStopScan,
                    enabled = state.isScanning
                ) {
                    Text("Stop Scan")
                }

                OutlinedButton(
                    onClick = onDisconnect,
                    enabled = state.connectedDevice != null
                ) {
                    Text("Disconnect")
                }

                OutlinedButton(
                    onClick = onRequestWeather,
                    enabled = state.isAuthorized
                ) {
                    Text("GET")
                }

                OutlinedButton(
                    onClick = onRefreshWeather,
                    enabled = state.isAuthorized
                ) {
                    Text("REFRESH")
                }

                OutlinedButton(
                    onClick = onPing,
                    enabled = state.connectedDevice != null
                ) {
                    Text("PING")
                }
            }
        }
    }
}

@Composable
private fun WeatherPanel(
    weather: WeatherSnapshot?,
    errorMessage: String?
) {
    PanelContainer {
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Weather", style = MaterialTheme.typography.titleMedium)

            if (weather == null) {
                Text("No weather yet. Connect and authenticate first.")
            } else if (!weather.error.isNullOrEmpty()) {
                Text("Error: ${weather.error}", color = MaterialTheme.colorScheme.error)
            } else {
                Text("City: ${weather.city.ifEmpty { "--" }}")
                Text("Weather: ${weather.weather.ifEmpty { "--" }}")
                Text("Temperature: ${weather.temperature.ifEmpty { "--" }} C")
                Text("Updated: ${weather.updateTime.ifEmpty { "--" }}")
            }

            if (!errorMessage.isNullOrEmpty() && weather?.error != errorMessage) {
                Text("Status: $errorMessage", color = MaterialTheme.colorScheme.error)
            }
        }
    }
}

@Composable
private fun DeviceRow(
    device: DiscoveredBleDevice,
    connectedAddress: String?,
    onConnect: (DiscoveredBleDevice) -> Unit
) {
    val isConnected = device.address == connectedAddress
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .clickable { onConnect(device) },
        shape = MaterialTheme.shapes.medium,
        tonalElevation = if (isConnected) 4.dp else 1.dp,
        color = if (isConnected) MaterialTheme.colorScheme.secondaryContainer else MaterialTheme.colorScheme.surfaceVariant
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .width(10.dp)
                    .height(10.dp)
                    .background(
                        color = if (isConnected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline,
                        shape = RectangleShape
                    )
            )
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(device.name, style = MaterialTheme.typography.titleSmall)
                Text(device.address, style = MaterialTheme.typography.bodySmall)
            }
            Text("RSSI ${device.rssi}")
        }
    }
}

@Composable
private fun LogPanel(logs: List<String>) {
    PanelContainer {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            if (logs.isEmpty()) {
                Text("No log yet.")
            } else {
                logs.takeLast(16).forEach { line ->
                    Text(
                        text = line,
                        style = MaterialTheme.typography.bodySmall,
                        fontFamily = FontFamily.Monospace
                    )
                }
            }
        }
    }
}

@Composable
private fun PanelContainer(content: @Composable () -> Unit) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        tonalElevation = 2.dp,
        shadowElevation = 0.dp,
        color = MaterialTheme.colorScheme.surface
    ) {
        Column(modifier = Modifier.padding(16.dp)) {
            content()
        }
    }
}
