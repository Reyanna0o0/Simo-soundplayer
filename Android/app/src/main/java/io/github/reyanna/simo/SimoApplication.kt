package io.github.reyanna.simo

import android.app.Application
import io.github.reyanna.simo.data.SimoRepository
import io.github.reyanna.simo.backup.AndroidBackupManager
import java.io.File

class SimoApplication : Application() {
    var startupMessage: String? = null; private set
    val restoreBlocked get() = File(noBackupFilesDir, "library-restore/pending.json").exists()
    private val repositoryDelegate = lazy { SimoRepository(this) }
    val repository by repositoryDelegate
    val repositoryOpened get() = repositoryDelegate.isInitialized()
    override fun onCreate() {
        super.onCreate()
        if (getProcessName().endsWith(":purchases")) {
            android.webkit.WebView.setDataDirectorySuffix("dlsite")
            return
        }
        startupMessage = AndroidBackupManager.applyPendingBeforeDatabaseOpen(this)
    }
}
