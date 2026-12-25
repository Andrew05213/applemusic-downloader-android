"""Offline harness: no emulator, accounts, provider, network, or audio."""
import subprocess
import tempfile
import unittest
from pathlib import Path

from preview_check import Device


def cp(code=0, out=b"", err=b""):
    return subprocess.CompletedProcess([], code, out, err)


class HarnessTests(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)

    def device(self, responses):
        calls = []
        def invoke(args, capture_output, timeout):
            self.assertGreater(timeout, 0)
            self.assertEqual(args[:3], ["adb", "-s", "emulator-5554"])
            calls.append(args[3:])
            response = responses.pop(0)
            if isinstance(response, Exception):
                raise response
            return response
        return Device(Path(self.temp.name), invoke), calls

    def test_recover_read_only_observation_once(self):
        d, calls = self.device([cp(1, err=b"error: device offline"), cp(), cp(out=b"device"), cp(out=b"ok")])
        self.assertEqual(d.adb("exec-out","cat","/sdcard/amdl_preview.xml",safe_retry=True), b"ok")
        self.assertEqual(d.reconnects, 1)
        self.assertEqual(calls[0], calls[-1])
        self.assertEqual(calls[1], ["reconnect"])

    def test_never_repeat_ambiguous_tap(self):
        d, calls = self.device([subprocess.TimeoutExpired("adb", 15)])
        with self.assertRaisesRegex(RuntimeError, "timeout"):
            d.adb("shell","input","tap","12","34")
        self.assertEqual(len(calls), 1)

    def test_unrecovered_disconnect_fails_not_passes(self):
        d, calls = self.device([cp(1,err=b"error: closed"),cp(),cp(out=b"device"),cp(1,err=b"error: closed")])
        with self.assertRaisesRegex(RuntimeError, "closed"):
            d.adb("get-state",safe_retry=True)
        self.assertEqual(len(calls), 4)

    def test_read_nontransport_failure_is_not_retried(self):
        d, calls = self.device([cp(1,err=b"permission denied")])
        with self.assertRaisesRegex(RuntimeError, "permission denied"):
            d.adb("get-state",safe_retry=True)
        self.assertEqual(len(calls), 1)

    def test_last_success_survives_new_failed_stage(self):
        d, _ = self.device([])
        d.mark("cold-launch"); d.ok()
        d.mark("rotate"); d.record("failed")
        self.assertEqual(d.last_ok, "cold-launch")
        self.assertIn('"status": "failed"', (d.out/"timeline.jsonl").read_text(encoding="utf-8"))


if __name__ == "__main__":
    unittest.main()
