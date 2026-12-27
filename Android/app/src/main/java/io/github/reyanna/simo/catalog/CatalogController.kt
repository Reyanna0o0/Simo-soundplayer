package io.github.reyanna.simo.catalog

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.compose.runtime.*
import io.github.reyanna.simo.data.*
import io.github.reyanna.simo.network.*
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import okhttp3.Request
import java.io.File

internal data class Artwork(val account:String,val url:String,val limit:Long,val generation:Int)
internal object CatalogArtwork {
    private val concurrent=Semaphore(3)
    private var cachedBytes: Long? = null
    private val mutex=Mutex()
    private fun directory(context: Context)=File(context.cacheDir,"catalog-art")
    suspend fun clear(context:Context,limit:Long=0) = withContext(Dispatchers.IO) {
        mutex.withLock { NasFiles.trim(directory(context),limit); cachedBytes=null }
    }
    suspend fun get(context:Context,art:Artwork):Any=withContext(Dispatchers.IO) {
        concurrent.withPermit {
            val url=requireNotNull(CatalogIdentity.cover(art.url))
            val dir=directory(context)
            val file=File(dir,(art.account+"\n"+url).fingerprint())
            if(art.limit>0 && file.isFile && file.length()>0) {
                file.setLastModified(System.currentTimeMillis())
                return@withPermit file
            }
            val bytes=CatalogHttp.read(Request.Builder().url(url).build(),8*1024*1024)
            val info=BitmapFactory.Options().apply { inJustDecodeBounds=true }
            BitmapFactory.decodeByteArray(bytes,0,bytes.size,info)
            require(info.outWidth>0 && info.outHeight>0 && info.outWidth.toLong()*info.outHeight<=40_000_000)
            if(art.limit==0L) return@withPermit bytes
            mutex.withLock {
                ensureActive()
                dir.mkdirs()
                val tmp=File.createTempFile("cover-",".part",dir)
                val previous=file.length()
                try { tmp.writeBytes(bytes); check(tmp.renameTo(file)) } finally { tmp.delete() }
                val used=cachedBytes?.let { it - previous + bytes.size } ?: dir.listFiles().orEmpty().sumOf { it.length() }
                // Trim a small margin so filling a large library does not re-sort every file for every new cover.
                cachedBytes=if (used>art.limit) {
                    NasFiles.trim(dir,art.limit*97/100,file)
                    dir.listFiles().orEmpty().sumOf { it.length() }
                } else used
            }
            file
        }
    }
}
internal val limits=listOf(50,100,250,500,1024,2048,3072,5120)
internal data class CatalogData(val receipts:Receipts?=null,val indices:List<NasIndex> = emptyList()) {
    /** Use the same resolved records for catalog search, creator filters, work details and player. */
    fun presentation(raw:LibrarySnapshot, link:Boolean): Pair<LibrarySnapshot,List<CatalogItem>> {
        val rows=CatalogMatch.project(raw,receipts,indices,link)
        val library=decorate(raw,rows)
        if (library===raw) return raw to rows
        val resolved=library.works.associateBy { it.id }
        return library to rows.map { row ->
            if (row.purchase==null || row.works.isEmpty()) row
            else row.copy(works=row.works.map { resolved.getValue(it.id) })
        }
    }

    fun decorate(raw:LibrarySnapshot,items:List<CatalogItem>):LibrarySnapshot {
        val associations=items.flatMap { row->row.works.mapNotNull { w->row.purchase?.let { w.id to it } } }.toMap()
        if (associations.isEmpty()) return raw
        return raw.copy(works=raw.works.map { w->
            val info=associations[w.id] ?: return@map w
            val manual=raw.settings["catalog.manual."+w.id].orEmpty().split(',')
            w.copy(rjCode=info.code,title=if ("title" in manual) w.title else info.title,
                circleName=if ("circle" in manual) w.circleName else info.circle ?: w.circleName,
                seiyuuNames=if ("voices" in manual) w.seiyuuNames else info.voices.ifEmpty { w.seiyuuNames },
                coverPath=w.coverPath ?: info.cover?.let { "catalog://"+info.code })
        })
    }
}

internal class CatalogController(context: Context, val repo:SimoRepository, private val scope:CoroutineScope) {
    private val app=context.applicationContext
    private val disk=CatalogDisk(app)
    private val access=NetworkResourceAccess(CredentialStore(app))
    var data by mutableStateOf(CatalogData());private set
    var progress by mutableStateOf("");private set
    var notice by mutableStateOf("");private set
    var busy by mutableStateOf(false);private set
    var ready by mutableStateOf(false);private set
    var generation by mutableIntStateOf(0); private set
    private var active:Job?=null
    private var loadSeq=0
    private val updater = ContentUpdater(repo, access)
    private val companions = NasCompanions(app, repo)
    var plans by mutableStateOf<List<ContentUpdate>>(emptyList()); private set
    var review by mutableStateOf<List<ContentUpdate>?>(null); private set
    var failedChecks by mutableIntStateOf(0); private set
    var checked by mutableStateOf(false); private set
    var matchNotice by mutableStateOf<String?>(null); private set
    fun acknowledgeMatch() { matchNotice = null }

    suspend fun computePlans(library: LibrarySnapshot, indices: List<NasIndex>) {
        plans = withContext(Dispatchers.Default) { ContentUpdates.plans(library, indices) }
    }
    fun dismissReview() {
        if (busy) { cancel(); return }
        review = null
    }
    fun selectUpdates(ids: Set<Long>) {
        if (busy) return
        failedChecks = 0
        checked = false
        notice = ""
        review = plans.filter { it.workId in ids && it.flagged }
    }
    fun checkUpdates(selected: List<ContentUpdate>) = launch {
        failedChecks = 0
        review = selected
        checked = false
        val scanned = mutableMapOf<String, NasWork>()
        for ((i, plan) in selected.withIndex()) {
            ensureScanActive()
            progress = "${i+1} / ${selected.size}"
            try { scanned[plan.item.id] = updater.inspect(plan) }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { failedChecks++ }
        }
        val refreshed = data.indices.map { index ->
            val items = index.works.map { scanned[it.id] ?: it }
            index.copy(works = items, missing = index.missing.filter { path ->
                index.works.none { it.root == path && it.id in scanned }
            })
        }
        withContext(Dispatchers.IO) {
            for (index in refreshed) if (index.works.any { it.id in scanned }) disk.save(index)
        }
        data = data.copy(indices = refreshed)
        computePlans(repo.snapshot(), refreshed)
        val requested = selected.associate { it.workId to it.item.id }
        review = plans.filter { it.item.id in scanned && requested[it.workId] == it.item.id }
        checked = true
    }
    private suspend fun ensureScanActive() {
        currentCoroutineContext().ensureActive()
        val playing = io.github.reyanna.simo.playback.PlaybackRuntime.state.value
        if (playing.current?.isNetworkAudio == true && (playing.playing || playing.buffering)) delay(if (playing.buffering) 300 else 60)
    }
    fun applyUpdates(selected: List<ContentUpdate>) = launch {
        require(checked && selected.isNotEmpty() && selected.all { it in review.orEmpty() && it.applicable })
        var applied = 0
        var failed = 0
        try {
            for ((i, plan) in selected.withIndex()) {
                ensureScanActive()
                progress = "${i+1} / ${selected.size}"
                try {
                    require(plan in plans)
                    updater.apply(plan, updater.inspect(plan), notify = false)
                    applied++
                    matchFiles(plan.workId)
                } catch (e: CancellationException) { throw e }
                catch (_: Exception) { failed++ }
            }
            notice = if (failed == 0) "作品内容已更新" else "部分作品未更新，请重新核对"
            failedChecks = failed
        } finally {
            withContext(NonCancellable) {
                repo.refresh()
                computePlans(repo.snapshot(), data.indices)
                checked = false
                review = if (applied == selected.size) null else plans.filter { p -> p.flagged && selected.any { it.workId == p.workId } }
            }
        }
    }
    fun matchFiles(id:Long, retry:Boolean=false) {
        scope.launch {
            try {
                if (retry) matchNotice = "正在处理…"
                companions.match(id, retry)
                if (retry) matchNotice = "匹配检查完成，未匹配的文件仍在附件中"
            }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                notice = "部分文件未能匹配，可在作品文件中查看"
                if (retry) matchNotice = notice
            }
        }
    }
    private fun launch(block:suspend ()->Unit) {
        if (busy) return
        busy=true; notice="";progress=""
        active=scope.launch {
            try { block() }
            catch (e:CancellationException) { notice="操作已取消";throw e }
            catch (e:Exception) {
                notice=when(e) {
                    is CatalogProblem -> e.label
                    is NetworkAccessException,is SimoDataException -> e.message.orEmpty()
                    else -> "操作失败，请检查来源后重试"
                }
            } finally { progress="";busy=false }
        }
    }
    fun cancel()=active?.cancel()
    private suspend fun reload() {
        val version=++loadSeq
        val sources=repo.snapshot().networkSources
        val fresh=withContext(Dispatchers.IO) {
            CatalogData(disk.receipts(),sources.mapNotNull { source-> disk.index(source.id)?.takeIf { it.matches(source) } })
        }
        if (version==loadSeq) { data=fresh;ready=true }
    }
    fun load()=scope.launch {
        try { reload() } catch (e:CancellationException) { throw e }
        catch (_:Exception) { notice="无法读取目录，请重新同步"; ready=true }
    }
    fun afterLogin(disconnected:Boolean)=launch {
        reload()
        if (disconnected) { generation++; CatalogArtwork.clear(app) }
        notice=if(disconnected) "已断开 DLsite" else "同步完成"
    }
    fun clearCovers(limit:Long=0)=launch {
        CatalogArtwork.clear(app,limit)
        if (limit==0L) notice="已清除封面缓存"
    }
    fun artwork(info:Purchase?,settings:Map<String,String>):Artwork? {
        val account=data.receipts?.account ?: return null
        if (settings["obscureWorkCovers"]=="true" || settings["catalog.art"]=="never") return null
        val limit=settings["catalog.limit"]?.toIntOrNull()?.takeIf { it in limits } ?: 100
        return info?.cover?.let { Artwork(account,it,if(settings["catalog.art"]=="cached") limit*1048576L else 0L,generation) }
    }
    fun prefetch()=launch {
        val items=data.receipts?.verified?.values.orEmpty().mapNotNull { artwork(it,repo.snapshot().settings) }.filter { it.limit>0 }
        if(items.isEmpty()) throw CatalogProblem("没有可缓存的封面")
        var failed=0
        for((i,model) in items.withIndex()) {
            val settings=repo.snapshot().settings
            if (settings["obscureWorkCovers"]=="true" || settings["catalog.art"]!="cached") break
            progress="${i+1} / ${items.size}"
            try { CatalogArtwork.get(app,model) }
            catch(e:CancellationException) { throw e } catch(_:Exception) { failed++ }
        }
        generation++
        notice=if(failed==0) "缓存完成" else "部分封面未能缓存"
    }
    fun importList(uri:Uri)=launch {
        if (data.receipts?.account?.startsWith("dlsite-")==true) throw CatalogProblem("请先断开在线账号")
        withContext(Dispatchers.IO) {
            val bytes=app.contentResolver.openInputStream(uri)!!.use { input ->
                val output=java.io.ByteArrayOutputStream()
                val buffer=ByteArray(65536)
                while(true) {
                    ensureActive()
                    val n=input.read(buffer)
                    if(n<0) break
                    if(n+output.size()>DLsiteFeed.LIMIT) throw CatalogProblem("清单文件过大")
                    output.write(buffer,0,n)
                }
                output.toByteArray()
            }
            val next=DLsiteFeed.offline(bytes)
            ensureActive()
            disk.save(next)
        }
        reload();notice="已导入离线清单"
    }
    fun enrich(code:String?=null)=launch {
        val before=data.receipts ?: return@launch
        val selected=before.entries.filter { if(code!=null) it.code==code else !it.confirmed || it.cover==null || it.voices.isEmpty() }
        val changed=mutableMapOf<String,Purchase>()
        var failed=false
        for ((i,item) in selected.withIndex()) {
            progress="${i+1} / ${selected.size}"
            try { changed[item.code]=withContext(Dispatchers.IO) { CatalogHttp.product(item) } }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { failed=true;break }
            if(selected.size>1) delay(400)
        }
        val next=before.copy(entries=before.entries.map { changed[it.code] ?: it })
        withContext(Dispatchers.IO) {
            check(disk.receipts()?.synced==before.synced)
            disk.save(next)
        }
        reload()
        notice=if(failed) "部分资料未能读取" else "资料核对完成"
    }
    fun forget(id:String)=launch { withContext(Dispatchers.IO) { disk.forget(id) };reload();notice="已移除目录索引，原文件和媒体库未变" }
    suspend fun folders(s:NetworkSource,path:String)=access.list(s,path).filter { it.isDirectory }.sortedBy { it.name }
    private fun current(s:NetworkSource)=repo.snapshot().networkSources.any { it==s && it.enabled }
    fun scan(source:NetworkSource,root:String,mode:ScanMode,one:String?=null,done:(NasIndex)->Unit={})=launch {
        val prior=data.indices.singleOrNull { it.matches(source) }
        val ids=data.receipts?.verified.orEmpty().keys
        if (mode==ScanMode.QUICK && ids.isEmpty()) throw CatalogProblem("请先同步已购作品")
        val job=currentCoroutineContext()[Job]
        val fresh=access.withListing(source) { list ->
            var last=0L
            val scanner=NasScanner(source,list) { dirs,files ->
                val now=System.currentTimeMillis()
                if (now-last>=200) {
                    scope.launch { if(job?.isActive==true) progress="$dirs / $files" }
                    last=now
                }
            }
            if(one==null) scanner.scan(root,mode,prior,ids)
            else {
                require(one==root || one.inside(root))
                val work=scanner.one(one,root)
                NasIndex(source.id,source.catalogScope(),root,prior?.works.orEmpty().filterNot { it.root==one }+work,
                    missing=prior?.missing.orEmpty().filterNot { it==one })
            }
        }
        if (!current(source)) throw CatalogProblem("来源已变化，请重新确认。")
        withContext(Dispatchers.IO) { ensureActive();disk.save(fresh) }
        reload()
        // Indexing must remain read-only with respect to the media library.
        notice=if (fresh.missing.isNotEmpty()) "部分旧目录未找到，已保留原索引" else "索引完成"
        done(fresh)
    }
    fun add(source:NetworkSource,item:NasWork,folder:String?,purchase:Purchase?,existing:Long?,onDone:(Long)->Unit)=launch {
        require(item in data.indices.single { it.matches(source) }.works)
        val result=repo.importCatalogWork(source,item,folder,purchase,existing)
        matchFiles(result)
        notice="已加入媒体库"
        onDone(result)
    }
}
