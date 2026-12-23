# Third-party software | اجزای شخص ثالث

SBridge is a personal fork of EZcall (MIT; see LICENSE and NOTICE). Dependencies retain their upstream licenses and notices.

| Component | Use | Upstream terms |
| --- | --- | --- |
| Vazirmatn | Persian typeface on Android | [Bundled SIL Open Font License and copyright](docs/assets/Vazirmatn-OFL.txt) |
| gVisor netstack, Google B-tree, Go and golang.org/x | Sender VPN gateway | [Bundled notices](android/app/src/main/assets/licenses/vpn-gateway.txt) · [Module versions](android/vpngateway/go.mod) |
| Gradle Wrapper | Android builds | [Gradle license](https://github.com/gradle/gradle/blob/master/LICENSE) |
| Material Components for Android | Android user interface | [Material Components](https://github.com/material-components/material-components-android/blob/master/LICENSE) |
| AndroidX CameraX | Receiver camera preview and live QR scanning | [AndroidX license](https://android.googlesource.com/platform/frameworks/support/+/refs/heads/androidx-main/LICENSE.txt) |
| ZXing core | Pairing QR | [ZXing](https://github.com/zxing/zxing/blob/master/LICENSE) |
| LibADB Android | Optional on-device Wireless debugging setup, including an adapted pairing client with socket cancellation | [LibADB 3.1.1 license and notices](https://github.com/MuntashirAkon/libadb-android/tree/3.1.1) · [Bundled Apache 2.0 license for the adapted client](android/app/src/main/assets/licenses/libadb-android-Apache-2.0.txt) |
| Shizuku API | Optional call audio setup through Shizuku | [Shizuku API licenses and notices](https://github.com/RikkaApps/Shizuku-API) |
| Shizuku app icon | Identifies Shizuku in its setup guide | [RikkaApps Shizuku artwork terms](https://github.com/RikkaApps/Shizuku#license) |
| Conscrypt | Android TLS provider | [Conscrypt notices](https://github.com/google/conscrypt/blob/master/NOTICE) |
| Bouncy Castle | Cryptographic dependency on Android | [Bouncy Castle license](https://www.bouncycastle.org/about/license/) |
| Tether | EchoGate level-correlation echo gate and Samsung-Exynos vendor handset-key handling, adapted in the Android Sender (see NOTICE) | MIT License, Copyright (c) 2026 The Tether authors |
| Vosk Android + JNA | On-device speech recognition in the Android Sender | [Vosk Apache 2.0](https://github.com/alphacep/vosk-android) · [JNA Apache 2.0 / LGPL](https://github.com/java-native-access/jna) |
| libopus 1.5.2 | Cellular call audio encoding in Sender and decoding on Android Receiver and iPhone | [Xiph.Org license](ios/Vendor/Opus/libopus-license.txt) · [Source and build notes](ios/Vendor/Opus/README.md) |
| System.Security.Cryptography.ProtectedData 8.0.0 | Windows receiver DPAPI vault | MIT (.NET) |
| Concentus 2.2.3 | Windows receiver Opus call audio | BSD-3-Clause |
| NAudio.WinMM 2.2.1 | Windows receiver microphone/speaker | MIT |
| ZXing.Net 0.16.11 | Windows receiver pairing QR decode | Apache-2.0 |

The build declares its direct Android dependencies in the [Sender](android/app/build.gradle.kts) and [Receiver](android/receiver/build.gradle.kts) Gradle files.

## iPhone SMS alert sounds

These sounds are distributed under [CC0 1.0](https://creativecommons.org/publicdomain/zero/1.0/). The app bundles mono PCM WAV versions with normalized peak levels and trimmed silence. Each name below maps to the original audio file.

| Source | SBridge tone and original filename |
| --- | --- |
| [Interface Sounds by Kenney](https://opengameart.org/content/interface-sounds) | Bright Ping (`confirmation_001.ogg`), Digital Chime (`confirmation_002.ogg`), Echo Chime (`confirmation_004.ogg`), Glass Tap (`glass_004.ogg`), Pluck (`pluck_002.ogg`), Soft Pop (`bong_001.ogg`), Retro Blip (`select_004.ogg`) |
| [UI Sound Effects by Robin Lamb](https://opengameart.org/content/ui-sound-effects-button-clicks-user-feedback-notifications) | Bell (`Ding.wav`), Low Bell (`ding_deep.wav`), Shimmer (`chimes.wav`) |
| [Chimey UI Sounds by MouseBYTE](https://opengameart.org/content/chimey-ui-sounds) | Melodic Chime (`Chime_Confirm.mp3`), Sparkle (`Chime_Save.mp3`) |
| [Alert/Notification Sound by frosty ham](https://opengameart.org/content/alertnotification-sound) | Digital Pulse (`alert.wav`) |
