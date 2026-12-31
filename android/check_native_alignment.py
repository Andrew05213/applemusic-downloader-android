"""Verify the ELF load segments in the 64-bit Android APK, alongside zipalign."""
import struct
import sys
from zipfile import ZipFile

PAGE = 16 * 1024


def check_library(name, data):
    if data[:6] != b"\x7fELF\x02\x01":
        raise ValueError(f"{name}: expected a little-endian ELF64 library")
    offset, = struct.unpack_from("<Q", data, 32)
    stride, count = struct.unpack_from("<HH", data, 54)
    if stride < 56 or offset + stride * count > len(data):
        raise ValueError(f"{name}: invalid program header table")
    loads = 0
    for i in range(count):
        kind, _, file_pos, address, _, _, _, alignment = struct.unpack_from("<II6Q", data, offset + i * stride)
        if kind == 1:  # PT_LOAD
            loads += 1
            if alignment < PAGE or alignment & (alignment - 1) or (address - file_pos) % PAGE:
                raise ValueError(f"{name}: segment {i} is not 16 KiB aligned")
    if not loads:
        raise ValueError(f"{name}: missing PT_LOAD segments")


if __name__ == "__main__":
    with ZipFile(sys.argv[1]) as apk:
        for abi in ("arm64-v8a", "x86_64"):
            libs = [n for n in apk.namelist() if n.startswith(f"lib/{abi}/") and n.endswith(".so")]
            if not libs:
                raise SystemExit(f"Missing ABI {abi}")
            for name in libs:
                check_library(name, apk.read(name))
            print(f"16 KiB ELF alignment OK: {abi}, {len(libs)} libraries")
