package com.wxh.esp32weather

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update

data class BleWeatherUiState(
    val bluetoothEnabled: Boolean = false,
    val permissionsGranted: Boolean = false,
    val isScanning: Boolean = false,
    val connectionState: String = "Idle",
    val isAuthorized: Boolean = false,
    val connectedDevice: DiscoveredBleDevice? = null,
    val discoveredDevices: List<DiscoveredBleDevice> = emptyList(),
    val weather: WeatherSnapshot? = null,
    val logs: List<String> = emptyList(),
    val errorMessage: String? = null
)

class BleWeatherViewModel(application: Application) : AndroidViewModel(application), BleWeatherListener {
    private val bleManager = BleWeatherManager(application.applicationContext, this)
    private val _uiState = MutableStateFlow(
        BleWeatherUiState(
            bluetoothEnabled = bleManager.isBluetoothEnabled,
            permissionsGranted = bleManager.hasRequiredPermissions()
        )
    )
    val uiState: StateFlow<BleWeatherUiState> = _uiState.asStateFlow()

    fun refreshEnvironment() {
        _uiState.update {
            it.copy(
                bluetoothEnabled = bleManager.isBluetoothEnabled,
                permissionsGranted = bleManager.hasRequiredPermissions()
            )
        }
    }

    fun startScan() {
        refreshEnvironment()
        if (!uiState.value.permissionsGranted || !uiState.value.bluetoothEnabled) {
            return
        }

        _uiState.update {
            it.copy(
                discoveredDevices = emptyList(),
                errorMessage = null
            )
        }
        bleManager.startScan()
    }

    fun stopScan() {
        bleManager.stopScan()
    }

    fun connect(device: DiscoveredBleDevice) {
        _uiState.update {
            it.copy(
                errorMessage = null,
                weather = it.weather
            )
        }
        bleManager.connect(device)
    }

    fun disconnect() {
        bleManager.disconnect()
    }

    fun refreshWeather() {
        bleManager.refreshWeather()
    }

    fun requestWeather() {
        bleManager.requestWeather()
    }

    fun ping() {
        bleManager.ping()
    }

    override fun onCleared() {
        bleManager.disconnect()
        super.onCleared()
    }

    override fun onLog(message: String) {
        _uiState.update { state ->
            val nextLogs = (state.logs + message).takeLast(60)
            state.copy(logs = nextLogs)
        }
    }

    override fun onScanStateChanged(scanning: Boolean) {
        _uiState.update {
            it.copy(
                isScanning = scanning,
                connectionState = if (scanning) "Scanning" else it.connectionState
            )
        }
    }

    override fun onDeviceFound(device: DiscoveredBleDevice) {
        _uiState.update { state ->
            val merged = (state.discoveredDevices + device)
                .groupBy { it.address }
                .map { entry -> entry.value.maxByOrNull { it.rssi } ?: entry.value.first() }
                .sortedWith(
                    compareByDescending<DiscoveredBleDevice> { it.name.equals("esp32_TQ", ignoreCase = true) }
                        .thenByDescending { it.rssi }
                )

            state.copy(discoveredDevices = merged)
        }
    }

    override fun onConnectionStateChanged(state: String, device: DiscoveredBleDevice?) {
        _uiState.update {
            it.copy(
                connectionState = state,
                connectedDevice = device,
                isScanning = false
            )
        }
    }

    override fun onAuthorizationChanged(authorized: Boolean) {
        _uiState.update {
            it.copy(
                isAuthorized = authorized,
                connectionState = if (authorized) "Authorized" else it.connectionState
            )
        }

        if (authorized) {
            bleManager.requestWeather()
        }
    }

    override fun onWeatherUpdated(weather: WeatherSnapshot) {
        _uiState.update {
            it.copy(
                weather = weather,
                errorMessage = weather.error
            )
        }
    }

    override fun onError(message: String) {
        _uiState.update {
            it.copy(errorMessage = message)
        }
        onLog("! $message")
    }
}
