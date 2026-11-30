#!/usr/bin/env python3
"""Install the pinned minimum Android toolchain inside this project only."""
import argparse
import hashlib
import json
import shutil
import subprocess
import sys
import tarfile
import zipfile
from pathlib import Path

ROOT = Path(__file__).resolve().parent.parent
TOOLS = ROOT / ".toolchain"
LOCK = json.loads((ROOT / "scripts/toolchain-lock.json").read_text())


def digest(path, algorithm):
    value = hashlib.new(algorithm)
    with path.open("rb") as stream:
        for chunk in iter(lambda: stream.read(1024 * 1024), b""):
            value.update(chunk)
    return value.hexdigest()


def require_space(extra=0):
    available = shutil.disk_usage(TOOLS).free
    required = LOCK["minimumFreeBytes"] + extra
    if available < required:
        raise SystemExit(f"STOP: {available / 1024**3:.2f} GiB free; preserving 3 GiB requires {required / 1024**3:.2f} GiB before this operation.")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--accept-sdk-license", action="store_true", help="Accept the official Android SDK license saved alongside this script.")
    args = parser.parse_args()
    if not args.accept_sdk_license:
        parser.error("Read scripts/android-sdk-license.txt and pass --accept-sdk-license to install.")
    TOOLS.mkdir(exist_ok=True)
    downloads = TOOLS / "downloads"
    downloads.mkdir(exist_ok=True)
    receipt_path = TOOLS / "installation-receipt.json"
    receipts = json.loads(receipt_path.read_text()) if receipt_path.exists() else []
    for item in LOCK["packages"]:
        destination = TOOLS / item["destination"]
        if destination.is_dir() and any(r["id"] == item["id"] and r["checksum"] == item["checksum"] for r in receipts):
            print(f"Already installed: {item['id']} {item['version']}", flush=True)
            continue
        require_space(item["size"] * 4)
        archive = downloads / item["url"].split("/")[-1]
        if not archive.exists() or digest(archive, item["checksumAlgorithm"]) != item["checksum"]:
            print(f"Downloading {item['id']} {item['version']} ({item['size'] / 1024**2:.1f} MiB)", flush=True)
            subprocess.run(["curl", "-fsSL", "--retry", "2", "--connect-timeout", "20", "--max-time", "600", item["url"], "-o", str(archive)], check=True)
        actual = digest(archive, item["checksumAlgorithm"])
        if actual != item["checksum"]:
            raise SystemExit(f"Checksum mismatch for {item['id']}; archive left for inspection.")
        staging = TOOLS / ("staging-" + item["id"].replace(";", "-"))
        if staging.exists():
            shutil.rmtree(staging)
        staging.mkdir()
        if archive.name.endswith(".zip"):
            with zipfile.ZipFile(archive) as bundle:
                unpacked = sum(member.file_size for member in bundle.infolist())
            require_space(unpacked)
            subprocess.run(["unzip", "-q", str(archive), "-d", str(staging)], check=True)
        else:
            with tarfile.open(archive) as bundle:
                unpacked = sum(member.size for member in bundle.getmembers())
            require_space(unpacked)
            subprocess.run(["tar", "-xzf", str(archive), "-C", str(staging)], check=True)
        roots = [p for p in staging.iterdir() if p.name != "__MACOSX"]
        if len(roots) != 1 or not roots[0].is_dir():
            raise SystemExit(f"Unexpected archive layout for {item['id']}; inspect {staging}")
        destination.parent.mkdir(parents=True, exist_ok=True)
        if destination.exists():
            raise SystemExit(f"Unrecorded installation already exists: {destination}")
        roots[0].rename(destination)
        shutil.rmtree(staging)
        receipts = [r for r in receipts if r["id"] != item["id"]]
        receipts.append({**item, "installedBytes": unpacked, "archiveBytes": archive.stat().st_size, "archiveSha256": digest(archive, "sha256"), "verified": True})
        receipt_path.write_text(json.dumps(receipts, indent=2) + "\n")
        archive.unlink()  # Download produced by this script; checksum receipt remains.
        require_space()
        print(f"Installed {item['id']}; free {shutil.disk_usage(TOOLS).free / 1024**3:.2f} GiB", flush=True)
    license_text = (ROOT / "scripts/android-sdk-license.txt").read_text().strip()
    licenses = TOOLS / "sdk/licenses"
    licenses.mkdir(exist_ok=True)
    (licenses / "android-sdk-license").write_text(hashlib.sha1(license_text.encode()).hexdigest() + "\n")
    (TOOLS / "android-user").mkdir(exist_ok=True)
    (TOOLS / "gradle-home").mkdir(exist_ok=True)
    print("Pinned minimum toolchain installed; no Android Studio, emulator or NDK installed.")


if __name__ == "__main__":
    main()
