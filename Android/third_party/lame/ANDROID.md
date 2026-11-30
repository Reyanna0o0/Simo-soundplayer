Simo Android native audio components

LAME 4.0 - LGPL-2.0-or-later
Upstream: https://lame.sourceforge.io/
Complete original source: third_party/lame/lame-4.0/ (COPYING, AUTHORS, ChangeLog retained).
Android adapter: app/src/main/cpp/lame-jni.c and app/src/main/cpp/lame-config/config.h.
Rebuild: python3 scripts/build-native-audio.py

FFmpeg 8.0.1 - LGPL-2.1-or-later
Upstream: https://ffmpeg.org/ (official n8.0.1 source archive)
Complete original source: third_party/ffmpeg/ffmpeg-n8.0.1.tar.gz
SHA256: 679aa13a19415d5ddab91e580084e3ab20c963c8240001e5cbb955a97bdd81b1
Android adapter: app/src/main/cpp/media-jni.c
Rebuild: python3 scripts/build-native-audio.py --media-only
Dynamic libraries: libavformat.so, libavcodec.so, libavutil.so, libswresample.so.
JNI adapter: libsimo_media.so, linked dynamically to the above libraries.
GPL, nonfree, version3, network, and external codecs disabled.
CONFIG_GPL=0, CONFIG_NONFREE=0, CONFIG_VERSION3=0.
The original project's SimoAVI bridge algorithm is ported to Android JNI.
The upstream FFmpeg and LAME source files are unmodified.

Both are built with official Android NDK r30, API 29, arm64-v8a and armeabi-v7a,
with 16 KiB ELF page alignment. Complete source, adapters, configuration and
build manifests are retained in the project. Native libraries can be replaced
and the application rebuilt. These component licenses are independent of the
application license. The host FFmpeg program is used only to generate/inspect
test fixtures; it is not distributed in the APK.

Full license texts follow.
