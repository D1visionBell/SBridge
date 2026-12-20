from io import BytesIO
from pathlib import Path
import struct
from tempfile import TemporaryDirectory
import unittest
from zipfile import ZipFile

from ble_connection_log import BTSNOOP_HEADER, BTSNOOP_RECORD, capture_version, local_hci_version, qualcomm_versions


def record(packet):
    return BTSNOOP_RECORD.pack(len(packet), len(packet), 3, 0, 0) + packet


class ControllerVersionTest(unittest.TestCase):
    def test_reads_latest_successful_local_version_and_ignores_other_events(self):
        older = b"\x04\x0e\x0c\x01\x01\x10\0" + struct.pack("<BHBHH", 12, 1, 12, 70, 2)
        latest = b"\x04\x0e\x0c\x01\x01\x10\0" + struct.pack("<BHBHH", 14, 0x1234, 14, 29, 0x5678)
        failed = latest[:6] + b"\x01" + latest[7:]
        capture = BTSNOOP_HEADER + record(older) + record(latest) + record(failed)
        capture += record(b"\x04\x0c\x08" + bytes(8))
        expected = "company_id=0x001d hci_version=0x0e hci_subversion=0x1234 lmp_version=0x0e lmp_subversion=0x5678"
        self.assertEqual(local_hci_version(BytesIO(capture)), expected)
        with TemporaryDirectory() as directory:
            bugreport = Path(directory) / "bugreport.zip"
            with ZipFile(bugreport, "w") as archive:
                root = "FS/data/misc/bluetooth/logs/"
                archive.writestr(root + "btsnoop_hci.log", BTSNOOP_HEADER)
                archive.writestr(root + "btsnoop_hci.log.last", capture)
            self.assertEqual(capture_version(bugreport), expected)

    def test_missing_and_truncated_captures_are_distinct(self):
        self.assertIsNone(local_hci_version(BytesIO(BTSNOOP_HEADER)))
        with self.assertRaisesRegex(ValueError, "Incomplete btsnoop packet"):
            local_hci_version(BytesIO(BTSNOOP_HEADER + record(b"abc")[:-1]))

    def test_reads_reported_qualcomm_version_without_using_firmware_file_metadata(self):
        boot_log = (
            "I/vendor.qti.bluetooth@1.0-patch_dl_manager( 700): Current Patch Version : 0x6699\n"
            "I/vendor.qti.bluetooth@1.0-patch_dl_manager( 700): Current ROM Build Version : 0x1001\n"
            "I/vendor.qti.bluetooth@1.0-patch_dl_manager( 700): Patch Version : 0x0002\n"
        )
        self.assertEqual(qualcomm_versions(boot_log), {"patch_version": "0x6699", "rom_build_version": "0x1001"})
