# Test report and phone test plan

## Tested automatically (`./gradlew test`)

| Area | Tests |
| --- | --- |
| Room codes, invites, key derivation, encryption, replay protection, sessions | `ChannelTest`, `CryptoTest`, `SessionTest`, `WireTest` |
| Mesh: joining, loss, reconnecting, relaying, key renewal, 16 members | `MeshTest` (simulated network) |
| Four nodes over real UDP sockets, including a dropped link | `UdpIntegrationTest` |
| Floor control, jitter buffer, voice detection, adaptive bitrate | `FloorTest`, `AudioTest` |
| Opus round trip, bitrate, loss, corrupt packets | `OpusTest` (same C sources as in the APK) |
| Interface selection | `InterfaceTest` |
| Translations, settings and channel storage | `LocalizationTest`, `RepositoryTest` |
| Screens in both languages, large text, landscape, light theme, talk button | `ScreensTest`, `AppTest` |

`ScreensTest` runs for the debug build only, because the activity that hosts single screens is not part of release builds.

## Tested on an emulator (Android 12, x86_64, software emulation)

- The debug APK installs, starts and passes `AppFlowTest`: create a channel, switch the language, join by invite link, turn the radio on and off with the microphone staying closed, load the codec and use the Android Keystore.
- The minified release build, signed with a debug key, exchanged voice in both directions with a second peer on the host computer (`DeviceVoiceTest`). The app showed who was talking and had an active playback track. While the talk button was held, the app sent Opus frames that the peer decrypted and decoded.
- When the emulator's audio service crashed, the app stayed alive, showed the microphone error and kept its connection.

The emulator has no real microphone or speaker, so this proves the data path, not how voice sounds. It is also far slower than a phone, so nothing about latency was derived from it.

To repeat the voice exchange, turn the radio on in a channel without a password, then:

```bash
adb emu redir add udp:47630:47630
```

```bash
./gradlew :audio:testDebugUnitTest --tests '*DeviceVoiceTest' -Proadlink.room=XXXX-XXXX-XXXX -i
```

Hold the talk button when the test asks for it. For a phone on the same Wi-Fi leave out the first command and add `-Proadlink.host=<phone address>`.

## Implemented, not tested: needs phones

Wi-Fi Direct, mDNS and beacon discovery between devices, hotspot use, Bluetooth links, headsets and their buttons, echo and noise processing, real microphones and speakers, QR scanning with a camera, phone-call interruptions, long screen-off sessions, battery use, range, and latency.

## Phone test plan

Use at least two phones, ideally of different makes, and three or more for group tests. Mobile data off.

- [ ] Same Wi-Fi: phones find each other; talk both ways
- [ ] Hotspot of one phone: same
- [ ] Wi-Fi Direct, automatic role, two phones on Android 10 or newer: connect without a dialog
- [ ] Wi-Fi Direct, one host, two or more joining
- [ ] Wi-Fi Direct with an Android 9 phone
- [ ] Bluetooth between paired phones
- [ ] Wrong password shows the password message
- [ ] Two people press at the same time: one gets the floor, the other hears the busy tone
- [ ] Walk out of range and back: reconnects without touching the phone
- [ ] Tap mode and hands-free mode, quiet and in wind
- [ ] Bluetooth, wired and USB headset: plugged in before and during use; button toggles talking
- [ ] Incoming call: voice stops, then returns afterwards
- [ ] Music playing: gets quieter while someone talks
- [ ] Screen off for 60 minutes: still receives; note battery use
- [ ] Android's microphone indicator is off whenever the app says the microphone is closed
- [ ] Turning the radio off ends the notification and all connections
- [ ] Latency: record both phones with a third device and measure the distance between claps
- [ ] Range: note distance and surroundings where voice breaks up
