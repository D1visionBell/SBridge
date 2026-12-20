"""Collect SBridge connection-test logs and local Bluetooth controller metadata."""

import argparse
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import struct
import subprocess
from zipfile import BadZipFile, ZipFile, is_zipfile


DEVICE_PROPERTIES = ("ro.product.model", "ro.build.version.incremental")
FIRMWARE_PROPERTIES = (
    "vendor.bluetooth_fw_ver",
    "vendor.bluetooth.fw_version",
    "vendor.bluetooth.firmware.version",
)
CONTROLLER_PROPERTIES = (
    "vendor.bluetooth.soc",
    "vendor.qcom.bluetooth.soc",
    "ro.vendor.bluetooth.soc",
    "persist.vendor.qcom.bluetooth.soc",
)
QUALCOMM_BOOT_TAGS = (
    "vendor.qti.bluetooth@1.0-patch_dl_manager:I",
    "vendor.qti.bluetooth@1.1-patch_dl_manager:I",
)
QUALCOMM_VERSION = re.compile(
    r": Current (Product ID|Patch Version|ROM Build Version|SOC Version)\s*:\s*(0x[0-9a-f]{1,16})$", re.I | re.M
)
BTSNOOP_HEADER = struct.pack(">8sII", b"btsnoop\0", 1, 1002)
BTSNOOP_RECORD = struct.Struct(">IIIIQ")


def local_hci_version(stream):
    if stream.read(len(BTSNOOP_HEADER)) != BTSNOOP_HEADER:
        raise ValueError("Expected an Android H4 btsnoop capture")

    version = None
    while header := stream.read(BTSNOOP_RECORD.size):
        if len(header) != BTSNOOP_RECORD.size:
            raise ValueError("Incomplete btsnoop record header")
        original_size, captured_size, _, _, _ = BTSNOOP_RECORD.unpack(header)
        if not 0 < captured_size <= min(original_size, 65_540):
            raise ValueError("Invalid btsnoop packet size")
        packet = stream.read(captured_size)
        if len(packet) != captured_size:
            raise ValueError("Incomplete btsnoop packet")
        # H4 event, Command Complete, Read Local Version Information (0x1001), success.
        if len(packet) == 15 and packet[:3] == b"\x04\x0e\x0c" and packet[4:7] == b"\x01\x10\0":
            hci, hci_sub, lmp, company, lmp_sub = struct.unpack_from("<BHBHH", packet, 7)
            version = (
                f"company_id=0x{company:04x} hci_version=0x{hci:02x} hci_subversion=0x{hci_sub:04x} "
                f"lmp_version=0x{lmp:02x} lmp_subversion=0x{lmp_sub:04x}"
            )
    return version


def capture_version(path):
    if not is_zipfile(path):
        with path.open("rb") as stream:
            return local_hci_version(stream)

    with ZipFile(path) as archive:
        for filename in ("btsnoop_hci.log", "btsnoop_hci.log.last"):
            for entry in archive.infolist():
                if PurePosixPath(entry.filename).name == filename:
                    with archive.open(entry) as stream:
                        if version := local_hci_version(stream):
                            return version
    return None


def adb_path():
    if adb := shutil.which("adb"):
        return adb
    if local_app_data := os.environ.get("LOCALAPPDATA"):
        adb = Path(local_app_data) / "Android" / "Sdk" / "platform-tools" / "adb.exe"
        if adb.is_file():
            return str(adb)
    return "adb"


def qualcomm_versions(logcat):
    return {field.lower().replace(" ", "_"): value.lower() for field, value in QUALCOMM_VERSION.findall(logcat)}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--serial", required=True, help="Device serial from adb devices")
    parser.add_argument("--adb", default=adb_path(), help="Path to Android Debug Bridge")
    parser.add_argument("--hci-capture", type=Path, help="Optional H4 snoop file or Android bugreport ZIP")
    args = parser.parse_args()

    def adb(*command):
        return subprocess.run(
            [args.adb, "-s", args.serial, *command], check=True, capture_output=True,
            encoding="utf-8", errors="replace", timeout=30
        ).stdout.strip()

    try:
        keys = DEVICE_PROPERTIES + FIRMWARE_PROPERTIES + CONTROLLER_PROPERTIES
        values = {key: adb("shell", "getprop", key) for key in keys}
        has_vendor_firmware = any(values[key] for key in FIRMWARE_PROPERTIES)
        boot_versions = {} if has_vendor_firmware else qualcomm_versions(
            adb("logcat", "-d", "-v", "brief", "-s", *QUALCOMM_BOOT_TAGS)
        )
        logcat = adb("logcat", "-d", "-v", "threadtime", "-s", "SBridgePong:I")
        version = capture_version(args.hci_capture) if args.hci_capture else None
    except (OSError, ValueError, BadZipFile, subprocess.SubprocessError) as error:
        parser.exit(1, f"Could not collect Bluetooth diagnostics: {error}\n")

    print("SBridge Bluetooth controller metadata")
    for key in DEVICE_PROPERTIES:
        print(f"{key}={values[key] or 'unavailable'}")
    for key in FIRMWARE_PROPERTIES + CONTROLLER_PROPERTIES:
        if values[key]:
            print(f"{key}={values[key]}")
    for field, value in boot_versions.items():
        print(f"qualcomm_init_{field}={value}")
    if not has_vendor_firmware and "patch_version" not in boot_versions:
        print("vendor_firmware=unavailable")
    print(f"hci_local_version={version or ('unavailable' if args.hci_capture else 'not_collected')}")
    print("\nSBridge connection-test log")
    print(logcat)


if __name__ == "__main__":
    main()
