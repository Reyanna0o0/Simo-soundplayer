package io.github.reyanna.simo.catalog

import io.github.reyanna.simo.core.MediaClassification
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.importing.MediaImportRules
import io.github.reyanna.simo.network.*
import kotlinx.serialization.Serializable

internal fun NetworkSource.catalogScope() = listOf(kind.name,endpoint,directHttpPath.orEmpty()).joinToString("\n").fingerprint()
internal fun String.parentPath() = substringBeforeLast('/',"")
internal fun String.childPath(name:String) = if (isEmpty()) name else "$this/$name"
internal fun String.inside(root:String) = root.isEmpty() || startsWith("$root/")

private val audioExtensions=setOf("mp3","m4a","wav","flac","ogg","aac","opus","m4b")

@Serializable
data class NasFile(val path:String, val size:Long? = null, val modified:Long? = null, val etag:String? = null) {
    val name get()=path.substringAfterLast('/')
    val type get()=name.substringAfterLast('.',"").lowercase()
    val audio get()=type in audioExtensions
    val kind get()=MediaClassification.attachmentKind(type)
    val folder get()=path.parentPath()
    fun resource(source: NetworkSource) = NetworkTrackResource(source.id,path,ResourceRevision(size,etag,modified),size)
}
@Serializable
data class NasWork(val sourceId:String, val scope:String, val root:String, val name:String, val code:String?,
                   val files:List<NasFile> = emptyList(), val checked:Boolean=false) {
    val id get()=sourceId+":"+scope+":"+root
    val paths by lazy { files.mapTo(hashSetOf()) { it.path } }
    val audio by lazy { files.filter { it.audio } }
    val versions by lazy { audio.groupBy { it.folder }.keys.sortedWith(MediaImportRules::naturalCompare) }
    fun versionTitle(path:String) = path.removePrefix(root).trimStart('/').ifBlank { name }
    fun defaultVersion() = versions.firstOrNull { !Regex("特典|おまけ|bonus|omake|フリートーク", RegexOption.IGNORE_CASE)
        .containsMatchIn(versionTitle(it)) } ?: versions.firstOrNull()
    fun matches(source: NetworkSource) = sourceId==source.id && scope==source.catalogScope()
}
@Serializable
data class NasIndex(val sourceId:String, val scope:String, val root:String, val works:List<NasWork>,
                    val updated:Long=System.currentTimeMillis(), val missing:List<String> = emptyList()) {
    fun matches(s: NetworkSource) = sourceId==s.id && scope==s.catalogScope()
}

enum class ScanMode { QUICK, NEW, FULL }
fun interface Listing { fun list(path:String):List<NetworkEntry> }

/** A scan only lists directories. Never opens a media file, hashes content or follows NAS links. */
class NasScanner(private val source: NetworkSource, private val listing: Listing, private val tick:(Int,Int)->Unit={_,_->}) {
    private val scope=source.catalogScope()
    private var folders=0
    private var count=0
    private val visited=hashSetOf<String>()
    private fun directory(path:String):List<NetworkEntry> {
        relativeComponents(path)
        if (!visited.add(path) || ++folders>20000 || path.count { it=='/' }>48) throw NetworkAccessException(NetworkFailure.LIMIT)
        val list=listing.list(path)
        count+=list.size
        if (count>150000) throw NetworkAccessException(NetworkFailure.LIMIT)
        if (folders==1 || folders%5==0) tick(folders,count)
        val unique=hashSetOf<String>()
        return list.filter { f ->
            validateComponent(f.name)
            if (f.relativePath!=path.childPath(f.name)) throw NetworkAccessException(NetworkFailure.INVALID_PATH)
            unique.add(f.relativePath) && f.name !in setOf(".DS_Store","Thumbs.db","@eaDir","#recycle",".AppleDouble",".Trash",".Trashes") &&
                !f.name.startsWith("._")
        }
    }
    private fun file(entry:NetworkEntry) = NasFile(entry.relativePath,entry.revision.size,entry.revision.modifiedAtMs,entry.revision.etag)
    private fun hint(path:String):NasWork {
        val name=path.substringAfterLast('/').ifBlank { source.name }
        return NasWork(source.id,scope,path,name,CatalogIdentity.unique(name))
    }
    private fun finished(path:String,files:List<NasFile>)=hint(path).copy(
        files=files.sortedWith { a,b->MediaImportRules.naturalCompare(a.path,b.path) }, checked=true)
    fun one(path:String, indexRoot:String?=null):NasWork {
        val numbered=hint(path).code!=null
        val out=mutableListOf<NasFile>()
        fun visit(dir:String) {
            for(e in directory(dir)) {
                if (!e.isDirectory) out+=file(e)
                else if (numbered || path!=indexRoot) {
                    if (!numbered && CatalogIdentity.unique(e.name)!=null)
                        throw CatalogProblem("此文件夹包含其他作品，请完整刷新以分别索引")
                    visit(e.relativePath)
                }
            }
        }
        visit(path)
        return finished(path,out)
    }
    fun scan(root:String, mode:ScanMode, previous:NasIndex?, purchased:Set<String>):NasIndex {
        require(source.enabled && source.kind in listOf(SourceKind.WEBDAV,SourceKind.SMB))
        val before=previous?.takeIf { it.matches(source) && it.root==root }
        val result=before?.works.orEmpty().associateBy { it.root }.toMutableMap()
        val rootIsWork=root.isNotEmpty() && CatalogIdentity.unique(root.substringAfterLast('/'))!=null
        val initial=directory(root)
        val found=hashSetOf<String>()
        if (mode!=ScanMode.FULL) {
            val candidates=if (rootIsWork) listOf(root) else initial.filter { it.isDirectory }.map { it.relativePath }
            val known=result.keys.mapTo(hashSetOf()) { path ->
                if (path==root) root else root.childPath(path.removePrefix(root).trimStart('/').substringBefore('/'))
            }
            for (p in candidates) {
                val w=hint(p)
                if (mode==ScanMode.QUICK && w.code !in purchased) continue
                if(p !in known) result[p]=w
            }
            val visible=candidates.toSet()
            return NasIndex(source.id,scope,root,result.values.toList(),missing=before?.missing.orEmpty().filterNot { it in visible })
        }
        // Respect a numbered work root even if its tracks are grouped by version, disc or language.
        // A container without a number may instead contain several numbered works.
        fun collect(dir:String,entries:List<NetworkEntry>,numbered:Boolean):List<NasFile> {
            val files=mutableListOf<NasFile>()
            for (e in entries) {
                if (!e.isDirectory) { files+=file(e); continue }
                val isWork=!numbered && CatalogIdentity.unique(e.name)!=null
                val children=collect(e.relativePath,directory(e.relativePath),numbered || isWork)
                if (isWork) {
                    result[e.relativePath]=finished(e.relativePath,children)
                    found+=e.relativePath
                } else files+=children
            }
            return files
        }
        if (rootIsWork) {
            result[root]=finished(root,collect(root,initial,true))
            found+=root
        } else {
            val loose=initial.filterNot { it.isDirectory }.map(::file)
            if (loose.any { it.audio }) { result[root]=finished(root,loose);found+=root }
            for (e in initial.filter { it.isDirectory }) {
                val numbered=CatalogIdentity.unique(e.name)!=null
                val beforeChildren=found.size
                val children=collect(e.relativePath,directory(e.relativePath),numbered)
                if (numbered || children.isNotEmpty() || found.size==beforeChildren) {
                    result[e.relativePath]=finished(e.relativePath,children)
                    found+=e.relativePath
                } else if (result[e.relativePath]?.checked==false) result.remove(e.relativePath)
            }
        }
        return NasIndex(source.id,scope,root,result.values.toList(),missing=result.keys.filterNot(found::contains))
    }
}

data class CatalogItem(val key:String, val code:String?, val purchase:Purchase?, val works:List<WorkRecord>,val nas:List<NasWork>) {
    val title get()=works.firstOrNull()?.title ?: purchase?.title ?: nas.first().name
    val circle get()=if (works.isEmpty()) purchase?.circle else works.first().circleName
    val voices get()=works.firstOrNull()?.seiyuuNames ?: purchase?.voices.orEmpty()
    val favorite get()=works.any { it.favorite }
    val hasLocal get()=works.any { !it.folderPath.startsWith("network-work:") }
    val onNas get()=nas.isNotEmpty() || works.any { it.folderPath.startsWith("network-work:") }
    fun inScope(scope:String) = when(scope) {
        "library" -> works.isNotEmpty()
        "local" -> hasLocal
        "nas" -> onNas
        "purchases" -> purchase!=null
        "missing" -> purchase!=null && !hasLocal && !onNas
        "available" -> nas.isNotEmpty() && works.isEmpty()
        else -> true
    }
}
object CatalogMatch {
    fun inferred(work:WorkRecord):String? {
        if (!work.rjCode.isNullOrBlank()) return CatalogIdentity.code(work.rjCode)
        return CatalogIdentity.unique(work.folderRelativePath.substringAfterLast('/')+" "+work.title)
    }
    fun project(library:LibrarySnapshot, receipts:Receipts?, indices:List<NasIndex>, link:Boolean):List<CatalogItem> {
        val sales=receipts?.verified.orEmpty()
        val local=library.works.filter { it.libraryKind==LibraryKind.COLLECTION }
        val nas=indices.flatMap { idx ->
            val skipped=idx.missing.toSet()
            idx.works.filterNot { it.root in skipped }
        }
        val exact=nas.associateBy { it.id }
        val networkById=library.networkSources.associateBy { it.librarySourceId }
        val oldPaths=library.tracks.groupBy { it.workId }
        val codes=linkedMapOf<String,String?>()
        val byFolder=nas.groupBy { it.sourceId }
        val works=local.groupBy { w ->
            val source=networkById[w.sourceId]
            val path=source?.let { s->
                val marked=library.settings["catalog.root."+w.id]?.let { exact[it] }
                marked ?: if (w.folderPath.startsWith("network-work:")) {
                    val files=oldPaths[w.id].orEmpty().filter { it.filePath.startsWith("network-track:") }.mapNotNull { it.relativePath }
                    if(files.isEmpty()) null else byFolder[s.id].orEmpty().filter { row -> files.all { path-> if (row.checked) path in row.paths else path.inside(row.root) } }.maxByOrNull { it.root.length }
                } else null
            }
            val id=if (!w.rjCode.isNullOrBlank()) CatalogIdentity.code(w.rjCode) else path?.code ?: inferred(w)
            val key=id ?: path?.id ?: "work:"+w.id
            codes[key]=id
            key
        }
        val folders=nas.groupBy { n -> (n.code ?: n.id).also { codes[it]=n.code } }
        val bought=sales.values.associateBy { p-> (if(link) p.code else "purchase:"+p.code).also { codes[it]=p.code } }
        return codes.map { (key,id)->CatalogItem(key,id,bought[key],works[key].orEmpty(),folders[key].orEmpty()) }
    }
}
