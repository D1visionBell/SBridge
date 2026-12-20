# SBridge on iPhone

SBridge is a local-only fork of EZcall (MIT): Bluetooth pairing/sync plus LAN Wi-Fi call audio and SMS sync. There is no internet relay, no VoIP push, no vendor update policy and no diagnostic-report upload; the diagnostic report can be shared as a file from Settings.

Source builds target iOS and iPadOS 16 or later. Calls and Messages each use the full app window. Liquid Glass is available on iOS and iPadOS 26 or later. Use Xcode 26 or later on macOS to build. Open `sbridge.xcodeproj` and select the same signing team for SBridge and sbridgeWidgets. The project’s `SBRIDGE_BUNDLE_IDENTIFIER` build setting defaults to `app.sbridge.ios` (widgets `.widgets`, AutoFill `.autofill`, UI tests `.uitests`); change it only if your team needs a different ID. Register the App Group `group.app.sbridge.ios` (the `group.` prefix followed by `SBRIDGE_BUNDLE_IDENTIFIER`) and enable it in both targets’ provisioning profiles. Select a physical iPhone or iPad to try Bluetooth and QR scanning. If the live scanner is unavailable, choose a saved image of the Sender’s QR code.

From the repository root, check that the app builds without device signing.

```sh
xcodebuild -project ios/sbridge.xcodeproj -scheme sbridge -sdk iphonesimulator \
  -destination 'generic/platform=iOS Simulator' CODE_SIGNING_ALLOWED=NO build
```

Run the shared wire fixture against the Swift code and CryptoKit on macOS.

```sh
check_dir="$(mktemp -d)"
xcrun --sdk macosx swiftc ios/sbridge/RelayWire.swift ios/sbridge/LocalData.swift ios/sbridge/DialLink.swift ios/sbridge/SmsWorkflow.swift ios/sbridge/RelayPasscode.swift ios/Checks/WireCheck.swift -o "$check_dir/wire-check"
"$check_dir/wire-check" tests/protocol-v1.json tests/protocol-scenario.json
```

Run the call-routing source checks from the repository root with `swift ios/Checks/CallRoutingCheck.swift`.

Run the shared `sbridge` scheme's UI tests with Product → Test on an iPhone simulator. CI exercises the offline pairing and scanner UI in English and Persian. The **SBridge iOS IPA** workflow prepares the unsigned IPA on push to `main`, pull requests, and manual runs.

1. Complete the setup guide in SBridge on Android and show the Bluetooth pairing QR. On iPhone, scan the code in SBridge and finish the Bluetooth, notification, and call-audio permission screens.
2. Tap the gear at the top left of **Calls**, then select **Android** to use **Test Connection**. Save the combined report with **Save report** on Sender while the iPhone is connected (a local JSON file; nothing is uploaded). If the link stays down, Calls shows its status at the top of the list. Use **Reconnect Android** to start a fresh Bluetooth scan with the existing link.
3. In **Messages**, search conversations, compose an SMS or reply inside a thread. A sent SMS shows **Sending…**, then **Sent** or **Not Delivered** with a retry option. Tap the name at the top of a thread for the contact card, or the phone button to call. Enable **Send SMS** on the sending phone to use its SIM. SMS alerts use the iPhone’s Show Previews setting for the sender and message text.
4. Use **Settings → Messages and Contacts → Sync Now** after changing Android sharing or use pull-to-refresh in Messages or Contacts. On Android, **Forget iPhone** opens a fresh QR while keeping Android sharing and audio settings. It clears that link and its synced data on a connected, updated iPhone. On iPhone, **Forget Android** lets you keep or delete the local calls, messages, and contacts. Kept data stays in **Calls**, **Messages**, and **Contacts**, including after a relaunch. Use **Settings → Android** to link a phone again. The iPhone keeps its completed setup when you pair again.

SBridge uses QR pairing and Core Bluetooth. When SBridge is suspended, iOS can wake it for eligible pending Bluetooth events. The app reauthenticates before reading new data. A call can be missed while the phones are out of range or reconnecting. After swiping SBridge away in the App Switcher, reopen it to resume sharing. Leave SBridge Sender running on Android with Bluetooth on so that iPhone can find it. [Apple’s Bluetooth relaunch rules](https://developer.apple.com/documentation/technotes/tn3115-bluetooth-state-restoration-app-relaunch-rules)

When **Call control** is on in SBridge on Android, incoming Android calls appear in the iOS call screen, including the Lock Screen. Answer, decline and end act on Android's SIM call. iOS controls when the call stays full-screen or appears in the system call indicator. Tap the indicator to bring the system call controls back. When SBridge is in the foreground, dialing or answering opens its call screen. Choose **More → Minimize call** to continue using the app. In **Calls**, the expand button beside **End Call** opens the current call again. Use **Keypad** or the phone button beside a recent call or contact number to dial through Android. After call audio is set up on Android, the call plays on iPhone. With two-way audio, SBridge also sends the iPhone microphone. Allow the microphone when asked, or under **Calls** in Settings. Mute in the call screen stops sending the microphone. With compatible versions on both phones, iPhone shows **Reconnecting…** during a short Bluetooth outage and restores the active call and audio after authentication. If recovery expires, the SIM call stays on Android.

When CallKit handles an SBridge call, iPhone also records it in Phone → Recents. Tap an SBridge entry there to redial through the paired Android. Turn on Call control on Android for redialing.

For direct calls, enable **Siri Calling** in **SBridge → Settings → Calls**. If Siri needs a contact’s number, allow **iPhone Contacts** in the same section. Unlock the iPhone and ask **“Hey Siri, call Mom with SBridge.”** Enable **Call control** on the paired Android. On the signing team, enable the Siri capability for the SBridge app ID and refresh its provisioning profile. [Apple’s Siri capability setup](https://developer.apple.com/documentation/xcode/configuring-siri-support)

Open SBridge once after installing or updating it. With Siri set to English, you can also say **“Siri, Android call in SBridge”** or **“Siri, Android SMS in SBridge.”** Those shortcuts ask for a recipient. The SMS shortcut also asks for the message and confirms it before sending. Enable **Send SMS** on the paired Android to send messages.

Say **“Hey Siri, make a call with SBridge”** to open a contact picker. Tap a number to call it through Android. Say **“Hey Siri, send a message with SBridge”** to open a new SMS. Choose a contact or enter a number, then write and send the message. The picker shows shared Android contacts and iPhone contacts you’ve allowed SBridge to access.

- **“Show my missed calls in SBridge”** opens the missed-call list. SBridge records missed calls it sees ringing and ending unanswered over the relay.
- **“Call back my last missed call with SBridge”** asks you to confirm the caller’s number before calling through Android. On iOS 16 and 17, confirm the number in SBridge.
- **“Check my Android connection with SBridge”** runs the same Bluetooth round-trip test as Settings and reports the result.
- **“Find Sara in SBridge”** searches contacts by name. You can also say **“Find a contact in SBridge”** and give the name when Siri asks. Open SBridge once after changing contact access or syncing contacts so Siri can refresh the available names.

If Siri says it can’t access SBridge, check the app’s access under **Settings → Siri** (or **Apple Intelligence & Siri**) **→ Apps → SBridge**. On iOS 27, check **Settings → Siri → Excluded Apps**. You can also open **Shortcuts**, find **SBridge** and run **Call Through Android** or **Send Android SMS** to check that the action is available. [Apple’s Siri settings guide](https://support.apple.com/guide/iphone/change-siri-settings-iphc28624b81abc/ios)

To add the shortcut widget, edit the iPhone Home Screen, tap **Add Widget**, search for **SBridge**, and add **Calls & Messages**. On iOS and iPadOS 16, tap the widget to open Calls. On later versions, use the phone or message shortcut to open Calls or Messages in SBridge. The widget shows the last reported Android connection status below the shortcuts. If the previous standalone **Messages** widget is still on the Home Screen after updating, remove it.

## CarPlay

SBridge on CarPlay offers calls from Favorites and Recents through the paired Android. The car displays the system CallKit interface for the call. When the Android or SBridge settings require a SIM choice, choose the SIM on the CarPlay display. Complete pairing, enable two-way Call Audio on Android, and grant the iPhone microphone permission before driving. Siri calling uses the existing `INStartCallIntent` support.

Both Debug and Release default to `SBridgeCarPlay.entitlements` (CarPlay Communication + default calling/messaging + Siri + AutoFill + App Group), matching how the upstream unsigned IPA is sideloaded. `SBridgeDefaultCalling.entitlements` (no CarPlay) and `SBridge.entitlements` (no CarPlay/default-app roles) remain explicit optional overrides only: pass `SBRIDGE_CALLING_APP_ENTITLEMENTS=<file>` to `xcodebuild` if a provisioning profile cannot carry the restricted entitlements. No variant carries `aps-environment` or App Attest.

After signing with the entitlement, test calling from Favorites and Recents, Siri, incoming-call controls, SIM selection, and two-way vehicle audio. Disconnect the Sender while viewing the list and confirm dialing becomes unavailable.

## Device checks

1. Open SBridge on an already paired iPhone. Check that Calls opens first and that the bottom tabs switch to Contacts, Keypad and Messages. Open Messages, search and open a thread, send an SMS and check the Sending… and Sent states, then return to the list. In Calls, tap a row to call and the info button for details. On the keypad, hold 0 for + and hold delete to erase. Use VoiceOver to open Settings. Verify that a permission change on Android updates capabilities without re-pairing.
2. With **Test Connection** passing, send SBridge to the background and lock the iPhone. Call the Android phone and let it stop ringing. Check that the generic call alert remains in Notification Center and that SBridge shows the ended call on reopening. Send a new SMS with Show Previews set to Always, When Unlocked and Never. Check that the sender and text follow each setting before and after unlocking. Check that a new alert shows **SBridge** and opens the conversation both from the background and on a cold launch.
3. Leave SBridge in the background with both phones locked for at least ten minutes. Call the Android phone and send it an SMS, and check that both events reach the iPhone before opening SBridge. Next, with the iPhone still locked, turn Android Bluetooth off for one minute, turn it back on and repeat the Lock Screen check. Then run **Test Connection** with the same pairing. If authentication stalls, compare the iOS **Relay** log for GATT discovery, indication subscription and proof verification with Android’s GATT trace.
4. Swipe SBridge away in the App Switcher. Reopen it, confirm **Test Connection** passes, and check that notifications resume.
5. From the Sender’s **Status**, use **Test call audio** to verify iPhone playback with the test beeps. Tap **I heard the beeps**, then speak to test audio loopback. With **Call control** and call audio set up on Android, ring Android while the iPhone is locked. Answer on iPhone and check both directions of audio, mute, speaker and Bluetooth headset routing, then end from each phone in turn. Place a call from **Keypad** and check ringback and that the far end hears the iPhone. For both incoming and outgoing calls handled on iPhone, verify that the Android speaker is quiet and the far end cannot hear sound made near Android’s microphone. Disconnect Bluetooth, verify that the handset audio returns, then reconnect and verify that audio moves back to iPhone. End a call while muted and place another to check that the microphone starts unmuted. Decline an incoming call. Answer one call on Android and check that the iPhone shows it answered elsewhere and Android keeps the call audio.

6. With Call control on, finish an incoming call and place an outgoing call through SBridge. Check Phone → Recents for both entries and the SBridge attribution iOS displays. Redial each entry and confirm the outgoing call uses Android’s SIM. Repeat from Phone after force-quitting SBridge, then repeat with Bluetooth off. Check that a disconnected redial reports the problem and does not dial later.
7. Add the Home Screen widget and tap both shortcuts. Turn Bluetooth off and back on, then check that the widget shows Disconnected until the Android link reconnects. Send a fresh SMS and check that its Lock Screen notification shows the blue SBridge app icon.
8. On a paired iPhone, ask Siri to call a named iPhone contact with SBridge and verify the call uses Android’s SIM. Try a contact with multiple numbers and verify Siri asks which number to call. Repeat while locked and verify iOS requires unlocking. Run the call and SMS shortcuts in Shortcuts. Check that Siri reports the SMS as sent after Android confirms it, that canceling confirmation sends nothing, and that SBridge reports a connection failure when Android Bluetooth is off.
9. From the Home Screen, say “Make a call with SBridge.” Choose a phone number from shared Android contacts or an allowed iPhone contact and verify that Android places the call. Say “Send a message with SBridge,” choose a recipient, and verify the SMS is sent when you tap Send. Cancel each screen and check that no request reaches Android.

## Optional sideload build

Run **SBridge iOS IPA** in Actions (or push to `main`) and download the `sbridge-unsigned-ipa` artifact. It contains the versioned unsigned IPA, the requested `.entitlements` file, and `SHA256SUMS`. The unsigned IPA embeds no entitlements: what the installed app actually gets is decided at re-sign/sideload time by the provisioning profile the sideload tool creates (and your Apple ID tier). The manual-run `entitlements` input (default `carplay`; `default-calling` or `minimal` only when explicitly selected) just chooses which `.entitlements` file is recorded and shipped in the artifact. Verify with `shasum -a 256 -c SHA256SUMS` on macOS or compare the value from `Get-FileHash -Algorithm SHA256 <IPA>` on Windows.

The IPA requires signing with your own Apple provisioning and an installer that supports it. To retain widget and shared status functionality, provision both bundle identifiers and the matching App Group described above.

## Platform references

- [Core Bluetooth central role](https://developer.apple.com/library/archive/documentation/NetworkingInternetWeb/Conceptual/CoreBluetooth_concepts/PerformingCommonCentralRoleTasks/PerformingCommonCentralRoleTasks.html)
- [Core Bluetooth background processing and restoration](https://developer.apple.com/library/archive/documentation/NetworkingInternetWeb/Conceptual/CoreBluetooth_concepts/CoreBluetoothBackgroundProcessingForIOSApps/PerformingTasksWhileYourAppIsInTheBackground.html)
- [Conditions for Bluetooth state restoration](https://developer.apple.com/documentation/technotes/tn3115-bluetooth-state-restoration-app-relaunch-rules)
- [Local notifications](https://developer.apple.com/documentation/usernotifications/scheduling-a-notification-locally-from-your-app)
- [Camera scanning](https://developer.apple.com/documentation/visionkit/scanning-data-with-the-camera)
- [Protecting UI snapshots](https://developer.apple.com/documentation/uikit/preparing-your-ui-to-run-in-the-background)
- [CallKit](https://developer.apple.com/documentation/callkit)
- [TelephonyMessagingKit](https://developer.apple.com/documentation/telephonymessagingkit)
- [Apple Human Interface Guidelines](https://developer.apple.com/design/human-interface-guidelines)

## Default Calling and Messaging on iPhone

On iOS 18.2 or later, open **Settings → Apps → Default Apps** and choose SBridge under **Calling** and **Messaging**. A `tel:` link calls via the paired Android when available. If Android is unpaired or the connection does not become ready, **Use iPhone Phone** places the displayed number using the iPhone's line. An `im:` link with a phone number opens **New Message** with the recipient filled in. Tap **Send** to send SMS via the paired Android. SMS addressed to the iPhone's own line continues to use its carrier messaging app.

Calls started via a system phone link or directly by CallKit from Phone Recents use the iPhone's CallKit interface. iOS controls whether it shows the call full screen or in the system call indicator. The app still shows any permissions or audio handoff prompts needed before the call starts.

The default `SBridgeCarPlay.entitlements` includes both default-app roles (and CarPlay). Verify that the final app signature carries both default-app entitlements and that the app and widget retain their shared App Group. See Apple's [calling setup](https://developer.apple.com/documentation/callkit/preparing-your-app-to-be-the-default-calling-app) and [messaging setup](https://developer.apple.com/documentation/messages/preparing-your-app-to-be-the-default-messaging-app).
