"""Fetch only the pinned Wrapper interaction layer and Android account adapter."""
import hashlib
import os
import socket
import sys
import time
from http.client import IncompleteRead
from urllib.error import HTTPError, URLError
from pathlib import Path
from tempfile import NamedTemporaryFile
from urllib.request import urlopen

REV = "14a3f7b9845e78e3ff46f73f05c2630be0333f60"
BASE = f"https://raw.githubusercontent.com/Andrew05213/wrapper/{REV}/"
OUT = Path(__file__).resolve().parent / "mobile" / "build" / "wrapper-auth"
FILES = {
    "LICENSE": "fa8f96a9f842f192167c6c2f4bbeccfbb165f5b4b87b47d1b70f1ce50793012a",
    "lite/auth_interaction.cpp": "67f7e401db69708d0774f617f62058acb45a5d12a6eded7b1cdeaf46cae7e069",
    "lite/auth_interaction.h": "22557d7caa853b6e0b8e9d8fad075f830a0ef97ab936fa4ba28629ab8659eeda",
    "lite/auth_interaction_internal.h": "174d42ac43b6bb08fc789d5fa59e54878a66256c54a7c4e1e92bdcfeb06b7b00",
    "android-account/provider.cpp": "7f976a3de8099b8e049ad3ddda1fdd29fe0f940c9fce59ed403a4cde165ddd9d",
    "android-account/consumer-rules.pro": "93c14898c928e1198a723a5e9d0e30b97f057d1af21c427d13f04cfcae978f04",
    "android-account/src/main/java/dev/amdl/wrapper/AccountProvider.java": "316d5df84eae54ec9e284c42860d157be21765811091eacc053dad5ce844d697",
    "android-account/src/main/java/dev/amdl/wrapper/ActivityAuthorizer.java": "0d0f88f18cbb9f3bed268efa7dd80bcbe5c0b4b34db718b1b1e8b49f2ea68f01",
    "android-account/src/main/java/dev/amdl/wrapper/SessionVault.java": "5c89a9352e5de2f0a4925f6d1e5d957b717781d44cd993a610884258ef45739b",
    "android-account/src/main/java/dev/amdl/wrapper/Storefront.java": "4582231c3179c1c90a1debc739a05e273aab1d12216581a4f4ab5e74ad1b2c2e",
    "android-account/src/musickit/java/dev/amdl/wrapper/MusicKitAuthorization.java": "d602e63ac696f81d16f1980d6e33b388acc2850d837cafe6216fd123a960e6ea",
}


def check_source_tree():
    # Gradle compiles source directories recursively, not just our manifest.
    # Fail closed on unexpected sources or links; do not delete local files.
    for path in OUT.rglob("*"):
        if path.is_symlink() or (hasattr(path, "is_junction") and path.is_junction()):
            raise SystemExit(f"Unexpected link in Wrapper build cache: {path}")
        if path.suffix.lower() in {".java", ".kt", ".kts"} and path.relative_to(OUT).as_posix() not in FILES:
            raise SystemExit(f"Unexpected Wrapper source: {path}. Clean {OUT} and retry.")


def download(name):
    """Retry transient failures only. Never log URLs, bodies or headers."""
    for attempt in range(4):
        try:
            with urlopen(BASE + name, timeout=30) as response:
                return response.read(65537)
        except HTTPError as exc:
            exc.close()
            if exc.code not in {408, 429, 500, 502, 503, 504} or attempt == 3:
                raise
            reason = f"HTTP {exc.code}"
        except (URLError, TimeoutError, ConnectionError, IncompleteRead) as exc:
            cause = exc.reason if isinstance(exc, URLError) else exc
            if attempt == 3 or not isinstance(cause, (TimeoutError, ConnectionError, IncompleteRead, socket.gaierror)):
                raise
            reason = type(cause).__name__
        delay = 2 ** attempt
        print(f"{name}: {reason}, retry {attempt + 1}/3 in {delay}s", file=sys.stderr)
        time.sleep(delay)


def fetch(name, digest):
    target = OUT / name.removeprefix("lite/")
    if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest() == digest:
        return
    data = download(name)
    if len(data) > 65536 or hashlib.sha256(data).hexdigest() != digest:
        raise SystemExit(f"Wrapper {name} did not match pinned SHA-256")
    target.parent.mkdir(parents=True, exist_ok=True)
    with NamedTemporaryFile(dir=target.parent, delete=False) as tmp:
        tmp.write(data)
    try:
        os.replace(tmp.name, target)
    finally:
        Path(tmp.name).unlink(missing_ok=True)


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    check_source_tree()
    for path, expected in FILES.items():
        fetch(path, expected)
    print(f"Verified {len(FILES)} Wrapper account files including license: {REV}")
