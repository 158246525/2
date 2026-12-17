"""Check the exact candidate APK's native ABI and ELF page alignment; not a runtime test."""
from pathlib import PurePosixPath
import argparse
import struct
from zipfile import ZipFile

p = argparse.ArgumentParser(description=__doc__)
p.add_argument("apk")
ns = p.parse_args()
required = {"arm64-v8a": (2, 183), "armeabi-v7a": (1, 40), "x86": (1, 3), "x86_64": (2, 62)}
providers = set()
checked = 0
page = 16384

def require(value, detail):
    if not value:
        raise SystemExit(detail)

with ZipFile(ns.apk) as apk:
    members = set()
    for row in apk.infolist():
        path = PurePosixPath(row.filename)
        if len(path.parts) != 3 or path.parts[0] != "lib" or path.suffix != ".so":
            continue
        require(path not in members, f"Duplicate ZIP member: {path}")
        members.add(path)
        abi = path.parts[1]
        require(abi in required, f"Unexpected architecture directory: {path}")
        blob = apk.read(row)
        require(len(blob) >= 64 and blob[:4] == b"\x7fELF" and blob[5] == 1, f"Not a little-endian ELF: {path}")
        cls, machine = required[abi]
        require(blob[4] == cls and struct.unpack_from("<H", blob, 18)[0] == machine, f"ELF architecture mismatch: {path}")
        is64 = cls == 2
        off = struct.unpack_from("<Q" if is64 else "<I", blob, 32 if is64 else 28)[0]
        size, count = struct.unpack_from("<HH", blob, 54 if is64 else 42)
        require(size >= (56 if is64 else 32) and off + size * count <= len(blob), f"Invalid ELF program headers: {path}")
        load = 0
        for idx in range(count):
            i = off + idx * size
            if struct.unpack_from("<I", blob, i)[0] != 1:
                continue
            load += 1
            file_offset, virtual = struct.unpack_from("<QQ" if is64 else "<II", blob, i + (8 if is64 else 4))
            align = struct.unpack_from("<Q" if is64 else "<I", blob, i + (48 if is64 else 28))[0]
            require(align >= page and (file_offset - virtual) % page == 0, f"16 KiB load alignment failure: {path}")
        require(load, f"No loadable ELF segments: {path}")
        checked += 1
        if path.name == "libsherpa-onnx-jni.so":
            providers.add(abi)
require(providers == required.keys(), f"Missing speech runtime ABI(s): {sorted(required.keys() - providers)}")
print(f"Passed: exact APK contains four speech ABIs and {checked} libraries with 16 KiB ELF load alignment (static only).")
