# SBridge

**Use your Android SIM from your iPhone, a second Android phone, or a Windows PC — locally.**

SBridge is a personal fork of [EZcall](https://github.com/ehsatn/EZcall) (MIT;
see [LICENSE](LICENSE) and [NOTICE](NOTICE)). Make and answer calls, send and
receive SMS, and sync contacts from the Android phone that holds your SIM.

Unlike upstream, SBridge is **local-only**: pairing, calls, SMS and sync run
over Bluetooth LE and your local Wi-Fi network. There is no internet relay,
no VoIP-push wake-up server, no diagnostic-report upload, and no in-app
update check — the apps make no vendor-server calls at all. Out of Bluetooth
range and off a shared local Wi-Fi network means no calls or SMS sync (see
"Local Wi-Fi path" below).

[فارسی](README.fa.md)

## Devices

| Role | ID | Requirements |
| --- | --- | --- |
| Android phone with the SIM (Sender) | `app.sbridge.android` | Android 8+, telephony, Bluetooth LE advertising; call audio needs a compatible Android 13+ phone |
| iPhone (Receiver) | `app.sbridge.ios` | iOS 16+; CallKit, CarPlay, widgets, Live Activity, Siri, AutoFill |
| Second Android phone (Receiver) | `app.sbridge.android.receiver` | Android 10+, Bluetooth LE |
| Windows PC (Receiver) | `SBridge.exe` (see [desktop](desktop/README.md)) | Windows 10 build 19041+, Bluetooth LE; BLE-only, one Sender at a time |

SBridge installs alongside EZcall (different IDs and BLE UUIDs) but does not
pair with it: uninstall EZcall, install SBridge, re-pair, and redo the
call-audio setup (Wireless debugging / Shizuku grants are per-package).

## Quick setup

1. On the Sender, open **Connection → Show QR code** and allow nearby-devices access.
2. On the iPhone or Android Receiver, scan the QR code and allow notifications.
   On the Sender, open **Sharing** and choose what the receiver can access.
3. On the receiver, open **Settings → Test connection**. Enable **Call
   control** and **Send SMS** on the Sender to dial/answer and text from the
   receiver.

## Local Wi-Fi path (LAN)

Besides Bluetooth, SBridge keeps a control path on your local Wi-Fi network
so calls, SMS and sync continue on a shared network when Bluetooth drops or
goes out of range:

- **How it works:** the Sender advertises an mDNS service `_sbridge._tcp`
  (TXT record is only `v=1`). A paired receiver connects over TCP and runs
  the same authenticated pairing handshake as Bluetooth; all traffic is
  encrypted. Bluetooth stays the preferred route and Wi-Fi waits muted in
  standby; when Bluetooth is lost the Wi-Fi path is promoted, and call
  audio rides the same LAN connection. When Bluetooth returns, control
  moves back to it.
- **Privacy:** the mDNS advertisement carries no name, number or identity.
  An unpaired device on the same network learns nothing and cannot connect;
  only a paired receiver authenticates with the pairing key. Nothing leaves
  the local network and no server is involved.
- **Indicator and toggles:** the iPhone app shows the active path
  (Bluetooth / Wi-Fi / disconnected). The path can be switched off on both
  sides and is on by default: **Wi-Fi connection** on the Sender, **Wi-Fi
  connection path** on iPhone. Pairing still happens over Bluetooth + QR
  only.
- **iOS background limit (important):** the Wi-Fi path cannot wake the
  iPhone app when iOS has suspended it or after you force-quit it. Bluetooth
  remains the wake-up path for incoming calls, so keep Bluetooth on for
  reliable ringing. Wi-Fi helps while the app is alive but Bluetooth is
  lost or out of range.
- **Hotspot and client isolation:** joining the iPhone to the SIM phone's
  hotspot may work if mDNS and device-to-device traffic pass. On networks
  with AP/client isolation (some routers, guest networks) the phones cannot
  see each other and the Wi-Fi path never forms; Bluetooth alone then
  applies. There is no subnet-probe fallback.

New privacy toggles on iPhone: **Hide message text in notifications** (the
copy-code action still works) and **Require Face ID or Passcode** app lock
(off by default; incoming calls can still be answered from the system call
screen, and widgets/AutoFill sit outside the lock).

## Building with GitHub Actions

Push this repository to your own GitHub account; both workflows run on push
to `main`, on pull requests, and manually (**Actions → Run workflow**).
Artifacts are kept for 30 days.

### Android — `SBridge Android` workflow

Produces the `sbridge-android` artifact: signed, directly installable
release APKs (Sender and Receiver, general ARM and arm64-only) plus
`SHA256SUMS`. No secrets are required. (CI sets `MAVEN_CENTRAL_MIRROR` to
Google's read-only Maven Central mirror; `android/settings.gradle.kts`
uses it for both plugin and dependency resolution when set, and resolves
from Maven Central directly when it is unset, as in local builds.)

#### Android signing

Without configuration, CI generates an **ephemeral keystore** for each run.
The APKs install fine, but the signer changes every run, so Android refuses
in-place updates — you would have to uninstall first, losing pairing and app
data. The workflow summary warns about this on every such run.

For a stable signer, do this once:

```sh
keytool -genkeypair -keystore sbridge.jks -alias sbridge -keyalg RSA -keysize 4096 -validity 10950
# base64-encode it (Linux/macOS):
base64 -w0 sbridge.jks        # macOS: base64 -i sbridge.jks
# Windows PowerShell:
# [Convert]::ToBase64String([IO.File]::ReadAllBytes("sbridge.jks"))
```

Then in your GitHub repository, **Settings → Secrets and variables →
Actions**, add:

| Secret | Value |
| --- | --- |
| `SBRIDGE_KEYSTORE_BASE64` | the base64 keystore above |
| `SBRIDGE_KEYSTORE_PASSWORD` | keystore password |
| `SBRIDGE_KEY_ALIAS` | key alias (only if not `sbridge`) |
| `SBRIDGE_KEY_PASSWORD` | key password (only if different from the keystore password) |

Keep the keystore file and passwords backed up offline: losing them means
the next build cannot update the installed app in place. Alternatively you
may commit the keystore as `android/sbridge.jks` (it is the one keystore
`.gitignore` allows) and set only the password secrets — but then anyone who
can read the repository has the signing key file, so the secret-based route
is preferred, especially for a public repository.

Local builds use the same rules: `android/sbridge.jks` if present (passwords
from `SBRIDGE_KEYSTORE_PASSWORD` / `SBRIDGE_KEY_ALIAS` /
`SBRIDGE_KEY_PASSWORD` environment variables or the matching Gradle
properties), otherwise the debug key.

### iOS — `SBridge iOS IPA` workflow

Produces the `sbridge-unsigned-ipa` artifact: an unsigned IPA
(`sbridge-<version>-<build>-unsigned.ipa`), the requested `.entitlements`
file, plus `SHA256SUMS`, for sideload re-signing with your Apple ID
(AltStore/SideStore/Sideloadly/iLoader sign it at install time; a free
Apple ID means 7-day provisioning).

**Entitlements are decided at re-sign/sideload time, not by CI.** The IPA
is ad-hoc signed with the requested entitlements embedded (app, AutoFill
extension, and widget) so your sideload tool can discover which
capabilities to provision — keep app extensions enabled when re-signing.
What the installed app actually gets is still decided by the provisioning
profile the tool creates: a free Apple ID can provision the App Group
(widgets/Live Activity), but Apple only grants the AutoFill
credential-provider entitlement — required on both the app and its
extension for SMS-code AutoFill — to paid Developer Program accounts.
With a free ID that entitlement is stripped at re-sign, SBridge never
appears in Settings → General → AutoFill & Passwords, and the in-app
"SMS Code AutoFill" switch cannot turn on; use **Copy Code** on the
message instead. CarPlay and the default calling/messaging roles
additionally require Apple approval and are dropped by any personal
re-sign. When building from source in Xcode, select the same signing team
for the app, `sbridgeWidgets`, and `sbridgeAutoFill` targets and register
the App Group `group.app.sbridge.ios`. Basic CallKit answer/decline needs
none of these restricted entitlements.

The workflow runs on the `macos-15` GitHub-hosted runner and selects the
newest Xcode installed on the image. If a future Xcode/SDK is required,
bump the runner label in `.github/workflows/ios-ipa.yml`.

## Build from source

| Component | Documentation |
| --- | --- |
| Android Sender · Kotlin | [Build, sign and test on a device](android/README.md) |
| Android Receiver · Kotlin | [Build and test the receiver](android/receiver/README.md) |
| iPhone · SwiftUI | [Xcode, signing and device checks](ios/README.md) |
| Bluetooth protocol | [Specification](docs/protocol-v1.md) · [Shared test vector](tests/protocol-v1.json) |
| Security model | [docs/security.md](docs/security.md) |

Android debug builds (JDK 21, Android SDK 36, from `android/`). The offline
Persian digit Vosk model (~30 MB) is not in the repo (GitHub web-upload limit:
25 MB per file); CI fetches it automatically with SHA-256 verification. For a
local build, fetch it once first (`bash tools/fetch_vosk_model.sh`, or
`tools\fetch_vosk_model.ps1` on Windows):

```sh
bash tools/fetch_vosk_model.sh
./gradlew :app:assembleDebug :receiver:assembleDebug :app:testDebugUnitTest :receiver:testDebugUnitTest
```

## Attribution

SBridge is a personal fork, not affiliated with or endorsed by the EZcall
project. Original code: EZcall contributors, MIT License. Echo-gate and
Samsung vendor-key code adapted from Tether (MIT). Full details in
[NOTICE](NOTICE) and [THIRD_PARTY.md](THIRD_PARTY.md); license text in
[LICENSE](LICENSE).
