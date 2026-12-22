# Architecture

## Layers

```
app            RadioScreen, DevicesScreen, ChannelsScreen, SettingsScreen, ...
               MainViewModel -> RadioController <- RadioService (foreground, notification, headset button)
               SettingsRepository, ChannelRepository (DataStore; channels sealed with an Android Keystore key)
audio          VoiceEngine (capture, playback, focus)   AudioRouter   Opus (JNI)
connectivity   LocalLinks   WifiDirect   NsdDiscovery   BeaconDiscovery   BluetoothTransport
core           MeshNode > MeshEngine > Session, FloorController, JitterBuffer, VoiceActivityDetector, ...
```

`core` has no Android dependency, so the protocol runs in plain JVM tests. `MeshEngine` is single-threaded and takes time and packets as input, which lets tests run a whole simulated network. `RadioController` is the only place where audio, mesh and connectivity meet. It publishes one `RadioState`; the interface, notification and headset button all read that state and call the same methods. Dependencies are wired by hand in `AppContainer`.

## Channels and keys

- A room code is 12 Crockford base-32 characters: 55 random bits and a check symbol that catches typing errors.
- PBKDF2-HMAC-SHA256 (120,000 rounds) turns code and optional password into a master key. HKDF derives separate keys for discovery, handshake, relaying and the Wi-Fi Direct group.
- A public tag is derived from the code alone. Phones on the same channel with different passwords can therefore tell the user about the password instead of failing silently.
- The QR code holds code, name and a "needs password" flag, never the password.
- No key ships with the app.

## Connection between two phones

1. Discovery finds an address: mDNS (`_roadlink._udp`), authenticated broadcast beacons on UDP 47631, or the known address of the Wi-Fi Direct host.
2. Handshake on UDP 47630: ephemeral P-256 ECDH, authenticated with a MAC under the channel's handshake key.
3. HKDF gives one ChaCha20-Poly1305 key per direction. A 1,024-packet window rejects replays. Keys are renewed every 30 minutes.

A phone's ID is random and changes every time the radio is turned on.

## Voice

Microphone > Android echo/noise/gain effects > 140 Hz high-pass > gain > Opus (16 kHz mono, 20 ms, in-band error correction) > one encryption per frame > one UDP packet per member.

Each speaker has a sender key that is handed out over the pairwise sessions and replaced when someone leaves. The frame is encrypted once and sent to each member by unicast. Wi-Fi multicast was rejected: access points send it at the lowest rate, without acknowledgement, and delay it for sleeping phones.

The receiver has an adaptive jitter buffer, uses Opus error correction for single lost frames and concealment for longer gaps. Receivers report loss once per second, and the speaker adapts bitrate and error-correction strength.

## Group

- Every phone connects to every other phone (full mesh), so there is no central server role above IP.
- If two members cannot reach each other, a member that reaches both relays the still-encrypted packets over one hop.
- The channel admits 8 phones. The protocol and tests go to 16; the constant is `RadioController.MAX_MEMBERS`.
- Floor control is distributed. A request carries a Lamport turn number; the lowest (turn, id) wins, so two people pressing at once resolve the same way everywhere. A silent holder loses the floor after a timeout.

## Choosing a link

Automatic mode runs local Wi-Fi/hotspot discovery and Wi-Fi Direct at the same time and tries paired Bluetooth phones after 45 seconds without anyone. For each member the first path that completes a handshake is used and kept while it works. A direct path replaces a relayed one; otherwise the link changes only when the current one fails. Every change shows a message naming the new link. A manually chosen mode is never left.

Wi-Fi Direct uses a group name and passphrase derived from the channel key, so on Android 10+ phones join without a system dialog. In automatic role each phone alternates between joining and hosting in random slots until they meet.

## Background

The foreground service has the types `microphone` and `connectedDevice`, a partial wake lock and a Wi-Fi lock. The microphone is opened only while transmitting, or while hands-free mode is on and someone is connected. The radio screen shows its real state, reported by the capture thread. Android does not restart the service after killing it, so a microphone session never starts by itself.

## Adding a transport

Implement `Transport` in `core/mesh`, attach it to `MeshNode`, and add a `LinkKind`. Encryption, floor control and relaying work above it unchanged.
