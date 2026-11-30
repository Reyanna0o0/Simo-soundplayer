#!/usr/bin/env python3
"""Host JNI + exact retained FFmpeg 8.0.1 source integration tests, not device tests."""
import importlib.util
import json
import pathlib
import shutil
import struct
import subprocess
import tempfile
import unittest
import wave

ROOT = pathlib.Path(__file__).resolve().parents[4]
JAVA = r'''
package io.github.reyanna.simo.mediaexport;
import java.io.*;
public class MediaNative {
    static { System.loadLibrary("simo_media"); }
    native long open(String path, long first, long last);
    native int[] info(long handle);
    native byte[] read(long handle, NativeCancellation cancellation);
    native void close(long handle);
    native long createResampler(int ir, int ic, int ie, int or, int oc, int oe);
    native byte[] resample(long handle, byte[] input);
    native void closeResampler(long handle);
    native void remuxAvi(String input, String output, NativeCancellation cancellation);
    public static void main(String[] args) throws Exception {
        MediaNative codec = new MediaNative();
        NativeCancellation cancellation = new NativeCancellation(args[0].equals("cancel"));
        if (args[0].equals("avi")) { codec.remuxAvi(args[1], args[2], cancellation); return; }
        if (args[0].equals("resample")) {
            long handle = codec.createResampler(44100, 1, 5, 48000, 2, 5);
            try (FileOutputStream out = new FileOutputStream(args[2])) {
                out.write(codec.resample(handle, java.nio.file.Files.readAllBytes(java.nio.file.Path.of(args[1]))));
                while (true) { byte[] b = codec.resample(handle, null); if (b.length == 0) break; out.write(b); }
            } finally { codec.closeResampler(handle); }
            return;
        }
        long handle = codec.open(args[1], Long.parseLong(args[3]), Long.parseLong(args[4]));
        try (FileOutputStream out = new FileOutputStream(args[2])) {
            int[] info = codec.info(handle);
            System.out.println(info[0] + "," + info[1] + "," + info[2]);
            while (true) { byte[] b = codec.read(handle, cancellation); if (b == null) break; out.write(b); }
        } finally { codec.close(handle); }
    }
}
class NativeCancellation {
    private final boolean value;
    NativeCancellation(boolean cancelled) { value = cancelled; }
    public boolean isCancelled() { return value; }
}
'''

class NativeMediaContract(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="simo-native-media-")
        cls.path = pathlib.Path(cls.temp.name)
        cls.jdk = ROOT / ".toolchain/jdk/Contents/Home"
        cls.ffmpeg = shutil.which("ffmpeg")
        cls.ffprobe = shutil.which("ffprobe")
        if not cls.ffmpeg or not cls.ffprobe:
            raise unittest.SkipTest("Existing fixture generator required; no download attempted")
        source = ROOT / ".toolchain/native-media/FFmpeg-n8.0.1"
        build = ROOT / ".toolchain/native-media/build-host-tests"
        build.mkdir(parents=True, exist_ok=True)
        if not (build / "config.h").exists():
            arguments = [str(source / "configure"), "--cc=clang", "--target-os=darwin", "--disable-everything", "--disable-autodetect", "--disable-programs",
                "--disable-doc", "--disable-debug", "--disable-network", "--disable-asm", "--disable-avdevice", "--disable-avfilter", "--disable-swscale",
                "--enable-pic", "--disable-shared", "--enable-static", "--enable-small", "--enable-swresample", "--enable-protocol=file",
                "--enable-demuxer=aiff,caf,avi,mov,wav,flac,mp3,aac,ogg", "--enable-muxer=mov", "--enable-parser=h264,hevc,mpeg4video,mpegaudio,mjpeg,aac,flac,opus,vorbis",
                "--enable-decoder=aac,alac,mp3,flac,vorbis,opus,pcm_u8,pcm_s8,pcm_s16le,pcm_s16be,pcm_s24le,pcm_s24be,pcm_s32le,pcm_s32be,pcm_f32le,pcm_f32be,pcm_f64le,pcm_f64be,pcm_alaw,pcm_mulaw,adpcm_ima_qt,h264,mpeg4,mjpeg",
                "--enable-bsf=extract_extradata,aac_adtstoasc"]
            with (build / "test-build.log").open("w") as log:
                subprocess.run(arguments, cwd=build, stdout=log, stderr=subprocess.STDOUT, check=True)
                subprocess.run(["make", "-j4"], cwd=build, stdout=log, stderr=subprocess.STDOUT, check=True)
        command = ["xcrun", "clang", "-dynamiclib", "-std=gnu17", "-O2", "-fPIC", "-fvisibility=hidden", "-I" + str(source), "-I" + str(build),
            "-I" + str(cls.jdk / "include"), "-I" + str(cls.jdk / "include/darwin"), str(ROOT / "app/src/main/cpp/media-jni.c"),
            *[str(build / ("lib" + name) / ("lib" + name + ".a")) for name in ("avformat", "avcodec", "swresample", "avutil")],
            "-lm", "-pthread", "-o", str(cls.path / "libsimo_media.dylib")]
        result = subprocess.run(command, capture_output=True, text=True)
        if result.returncode: raise RuntimeError(result.stderr)
        java = cls.path / "MediaNative.java"; java.write_text(JAVA)
        subprocess.run([str(cls.jdk / "bin/javac"), "-d", str(cls.path), str(java)], check=True)

    @classmethod
    def tearDownClass(cls): cls.temp.cleanup()

    def run_native(self, mode, source, output, first=0, last=-1, check=True):
        return subprocess.run([str(self.jdk / "bin/java"), "-Djava.library.path=" + str(self.path), "-cp", str(self.path),
            "io.github.reyanna.simo.mediaexport.MediaNative", mode, str(source), str(output), str(first), str(last)], check=check, capture_output=True, text=True)

    def pcm32(self, name="source.wav", rate=48000, count=48000):
        source = self.path / name
        values = [((i * 65539) % 0x7fffffff) * (-1 if i % 2 else 1) for i in range(count)]
        raw = struct.pack("<" + "i" * count, *values)
        with wave.open(str(source), "wb") as stream:
            stream.setnchannels(1); stream.setsampwidth(4); stream.setframerate(rate); stream.writeframes(raw)
        return source, raw

    def test_pcm32_clip_preserves_low_bits_and_sample_count(self):
        source, raw = self.pcm32(); out = self.path / "slice.raw"
        result = self.run_native("decode", source, out, 101, 779)
        self.assertEqual(result.stdout.strip(), "48000,1,3")
        self.assertEqual(out.read_bytes(), raw[4848*4:37392*4])

    def test_aiff_24_decodes_without_16bit_reduction(self):
        source, raw = self.pcm32(); aiff = self.path / "fixture.aiff"; out = self.path / "aiff.raw"
        subprocess.run([self.ffmpeg, "-v", "error", "-y", "-i", str(source), "-c:a", "pcm_s24be", str(aiff)], check=True)
        result = self.run_native("decode", aiff, out)
        self.assertEqual(result.stdout.strip(), "48000,1,3")
        expected = b"".join(struct.pack("<i", value[0] & ~255) for value in struct.iter_unpack("<i", raw))
        self.assertEqual(out.read_bytes(), expected)

    def test_caf_float64_exact_precision(self):
        source = self.path / "fixture.caf"; out = self.path / "caf.raw"
        values = [0.1234567890123, -0.9999999998, 0.00000000009, 0.5] * 256
        raw = struct.pack("<" + "d" * len(values), *values)
        source.write_bytes(b"caff" + struct.pack(">HH", 1, 0) + b"desc" + struct.pack(">Qd4sIIIII", 32, 44100., b"lpcm", 3, 8, 1, 1, 64)
            + b"data" + struct.pack(">QI", len(raw)+4, 0) + raw)
        result = self.run_native("decode", source, out)
        self.assertEqual(result.stdout.strip(), "44100,1,5")
        self.assertEqual(out.read_bytes(), raw)

    def test_float64_resampler_keeps_high_precision_output(self):
        source = self.path / "input-double.raw"; out = self.path / "output-double.raw"
        source.write_bytes(struct.pack("<" + "d" * 44100, *([0.1234567890123] * 44100)))
        self.run_native("resample", source, out)
        values = struct.unpack("<" + "d" * (len(out.read_bytes())//8), out.read_bytes())
        self.assertEqual(len(values), 48000*2)
        # iOS explicitly duplicates mono to stereo at unity gain.
        # Resampling FIR phases introduce approximately 1.4e-6 ripple for this DC fixture.
        self.assertTrue(all(abs(value - .1234567890123) < 2e-6 for value in values[200:-200]))
        self.assertTrue(any(round(value * 32768) / 32768 != value for value in values))

    def test_native_cancellation_stops_before_pcm_output(self):
        source, _ = self.pcm32(); out = self.path / "cancel.raw"
        result = self.run_native("cancel", source, out, check=False)
        self.assertNotEqual(result.returncode, 0); self.assertEqual(out.stat().st_size, 0)
        self.assertIn("cancelled", result.stderr)

    def test_avi_remux_retains_video_and_audio(self):
        source = self.path / "fixture.avi"; out = self.path / "fixture.mov"
        subprocess.run([self.ffmpeg, "-v", "error", "-y", "-f", "lavfi", "-i", "color=c=red:s=32x32:r=10:d=1", "-f", "lavfi", "-i", "sine=frequency=440:duration=1", "-c:v", "mpeg4", "-c:a", "libmp3lame", "-shortest", str(source)], check=True)
        self.run_native("avi", source, out)
        info = json.loads(subprocess.check_output([self.ffprobe, "-v", "error", "-show_streams", "-of", "json", str(out)]))
        self.assertEqual([s["codec_name"] for s in info["streams"]], ["mpeg4", "mp3"])
        subprocess.run([self.ffmpeg, "-v", "error", "-i", str(out), "-f", "null", "-"], check=True)

if __name__ == "__main__": unittest.main(verbosity=2)
