package io.github.reyanna.simo.spatial

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SpatialCacheTest {
    @Test fun clearsOnlyGeneratedDepthAndPartialFiles() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val cache = File(app.cacheDir, "spatial-depth").apply { mkdirs() }
        val depth = File(cache, "sample.depth").apply { writeBytes(byteArrayOf(1, 2, 3)) }
        val partial = File(cache, "sample.part").apply { writeBytes(byteArrayOf(4)) }
        val unrelated = File(cache, "readme.txt").apply { writeText("keep") }
        val original = File(app.filesDir, "original.png").apply { writeText("original") }
        val model = File(app.noBackupFilesDir, "spatial-model/model.onnx").apply { parentFile!!.mkdirs(); writeText("model") }
        assertEquals(4L, SpatialDepthEngine.cacheBytes(app))
        SpatialDepthEngine.clearCache(app)
        assertEquals(0L, SpatialDepthEngine.cacheBytes(app))
        assertFalse(depth.exists()); assertFalse(partial.exists())
        assertEquals("keep", unrelated.readText()); assertEquals("original", original.readText()); assertEquals("model", model.readText())
    }
}
