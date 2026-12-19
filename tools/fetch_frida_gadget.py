#!/usr/bin/env python3
"""Fetch the pinned official Frida Gadget into jniLibs, verified by SHA-256.

The gadget .so binaries are large and are not pushed through the text-only
snapshot channel, so CI (and any local build) runs this first: it downloads
the official release archive for each ABI, verifies the archive SHA-256 and
the extracted .so SHA-256 against app/src/main/assets/frida/gadget-manifest.json,
and only then installs it as libfrida-gadget.so. Existing files whose hash
already matches are left untouched.
"""
import hashlib
import json
import lzma
import pathlib
import sys
import urllib.request

ROOT = pathlib.Path(__file__).resolve().parent.parent
MANIFEST = ROOT / "app/src/main/assets/frida/gadget-manifest.json"
ASSET_SUFFIX = {
    "arm64-v8a": "android-arm64.so.xz",
    "armeabi-v7a": "android-arm.so.xz",
    "x86": "android-x86.so.xz",
    "x86_64": "android-x86_64.so.xz",
}


def sha256(data: bytes) -> str:
    return hashlib.sha256(data).hexdigest()


def main() -> int:
    manifest = json.loads(MANIFEST.read_text(encoding="utf-8"))
    version = manifest["version"]
    for abi, suffix in ASSET_SUFFIX.items():
        dest = ROOT / "app/src/main/jniLibs" / abi / "libfrida-gadget.so"
        want_so = manifest["gadgetSha256"][abi]
        want_archive = manifest["gadgetArchiveSha256"][abi]
        if dest.is_file() and sha256(dest.read_bytes()) == want_so:
            print(f"{abi}: already pinned {version}, skipping")
            continue
        url = f"https://github.com/frida/frida/releases/download/{version}/frida-gadget-{version}-{suffix}"
        print(f"{abi}: downloading {url}")
        request = urllib.request.Request(url, headers={"User-Agent": "Matheus-CI-gadget-fetch"})
        with urllib.request.urlopen(request, timeout=300) as response:
            archive = response.read()
        if sha256(archive) != want_archive:
            print(f"{abi}: archive SHA-256 mismatch, refusing", file=sys.stderr)
            return 1
        extracted = lzma.decompress(archive)
        if sha256(extracted) != want_so:
            print(f"{abi}: extracted SHA-256 mismatch, refusing", file=sys.stderr)
            return 1
        dest.parent.mkdir(parents=True, exist_ok=True)
        tmp = dest.with_suffix(".so.tmp")
        tmp.write_bytes(extracted)
        tmp.replace(dest)
        print(f"{abi}: installed Gadget {version} ({len(extracted)} bytes), hashes verified")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
