# ESP32 Weather BLE App

An Android 16 friendly BLE client for the `esp32_TQ` device from this workspace.

## What it does

- Scans for the ESP32 BLE weather device
- Connects and subscribes to notifications
- Sends `AUTH:12345678` automatically
- Requests weather data with `GET`
- Supports manual refresh with `REFRESH`
- Shows logs so BLE debugging stays visible

## Open in Android Studio

1. Open the `Esp32WeatherBleApp` folder in Android Studio.
2. Let Android Studio install the missing SDK packages if prompted.
3. Use a real Android phone with BLE enabled.

## Build on GitHub

The workflow file lives at `.github/workflows/android-debug-apk.yml`.

Once the project is pushed to GitHub, open the `Actions` tab and run the workflow.
It uploads a debug APK artifact named `esp32-weather-debug-apk`.

