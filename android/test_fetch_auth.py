"""Offline tests for the pinned Android account source fetcher."""
import hashlib
import importlib.util
import io
import ssl
import unittest
from contextlib import redirect_stderr
from pathlib import Path
from tempfile import TemporaryDirectory
from unittest.mock import call, patch
from urllib.error import HTTPError, URLError

spec = importlib.util.spec_from_file_location("fetch_auth", Path(__file__).with_name("fetch-auth.py"))
auth = importlib.util.module_from_spec(spec)
spec.loader.exec_module(auth)
DIGEST = hashlib.sha256(b"expected").hexdigest()


def http_error(code):
    return HTTPError("https://example.invalid/private", code, "private", {}, io.BytesIO())


class FetchAuthTest(unittest.TestCase):
    def setUp(self):
        folder = TemporaryDirectory()
        self.addCleanup(folder.cleanup)
        self.enterContext(patch.object(auth, "OUT", Path(folder.name)))
        self.sleep = self.enterContext(patch.object(auth.time, "sleep"))
        self.open = self.enterContext(patch.object(auth, "urlopen"))
        self.log = self.enterContext(redirect_stderr(io.StringIO()))

    def test_transient_then_cached(self):
        self.open.side_effect = [http_error(503), URLError(TimeoutError()), http_error(429), io.BytesIO(b"expected")]
        auth.fetch("LICENSE", DIGEST)
        auth.fetch("LICENSE", DIGEST)
        self.assertEqual(self.open.call_count, 4)
        self.assertEqual(self.sleep.call_args_list, [call(1), call(2), call(4)])
        self.assertNotIn("private", self.log.getvalue())
        self.assertEqual((auth.OUT / "LICENSE").read_bytes(), b"expected")

    def test_exhausted(self):
        self.open.side_effect = [http_error(503) for _ in range(4)]
        with self.assertRaises(HTTPError):
            auth.fetch("LICENSE", DIGEST)
        self.assertEqual(self.open.call_count, 4)
        self.assertEqual(self.sleep.call_count, 3)
        self.assertFalse((auth.OUT / "LICENSE").exists())

    def test_permanent_errors_fail_immediately(self):
        for error in (http_error(403), http_error(404), URLError(ssl.SSLCertVerificationError())):
            self.open.reset_mock()
            self.open.side_effect = error
            with self.assertRaises(type(error)):
                auth.fetch("LICENSE", DIGEST)
            self.open.assert_called_once()
        self.sleep.assert_not_called()

    def test_integrity_failures_preserve_existing_file(self):
        target = auth.OUT / "LICENSE"
        target.write_bytes(b"old")
        for data in (b"unexpected", b"x" * 65537):
            self.open.return_value = io.BytesIO(data)
            with self.assertRaises(SystemExit):
                auth.fetch("LICENSE", DIGEST)
            self.assertEqual(target.read_bytes(), b"old")
        self.sleep.assert_not_called()
