import ai.onnxruntime.*;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.File;
import java.nio.*;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.*;
import javax.imageio.ImageIO;

/** Desktop CPU smoke check of the exact packaged model. This is not an Android device test. */
public class VerifySpatialModel {
    static String sha(File file) throws Exception {
        var digest = MessageDigest.getInstance("SHA-256");
        try (var stream = Files.newInputStream(file.toPath())) {
            byte[] bytes = new byte[65536]; int n;
            while ((n = stream.read(bytes)) >= 0) digest.update(bytes, 0, n);
        }
        return HexFormat.of().formatHex(digest.digest());
    }
    public static void main(String[] args) throws Exception {
        var root = Path.of(args[0]).toAbsolutePath();
        var asset = root.resolve("app/src/main/assets/spatial");
        var hashes = Map.of("model.onnx", "345f249eda90f33e0548890f2fe1e89662c1dbb5a8b7c10a50492558f65e85a3",
            "model.onnx_data", "c4fba31e921953367d8c5348b92296b2bf41f9cef9745ffaca01e2b1653e6d08");
        for (var item : hashes.entrySet()) if (!sha(asset.resolve(item.getKey()).toFile()).equals(item.getValue())) throw new AssertionError("hash " + item.getKey());
        var original = ImageIO.read(root.resolve("app/src/main/assets/original/splash-original.png").toFile());
        var image = new BufferedImage(518, 392, BufferedImage.TYPE_INT_RGB);
        var graphics = image.createGraphics();
        graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        graphics.drawImage(original, 0, 0, 518, 392, null); graphics.dispose();
        var input = ByteBuffer.allocateDirect(518 * 392 * 3 * 4).order(ByteOrder.nativeOrder()).asFloatBuffer();
        float[] mean = {.485f, .456f, .406f}, std = {.229f, .224f, .225f};
        for (int c = 0; c < 3; c++) for (int y = 0; y < 392; y++) for (int x = 0; x < 518; x++)
            input.put((((image.getRGB(x, y) >>> (16 - c * 8)) & 255) / 255f - mean[c]) / std[c]);
        input.flip();
        var env = OrtEnvironment.getEnvironment(); env.setTelemetry(false);
        long begin = System.nanoTime();
        try (var options = new OrtSession.SessionOptions()) {
            options.setIntraOpNumThreads(4); options.setInterOpNumThreads(1);
            try (var session = env.createSession(asset.resolve("model.onnx").toString(), options);
                 var tensor = OnnxTensor.createTensor(env, input, new long[]{1,3,392,518});
                 var result = session.run(Map.of("pixel_values", tensor))) {
                var depth = (OnnxTensor) result.get(0);
                if (!Arrays.equals(depth.getInfo().getShape(), new long[]{1,392,518})) throw new AssertionError("output shape");
                float[] values = new float[518 * 392]; depth.getFloatBuffer().get(values);
                for (float value : values) if (!Float.isFinite(value)) throw new AssertionError("nonfinite prediction");
                float[] sorted = values.clone(); Arrays.sort(sorted);
                float low = sorted[values.length / 100], high = sorted[values.length * 99 / 100];
                if (high - low <= Math.max(.00001f, Math.abs(high) * .0001f)) throw new AssertionError("constant prediction");
                var preview = new BufferedImage(518, 392, BufferedImage.TYPE_INT_RGB);
                for (int i = 0; i < values.length; i++) {
                    int value = Math.round(Math.min(1, Math.max(0, (values[i] - low) / (high - low))) * 255);
                    preview.setRGB(i % 518, i / 518, (value << 16) | (value << 8) | value);
                }
                var out = root.resolve("validation/spatial"); Files.createDirectories(out);
                ImageIO.write(preview, "png", out.resolve("depth-host.png").toFile());
                String report = String.format(Locale.ROOT, "{\"runtime\":\"onnxruntime-1.32.0-desktop-cpu\",\"fixture\":\"original/splash-original.png\",\"input\":[1,3,392,518],\"output\":[1,392,518],\"finite\":true,\"p01\":%.7f,\"p99\":%.7f,\"secondsIncludingSession\":%.3f,\"modelHashesVerified\":true,\"androidDeviceTest\":false}%n", low, high, (System.nanoTime()-begin)/1e9);
                Files.writeString(out.resolve("host-inference.json"), report); System.out.print(report);
            }
        }
    }
}
