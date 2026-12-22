# Known limitations

## Not yet verified on real phones

ROADLINK was built and tested without physical phones. Everything that depends on radio hardware, a real microphone, a headset or a phone maker's battery management is implemented but unproven. [TESTING.md](TESTING.md) lists what was tested, and how to test the rest.

## Range and latency

- Range depends on phones, antennas, terrain and traffic. Nothing here extends the range of Wi-Fi or Bluetooth. Between moving vehicles expect gaps as soon as distance or obstacles grow.
- End-to-end latency has not been measured, so no figure is claimed. Bluetooth headsets add their own delay, which an app cannot remove.
- Relaying works over one hop. It is not a long chain of phones.

## Wi-Fi Direct

- Phones using the automatic role can form two separate groups when several start at once. For three or more phones choose one *Host* and set the others to *Join*.
- If the host leaves, its group ends. In automatic mode the others form a new one, which interrupts voice.
- Android 9 cannot join by name. There the host's phone asks to accept each connection.
- Many phones limit a Wi-Fi Direct group to fewer than 8 members, and some cannot use Wi-Fi and Wi-Fi Direct at once. A hotspot is the more dependable choice for large groups.
- Some access points block traffic between their clients ("client isolation"). ROADLINK cannot work around that.

## Bluetooth

- The Bluetooth link needs phones that are already paired in Android settings. It is meant for a few phones at close range.
- A Bluetooth headset and a Bluetooth phone link share the same radio, so quality may drop when both are used.
- Headset microphones usually switch the headset to telephone-quality audio. That is a property of the Bluetooth profile.

## Headsets and intercoms

- Standard wired, USB and Bluetooth headsets are supported through Android. ROADLINK does not connect to the proprietary mesh or intercom protocols of helmet intercoms; those are not public. Such a device works only as an ordinary Bluetooth headset.
- Headset buttons toggle talking with one press. Android does not report press and release reliably for them, so holding a headset button is not supported. Some headsets keep the button for themselves.

## Audio

- Echo cancellation, noise suppression and automatic gain come from the phone. Where the phone has none, the switch says so.
- Hands-free mode uses signal level and noise tracking. Strong wind or an open exhaust can open the microphone; raise the threshold or use the button.
- Voice is sampled at 16 kHz. That is wideband speech, not music quality.

## Security

- Everyone who knows the room code and password is trusted. A member could send under another member's name or relay wrongly on purpose. There is no way to expel someone other than creating a new channel.
- A room code alone protects well against strangers, but anyone who sees the QR code can join. Use a password when the code is shared publicly.
- Phones nearby can see that ROADLINK is used and the name chosen in the app. They cannot hear the voice.
- The implementation has not had an independent security audit.

## Android

- Some manufacturers stop background apps in spite of the foreground service. Excluding ROADLINK from battery optimisation helps.
- The radio must be turned on while the app is open. Android does not allow microphone sessions to start in the background.
- Future Android versions plan a separate permission for local network access. The app targets API 36, where it is not enforced.
- The debug APK is signed with a debug key and is not suited for app stores. Releases need your own key.
