# SBridge project instructions

SBridge is a personal, local-only fork of EZcall (MIT; see LICENSE/NOTICE).
These rules replace the upstream EZcall instructions, which no longer apply
(no vendor servers, no Play bundle, no WebRTC to keep).

## Product rules

- **Local only.** Pairing/calls/SMS/sync over Bluetooth LE + LAN Wi-Fi. Do not
  reintroduce internet relay/signaling/TURN/WebRTC, VoIP push, diagnostic
  report upload, in-app update checks, Play Integrity, or App Attest, and do
  not add calls to vendor hosts (nian.trade, chbkn.dev, workers.dev,
  ehsatn.github.io, api.github.com update checks). The Android `INTERNET`
  permission and Phone Tools sender-radio toggles are for LAN/loopback and
  radio control — keep them.
- **IDs are fixed:** Sender `app.sbridge.android`, Receiver
  `app.sbridge.android.receiver`, iOS `app.sbridge.ios` (App Group
  `group.app.sbridge.ios`), BLE service family `0e51b904-04b6-410f-a049-60cff85cafe8`
  (+1…+5 characteristics, advertisement data `"SL"`). Changing any of these
  breaks pairing/installs. Internal package/target names were renamed to match (`app.sbridge.*`,
  `sbridge` scheme/targets); the native Opus library is `libsbridgeopus.so`
  with JNI symbols for `app.sbridge.android.SbridgeOpus` (binary-patched,
  see NOTICE/DELIVERY notes) — do not rename it back.
- **CarPlay entitlements are the iOS default** (`SBridgeCarPlay.entitlements`
  for Debug and Release, and in CI). `SBridgeDefaultCalling.entitlements` /
  `SBridge.entitlements` are explicit opt-in variants only, never the default.
- Keep CallKit, CarPlay, widgets, Live Activity, Siri/App Intents, AutoFill,
  and Phone Tools working. No VoIP-push wake: the iPhone rings when BLE delivers the call, or over
  the LAN Wi-Fi control transport (_sbridge._tcp mDNS + authenticated TCP,
  BLE preferred, LAN standby) while iOS keeps the app alive; LAN cannot wake
  a suspended/force-quit app.

## Builds and CI

- Android: JDK 21, SDK 36. CI (`.github/workflows/android.yml`) builds signed
  release APKs; signing comes from `SBRIDGE_KEYSTORE_BASE64` + password
  secrets, a committed `android/sbridge.jks`, or an ephemeral CI keystore
  (warns in the job summary; breaks in-place updates). Never commit keystore
  passwords or other secrets.
- iOS: CI (`.github/workflows/ios-ipa.yml`) builds an IPA on `macos-15`
  with the newest installed Xcode selected, ad-hoc signed at packaging with
  the requested entitlements embedded (app + AutoFill + widget) so sideload
  tools can discover capabilities; actual entitlements are decided by the
  provisioning profile at sideload re-signing. No signing certificates in CI.
- Keep `versionCode` / `CURRENT_PROJECT_VERSION` monotonic so updates install.
- Pin GitHub Actions by full SHA (with the version in a comment), as upstream did.

## Attribution

- Keep LICENSE, NOTICE, and THIRD_PARTY.md accurate. Tether-derived code
  (EchoGate, Samsung vendor keys) carries its MIT attribution in NOTICE and
  in-file comments — do not strip them.
