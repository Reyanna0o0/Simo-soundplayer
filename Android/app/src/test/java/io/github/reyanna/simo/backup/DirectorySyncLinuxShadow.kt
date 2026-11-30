package io.github.reyanna.simo.backup

import java.io.File
import java.io.FileDescriptor
import java.nio.channels.FileChannel
import java.nio.file.StandardOpenOption
import java.util.Collections
import java.util.IdentityHashMap
import org.robolectric.annotation.Implementation
import org.robolectric.annotation.Implements
import org.robolectric.shadows.ShadowLinux

/** Robolectric's RandomAccessFile-backed open rejects directories. The host
 * channel performs a real directory force for backup tests; production Os calls
 * are unchanged. This is host durability evidence, not Android crash testing. */
@Implements(className = "libcore.io.Linux", isInAndroidSdk = false)
class DirectorySyncLinuxShadow : ShadowLinux() {
    private val directories = Collections.synchronizedMap(IdentityHashMap<FileDescriptor, FileChannel>())
    @Implementation override fun open(path: String, flags: Int, mode: Int): FileDescriptor {
        if (!File(path).isDirectory) return super.open(path, flags, mode)
        return FileDescriptor().also { directories[it] = FileChannel.open(File(path).toPath(), StandardOpenOption.READ) }
    }
    @Implementation protected fun fsync(descriptor: FileDescriptor) {
        directories[descriptor]?.force(true) ?: descriptor.sync()
    }
    @Implementation protected fun close(descriptor: FileDescriptor) {
        directories.remove(descriptor)?.close()
    }
}
