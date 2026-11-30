package io.github.reyanna.simo.backup

import org.junit.Assert.*
import org.junit.Test
import org.junit.Rule
import org.junit.rules.TemporaryFolder
import java.io.File

class RestoreSwapTest {
    @get:Rule val temporary = TemporaryFolder()
    private class ProcessDeath : Error()
    private data class Setup(val targets: List<RestoreTarget>, val rollback: File)
    private fun setup(): Setup {
        val root = temporary.newFolder()
        val targets = listOf("database", "WorkAssets", "SavedClips").map { name ->
            val original = File(root, "live/$name")
            if (name != "SavedClips") { original.mkdirs(); File(original, "original").writeText(name) }
            val replacement = File(root, "stage/$name").apply { mkdirs() }
            File(replacement, "replacement").writeText(name)
            RestoreTarget(name, original, replacement)
        }
        return Setup(targets, File(root, "rollback"))
    }
    private fun assertOriginal(setup: Setup) {
        setup.targets.forEach { target ->
            if (target.name == "SavedClips") assertFalse(target.destination.exists())
            else {
                assertEquals(target.name, File(target.destination, "original").readText())
                assertFalse(File(target.destination, "replacement").exists())
            }
        }
    }

    @Test fun everyInterruptedInstallRestoresOriginalLibraryAndInitiallyAbsentFolder() {
        val points = listOf("installing") + listOf("database", "WorkAssets", "SavedClips").flatMap { listOf("saved:$it", "installed:$it") }
        for (point in points) {
            val setup = setup(); var phase = "prepared"; var absent = emptySet<String>()
            try {
                RestoreSwap(setup.targets, setup.rollback, {}, { if (it == point) throw ProcessDeath() }).install(
                    begin = { absent = it; phase = "installing" }, finish = { phase = "complete" })
                fail("Expected interruption at $point")
            } catch (_: ProcessDeath) { }
            assertEquals("installing", phase)
            RestoreSwap(setup.targets, setup.rollback, {}).rollBack(absent)
            assertOriginal(setup)
            RestoreSwap(setup.targets, setup.rollback, {}).rollBack(absent)
            assertOriginal(setup)
        }
    }

    @Test fun interruptedRollbackIsIdempotentBeforeAndAfterEachOriginalRename() {
        for (point in listOf("removed:database", "restored:database", "removed:WorkAssets", "restored:WorkAssets", "restored:SavedClips")) {
            val setup = setup(); var absent = emptySet<String>()
            RestoreSwap(setup.targets, setup.rollback, {}).install({ absent = it }, {})
            try { RestoreSwap(setup.targets, setup.rollback, {}, { if (it == point) throw ProcessDeath() }).rollBack(absent) }
            catch (_: ProcessDeath) { }
            RestoreSwap(setup.targets, setup.rollback, {}).rollBack(absent)
            assertOriginal(setup)
        }
    }

    @Test fun completedSwapKeepsOldLibraryAndPublishesAllReplacements() {
        val setup = setup(); var completed = false
        RestoreSwap(setup.targets, setup.rollback, {}).install({}, { completed = true })
        assertTrue(completed)
        setup.targets.forEach { assertEquals(it.name, File(it.destination, "replacement").readText()) }
        assertEquals("database", File(setup.rollback, "database/original").readText())
    }

    @Test fun existingRollbackCannotBeOverwritten() {
        val setup = setup(); setup.rollback.mkdirs(); File(setup.rollback, "database").writeText("preserve")
        assertThrows(IllegalStateException::class.java) { RestoreSwap(setup.targets, setup.rollback, {}).install({}, {}) }
        assertEquals("preserve", File(setup.rollback, "database").readText())
        assertOriginal(setup)
    }

    @Test fun archivePathsRejectTraversalUnrelatedFilesAndControlCharacters() {
        listOf("../database/hibiki.db", "/database/hibiki.db", "files/WorkAssets/../secret", "files/WorkAssets//x", "files/WorkAssets/./x", "files/WorkAssets/x\\y", "files/WorkAssets/x\u0000y", "files/WorkAssets/x\ny", "files/WorkAssets", "database/hibiki.db-wal", "files/network-credentials-v1/key").forEach { assertFalse(it, BackupPaths.validEntry(it)) }
        listOf("manifest.json", "database/hibiki.db", "files/WorkAssets/中文 封面.png", "files/SavedClips/clip.wav").forEach { assertTrue(it, BackupPaths.validEntry(it)) }
        assertFalse(BackupPaths.validToken("../../x"))
        assertFalse(BackupPaths.validToken("1-1-1-1-1"))
        assertTrue(BackupPaths.validToken("12345678-1234-1234-1234-123456789abc"))
    }
}
