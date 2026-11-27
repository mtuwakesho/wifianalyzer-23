# WiFi Analyzer

A small Android Wi-Fi survey app built with Kotlin and Jetpack Compose. It shows nearby access points, signal strength, security type, frequency band, channel, and an at-a-glance channel overlap chart.

## Build

Open this folder in Android Studio or build with Gradle 8.9 and JDK 17:

```sh
gradle assembleDebug
```

The debug APK is written to `app/build/outputs/apk/debug/app-debug.apk`. The GitHub Actions workflow at `.github/workflows/build.yml` builds and uploads that APK for pushes to `main`, pull requests, and manual runs.

## Permissions and scan behavior

The app asks for precise location access because Android protects Wi-Fi scan results as location-sensitive data. Location services must also be enabled on the device. The app does not request internet access or transmit scan data.

Android controls how often third-party apps can start Wi-Fi scans. If a scan is throttled, the app reports that it is showing the most recent results returned by the device.
