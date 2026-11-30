# 第三方组件与许可记录

`app/src/main/assets/licenses/runtime-components.json` 记录实际 debugRuntimeClasspath 的组件坐标、制品 SHA-256 与其官方 POM 许可声明。`THIRD_PARTY.txt` 汇总组件清单及原始许可证/NOTICE，应用的开源许可页面读取该文件。测试和构建工具不计入 APK 运行依赖。

刷新流程（先使用已安装的项目工具链）：

```sh
./scripts/build.sh :app:writeThirdPartyArtifacts
python3 scripts/collect-third-party.py
./scripts/build.sh :app:assembleDebug
```

记录包含 AndroidX / Compose / Media3、Kotlin、Coroutines、Serialization、Coil、OkHttp / Okio、Guava、Accompanist、SMBJ / asn-one / MBassador、PDFBox Android、Bouncy Castle、SLF4J、JSpecify 及 ONNX Runtime。完整坐标以生成的 JSON 为准。

PDFBox Android 固定 `2.0.27.0`，不添加 JP2 可选组件或 JCenter。它与 SMBJ 使用同一套 Bouncy Castle `jdk18on:1.79`（prov / pkix / util），移除 PDFBox 默认的 `jdk15to18:1.72`，避免同名 class 冲突。未移除实际加密实现。

原始许可依据：

- PDFBox Android：https://github.com/TomRoush/PdfBox-Android
- Bouncy Castle 1.79：https://github.com/bcgit/bc-java/blob/r1rv79/LICENSE.html
- MBassador 1.3.0：https://github.com/bennidi/mbassador/blob/1.3.0/LICENSE
- Apache 2.0：https://www.apache.org/licenses/LICENSE-2.0.txt

`NATIVE_AUDIO.txt` 单独记录 LAME / FFmpeg 的实际版本、源码校验和、适配代码与重建方式，并包含上游许可原文。原项目源码/视觉素材说明保留在 `LICENSE.txt` 与 `ASSETS.md`。分发包需同时保留这些文件和相应源码材料；具体本地重建入口见 `NATIVE_AUDIO.txt`。

ONNX Runtime Android 固定为 `1.32.0`。AAR 仅随附 1DS notice，完整 MIT 和第三方声明从 Microsoft 同版本官方 PyPI 发布包提取；发布包 SHA-256 已按官方 JSON 核对，来源记录在 `licenses/ONNXRuntime-provenance.json`。不安装或执行该 PyPI 包，APK 只使用 Android AAR 的 ARMv7 / ARM64 原生库。模型与转换来源另外记录在 `assets/spatial/manifest.json`。
