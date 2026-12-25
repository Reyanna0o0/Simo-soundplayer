package io.github.reyanna.simo.catalog

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.view.WindowManager
import android.webkit.*
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.Localizer
import io.github.reyanna.simo.ui.components.*
import io.github.reyanna.simo.ui.screens.NavigationBar
import io.github.reyanna.simo.ui.theme.*
import kotlinx.coroutines.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.IOException
import java.util.concurrent.TimeUnit
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

/** No redirects, ambient credentials, DOM bridge, or session headers on image / product requests. */
internal object CatalogHttp {
    private val client = OkHttpClient.Builder().followRedirects(false).followSslRedirects(false)
        .callTimeout(35,TimeUnit.SECONDS).build()
    suspend fun read(request: Request, limit: Int): ByteArray = suspendCancellableCoroutine { cont ->
        val call = client.newCall(request)
        cont.invokeOnCancellation { call.cancel() }
        call.enqueue(object: Callback {
            override fun onFailure(call: Call, e: IOException) { if (cont.isActive) cont.resumeWithException(CatalogProblem("网络连接失败，请重试")) }
            override fun onResponse(call: Call, response: Response) {
                try {
                    val bytes = response.use {
                        if (it.code in 300..399 || it.code == 401 || it.code==403 || it.body?.contentType()?.subtype == "html")
                            throw CatalogProblem("登录已过期，请重新登录")
                        if (it.code==429) throw CatalogProblem("请求过于频繁，请稍后重试")
                        val body=it.body
                        if (it.code!=200 || body==null || body.contentLength()>limit) throw IOException()
                        val input=body.source()
                        if (input.request(limit.toLong()+1)) throw IOException()
                        input.readByteArray()
                    }
                    if (cont.isActive) cont.resume(bytes)
                } catch (e: Exception) {
                    if (cont.isActive) cont.resumeWithException(e as? CatalogProblem ?: CatalogProblem("无法读取服务器返回的资料"))
                }
            }
        })
    }

    suspend fun play(endpoint: DLsiteFeed.Endpoint, ids: List<String>): JsonElement {
        val url = "https://play.dlsite.com" + endpoint.path
        val cookies = withContext(Dispatchers.Main.immediate) { CookieManager.getInstance().getCookie(url) }
        if (cookies.isNullOrBlank()) throw CatalogProblem("请先在官网完成登录")
        val request = Request.Builder().url(url).header("Accept","application/json").header("Cookie",cookies)
        if (endpoint==DLsiteFeed.Endpoint.WORKS) {
            val json = buildJsonObject { put("worknos",JsonArray(ids.map { JsonPrimitive(it) })) }
            request.post(json.toString().toRequestBody("application/json".toMediaType()))
        }
        val bytes = read(request.build(),DLsiteFeed.LIMIT)
        return Json.parseToJsonElement(bytes.decodeToString())
    }

    suspend fun product(item: Purchase): Purchase {
        require(CatalogIdentity.code(item.code)==item.code)
        val request=Request.Builder().url("https://www.dlsite.com/home/api/=/product.json?workno="+item.code).build()
        return DLsiteFeed.enrich(item,Json.parseToJsonElement(read(request,1_500_000).decodeToString()))
    }
}

/** Dedicated WebView data directory in a non-exported secondary process. Only a result code returns to the player. */
class DLsiteActivity : ComponentActivity() {
    companion object {
        fun start(context: Context, action: String, settings: Map<String,String>) =
            Intent(context, DLsiteActivity::class.java).putExtra("mode",action)
                .putExtra("palette", settings["appAppearancePalette"]).putExtra("locale",settings["appInterfaceLanguage"])
    }
    private var browser: WebView? = null
    override fun onDestroy() {
        browser?.stopLoading()
        browser?.destroy()
        browser = null
        super.onDestroy()
    }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        val mode = intent.getStringExtra("mode")
        if (mode !in listOf("login","sync","disconnect")) { finish(); return }
        val local = Localizer(this,intent.getStringExtra("locale") ?: "system")
        val disk = CatalogDisk(this)
        setContent {
            val scope = rememberCoroutineScope()
            var status by remember { mutableStateOf("") }
            var web by remember { mutableStateOf(mode=="login") }
            var job by remember { mutableStateOf<Job?>(null) }
            val busy = job?.isActive==true
            fun sync() {
                if (job?.isActive==true) return
                status=local.text("正在核对账号…")
                job=scope.launch {
                    try {
                        val data=withContext(Dispatchers.IO) {
                            val before=disk.receipts()
                            DLsiteFeed.sync(before,CatalogHttp::play) { done,total ->
                                scope.launch(Dispatchers.Main.immediate) { status=local.text("已购作品")+"  $done / $total" }
                            }
                        }
                        ensureActive()
                        withContext(Dispatchers.IO) { disk.save(data) }
                        setResult(Activity.RESULT_OK)
                        finish()
                    } catch (e: CancellationException) { throw e }
                    catch (e: Exception) {
                        status=local.text((e as? CatalogProblem)?.label ?: "同步失败，已保留原记录")
                        web=true
                    } finally { job=null }
                }
            }
            LaunchedEffect(Unit) {
                if (mode=="sync") sync()
                if (mode=="disconnect") {
                    status=local.text("正在断开账号…")
                    // The dedicated process has its own WebView store. Clear even after a canceled first sign-in.
                    WebStorage.getInstance().deleteAllData()
                    CookieManager.getInstance().removeAllCookies {
                        CookieManager.getInstance().flush()
                        disk.clearAccount()
                        setResult(Activity.RESULT_OK)
                        finish()
                    }
                }
            }
            BackHandler { if (mode!="disconnect") { job?.cancel(); finish() } }
            CompositionLocalProvider(LocalStrings provides local) {
                SimoTheme(AppPalette.fromStored(intent.getStringExtra("palette"))) {
                    SimoPage {
                        Column(Modifier.fillMaxSize().systemBarsPadding().imePadding()) {
                            NavigationBar("DLsite",{ if(mode!="disconnect") { job?.cancel();finish() } })
                            if (web) {
                                Row(Modifier.fillMaxWidth().padding(horizontal=12.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)) {
                                    SimoPillButton(local.text("重新登录"), { browser?.loadUrl(LOGIN) }, Modifier.weight(1f), !busy)
                                    SimoPillButton(local.text("已登录，开始同步"), { sync() }, Modifier.weight(1.6f), !busy)
                                }
                            }
                            SimoText(status.ifBlank { local.text("请在 DLsite 官网完成登录，厮磨只读取已购资料。") },
                                Modifier.padding(14.dp),style=SimoTheme.typography.footnote)
                            if (web) AndroidView(factory = { context ->
                                WebView(context).apply {
                                    browser=this
                                    settings.allowFileAccess=false
                                    settings.allowContentAccess=false
                                    settings.mixedContentMode=WebSettings.MIXED_CONTENT_NEVER_ALLOW
                                    settings.javaScriptEnabled=true
                                    settings.domStorageEnabled=true
                                    settings.setSupportMultipleWindows(false)
                                    CookieManager.getInstance().setAcceptThirdPartyCookies(this,false)
                                    webViewClient=object: WebViewClient() {
                                        override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                                            val blocked=!CatalogIdentity.browserUrl(request.url.toString(),request.isForMainFrame)
                                            if (blocked && request.isForMainFrame) status=local.text("请留在 DLsite 官网完成登录")
                                            return blocked
                                        }
                                        override fun shouldInterceptRequest(view: WebView, request: WebResourceRequest): WebResourceResponse? {
                                            if (request.isForMainFrame && !CatalogIdentity.browserUrl(request.url.toString(),true))
                                                return WebResourceResponse("text/plain","UTF-8",403,"Blocked",emptyMap(),null)
                                            return null
                                        }
                                        override fun onReceivedError(view: WebView, request: WebResourceRequest, error: WebResourceError) {
                                            if (request.isForMainFrame) status=local.text("登录页加载失败，请检查网络")
                                        }
                                        override fun onPageFinished(view: WebView, url: String) { CookieManager.getInstance().flush() }
                                    }
                                    loadUrl(LOGIN)
                                }
                            },modifier=Modifier.fillMaxWidth().weight(1f))
                        }
                    }
                }
            }
        }
    }
}
private const val LOGIN="https://www.dlsite.com/home/login/=/skip_register/1"
