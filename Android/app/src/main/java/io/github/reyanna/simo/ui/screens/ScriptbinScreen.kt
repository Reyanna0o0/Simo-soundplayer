package io.github.reyanna.simo.ui.screens

import android.annotation.SuppressLint
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import io.github.reyanna.simo.importing.DirectLinkValidator
import io.github.reyanna.simo.ui.LocalStrings
import io.github.reyanna.simo.ui.components.*
import org.json.JSONObject
import java.net.URI

@SuppressLint("SetJavaScriptEnabled")
@Composable
fun ScriptbinScreen(onBack: () -> Unit, onRead: (String, String) -> Unit, onError: (String) -> Unit) {
    val t = LocalStrings.current
    var input by remember { mutableStateOf("") }; var canonical by remember { mutableStateOf<String?>(null) }
    var browser by remember { mutableStateOf<WebView?>(null) }
    SimoPage { Column(Modifier.fillMaxSize()) {
        NavigationBar(t.text("Scriptbin 台本链接"), onBack)
        SimoField(input, { input = it }, "https://scriptbin.works/u/…", Modifier.padding(16.dp))
        Row(Modifier.padding(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            SimoPillButton(t.text("打开网页"), {
                runCatching { DirectLinkValidator.canonical(input, "scriptbin.works") }.onSuccess { canonical = it }.onFailure { onError(it.message.orEmpty()) }
            })
            SimoPillButton(t.text("读取正文"), {
                val web = browser ?: return@SimoPillButton
                if (runCatching { DirectLinkValidator.canonical(web.url.orEmpty(), "scriptbin.works") }.getOrNull() != canonical) {
                    onError(t.text("请先在网页完成确认，并返回目标作品页。")); return@SimoPillButton
                }
                web.evaluateJavascript("""
                    (function(){
                      if(location.pathname==='/agree-terms'||document.querySelector('input[type="password"]')) return JSON.stringify({error:'请先在网页完成确认。'});
                      const plain=document.querySelector('.script-text-real');
                      let text='';
                      if(plain){
                        let lines=plain.querySelectorAll('.line-raw');
                        if(!lines.length) lines=plain.querySelectorAll('.line-txt');
                        if(!lines.length) return JSON.stringify({error:'台本排版无法识别，尚未导入。'});
                        text=Array.from(lines,n=>n.textContent).join('\n');
                      }else{
                        const roots=Array.from(document.querySelectorAll('.markdown-script-real')).filter(n=>!n.parentElement.closest('.markdown-script-real'));
                        text=roots.map(n=>n.innerText).join('\n\n');
                      }
                      return JSON.stringify({text:text,title:document.querySelector('meta[property="og:title"]')?.content || ''});
                    })()
                """.trimIndent()) { encoded ->
                    runCatching {
                        require(runCatching { DirectLinkValidator.canonical(web.url.orEmpty(), "scriptbin.works") }.getOrNull() == canonical) { "提取时网页已切换，请返回原台本页后重试。" }
                        val decoded = org.json.JSONTokener(encoded).nextValue() as? String ?: error("没有读到正文。")
                        val result = JSONObject(decoded)
                        require(!result.has("error")) { result.optString("error") }
                        val text = result.optString("text").trim(); val title = result.optString("title").trim()
                        require(text.isNotBlank() && title.isNotBlank() && text.toByteArray().size <= 2 * 1024 * 1024) { "没有读到可保存的台本正文，尚未导入。" }
                        onRead(title, text)
                    }.onFailure { onError(it.message.orEmpty()) }
                }
            }, enabled = canonical != null)
        }
        canonical?.let { address ->
            AndroidView(factory = { context -> WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.allowFileAccess = false
                settings.allowContentAccess = false
                settings.cacheMode = android.webkit.WebSettings.LOAD_NO_CACHE
                webViewClient = object : WebViewClient() {
                    override fun shouldOverrideUrlLoading(view: WebView?, request: WebResourceRequest?): Boolean {
                        val uri = request?.url ?: return true
                        return !request.isForMainFrame || uri.scheme != "https" || uri.host != "scriptbin.works" ||
                            (uri.path != "/agree-terms" && uri.path != URI(address).path)
                    }
                }
                browser = this; loadUrl(address)
            } }, modifier = Modifier.weight(1f).fillMaxWidth(), update = { web -> if (web.tag != address) { web.tag = address; web.loadUrl(address) } },
                onRelease = { it.stopLoading(); it.clearCache(true); it.clearHistory(); it.destroy(); browser = null
                    android.webkit.CookieManager.getInstance().removeAllCookies(null)
                    android.webkit.WebStorage.getInstance().deleteAllData()
                })
        }
    } }
}
