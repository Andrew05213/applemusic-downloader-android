"""Fetch only the pinned, standalone Wrapper account interaction layer."""
import hashlib
import os
from pathlib import Path
from tempfile import NamedTemporaryFile
from urllib.request import urlopen

REV = "ce4f10cbd1f9c926b8dd9b8a1719be1c8e182a88"
BASE = f"https://raw.githubusercontent.com/Andrew05213/wrapper/{REV}/"
OUT = Path(__file__).resolve().parent / "mobile" / "build" / "wrapper-auth"
FILES = {
    "LICENSE": "fa8f96a9f842f192167c6c2f4bbeccfbb165f5b4b87b47d1b70f1ce50793012a",
    "lite/auth_interaction.cpp": "67f7e401db69708d0774f617f62058acb45a5d12a6eded7b1cdeaf46cae7e069",
    "lite/auth_interaction.h": "22557d7caa853b6e0b8e9d8fad075f830a0ef97ab936fa4ba28629ab8659eeda",
    "lite/auth_interaction_internal.h": "174d42ac43b6bb08fc789d5fa59e54878a66256c54a7c4e1e92bdcfeb06b7b00",
}


def fetch(name, digest):
    target = OUT / Path(name).name
    if target.is_file() and hashlib.sha256(target.read_bytes()).hexdigest() == digest:
        return
    with urlopen(BASE + name, timeout=30) as response:
        data = response.read(65537)
    if len(data) > 65536 or hashlib.sha256(data).hexdigest() != digest:
        raise SystemExit(f"Wrapper {name} did not match pinned SHA-256")
    with NamedTemporaryFile(dir=OUT, delete=False) as tmp:
        tmp.write(data)
    try:
        os.replace(tmp.name, target)
    finally:
        Path(tmp.name).unlink(missing_ok=True)


if __name__ == "__main__":
    OUT.mkdir(parents=True, exist_ok=True)
    for path, expected in FILES.items():
        fetch(path, expected)
    print(f"Verified Wrapper auth interaction and license: {REV}")
