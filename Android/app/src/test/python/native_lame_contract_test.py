#!/usr/bin/env python3
"""Host JNI integration proof using the exact Android JNI/LAME sources.

Requires the already-installed JDK, Apple clang and local ffmpeg/ffprobe. This
does not execute Android ELF libraries or validate any physical Android device.
"""
import importlib.util
import json
import math
import pathlib
import shutil
import struct
import subprocess
import tempfile
import unittest

ROOT = pathlib.Path(__file__).resolve().parents[4]
spec = importlib.util.spec_from_file_location("native_build", ROOT / "scripts/build-native-audio.py")
build = importlib.util.module_from_spec(spec)
spec.loader.exec_module(build)

JAVA = r'''
package io.github.reyanna.simo.mediaexport;
import java.io.*;
public class LameNative {
    static { System.loadLibrary("simo_lame"); }
    native long create(int rate, int channels);
    native byte[] encode(long handle, byte[] pcm);
    native byte[] encodeFloat(long handle, byte[] pcm);
    native byte[] flush(long handle);
    native byte[] tag(long handle);
    native int outputSampleRate(long handle);
    native void close(long handle);
    public static void main(String[] args) throws Exception {
        LameNative codec = new LameNative();
        int rate = Integer.parseInt(args[0]), channels = Integer.parseInt(args[1]);
        int frames = Integer.parseInt(args[2]);
        boolean floating = args.length > 4 && args[4].equals("float");
        long handle = codec.create(rate, channels);
        try (RandomAccessFile output = new RandomAccessFile(args[3], "rw")) {
            output.setLength(0);
            for (int start = 0; start < frames; start += 1024) {
                int size = Math.min(1024, frames - start);
                byte[] pcm = new byte[size * channels * (floating ? 4 : 2)];
                for (int f = 0; f < size; ++f) for (int c = 0; c < channels; ++c) {
                    double amplitude = Math.sin(2 * Math.PI * (440 + c * 110) * (start + f) / rate) * .3662109375;
                    int value = floating ? Float.floatToIntBits((float)amplitude) : (short)(amplitude * 32768);
                    int offset = (f * channels + c) * (floating ? 4 : 2);
                    pcm[offset] = (byte)value; pcm[offset + 1] = (byte)(value >> 8);
                    if (floating) { pcm[offset + 2] = (byte)(value >> 16); pcm[offset + 3] = (byte)(value >> 24); }
                }
                output.write(floating ? codec.encodeFloat(handle, pcm) : codec.encode(handle, pcm));
            }
            output.write(codec.flush(handle));
            byte[] tag = codec.tag(handle);
            if (tag.length == 0) throw new IOException("No gapless metadata");
            output.seek(0); output.write(tag); output.getFD().sync();
            System.out.println(codec.outputSampleRate(handle));
        } finally { codec.close(handle); }
    }
}
'''

class NativeLameContract(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.temp = tempfile.TemporaryDirectory(prefix="simo-native-lame-")
        cls.path = pathlib.Path(cls.temp.name)
        cls.jdk = ROOT / ".toolchain/jdk/Contents/Home"
        cls.ffprobe = shutil.which("ffprobe")
        cls.ffmpeg = shutil.which("ffmpeg")
        if not cls.ffmpeg or not cls.ffprobe:
            raise unittest.SkipTest("Existing ffmpeg and ffprobe required; no download attempted")
        lame = ROOT / "third_party/lame/lame-4.0"
        sources = [lame / "libmp3lame" / (name + ".c") for name in build.SOURCES]
        command = ["xcrun", "clang", "-dynamiclib", "-std=gnu17", "-O2", "-fPIC", "-fvisibility=hidden", "-DHAVE_CONFIG_H",
            "-I" + str(ROOT / "app/src/main/cpp/lame-config"), "-I" + str(lame), "-I" + str(lame / "include"),
            "-I" + str(lame / "libmp3lame"), "-I" + str(cls.jdk / "include"), "-I" + str(cls.jdk / "include/darwin"),
            *map(str, sources), str(ROOT / "app/src/main/cpp/lame-jni.c"), "-o", str(cls.path / "libsimo_lame.dylib")]
        result = subprocess.run(command, capture_output=True, text=True)
        if result.returncode:
            raise RuntimeError(result.stderr)
        source = cls.path / "LameNative.java"
        source.write_text(JAVA)
        subprocess.run([str(cls.jdk / "bin/javac"), "-d", str(cls.path), str(source)], check=True)

    @classmethod
    def tearDownClass(cls):
        cls.temp.cleanup()

    def encode(self, rate, channels, frames, expected_rate, floating=False):
        output = self.path / f"fixture-{rate}-{channels}-{frames}.mp3"
        result = subprocess.run([str(self.jdk / "bin/java"), "-Djava.library.path=" + str(self.path), "-cp", str(self.path),
            "io.github.reyanna.simo.mediaexport.LameNative", str(rate), str(channels), str(frames), str(output), "float" if floating else "short"], check=True, capture_output=True, text=True)
        self.assertEqual(int(result.stdout.strip()), expected_rate)
        info = json.loads(subprocess.check_output([self.ffprobe, "-v", "error", "-show_streams", "-of", "json", str(output)]))
        stream = info["streams"][0]
        self.assertEqual(stream["codec_name"], "mp3")
        self.assertEqual(int(stream["sample_rate"]), expected_rate)
        self.assertEqual(stream["channels"], channels)
        decoded = subprocess.check_output([self.ffmpeg, "-v", "error", "-i", str(output), "-f", "s16le", "-"])
        actual_frames = len(decoded) // (channels * 2)
        # LAME delay/padding metadata must trim the encoded frame padding.
        self.assertLessEqual(abs(actual_frames - round(frames * expected_rate / rate)), 2)
        values = struct.unpack("<" + "h" * (len(decoded) // 2), decoded)
        self.assertGreater(max(abs(x) for x in values), 1000)
        self.assertGreater(output.stat().st_size, 100)

    def test_stereo_44100_gapless_tag(self): self.encode(44100, 2, 44100, 44100)
    def test_mono_8000_gapless_tag(self): self.encode(8000, 1, 8000, 8000)
    def test_high_rate_resampling(self): self.encode(96000, 2, 96000, 48000)
    def test_sub_frame_clip(self): self.encode(44100, 1, 400, 44100)
    def test_float32_mono_input(self): self.encode(44100, 1, 44100, 44100, True)
    def test_float32_stereo_input(self): self.encode(48000, 2, 48000, 48000, True)

if __name__ == "__main__": unittest.main(verbosity=2)
