package io.github.reyanna.simo.spatial

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import io.github.reyanna.simo.ui.components.SpatialDepthField
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.io.DataInputStream
import java.io.DataOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

data class SpatialArtworkData(val image: Bitmap, val depth: SpatialDepthField)

/** All inference is local. Cache files are derived data, outside the library backup. */
object SpatialDepthEngine {
    private val lock = Mutex()
    private const val revision = "depth-v2-small-c3b67641-518x392-v1"
    private val modelHashes = mapOf("model.onnx" to "345f249eda90f33e0548890f2fe1e89662c1dbb5a8b7c10a50492558f65e85a3",
        "model.onnx_data" to "c4fba31e921953367d8c5348b92296b2bf41f9cef9745ffaca01e2b1653e6d08")
    suspend fun cacheBytes(context: Context): Long = withContext(Dispatchers.IO) {
        lock.withLock { cacheFiles(context).sumOf { it.length() } }
    }
    suspend fun clearCache(context: Context) = withContext(Dispatchers.IO) {
        // Serialize with inference so an in-flight writer cannot recreate a half-cleared
        // result. Original artwork, crop preferences and the bundled model are untouched.
        lock.withLock {
            cacheFiles(context).forEach { file ->
                ensureActive()
                check(file.delete() || !file.exists()) { "无法清理空间效果缓存，请稍后重试。" }
            }
        }
    }
    private fun cacheFiles(context: Context): List<File> =
        File(context.applicationContext.cacheDir, "spatial-depth").listFiles()
            ?.filter { it.isFile && it.extension in setOf("depth", "part") }.orEmpty()
    suspend fun load(context: Context, model: Any): SpatialArtworkData = withContext(Dispatchers.IO) {
        val app = context.applicationContext
        val uri = when(model) {
            is File -> Uri.fromFile(model)
            is Uri -> model
            is String -> if (model.startsWith('/')) Uri.fromFile(File(model)) else Uri.parse(model)
            else -> error("空间效果无法读取这张图片。")
        }
        require(uri.scheme in setOf("content", "file")) { "空间效果需要本地图片。" }
        val key = MessageDigest.getInstance("SHA-256").apply {
            update(revision.toByteArray())
            app.contentResolver.openInputStream(uri)?.use { input -> val buffer = ByteArray(65536); var total = 0L
                while (true) { ensureActive(); val n = input.read(buffer); if (n < 0) break; total += n; require(total <= 100L * 1024 * 1024) { "空间效果图片过大。" }; update(buffer, 0, n) }
            } ?: error("无法读取空间效果图片。")
        }.digest().joinToString("") { "%02x".format(it) }
        val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(app.contentResolver, uri)) { decoder, info, _ ->
            decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
            val max = maxOf(info.size.width, info.size.height); if (max > 2048) decoder.setTargetSize((info.size.width * 2048L / max).toInt().coerceAtLeast(1), (info.size.height * 2048L / max).toInt().coerceAtLeast(1))
        }
        try {
            lock.withLock {
                ensureActive()
                val directory = File(app.cacheDir, "spatial-depth").apply { mkdirs() }
                val cache = File(directory, "$key.depth")
                val cached = runCatching { DataInputStream(cache.inputStream().buffered()).use { input ->
                    require(input.readInt() == 0x53445031); val w = input.readInt(); val h = input.readInt()
                    require(w in 2..2048 && h in 2..2048 && cache.length() == 12L + w * h)
                    SpatialDepthField(w, h, ByteArray(w * h).also(input::readFully))
                } }.getOrNull()
                if (cached != null) { cache.setLastModified(System.currentTimeMillis()); return@withLock SpatialArtworkData(bitmap, cached) }
                val modelDirectory = File(app.noBackupFilesDir, "spatial-model/$revision").apply { mkdirs() }
                for ((name, expected) in modelHashes) {
                    val target = File(modelDirectory, name)
                    if (!target.isFile || hash(target) != expected) {
                        val part = File(modelDirectory, "$name.part")
                        try {
                            app.assets.open("spatial/$name").use { input ->
                                part.outputStream().use { output ->
                                    val buffer = ByteArray(65536)
                                    while (true) {
                                        ensureActive()
                                        val n = input.read(buffer)
                                        if (n < 0) break
                                        require(modelDirectory.usableSpace > 128L * 1024 * 1024) { "空间不足，无法准备景深模型。" }
                                        output.write(buffer, 0, n)
                                    }
                                }
                            }
                            check(hash(part) == expected) { "景深模型校验失败。" }
                            check(part.renameTo(target)) { "无法保存景深模型。" }
                        } finally { part.delete() }
                    }
                }
                ensureActive()
                val depth = infer(bitmap, File(modelDirectory, "model.onnx"))
                ensureActive()
                val partial = File(directory, "$key.part")
                try { DataOutputStream(partial.outputStream().buffered()).use { out -> out.writeInt(0x53445031); out.writeInt(depth.width); out.writeInt(depth.height); out.write(depth.values) }
                    check(partial.renameTo(cache)); directory.listFiles()?.filter { it.extension == "depth" }?.sortedByDescending { it.lastModified() }?.drop(200)?.forEach(File::delete)
                } finally { partial.delete() }
                SpatialArtworkData(bitmap, depth)
            }
        } catch (failure: Throwable) { bitmap.recycle(); throw failure }
    }
    private fun hash(file: File): String = MessageDigest.getInstance("SHA-256").apply { file.inputStream().use { input -> val buffer = ByteArray(65536); while(true) { val n = input.read(buffer); if(n < 0) break; update(buffer, 0, n) } } }.digest().joinToString("") { "%02x".format(it) }
    private suspend fun infer(bitmap: Bitmap, model: File): SpatialDepthField = coroutineScope {
        val width = 518; val height = 392
        val scaled = Bitmap.createScaledBitmap(bitmap, width, height, true)
        val pixels = IntArray(width * height); scaled.getPixels(pixels, 0, width, 0, 0, width, height); if (scaled !== bitmap) scaled.recycle()
        val input = ByteBuffer.allocateDirect(3 * width * height * 4).order(ByteOrder.nativeOrder()).asFloatBuffer()
        val mean = floatArrayOf(.485f, .456f, .406f); val std = floatArrayOf(.229f, .224f, .225f)
        for (channel in 0..2) for (pixel in pixels) input.put((((pixel ushr (16 - channel * 8)) and 255) / 255f - mean[channel]) / std[channel])
        input.flip()
        val environment = OrtEnvironment.getEnvironment().also { it.setTelemetry(false) }
        OrtSession.SessionOptions().use { options ->
            options.setIntraOpNumThreads(minOf(4, Runtime.getRuntime().availableProcessors()).coerceAtLeast(1))
            options.setInterOpNumThreads(1)
            environment.createSession(model.path, options).use { session ->
                OnnxTensor.createTensor(environment, input, longArrayOf(1, 3, height.toLong(), width.toLong())).use { tensor ->
                    OrtSession.RunOptions().use { run ->
                        val terminate = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) { try { awaitCancellation() } finally { runCatching { run.setTerminate(true) } } }
                        try {
                            session.run(mapOf("pixel_values" to tensor), run).use { output ->
                                val depth = output[0] as OnnxTensor
                                val shape = depth.info.shape
                                require(shape.contentEquals(longArrayOf(1, height.toLong(), width.toLong()))) { "景深模型返回了不兼容的尺寸。" }
                                val values = FloatArray(width * height); depth.floatBuffer.get(values)
                                ensureActive(); SpatialDepthField.normalize(width, height, values)
                            }
                        } finally { withContext(NonCancellable) { terminate.cancelAndJoin() } }
                    }
                }
            }
        }
    }
}
