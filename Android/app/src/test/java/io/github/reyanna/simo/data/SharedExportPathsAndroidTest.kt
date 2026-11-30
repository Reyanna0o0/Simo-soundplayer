package io.github.reyanna.simo.data

import android.app.Application
import androidx.core.content.FileProvider
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [29], application = Application::class)
class SharedExportPathsAndroidTest {
    @Test fun cacheReportsAndSavedExportsBothResolveWithoutExposingUnrelatedFiles() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val report = File(app.cacheDir, "exports/same.png").apply { parentFile!!.mkdirs(); writeText("cached report") }
        val saved = File(app.filesDir, "Exports/same.png").apply { parentFile!!.mkdirs(); writeText("saved export") }
        val authority = app.packageName + ".files"
        val reportUri = FileProvider.getUriForFile(app, authority, report)
        val savedUri = FileProvider.getUriForFile(app, authority, saved)
        assertNotEquals(reportUri, savedUri)
        assertEquals("cached report", app.contentResolver.openInputStream(reportUri)!!.bufferedReader().use { it.readText() })
        assertEquals("saved export", app.contentResolver.openInputStream(savedUri)!!.bufferedReader().use { it.readText() })
        val unrelated = File(app.filesDir, "not-an-export.txt").apply { writeText("private") }
        assertNotNull(runCatching { FileProvider.getUriForFile(app, authority, unrelated) }.exceptionOrNull())
    }
}
