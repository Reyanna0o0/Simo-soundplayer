# Building the Android source / Android 源码构建

Building the source is separate from installing the signed APK. The pinned setup below is for macOS ARM64; Android output targets ARM64 / ARMv7 phones, API 29+.

```sh
cd Android
python3 scripts/install-toolchain.py --help
# Read the displayed Android SDK license before accepting it.
python3 scripts/install-toolchain.py --accept-sdk-license
python3 scripts/prepare-spatial-model.py
./scripts/build.sh :app:assembleDebug
./scripts/check.sh
```

The installer keeps Java, Android SDK, Gradle, test caches and a locally generated development signing key inside `.toolchain`. None are distributed in this source tree. Keep your own signing key for future in-place updates; it cannot replace the maintainer's signing identity. The generated APK is under `app/build/outputs/apk/debug/`.

模型下载器按 `app/src/main/assets/spatial/manifest.json` 中固定 revision 与 SHA-256 核对两个模型文件。已有完整文件时不重新下载，不安装训练工具链，不上传图片。模型及 ONNX Runtime 的许可和来源在 `app/src/main/assets/licenses/`。

## Native audio rebuild

```sh
python3 scripts/build-native-audio.py --help
python3 scripts/build-native-audio.py --install-ndk
python3 scripts/build-native-audio.py --media-only
./scripts/build.sh :app:assembleDebug
```

Review `--help` before running: the script retains its own pinned NDK under `.toolchain`, requires free space, and produces `app/src/main/jniLibs/{arm64-v8a,armeabi-v7a}`. LAME and FFmpeg source, JNI adapters, configuration, licenses and SHA-256 build manifests are included. These libraries can be modified and rebuilt independently of the app license. See [native source details](../third_party/lame/ANDROID.md).

Upstream FFmpeg 8.0.1 is retained as its complete source tarball. LAME 4.0 source files are retained; one upstream Finder `.DS_Store` metadata file is omitted from this public copy and recorded under `publicDistribution` in its provenance file. None of the 21 Android LAME build inputs is changed or omitted.

`reference/ios-build44-manifest.json` records the reference revision. `prepare_reference.py --source ...` can refresh approved assets from a clean checkout of that exact iOS revision; it is not required for an ordinary build because the selected artwork and five language resources are included.

`check.sh` separates core, backup filesystem, API 29 UI, and API 36 UI test processes. These host checks do not substitute for physical Android playback, output routing, NAS, PiP or sensor validation. The final release receipt must identify the exact frozen source and APK, rather than reuse an earlier development build's report.
