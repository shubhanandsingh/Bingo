# Bingo LAN Android (Host + Play in One APK)

This Android project embeds your exact Bingo LAN multiplayer server (ported from Python `aiohttp` to Kotlin **Ktor CIO**) and serves your `index.html` inside an in-app **WebView** while simultaneously hosting it on port `8080` for friends on the same Wi-Fi or Mobile Hotspot.

## How to Build the APK

### Option 1: Build in the Cloud via GitHub (No Android Studio Required)
1. Create a new repository on GitHub and upload all files from this ZIP.
2. Go to the **Actions** tab -> click **Build Android APK** -> **Run workflow**.
3. Wait ~2-3 minutes, then download **BingoLan-APK** (`app-debug.apk`) from the Artifacts section and install it on your Android phone.

### Option 2: Build Locally in Android Studio
1. Open the extracted `BingoLanAndroid` folder in **Android Studio**.
2. Wait for Gradle Sync to finish.
3. Click **Build -> Build Bundle(s) / APK(s) -> Build APK(s)**.
4. Copy `app/build/outputs/apk/debug/app-debug.apk` to your phone and install it.

## How to Play
1. Turn on your Android phone's **Mobile Hotspot** (or connect all phones to the same Wi-Fi).
2. Open the **Bingo LAN** app on the host phone.
3. Tap **IP** (if you turned on Hotspot after opening the app) and share the `http://192.168.x.x:8080` URL shown at the top bar.
4. Friends open that URL in Chrome/Safari on their phones—they don't even need the APK—while you play right inside the app!
