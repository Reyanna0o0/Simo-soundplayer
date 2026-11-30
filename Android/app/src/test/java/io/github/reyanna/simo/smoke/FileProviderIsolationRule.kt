package io.github.reyanna.simo.smoke

import androidx.core.content.FileProvider
import org.junit.rules.ExternalResource

/**
 * Robolectric creates a fresh application dataDir for each test while AndroidX's static
 * authority cache can outlive it. Reparse the real manifest roots for each test; never
 * replace URI generation or ContentResolver, so exports still exercise the real provider.
 */
class FileProviderIsolationRule : ExternalResource() {
    override fun before() = clearCachedRoots()
    override fun after() = clearCachedRoots()
    private fun clearCachedRoots() {
        val field = FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
        val cache = field.get(null) as MutableMap<*, *>
        synchronized(cache) { cache.clear() }
    }
}
