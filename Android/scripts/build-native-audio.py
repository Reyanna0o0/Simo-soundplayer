#!/usr/bin/env python3
"""Build the retained LAME 4.0 C encoder for Android, without Gradle/CMake.

The optional NDK download is pinned to Google's repository metadata and checked
before extraction. It preserves 3 GiB free space and removes only its own ZIP
after a complete verified installation. No system SDK, home cache or iOS file is modified.
"""
import argparse
import hashlib
import json
import os
import pathlib
import shutil
import stat
import subprocess
import sys
import time
import tarfile
import urllib.request
import zipfile

ROOT = pathlib.Path(__file__).resolve().parents[1]
NDK_VERSION = "30.0.16248370"
NDK_NAME = "android-ndk-r30"
NDK_URL = "https://dl.google.com/android/repository/android-ndk-r30-darwin.zip"
NDK_BYTES = 974984488
NDK_SHA1 = "c060be96767eefbb8e0a27796d6f43115fc1a0c4"
NDK_UNPACKED_BYTES = 2987420082
RESERVE = 3 * 1024**3
NDK = ROOT / ".toolchain/ndk" / NDK_NAME
SOURCES = ["VbrTag", "bitstream", "encoder", "fft", "gain_analysis", "id3tag", "lame", "newmdct", "presets", "psymodel",
    "quantize", "quantize_pvt", "reservoir", "set_get", "tables", "takehiro", "util", "vbrquantize", "version", "mpglib_interface"]

def space(required=0):
    available = shutil.disk_usage(ROOT).free
    if available < RESERVE + required:
        raise RuntimeError(f"Insufficient disk space: {available} free; need {required} plus {RESERVE} reserve")

def digest(path, algorithm="sha256"):
    result = hashlib.new(algorithm)
    with path.open("rb") as stream:
        while data := stream.read(1024 * 1024):
            result.update(data)
    return result.hexdigest()

def install_ndk():
    properties = NDK / "source.properties"
    if properties.exists():
        if NDK_VERSION not in properties.read_text():
            raise RuntimeError("Existing NDK has a different version; refusing to overwrite it")
        return
    downloads = ROOT / ".toolchain/downloads"
    downloads.mkdir(parents=True, exist_ok=True)
    archive = downloads / "android-ndk-r30-darwin.zip"
    partial = downloads / "android-ndk-r30-darwin.zip.part"
    space(NDK_BYTES + NDK_UNPACKED_BYTES)
    if not archive.exists():
        # A previous interrupted file belongs to this exact installer and URL.
        offset = partial.stat().st_size if partial.exists() else 0
        if offset > NDK_BYTES:
            raise RuntimeError("Partial NDK download is larger than the pinned archive")
        request = urllib.request.Request(NDK_URL, headers={"Accept-Encoding": "identity", **({"Range": f"bytes={offset}-"} if offset else {})})
        with urllib.request.urlopen(request, timeout=60) as response:
            if offset and response.status != 206:
                raise RuntimeError("Server refused partial download; existing partial file was preserved")
            expected = NDK_BYTES - offset
            if response.headers.get("Content-Length") and int(response.headers["Content-Length"]) != expected:
                raise RuntimeError("Archive length differs from official pinned metadata")
            last_notice = time.monotonic()
            with partial.open("ab" if offset else "wb") as output:
                while chunk := response.read(1024 * 1024):
                    output.write(chunk); offset += len(chunk)
                    if offset > NDK_BYTES:
                        raise RuntimeError("Download exceeds pinned size")
                    if time.monotonic() - last_notice > 15:
                        space(NDK_UNPACKED_BYTES + NDK_BYTES - offset)
                        print(f"NDK download {offset}/{NDK_BYTES} bytes", flush=True)
                        last_notice = time.monotonic()
        if offset != NDK_BYTES:
            raise RuntimeError("NDK download is incomplete")
        partial.rename(archive)
    if archive.stat().st_size != NDK_BYTES or digest(archive, "sha1") != NDK_SHA1:
        raise RuntimeError("NDK archive failed official size/SHA1 validation; it was not extracted")
    archive_sha256 = digest(archive)
    space(NDK_UNPACKED_BYTES)
    stage = NDK.parent / (NDK_NAME + ".installing")
    if stage.exists():
        raise RuntimeError(f"Interrupted extraction exists at {stage}; inspect before retrying")
    stage.mkdir(parents=True)
    print("Verified NDK; extracting official archive", flush=True)
    with zipfile.ZipFile(archive) as zipped:
        members = zipped.infolist()
        if sum(item.file_size for item in members) != NDK_UNPACKED_BYTES:
            raise RuntimeError("NDK unpacked inventory differs from inspected central directory")
        for index, item in enumerate(members):
            parts = pathlib.PurePosixPath(item.filename).parts
            if not parts or parts[0] != NDK_NAME or ".." in parts or pathlib.PurePosixPath(item.filename).is_absolute():
                raise RuntimeError("Unsafe archive path")
            destination = stage.joinpath(*parts[1:])
            if not parts[1:]:
                continue
            mode = item.external_attr >> 16
            destination.parent.mkdir(parents=True, exist_ok=True)
            if item.is_dir():
                destination.mkdir(exist_ok=True)
            elif stat.S_ISLNK(mode):
                target = zipped.read(item).decode("utf-8")
                resolved = (destination.parent / target).resolve()
                if not resolved.is_relative_to(stage.resolve()):
                    raise RuntimeError("Archive symlink leaves NDK tree")
                destination.symlink_to(target)
            else:
                with zipped.open(item) as source, destination.open("wb") as output:
                    shutil.copyfileobj(source, output, 1024 * 1024)
                destination.chmod(mode & 0o777 or 0o644)
            if index % 1000 == 0:
                space(); print(f"NDK extraction {index}/{len(members)}", flush=True)
    if NDK_VERSION not in (stage / "source.properties").read_text():
        raise RuntimeError("Extracted NDK version does not match")
    stage.rename(NDK)
    (NDK.parent / "installation-receipt.json").write_text(json.dumps({"version": NDK_VERSION, "url": NDK_URL,
        "archive_bytes": NDK_BYTES, "archive_sha1": NDK_SHA1, "archive_sha256": archive_sha256,
        "unpacked_bytes": NDK_UNPACKED_BYTES, "reserve_bytes": RESERVE}, indent=2) + "\n")
    archive.unlink()
    print("NDK installed; removed the verified installation ZIP", flush=True)

def build(abis):
    toolchain = NDK / "toolchains/llvm/prebuilt/darwin-x86_64"
    clang = toolchain / "bin/clang"
    if not clang.exists():
        raise RuntimeError("Pinned NDK is not installed; use --install-ndk after authorization")
    lame = ROOT / "third_party/lame"
    config = ROOT / "app/src/main/cpp/lame-config"
    source_files = [lame / "lame-4.0/libmp3lame" / (name + ".c") for name in SOURCES]
    source_files += [ROOT / "app/src/main/cpp/lame-jni.c"]
    targets = {"arm64-v8a": "aarch64-linux-android29", "armeabi-v7a": "armv7a-linux-androideabi29",
        "x86_64": "x86_64-linux-android29", "x86": "i686-linux-android29"}
    manifest = {"ndk": NDK_VERSION, "api": 29, "source_files": {str(p.relative_to(ROOT)): digest(p) for p in source_files}, "outputs": []}
    for abi in abis:
        space(256 * 1024**2)
        output_dir = ROOT / "app/src/main/jniLibs" / abi
        output_dir.mkdir(parents=True, exist_ok=True)
        output = output_dir / "libsimo_lame.so"
        command = [str(clang), "--target=" + targets[abi], "-std=gnu17", "-O2", "-fPIC", "-fvisibility=hidden", "-shared", "-DHAVE_CONFIG_H",
            "-ffile-prefix-map=" + str(ROOT) + "=.", "-ffile-prefix-map=" + str(NDK.resolve()) + "=ndk",
            "-I" + str(config), "-I" + str(lame / "lame-4.0"), "-I" + str(lame / "lame-4.0/include"), "-I" + str(lame / "lame-4.0/libmp3lame"),
            *map(str, source_files), "-lm", "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384", "-Wl,-soname,libsimo_lame.so", "-o", str(output)]
        print("Building LAME", abi, flush=True)
        subprocess.run(command, check=True)
        subprocess.run([str(toolchain / "bin/llvm-strip"), "--strip-unneeded", str(output)], check=True)
        inspection = subprocess.run([str(toolchain / "bin/llvm-readelf"), "-h", "-l", "-d", "-Ws", str(output)], check=True, text=True, capture_output=True).stdout
        (output_dir / "libsimo_lame.readelf.txt").write_text(inspection)
        if "Java_io_github_reyanna_simo_mediaexport_LameNative_create" not in inspection:
            raise RuntimeError("JNI exports missing")
        manifest["outputs"].append({"abi": abi, "file": str(output.relative_to(ROOT)), "bytes": output.stat().st_size, "sha256": digest(output)})
    (ROOT / "third_party/lame/android-build-manifest.json").write_text(json.dumps(manifest, indent=2) + "\n")
    print(json.dumps(manifest["outputs"], indent=2), flush=True)

def build_media(abis):
    """Small dynamically linked LGPL FFmpeg. No GPL/nonfree/external codecs."""
    archive = ROOT / "third_party/ffmpeg/ffmpeg-n8.0.1.tar.gz"
    expected = "679aa13a19415d5ddab91e580084e3ab20c963c8240001e5cbb955a97bdd81b1"
    if digest(archive) != expected:
        raise RuntimeError("Retained official FFmpeg source archive SHA256 mismatch")
    scratch = ROOT / ".toolchain/native-media"
    source = scratch / "FFmpeg-n8.0.1"
    space(700 * 1024**2)
    if not source.exists():
        scratch.mkdir(parents=True, exist_ok=True)
        with tarfile.open(archive) as tar:
            for member in tar.getmembers():
                path = pathlib.PurePosixPath(member.name)
                if path.is_absolute() or ".." in path.parts or member.issym() or member.islnk():
                    raise RuntimeError("Unexpected source archive path")
            tar.extractall(scratch)
    toolchain = NDK / "toolchains/llvm/prebuilt/darwin-x86_64"
    targets = {"arm64-v8a": ("aarch64", "aarch64-linux-android29"), "armeabi-v7a": ("arm", "armv7a-linux-androideabi29")}
    decoders = "aac,alac,mp3,flac,vorbis,opus,pcm_u8,pcm_s8,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_s32be,pcm_f32le,pcm_f32be,pcm_f64le,pcm_f64be,pcm_alaw,pcm_mulaw,adpcm_ima_qt,h264,mpeg4,mjpeg"
    outputs = []
    for abi in abis:
        if abi not in targets:
            raise RuntimeError("Media compatibility build currently targets the two approved phone ABIs")
        space(500 * 1024**2)
        arch, target = targets[abi]
        directory = scratch / ("build-" + abi); directory.mkdir(exist_ok=True)
        destination = ROOT / "app/src/main/jniLibs" / abi; destination.mkdir(parents=True, exist_ok=True)
        command = [str(source / "configure"), "--target-os=android", "--arch=" + arch, "--enable-cross-compile",
            "--cc=" + str(toolchain / "bin" / (target + "-clang")), "--cxx=" + str(toolchain / "bin" / (target + "-clang++")),
            "--ar=" + str(toolchain / "bin/llvm-ar"), "--ranlib=" + str(toolchain / "bin/llvm-ranlib"), "--strip=" + str(toolchain / "bin/llvm-strip"),
            "--sysroot=" + str(toolchain / "sysroot"), "--extra-cflags=-Os -fPIC -ffile-prefix-map=" + str(ROOT) + "=. -ffile-prefix-map=" + str(NDK.resolve()) + "=ndk",
            "--extra-ldflags=-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384", "--disable-everything", "--disable-autodetect",
            "--disable-programs", "--disable-doc", "--disable-debug", "--disable-network", "--disable-asm", "--disable-avdevice",
            "--disable-avfilter", "--disable-swscale", "--disable-static", "--enable-shared", "--enable-small", "--disable-symver",
            "--enable-swresample", "--enable-protocol=file", "--enable-demuxer=aiff,caf,avi,mov,wav,flac,mp3,aac,ogg",
            "--enable-muxer=mov", "--enable-parser=h264,hevc,mpeg4video,mpegaudio,mjpeg,aac,flac,opus,vorbis",
            "--enable-decoder=" + decoders, "--enable-bsf=extract_extradata,aac_adtstoasc"]
        print("Configuring LGPL FFmpeg", abi, flush=True)
        with (directory / "configure-build.log").open("w") as log:
            subprocess.run(command, cwd=directory, stdout=log, stderr=subprocess.STDOUT, check=True)
            # FFmpeg embeds the configure command in its public version string.
            # Retain flags and versions while removing machine-specific toolchain roots.
            header = directory / "config.h"
            lines = header.read_text().splitlines(keepends=True)
            header.write_text("".join(line.replace(str(NDK.resolve()), "ndk").replace(str(ROOT), ".")
                if line.startswith("#define FFMPEG_CONFIGURATION ") else line for line in lines))
            subprocess.run(["make", "-j4"], cwd=directory, stdout=log, stderr=subprocess.STDOUT, check=True)
        config = (directory / "config.h").read_text()
        if "#define CONFIG_GPL 0" not in config or "#define CONFIG_NONFREE 0" not in config:
            raise RuntimeError("FFmpeg license configuration is not LGPL-only")
        for library in ("avutil", "swresample", "avcodec", "avformat"):
            output = destination / ("lib" + library + ".so")
            shutil.copy2(directory / ("lib" + library) / output.name, output)
            subprocess.run([str(toolchain / "bin/llvm-strip"), "--strip-unneeded", str(output)], check=True)
            outputs.append({"abi": abi, "file": str(output.relative_to(ROOT)), "sha256": digest(output), "bytes": output.stat().st_size})
        bridge = destination / "libsimo_media.so"
        bridge_source = ROOT / "app/src/main/cpp/media-jni.c"
        if bridge_source.exists():
            subprocess.run([str(toolchain / "bin/clang"), "--target=" + target, "-std=gnu17", "-Os", "-fPIC", "-shared", "-fvisibility=hidden",
                "-I" + str(source), "-I" + str(directory), str(bridge_source), "-L" + str(destination), "-lavformat", "-lavcodec", "-lswresample", "-lavutil",
                "-Wl,-z,max-page-size=16384", "-Wl,-z,common-page-size=16384", "-Wl,-soname,libsimo_media.so", "-o", str(bridge)], check=True)
            subprocess.run([str(toolchain / "bin/llvm-strip"), "--strip-unneeded", str(bridge)], check=True)
            outputs.append({"abi": abi, "file": str(bridge.relative_to(ROOT)), "sha256": digest(bridge), "bytes": bridge.stat().st_size})
    for filename in ("COPYING.LGPLv2.1", "COPYING.LGPLv3", "LICENSE.md"):
        shutil.copy2(source / filename, ROOT / "third_party/ffmpeg" / filename)
    (ROOT / "third_party/ffmpeg/android-build-manifest.json").write_text(json.dumps({"version": "8.0.1", "archive_sha256": expected,
        "license": "LGPL-2.1-or-later", "gpl": False, "nonfree": False, "ndk": NDK_VERSION, "api": 29, "outputs": outputs}, indent=2) + "\n")
    print(json.dumps(outputs, indent=2), flush=True)

if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--install-ndk", action="store_true")
    parser.add_argument("--install-only", action="store_true")
    parser.add_argument("--media-only", action="store_true")
    parser.add_argument("--abis", nargs="+", choices=["arm64-v8a", "armeabi-v7a", "x86_64", "x86"], default=["arm64-v8a", "armeabi-v7a"])
    args = parser.parse_args()
    if args.install_ndk:
        install_ndk()
    if not args.install_only:
        if args.media_only: build_media(args.abis)
        else: build(args.abis)
