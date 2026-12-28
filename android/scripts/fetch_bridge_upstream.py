"""Fetch the pinned Go downloader source used by the Android bridge module."""
import hashlib
import io
import tarfile
from pathlib import Path
from urllib.request import urlopen

REV = "0bd54fbbfa50931e2f4fa16032d9aaeeaca0d89c"
SHA256 = "34e75dd64d763b15e57ba3ee99ff9c22d12cce4b2a2ae9cf220fc45333736e53"
URL = f"https://codeload.github.com/Andrew05213/applemusic-downloader-native/tar.gz/{REV}"
ROOT = Path(__file__).resolve().parent.parent
OUT = ROOT / "bridge" / "upstream" / "apple-music-downloader"
MARKER = OUT / ".commit"


def main() -> None:
    if MARKER.is_file() and MARKER.read_text(encoding="ascii").strip() == REV:
        return
    with urlopen(URL, timeout=120) as response:
        data = response.read(32 * 1024 * 1024 + 1)
    if len(data) > 32 * 1024 * 1024 or hashlib.sha256(data).hexdigest() != SHA256:
        raise SystemExit("Native downloader archive did not match pinned SHA-256")
    if OUT.exists():
        import shutil
        shutil.rmtree(OUT)
    OUT.mkdir(parents=True)
    prefix = f"applemusic-downloader-native-{REV}/apple-music-downloader/"
    count = 0
    with tarfile.open(fileobj=io.BytesIO(data), mode="r:gz") as archive:
        for member in archive.getmembers():
            if not member.isfile() or not member.name.startswith(prefix):
                continue
            relative = member.name[len(prefix):]
            if not relative or ".." in Path(relative).parts or member.name.startswith("/"):
                raise SystemExit("Unsafe path in native downloader archive")
            target = OUT / relative
            target.parent.mkdir(parents=True, exist_ok=True)
            source = archive.extractfile(member)
            if source is None:
                raise SystemExit(f"Missing archive entry: {relative}")
            target.write_bytes(source.read())
            count += 1
    if count == 0:
        raise SystemExit("Native downloader archive contained no Go module sources")
    MARKER.write_text(REV + "\n", encoding="ascii")
    print(f"Extracted {count} Go source files at {REV}")


if __name__ == "__main__":
    main()
