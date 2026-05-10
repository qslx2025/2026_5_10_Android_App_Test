package com.wxh.esp32weather

import android.Manifest
import android.annotation.SuppressLint
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothGatt
import android.bluetooth.BluetoothGattCallback
import android.bluetooth.BluetoothGattCharacteristic
import android.bluetooth.BluetoothGattDescriptor
import android.bluetooth.BluetoothGattService
import android.bluetooth.BluetoothManager
import android.bluetooth.le.BluetoothLeScanner
import android.bluetooth.le.ScanCallback
import android.bluetooth.le.ScanFilter
import android.bluetooth.le.ScanResult
import android.bluetooth.le.ScanSettings
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.ParcelUuid
import androidx.core.content.ContextCompat
import java.nio.charset.StandardCharsets
import java.util.UUID

private val WEATHER_SERVICE_UUID: UUID = UUID.fromString("6E400001-B5A3-F393-E0A9-E50E24DCCA9E")
private val WEATHER_RX_UUID: UUID = UUID.fromString("6E400002-B5A3-F393-E0A9-E50E24DCCA9E")
private val WEATHER_TX_UUID: UUID = UUID.fromString("6E400003-B5A3-F393-E0A9-E50E24DCCA9E")
private val CCCD_UUID: UUID = UUID.fromString("00002902-0000-1000-8000-00805F9B34FB")

data class DiscoveredBleDevice(
    val name: String,
    val address: String,
    val rssi: Int
)

data class WeatherSnapshot(
    val city: String = "",
    val weather: String = "",
    val temperature: String = "",
    val updateTime: String = "",
    val error: String? = null
)

interface BleWeatherListener {
    fun onLog(message: String)
    fun onScanStateChanged(scanning: Boolean)
    fun onDeviceFound(device: DiscoveredBleDevice)
    fun onConnectionStateChanged(state: String, device: DiscoveredBleDevice?)
    fun onAuthorizationChanged(authorized: Boolean)
    fun onWeatherUpdated(weather: WeatherSnapshot)
    fun onError(message: String)
}

class BleWeatherManager(
    private val context: Context,
    private val listener: BleWeatherListener
) {
    private val mainHandler = Handler(Looper.getMainLooper())
    private val bluetoothManager = context.getSystemService(BluetoothManager::class.java)
    private val bluetoothAdapter: BluetoothAdapter? = bluetoothManager?.adapter
    private val weatherParser = WeatherProtocolParser(listener)

    private var scanner: BluetoothLeScanner? = null
    private var currentGatt: BluetoothGatt? = null
    private var connectedDevice: DiscoveredBleDevice? = null
    private var txCharacteristic: BluetoothGattCharacteristic? = null
    private var rxCharacteristic: BluetoothGattCharacteristic? = null

    val isBluetoothEnabled: Boolean
        get() = bluetoothAdapter?.isEnabled == true

    fun hasRequiredPermissions(): Boolean {
        val permissions = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            arrayOf(
                Manifest.permission.BLUETOOTH_SCAN,
                Manifest.permission.BLUETOOTH_CONNECT
            )
        } else {
            arrayOf(Manifest.permission.ACCESS_FINE_LOCATION)
        }

        return permissions.all { permission ->
            ContextCompat.checkSelfPermission(context, permission) == PackageManager.PERMISSION_GRANTED
        }
    }

    @SuppressLint("MissingPermission")
    fun startScan() {
        if (!hasRequiredPermissions() || !isBluetoothEnabled) {
            return
        }

        val adapter = bluetoothAdapter ?: return
        scanner = adapter.bluetoothLeScanner
        if (scanner == null) {
            listener.onError("BLE scanner unavailable")
            return
        }

        listener.onScanStateChanged(true)
        listener.onLog("Scanning for esp32_TQ")

        val filters = listOf(
            ScanFilter.Builder()
                .setServiceUuid(ParcelUuid(WEATHER_SERVICE_UUID))
                .build()
        )
        val settings = ScanSettings.Builder()
            .setScanMode(ScanSettings.SCAN_MODE_LOW_LATENCY)
            .build()

        scanner?.startScan(filters, settings, scanCallback)
    }

    @SuppressLint("MissingPermission")
    fun stopScan() {
        scanner?.stopScan(scanCallback)
        listener.onScanStateChanged(false)
    }

    @SuppressLint("MissingPermission")
    fun connect(device: DiscoveredBleDevice) {
        if (!hasRequiredPermissions()) {
            listener.onError("Bluetooth permission missing")
            return
        }

        stopScan()
        disconnect()

        val target = bluetoothAdapter?.getRemoteDevice(device.address)
        if (target == null) {
            listener.onError("Device not found: ${device.address}")
            return
        }

        connectedDevice = device
        listener.onConnectionStateChanged("Connecting", device)
        listener.onLog("Connecting to ${device.name} (${device.address})")
        currentGatt = target.connectGatt(context, false, gattCallback, BluetoothDevice.TRANSPORT_LE)
    }

    @SuppressLint("MissingPermission")
    fun disconnect() {
        txCharacteristic = null
        rxCharacteristic = null
        weatherParser.reset()
        currentGatt?.disconnect()
        currentGatt?.close()
        currentGatt = null
        connectedDevice = null
        listener.onAuthorizationChanged(false)
        listener.onConnectionStateChanged("Disconnected", null)
    }

    fun requestWeather() {
        writeCommand("GET")
    }

    fun refreshWeather() {
        writeCommand("REFRESH")
    }

    fun ping() {
        writeCommand("PING")
    }

    @SuppressLint("MissingPermission")
    private fun enableNotifications(gatt: BluetoothGatt, characteristic: BluetoothGattCharacteristic) {
        gatt.setCharacteristicNotification(characteristic, true)
        val descriptor = characteristic.getDescriptor(CCCD_UUID)
        if (descriptor == null) {
            listener.onError("Notify descriptor missing")
            return
        }

        descriptor.value = BluetoothGattDescriptor.ENABLE_NOTIFICATION_VALUE
        gatt.writeDescriptor(descriptor)
    }

    @SuppressLint("MissingPermission")
    private fun writeCommand(command: String) {
        val gatt = currentGatt
        val characteristic = rxCharacteristic

        if (gatt == null || characteristic == null) {
            listener.onError("Write characteristic unavailable")
            return
        }

        listener.onLog("> $command")
        val payload = command.toByteArray(StandardCharsets.UTF_8)

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            gatt.writeCharacteristic(characteristic, payload, BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT)
        } else {
            characteristic.writeType = BluetoothGattCharacteristic.WRITE_TYPE_DEFAULT
            characteristic.value = payload
            gatt.writeCharacteristic(characteristic)
        }
    }

    private fun postToMain(block: () -> Unit) {
        if (Looper.myLooper() == Looper.getMainLooper()) {
            block()
        } else {
            mainHandler.post(block)
        }
    }

    private val scanCallback = object : ScanCallback() {
        override fun onScanResult(callbackType: Int, result: ScanResult) {
            val device = result.device
            val name = device.name ?: result.scanRecord?.deviceName ?: "Unknown BLE Device"
            val discovered = DiscoveredBleDevice(
                name = name,
                address = device.address ?: return,
                rssi = result.rssi
            )

            postToMain {
                listener.onDeviceFound(discovered)
            }
        }

        override fun onScanFailed(errorCode: Int) {
            postToMain {
                listener.onScanStateChanged(false)
                listener.onError("BLE scan failed: $errorCode")
            }
        }
    }

    private val gattCallback = object : BluetoothGattCallback() {
        @SuppressLint("MissingPermission")
        override fun onConnectionStateChange(gatt: BluetoothGatt, status: Int, newState: Int) {
            when (newState) {
                BluetoothGatt.STATE_CONNECTED -> {
                    postToMain {
                        listener.onConnectionStateChanged("Connected", connectedDevice)
                        listener.onLog("GATT connected, discovering services")
                    }
                    gatt.discoverServices()
                }

                BluetoothGatt.STATE_DISCONNECTED -> {
                    txCharacteristic = null
                    rxCharacteristic = null
                    weatherParser.reset()
                    gatt.close()
                    if (currentGatt === gatt) {
                        currentGatt = null
                    }
                    postToMain {
                        listener.onAuthorizationChanged(false)
                        listener.onConnectionStateChanged("Disconnected", null)
                        listener.onLog("GATT disconnected")
                    }
                }
            }
        }

        override fun onServicesDiscovered(gatt: BluetoothGatt, status: Int) {
            val service: BluetoothGattService? = gatt.getService(WEATHER_SERVICE_UUID)
            val tx = service?.getCharacteristic(WEATHER_TX_UUID)
            val rx = service?.getCharacteristic(WEATHER_RX_UUID)

            if (service == null || tx == null || rx == null) {
                postToMain {
                    listener.onError("Expected BLE service or characteristics missing")
                }
                return
            }

            txCharacteristic = tx
            rxCharacteristic = rx

            postToMain {
                listener.onConnectionStateChanged("Subscribing", connectedDevice)
                listener.onLog("Subscribing to weather notifications")
            }
            enableNotifications(gatt, tx)
        }

        override fun onDescriptorWrite(
            gatt: BluetoothGatt,
            descriptor: BluetoothGattDescriptor,
            status: Int
        ) {
            if (descriptor.uuid == CCCD_UUID) {
                postToMain {
                    listener.onLog("Notify enabled, sending auth")
                }
                writeCommand("AUTH:12345678")
            }
        }

        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic,
            value: ByteArray
        ) {
            if (characteristic.uuid != WEATHER_TX_UUID) {
                return
            }

            val chunk = value.toString(StandardCharsets.UTF_8)
            postToMain {
                weatherParser.consume(chunk)
            }
        }

        @Suppress("DEPRECATION")
        override fun onCharacteristicChanged(
            gatt: BluetoothGatt,
            characteristic: BluetoothGattCharacteristic
        ) {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                return
            }

            val bytes = characteristic.value ?: return
            if (characteristic.uuid != WEATHER_TX_UUID) {
                return
            }

            val chunk = bytes.toString(StandardCharsets.UTF_8)
            postToMain {
                weatherParser.consume(chunk)
            }
        }
    }
}

private class WeatherProtocolParser(
    private val listener: BleWeatherListener
) {
    private val buffer = StringBuilder()
    private var city = ""
    private var weather = ""
    private var temperature = ""
    private var update = ""

    fun consume(chunk: String) {
        if (chunk.isEmpty()) {
            return
        }

        buffer.append(chunk)

        while (true) {
            val newlineIndex = buffer.indexOf("\n")
            if (newlineIndex < 0) {
                return
            }

            val line = buffer.substring(0, newlineIndex).trim()
            buffer.delete(0, newlineIndex + 1)
            if (line.isNotEmpty()) {
                handleLine(line)
            }
        }
    }

    fun reset() {
        buffer.clear()
        city = ""
        weather = ""
        temperature = ""
        update = ""
    }

    private fun handleLine(line: String) {
        listener.onLog("< $line")

        when {
            line == "BEGIN" -> {
                city = ""
                weather = ""
                temperature = ""
                update = ""
            }

            line.startsWith("CITY:") -> city = line.removePrefix("CITY:")
            line.startsWith("WEATHER:") -> weather = line.removePrefix("WEATHER:")
            line.startsWith("TEMP:") -> temperature = line.removePrefix("TEMP:").removeSuffix("C")
            line.startsWith("UPDATE:") -> update = line.removePrefix("UPDATE:")
            line == "AUTH_OK" -> listener.onAuthorizationChanged(true)
            line == "AUTH_REQUIRED" -> {
                listener.onAuthorizationChanged(false)
                listener.onError("Authentication required")
            }

            line == "PONG" -> Unit
            line == "REFRESHING" -> Unit
            line.startsWith("ERROR:") -> {
                val message = line.removePrefix("ERROR:")
                listener.onWeatherUpdated(WeatherSnapshot(error = message))
                listener.onError(message)
            }

            line == "END" -> {
                listener.onWeatherUpdated(
                    WeatherSnapshot(
                        city = city,
                        weather = weather,
                        temperature = temperature,
                        updateTime = update
                    )
                )
            }
        }
    }
}
