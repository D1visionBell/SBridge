# SBridge for Windows · local preview

This receiver uses native WPF controls and the Windows Bluetooth LE APIs. It works with one Android Sender at a time. It needs Windows 10 version 2004 (build 19041) or later, a Bluetooth Low Energy central adapter and a 64-bit x86 processor for the packaged preview. The UI supports English and Persian. The language switch is at the bottom of the sidebar.

## Connect

1. On Android, start SBridge Sender, enable the features you want to share, and use Add device to show a fresh pairing code.
2. On the PC, open Connection, scan and select the phone. Choose the QR image or paste the pairing value beginning with `xcall:v1:`. Use a private transfer method. Anyone with the code could attempt to pair while it is valid. Delete temporary images and clear the clipboard after pairing.
3. Select Pair phone. Check that the Sender lists SBridge Windows and that the PC shows Connected. Sync runs when the Sender reports permissions. Use Sync to refresh manually.
4. Open Messages, Contacts or Calls. Choose a row or type a number. Check the recipient and SIM before sending an SMS. The Android phone places calls and sends texts. Carrier charges may apply.

On a later launch, the receiver tries the saved Bluetooth address. If it has changed, cancel reconnection, scan again and select the same device. The saved pairing still authenticates the phone. If the pairing has been removed on Android, forget the local profile and use a new code. Forget on Windows removes the local profile. Remove the PC from the Sender as well if it still appears there.

## Scope and data

- Incoming and outgoing SMS, delivery updates, read state, deletion, contacts and recent calls depend on what the Sender shares. Deleting a message also requests deletion on the phone and requires confirmation. Check the phone before retrying an unconfirmed SMS.
- Dial, answer, decline, end, hold, resume, take over and keypad actions depend on Android call ownership and available controls. Audio stays on the phone by default. To try Bluetooth call audio, disconnect, select **Use PC speakers and microphone for calls** and reconnect. Use headphones. The Sender needs compatible call audio settings. PC audio is requested when you dial, answer or take a call on Windows. The microphone opens during preparation of a two-way call. No voice is transmitted until Android confirms the active route. Mute stops transmission. Stop PC audio closes both PC devices. Check the handset if routing fails. The preview has no internet relay, recording downloads or background service. Closing the window disconnects.
- Pairing credentials and synced history are stored together under `%LOCALAPPDATA%\SBridge\receiver.dat` using Windows DPAPI for the current user. This does not isolate the file from other processes running as that user. The language preference is stored separately. Revocation takes effect when the PC next receives the Sender's updated permissions. An offline PC can display its cached data.
- Preview builds are unsigned. The physical Bluetooth connection, SIM behavior and real phone interoperability require device validation.

## Build and check

From the repository root on Windows with .NET 8 SDK installed, run the following in PowerShell.

```powershell
dotnet run -c Release --project desktop/Checks
dotnet publish desktop/Windows/SBridge.csproj -c Release -r win-x64 --self-contained true -p:PublishSingleFile=true -p:IncludeNativeLibrariesForSelfExtract=true -p:EnableCompressionInSingleFile=true -p:DebugType=None -o .local-archive/windows-preview
```

The checks use synthetic data, the shared v1 protocol vectors and isolated Windows storage. Pass an existing directory after `--` to save offscreen UI previews. They make no calls and send no messages.

This is the SBridge port of the upstream EZcall Windows receiver (MIT; see the repository LICENSE/NOTICE), renamed and switched to the SBridge BLE UUID family; the `xcall:v1:` pairing prefix and protocol labels are unchanged. The BLE receiver design in [PR #150 by eyousefifar](https://github.com/ehsatn/EZcall/pull/150) informed the upstream C# implementation. See the [protocol specification](../docs/protocol-v1.md). CI (`.github/workflows/windows.yml`) builds an unsigned single-file `SBridge.exe`; Windows SmartScreen will warn on first run because the build is not code-signed.
