# ROADLINK

Stay Connected. No Internet Required.

ROADLINK turns Android phones into walkie-talkies. Voice goes straight from phone to phone over Wi-Fi Direct, a shared Wi-Fi network, a phone hotspot, or Bluetooth as a fallback. There is no server, account or subscription. The interface is in English and Bahasa Indonesia.

Requires Android 9 (API 28) or newer. Automatic Wi-Fi Direct linking needs Android 10 or newer.

## Install

1. Copy `app-debug.apk` to the phone and open it. Allow "Install unknown apps" for the app you opened it with when Android asks. Or, with USB debugging on:

   ```bash
   adb install -r app/build/outputs/apk/debug/app-debug.apk
   ```

2. Open ROADLINK, enter a name and allow the permissions.
3. On the first phone: **Create channel**, then **Turn radio on**, then **Channels > Invite**.
4. On every other phone: **Scan QR code** (or type the room code), then **Turn radio on**.
5. When the radio screen shows the others as connected, hold the button and talk.

For a ride with three or more phones, set **Settings > Network > Wi-Fi Direct role** to *Host* on one phone and *Join* on the others. See [known limitations](docs/LIMITATIONS.md).

## Build

Needs JDK 17 or newer, the Android SDK (platform 36, build-tools 36.0.0, NDK 27.2.12479018, CMake 3.31.6), and `cmake`, a C compiler and JDK headers on the development machine for the codec tests.

```bash
echo "sdk.dir=/path/to/android-sdk" > local.properties
```

```bash
./gradlew clean
```

```bash
./gradlew test
```

```bash
./gradlew assembleDebug
```

The APK is written to `app/build/outputs/apk/debug/app-debug.apk`.

### Tests on a phone or emulator

```bash
./gradlew connectedDebugAndroidTest
```

### Release signing

`./gradlew assembleRelease` always works and gives an unsigned APK. To sign it, create a key and a `keystore.properties` file in the project root. Both are git-ignored and must stay private.

```properties
storeFile=release.jks
storePassword=...
keyAlias=roadlink
keyPassword=...
```

## Project layout

| Module | Contents |
| --- | --- |
| `core` | Pure Kotlin: channels and keys, packets, encryption, mesh, floor control, jitter buffer, voice detection |
| `audio` | Microphone, playback, routing, Opus (built from `third_party/opus-1.4`) |
| `connectivity` | Wi-Fi Direct, interface tracking, mDNS and beacon discovery, Bluetooth |
| `app` | Radio controller, foreground service, settings, Compose interface |

## Documents

- [Architecture](docs/ARCHITECTURE.md)
- [Known limitations](docs/LIMITATIONS.md)
- [Test report and phone test plan](docs/TESTING.md)
- [Localization checklist](docs/LOCALIZATION.md)
