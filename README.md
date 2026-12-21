<img src="assets/icon.svg" width="64" height="64" alt="Skippy icon">

# Skippy — YouTube Ad Auto-Skipper (Android)

A lightweight, 100% offline Android app that automatically taps YouTube's **Skip** button the instant it appears — with zero user input, no AI assistant, no ads, and no internet permission.

## Features

- **Instant Auto-Skip**: Uses an Android `AccessibilityService` scoped strictly to `com.google.android.youtube` to detect and tap the Skip button automatically.
- **Resilient Detection**: Handles both classic YouTube resource IDs (`skip_ad_button*`) and modern Litho `"Skip"` / `"Skip ad"` buttons across multiple languages, with gesture-tap fallback when YouTube ignores `ACTION_CLICK`.
- **Smart Countdown Awareness**: Never misfires during `"5...4...3"` countdowns, non-skippable ads, dialogs, or home-feed cards.
- **Optional Auto-Mute During Ads**: Off by default; optionally mutes media audio during ads and automatically restores it when your video resumes.
- **Zero Bloat & Private**: Requests **no `INTERNET` permission** — everything runs locally on-device.

## Installing the APK

1. Download or copy the built APK (`app/build/outputs/apk/release/app-release.apk` or `app/build/outputs/apk/debug/app-debug.apk`) to your Android phone (Android 8.0+ / API 26+).
2. Install the APK (allow "Install unknown apps" if prompted).
3. Open **Skippy** and tap **Open Accessibility Settings** to turn on **Skippy YouTube Ad Skipper**.
4. **Android 13+ note (sideloaded APKs)**: If Android says *"Restricted setting"* and grays out the toggle, tap **Open App Info** inside Skippy → tap **⋮** (top-right) → **Allow restricted settings**, then return to Accessibility Settings and enable Skippy.
5. Open YouTube — Skippy automatically skips ads as soon as the Skip button appears!

## Building from Source

```powershell
# Run unit tests
.\gradlew.bat testDebugUnitTest

# Build debug & release APKs
.\gradlew.bat assembleDebug assembleRelease
```
