# SBridge security and device verification

The Android phone owner controls the relay. Android provides the approved call, SMS and contact data. Authenticated sessions carry enabled categories to the linked receiver over Bluetooth or the local Wi-Fi network. SBridge is local-only: there is no internet relay, push wake-up server, report upload, or in-app update check, and the apps contact no vendor host. The iPhone keeps its local copy in app-private storage. Both apps support unlinking, which should be performed on both phones when decommissioning a pair.

```mermaid
flowchart LR
  Data[Android phone data] -->|Owner-approved categories| Relay[Visible Android relay]
  Relay <-->|Authenticated encrypted BLE| Phone[SBridge receiver on iPhone or Android]
  Phone -->|Protected copy| Cache[iPhone storage]
  Phone -->|System-controlled preview| Notifications[iOS notifications]
```

| Risk | Control | Check |
| --- | --- | --- |
| Nearby observer or app reads SMS or contacts | Ephemeral P-256 keys, QR-authenticated handshake and AES-256-GCM at the app layer | Compare both implementations against the fixed test vector, then capture a pairing and verify no message content appears in BLE payloads |
| Impostor connects or replays a packet | High-entropy local QR secret, proof in both directions, independent counters and per-connection keys | Try a stale QR, wrong secret, modified ciphertext and repeated frame |
| Device owner loses control of disclosure | Explicit category permissions, visible Android service and unpair | Decline each permission, toggle it off, then unpair and try to reconnect with the old link |
| Private content appears on the iPhone lock screen or in backups | SMS previews follow system notification settings. The protected app-local cache is excluded from backup | Receive a sample SMS while locked, inspect the preview and check backup flags |
| Incomplete sync replaces valid history | Bounded frames, staged snapshots and matching request IDs | Disconnect halfway through a sync, then retry and verify the previous complete snapshot stays visible |
| First pairing confirmation is lost | Each receiver saves both reconnect keys before allowing the sender to rotate | During first pairing, break the link after the sender accepts the encrypted ready message and before its reply reaches the receiver. Restart the receiver, reconnect without scanning again and run Test connection. Repeat with the receiver's ready withheld until after disconnect to exercise the original key. |
| Nearby device stalls enrollment or reconnect | Bounded buffering and timeout for unauthenticated peers | Open an idle BLE connection from another device and verify the real pair can recover |
| Bluetooth or OS lifecycle stops delivery | Reconnect, authenticated test and sync on demand | Test lock, Bluetooth toggles, airplane mode with Bluetooth enabled, OS termination, app force-quit and both phones restarting |

## Call control and call audio

Call control uses Android's answer-calls and phone permissions under the separate **Call control** switch. Call audio needs a component that SBridge starts through the phone's own Wireless debugging connection. It runs as the shell user until Android restarts, because Android lets that user capture call audio. On phones with Android's call audio interception devices, it can also send the iPhone microphone into the call.

| Risk | Control | Check |
| --- | --- | --- |
| Another app uses the shell-user component | It listens only on loopback. A 32-byte token in app-private storage authenticates both sides with HMAC before audio flows. It accepts only start, stop, audio and shutdown. | Connect from another app or with a wrong token and verify that no audio flows. Check that `ps -A` lists one `sbridge_audio` |
| Nearby observer hears a call | Each call gets a fresh 32-byte audio key over the authenticated link. Packets use AES-256-GCM with direction-separated nonces and replay rejection. | Capture BLE traffic during a call and verify that no audio is recoverable |
| Audio reaches the iPhone without the owner's intent | Only a call answered or placed from the iPhone moves its audio. Calls answered on Android keep their audio there. | Answer on Android while linked and verify that the iPhone shows the call ended elsewhere |
| Caller identity appears on the iPhone lock screen | The iOS call screen shows the name and number when **Caller number** is enabled, like a normal phone call. Fallback call notifications stay generic. | Ring a locked iPhone with and without **Caller number** |
| The component outlives the owner's wish | Restarting Android stops it. Removing SBridge under **Paired devices** in Wireless debugging prevents restarts. | Restart Android and verify that call audio reports stopped |

An onlooker who captures the live pairing QR obtains the pairing credential. Treat it like a password and unpair on Android if it is exposed. Separate session keys protect earlier captured traffic from later exposure of the pairing credential. Device access, Android battery policy, iOS background limits and intentional radio interference affect availability.

## Threat model for network services and radio exposure

The Bluetooth link protects content between paired phones. The services and radio behavior below reveal metadata to other parties, and each section states what that party learns.

### No network services

SBridge has no signaling/relay/TURN server, no VoIP-push wake-up server, and no diagnostic-report upload. Calls, SMS and sync travel only over the authenticated BLE link and, for media/SMS offers made over that link, the local Wi-Fi network. Consequences: out of Bluetooth range there is no delivery even on shared Wi-Fi, and an iPhone that has force-quit SBridge (or lost the BLE link) will not ring until the app/link is back. Diagnostic reports are generated locally and leave the phone only if the owner shares/saves the file manually; review it before sharing.

### Wi-Fi media path

During a call, the Sender can offer its private or link-local IPv4 addresses on its Wi-Fi network or hotspot, and the Receiver then exchanges audio with it over UDP. Each packet uses AES-256-GCM with the per-call key that was exchanged over the authenticated control link. Other devices on the same network can see both phones' local addresses, that a call is in progress, its duration, and packet sizes and timing. Variable-rate Opus packet sizes can reveal when someone is speaking. Those devices can drop or delay packets, which makes the call fall back to Bluetooth or to the Sender, but they cannot decrypt, alter or inject audio. Use the Sender's hotspot or a trusted Wi-Fi network for Wi-Fi calls.

### Remote network settings

When the owner allows remote network control on the Sender, an authenticated Receiver can turn on mobile data and the hotspot and turn off the Sender's Wi-Fi client. The command travels only over the authenticated, encrypted link and has no effect when the setting is off. A compromised or lost Receiver could use it to expose the Sender's hotspot or use mobile data, so unpair a lost Receiver on the Sender. The hotspot password protects the hotspot itself.

### Synchronized SMS state, call history and phone tools

With the owner's SMS sharing enabled, an authenticated Receiver can mark messages read on the Sender when the Sender advertises `sms_read_write`; this requires Android SMS write access; the Sender advertises the mirroring capability only while its own write check passes. An authenticated Receiver with SMS sharing can receive new messages. It cannot send without **Send SMS**, delete without the separate deletion opt-in, or change read state on a disconnected link. When call history sharing is enabled the Sender sends up to 500 recent call-log entries (withheld numbers are sent without an address). Phone, radio and Wi-Fi tools run only after the owner separately enables those Sender switches; they accept bounded actions from an authenticated Receiver and can change ringer mode, switch airplane mode/Wi-Fi/Bluetooth tethering, choose the default data SIM, run USSD codes and join Wi-Fi networks. A compromised Receiver can therefore use those enabled controls and can see USSD replies or Wi-Fi SSIDs returned to it; disable the switches or unpair a lost Receiver. Diagnostic requests return only allowlisted model, OS, capability and timing fields (up to 7 KB per Receiver report), never phone numbers, message text, contacts, keys or raw logs.

### Update channels

There is no in-app update check on either platform. New builds are installed manually from the owner's own GitHub Actions artifacts (signed APK; unsigned IPA re-signed at sideload install). Whoever controls that GitHub repository, the Android signing key, or the Apple ID used for sideloading controls updates; Android additionally refuses an update signed with a different key than the installed app.

### Bluetooth advertising

The Sender advertises a fixed SBridge service UUID (`0e51b904-…-60cff85cafe8`) and `"SL"` service data. iOS needs a stable UUID to reconnect in the background, so a nearby scanner can tell that an SBridge Sender is present and can follow the phone while it advertises. Android rotates the Bluetooth address, which limits long-term tracking by address alone. The Sender includes its Bluetooth device name only while a pairing window is open, so the name does not identify the owner outside pairing. Advertisements carry no phone number, pair key or account identifier.

Before public distribution, verify incoming SMS including multipart messages, outgoing SMS history, contact edit/deletion after sync, caller identity when permitted, hidden caller ID, consecutive calls, notification privacy, consent revocation, unpairing, and recovery from stale pair state. Run on Android 12 and a recent Android release with a physical iPhone, including protection of locked-device data and lock-screen notification behavior.
