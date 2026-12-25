package io.github.reyanna.simo.catalog

import android.content.Context
import android.net.Uri
import android.util.AtomicFile
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.io.FileNotFoundException

/** Rebuildable, per-install snapshots. Sessions and purchases never enter app_setting or library backups. */
internal class CatalogDisk(context: Context) {
    private val dir=File(context.noBackupFilesDir,"work-catalog")
    private val format=Json { ignoreUnknownKeys = true; encodeDefaults = true }
    private fun read(name:String):String? = try { AtomicFile(File(dir,name)).readFully().decodeToString() }
        catch (_:FileNotFoundException) { null }
    private fun write(name:String,value:String) {
        val file=AtomicFile(File(dir,name))
        val out=file.startWrite()
        try { out.write(value.toByteArray());file.finishWrite(out) }
        catch (err:Throwable) { file.failWrite(out);throw err }
    }
    fun receipts()=read("receipts.json")?.let { format.decodeFromString<Receipts>(it) }
    fun save(data:Receipts)=write("receipts.json",format.encodeToString(data))
    fun clearAccount() { AtomicFile(File(dir,"receipts.json")).delete() }
    fun index(source:String)=read(source.fingerprint()+".json")?.let { format.decodeFromString<NasIndex>(it) }
    fun save(data:NasIndex)=write(data.sourceId.fingerprint()+".json",format.encodeToString(data))
    fun forget(source:String)=AtomicFile(File(dir,source.fingerprint()+".json")).delete()
}

internal object NasFiles {
    private val copies=Mutex()
    // Cache keys include the share, path and file revision. Temporary reads never attach a phone path to a NAS work.
    suspend fun local(context:Context, source:NetworkSource, resource:NetworkTrackResource):String = withContext(Dispatchers.IO) {
        copies.withLock {
            require(source.enabled && source.id==resource.sourceId)
            relativeComponents(resource.relativePath)
            val dir=File(context.cacheDir,"nas-preview").apply { mkdirs() }
            val version=resource.expectedRevision
            val ext=resource.relativePath.substringAfterLast('.',"").takeIf { it.matches(Regex("[a-zA-Z0-9]{1,12}")) } ?: "bin"
            val key=(source.catalogScope()+JsonCodec.resource(resource)).fingerprint()
            val file=File(dir,"$key.$ext")
            if (version!=null && (version.modifiedAtMs!=null || version.etag!=null) && file.isFile &&
                version.size!=null && file.length()==version.size) {
                file.setLastModified(System.currentTimeMillis())
                return@withLock Uri.fromFile(file).toString()
            }
            val temp=File.createTempFile("preview-",".partial",dir)
            try {
                NetworkResourceAccess(CredentialStore(context)).copyPreview(source,resource,temp)
                ensureActive()
                check(temp.renameTo(file))
                trim(dir,512L*1024*1024,file)
                Uri.fromFile(file).toString()
            } finally { temp.delete() }
        }
    }
    fun trim(dir:File,budget:Long,keep:File?=null) {
        val files=dir.listFiles()?.filter { it.isFile }?.sortedBy { it.lastModified() } ?: return
        var bytes=files.sumOf { it.length() }
        for (file in files) {
            if(bytes<=budget) break
            val size=file.length()
            if(file!=keep && file.delete()) bytes-=size
        }
    }
}
