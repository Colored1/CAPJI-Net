package com.capji.netpulse.data.automation

import android.annotation.SuppressLint
import android.content.Context
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.HttpAuthHandler
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import com.capji.netpulse.R
import com.capji.netpulse.data.net.Diag
import com.capji.netpulse.domain.model.UiText
import com.capji.netpulse.domain.model.UiTextException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import org.json.JSONObject
import org.json.JSONTokener
import kotlin.coroutines.resume

data class AdminCreds(val host: String, val user: String, val pass: String)

/**
 * Universal engine for any modem web-admin: an OFF-SCREEN WebView logs in once, walks the menus by semantic keywords
 * (EN/FR/ES/AR), fills the MAC-filter / QoS / URL-filter form, presses Save/Apply, then re-reads the page to VERIFY.
 * It only reports success when the change is visible on the router afterwards; otherwise it fails honestly.
 */
object WebAutomator {
    private val lock = Mutex()

    suspend fun run(context: Context, creds: AdminCreds, task: AutomationTask): Result<Unit> = lock.withLock {
        withContext(Dispatchers.Main) {
            runCatching { withTimeout(120_000) { Session(context.applicationContext, creds, task).execute() } }
                .fold({ Result.success(Unit) }, {
                    Diag.add("automation failed: ${it.message}")
                    Result.failure(if (it is UiTextException) it else UiTextException(UiText(R.string.err_automation_failed)))
                })
        }
    }

    private class Session(val ctx: Context, val creds: AdminCreds, val task: AutomationTask) {
        private var loaded = false
        private var loadError = false
        private var authTried = false

        @SuppressLint("SetJavaScriptEnabled")
        private val web = WebView(ctx).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.loadWithOverviewMode = true
            // an off-screen WebView needs a layout pass, otherwise every element has size 0 and looks hidden
            measure(1080, 1920); layout(0, 0, 1080, 1920)
            webViewClient = object : WebViewClient() {
                override fun onPageStarted(v: WebView?, url: String?, favicon: Bitmap?) { loaded = false }
                override fun onPageFinished(v: WebView?, url: String?) { loaded = true }
                override fun onReceivedError(v: WebView?, r: WebResourceRequest?, e: WebResourceError?) {
                    if (r?.isForMainFrame == true) loadError = true
                }
                override fun onReceivedHttpAuthRequest(v: WebView?, h: HttpAuthHandler?, host: String?, realm: String?) {
                    if (!authTried) { authTried = true; h?.proceed(creds.user, creds.pass) } else h?.cancel()
                }
            }
        }

        private suspend fun js(code: String): String = suspendCancellableCoroutine { c ->
            web.evaluateJavascript(code) { r -> if (c.isActive) c.resume(r ?: "null") }
        }

        private suspend fun agent(phase: String, domain: String = "", visited: List<String> = emptyList()): JSONObject {
            val t = task.toAgentJson(domain, visited).put("phase", phase).put("user", creds.user).put("pass", creds.pass)
            val raw = js("($AGENT)(${t})")
            val s = (JSONTokener(raw).nextValue() as? String) ?: return JSONObject().put("s", "none")
            return runCatching { JSONObject(s) }.getOrDefault(JSONObject().put("s", "none"))
        }

        private suspend fun waitLoaded() { var i = 0; while (!loaded && !loadError && i++ < 40) delay(400) }

        suspend fun execute() {
            try {
                Diag.add("automation: ${task.feature} start on ${creds.host}")
                web.loadUrl("http://${creds.host}/")
                waitLoaded()
                if (loadError) throw UiTextException(UiText(R.string.err_unreachable, listOf(creds.host)))

                // 1) log in exactly ONCE (never retry: several routers lock the login after a few wrong passwords)
                delay(1200)
                var loggedIn = false
                var step = 0
                while (!loggedIn && step++ < 6) {
                    val r = agent("login")
                    Diag.add("automation: login step -> ${r.optString("s")}")
                    if (r.optString("s") == "login") {
                        delay(3000); waitLoaded(); delay(800)
                        if (agent("login").optString("s") == "login") throw UiTextException(UiText(R.string.err_wrong_credentials))
                        loggedIn = true
                    } else if (step >= 2) loggedIn = true else delay(1200)
                }

                // 2) find the feature page and do the work
                val domains = if (task.feature == Feature.SITE_BLOCK) task.domains else listOf("")
                val visited = mutableListOf<String>()
                var idle = 0
                var done = 0
                var steps = 0
                var verified = false
                while (done < domains.size && steps++ < 45) {
                    delay(1200)
                    val d = domains[done]
                    val r = agent("step", d, visited)
                    Diag.add("automation: step ${r.optString("s")} ${r.optString("d")}")
                    when (r.optString("s")) {
                        "nav" -> { visited += r.optString("d"); idle = 0; waitLoaded(); delay(900) }
                        "filled" -> {
                            idle = 0
                            delay(900)
                            agent("apply", d, visited)
                            delay(2200); waitLoaded()
                            var ok = agent("verify", d).optBoolean("found")
                            if (!ok) { web.reload(); waitLoaded(); delay(1500); ok = agent("verify", d).optBoolean("found") }
                            Diag.add("automation: saved, verified on router = $ok")
                            if (task.enable && !ok) throw UiTextException(UiText(R.string.err_automation_unverified))
                            if (!task.enable && ok && task.feature != Feature.SPEED_LIMIT) throw UiTextException(UiText(R.string.err_automation_unverified))
                            verified = true; done++
                        }
                        else -> if (++idle >= 4 && steps > 6) throw UiTextException(UiText(R.string.err_feature_missing)) else delay(600)
                    }
                }
                if (!verified) throw UiTextException(UiText(R.string.err_feature_missing))
            } finally {
                runCatching { CookieManager.getInstance().removeAllCookies(null); web.stopLoading(); web.destroy() }
            }
        }
    }

    /** Page agent: runs inside the router's own pages (same-origin frames included). One call = one small step. */
    private val AGENT = """
function(T){
var out=function(s,d){return JSON.stringify({s:s,d:d||'',found:false})};
function docs(){var r=[document];try{var f=document.querySelectorAll('iframe,frame');for(var i=0;i<f.length;i++){try{var d=f[i].contentDocument;if(d){r.push(d);var g=d.querySelectorAll('iframe,frame');for(var j=0;j<g.length;j++){try{if(g[j].contentDocument)r.push(g[j].contentDocument)}catch(e){}}}}catch(e){}}}catch(e){}return r}
function all(sel){var r=[];docs().forEach(function(d){try{var l=d.querySelectorAll(sel);for(var i=0;i<l.length;i++)r.push(l[i])}catch(e){}});return r}
function vis(e){try{var w=e.ownerDocument.defaultView;var st=w.getComputedStyle(e);if(st.display==='none'||st.visibility==='hidden')return false;return e.offsetWidth>0||e.offsetHeight>0||e.getClientRects().length>0}catch(x){return true}}
function txt(e){return ((e.innerText||e.textContent||e.value||e.title||'')+'').replace(/\s+/g,' ').trim().toLowerCase()}
function attrs(e){return ((e.name||'')+' '+(e.id||'')+' '+(e.placeholder||'')+' '+(e.getAttribute('aria-label')||'')+' '+(e.className||'')).toLowerCase()}
function setv(e,v){try{var d=Object.getOwnPropertyDescriptor(Object.getPrototypeOf(e),'value');if(d&&d.set)d.set.call(e,v);else e.value=v}catch(x){e.value=v}['input','change','keyup','blur'].forEach(function(n){try{e.dispatchEvent(new Event(n,{bubbles:true}))}catch(x){}})}
function click(e){try{e.scrollIntoView&&e.scrollIntoView()}catch(x){}try{e.click()}catch(x){try{e.dispatchEvent(new MouseEvent('click',{bubbles:true}))}catch(y){}}}
function score(t,l){var s=0;for(var i=0;i<l.length;i++){if(t.indexOf(l[i])>=0)s+=l[i].length}return s}
function pageText(){var t='';docs().forEach(function(d){try{t+=' '+(d.body?d.body.innerText:'');d.querySelectorAll('input,textarea').forEach(function(i){t+=' '+(i.value||'')});}catch(e){}});return t.toLowerCase()}
function inputs(){return all('input[type=text],input:not([type]),input[type=number],input[type=tel],textarea').filter(vis)}
function findBtn(words){var b=all('button,input[type=button],input[type=submit],a,span,div[onclick],td[onclick],li[onclick],input[type=image]').filter(vis),best=null,bs=-1;for(var i=0;i<b.length;i++){var t=txt(b[i]);if(!t||t.length>24)continue;for(var j=0;j<words.length;j++){if(t===words[j]||t.indexOf(words[j])===0){var sc=100-t.length;if(sc>bs){bs=sc;best=b[i]}}}}return best}
var ph=T.phase;
if(ph==='login'){
 var pw=all('input[type=password]').filter(vis)[0];
 if(!pw)return out('nologin');
 var ins=inputs(),u=null;for(var i=0;i<ins.length;i++){if(ins[i].compareDocumentPosition(pw)&4){u=ins[i]}}
 if(u)setv(u,T.user);setv(pw,T.pass);
 var b=findBtn(T.loginWords);
 if(b)click(b);else if(pw.form){try{pw.form.submit()}catch(e){}}else{try{pw.dispatchEvent(new KeyboardEvent('keydown',{key:'Enter',keyCode:13,bubbles:true}))}catch(e){}}
 return out('login');
}
if(ph==='apply'){var b=findBtn(T.applyWords);if(b)click(b);return out('saved',b?txt(b):'nobutton');}
if(ph==='verify'){
 var pt=pageText(),f=false,m=T.mac.toLowerCase(),m2=m.replace(/:/g,'-'),m3=m.replace(/:/g,'');
 if(T.feature==='BLOCK_DEVICE')f=m&&(pt.indexOf(m)>=0||pt.indexOf(m2)>=0||pt.indexOf(m3)>=0);
 else if(T.feature==='STATIC_BIND')f=(T.ip&&pt.indexOf(T.ip)>=0)&&(m&&(pt.indexOf(m)>=0||pt.indexOf(m2)>=0||pt.indexOf(m3)>=0));
 else if(T.feature==='SITE_BLOCK')f=T.domain&&pt.indexOf(T.domain.toLowerCase())>=0;
 else f=(T.ip&&pt.indexOf(T.ip)>=0)||(m&&(pt.indexOf(m)>=0||pt.indexOf(m2)>=0));
 return JSON.stringify({s:'verify',found:!!f});
}
/* ph==='step' */
var pt=pageText(),ins=inputs(),ma=[],ia=[],da=[],ua=[],dom=[];
ins.forEach(function(e){var a=attrs(e);
 if(/mac|hwaddr|hw_addr/.test(a))ma.push(e);
 if(/(^|[^a-z])ip|ipaddr|ip_addr|address/.test(a)&&!/mac/.test(a))ia.push(e);
 if(/down|dl_|_dl|downstream|download/.test(a))da.push(e);
 if(/(^|[^a-z])up($|[^a-z])|upstream|upload|ul_|_ul/.test(a)&&!/update/.test(a))ua.push(e);
 if(/url|domain|website|site|host|keyword|web/.test(a)&&!/mac/.test(a))dom.push(e);});
/* MAC typed as 6 boxes of 2 characters: recognised by shape, because their names are often just "m1".."m6" */
var segAll=ins.filter(function(e){return e.maxLength===2&&e.tagName==='INPUT'});
if(segAll.length>=6&&!ma.some(function(e){return e.maxLength===2})){segAll.slice(0,6).slice().reverse().forEach(function(e){ma.unshift(e)})}
var na=ins.filter(function(e){var a=attrs(e);return /host|name|desc|comment|remark|label|alias/.test(a)&&!/mac|(^|[^a-z])ip|url|domain|user|pass/.test(a)});
function unit(e){var t='';try{t=(e.parentNode?e.parentNode.innerText:'')+' '+(e.closest&&e.closest('tr')?e.closest('tr').innerText:'')}catch(x){}t=t.toLowerCase();return(/mbps|mb\/s|mbit/.test(t)&&!/kbps|kb\/s|kbit/.test(t))?1000:1}
function conv(e,kbps){var u=unit(e);return String(u===1?kbps:Math.max(1,Math.round(kbps/u)))}
var kw=score(pt,T.kw)>0,ready=false;
if(T.feature==='BLOCK_DEVICE'||T.feature==='STATIC_BIND')ready=kw&&(ma.length>0)&&(T.feature==='BLOCK_DEVICE'||ia.length>0);
else if(T.feature==='SPEED_LIMIT')ready=kw&&(ia.length>0||ma.length>0)&&(da.length>0||ua.length>0);
else ready=kw&&dom.length>0;
if(ready){
 all('select').filter(vis).forEach(function(s){for(var i=0;i<s.options.length;i++){var o=(s.options[i].text||'').toLowerCase();
  if(T.feature==='BLOCK_DEVICE'&&/deny|black|block|reject|interdire|refuser|bloquer|denegar|حظر|منع/.test(o)){s.selectedIndex=i;s.dispatchEvent(new Event('change',{bubbles:true}));break}}});
 all('input[type=checkbox]').filter(vis).forEach(function(c){if(/enable|enabled|activer|activar|تفعيل/.test(attrs(c))&&!c.checked)c.click()});
 if(T.feature==='BLOCK_DEVICE'||T.feature==='STATIC_BIND'){
  var seg=ma.filter(function(e){return e.maxLength===2});
  if(seg.length>=6){var p=T.mac.split(':');for(var k=0;k<6;k++)setv(seg[k],p[k])}
  else{var e=ma[0],hint=attrs(e),v=T.mac;if(e.maxLength===12)v=T.mac.replace(/:/g,'');else if(/-/.test(e.placeholder||'')||/xx-xx|aa-bb/i.test((e.parentNode?e.parentNode.innerText:'')))v=T.mac.replace(/:/g,'-');setv(e,v)}
  if(T.feature==='STATIC_BIND'&&ia[0]&&T.ip)setv(ia[0],T.ip);
  if(na[0]&&T.hostname)setv(na[0],T.hostname);
 }else if(T.feature==='SPEED_LIMIT'){
  if(ia[0]&&T.ip)setv(ia[0],T.ip);if(ma[0]&&!ia[0])setv(ma[0],T.mac);
  if(da[0])setv(da[0],T.enable?conv(da[0],T.down):'0');if(ua[0])setv(ua[0],T.enable?conv(ua[0],T.up):'0');
  if(na[0]&&T.hostname)setv(na[0],T.hostname);
 }else{
  var ta=dom.filter(function(e){return e.tagName==='TEXTAREA'})[0];
  if(ta)setv(ta,T.domainsAll);else setv(dom[0],T.domain);
 }
 var b=findBtn(T.addWords);if(b)click(b);
 return out('filled',b?txt(b):'nobutton');
}
var nodes=all('a,li,span,td,div[onclick],button,dt,p').filter(vis),best=null,bs=0,vis0=T.visited||[];
for(var i=0;i<nodes.length;i++){var t=txt(nodes[i]);if(!t||t.length>40||vis0.indexOf(t)>=0)continue;var s=score(t,T.kw);if(s>bs){bs=s;best=nodes[i]}}
if(!best){bs=0;for(var i=0;i<nodes.length;i++){var t=txt(nodes[i]);if(!t||t.length>30||vis0.indexOf(t)>=0)continue;var s=score(t,T.menu);if(s>bs){bs=s;best=nodes[i]}}}
if(best){var l=txt(best);click(best);return out('nav',l);}
return out('none');
}
""".trimIndent()
}
