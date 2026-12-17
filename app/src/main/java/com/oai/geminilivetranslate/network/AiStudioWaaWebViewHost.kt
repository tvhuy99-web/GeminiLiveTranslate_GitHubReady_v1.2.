package com.oai.geminilivetranslate.network

import android.annotation.SuppressLint
import android.content.Context
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.ConsoleMessage
import android.webkit.JavascriptInterface
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.oai.geminilivetranslate.core.SessionLogger
import org.json.JSONObject
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/**
 * Ultra-thin hidden Chromium WebView host on `https://aistudio.google.com` whose ONLY jobs are:
 *  1. Passively sniff AI Studio's public dynamic `x-goog-api-key`, `x-aistudio-visit-id`,
 *     `x-goog-authuser`, and `x-aistudio-g1-tier` on page bootstrap.
 *  2. Execute Google's official WAA/BotGuard VM (`Waa/Create` -> `+97` challenge decode ->
 *     `/js/bg/<hash>.js` -> `vm.a(program, ...)` -> `asyncSnapshotFn`) to produce fresh `!` proofs.
 *
 * It NEVER loads `/live` UI or clicks any DOM buttons.
 */
internal class AiStudioWaaWebViewHost(
    private val appContext: Context,
    private val logger: SessionLogger,
) {
    data class SniffedConfig(
        val apiKey: String,
        val visitId: String,
        val authUser: String,
        val g1Tier: String?,
        val userAgent: String,
    )

    private val main = Handler(Looper.getMainLooper())
    private val closed = AtomicBoolean(false)
    private val signSeq = AtomicInteger(0)
    private val signLock = Any()

    @Volatile private var webView: WebView? = null
    @Volatile private var userAgent: String = ""
    @Volatile private var sniffedApiKey: String = ""
    @Volatile private var sniffedVisitId: String = ""
    @Volatile private var sniffedAuthUser: String = "0"
    @Volatile private var sniffedG1Tier: String? = null
    @Volatile private var pageLoaded = false

    private val keyReadyLatch = CountDownLatch(1)
    private val vmReadyLatch = CountDownLatch(1)
    private val vmErrorRef = AtomicReference<String?>(null)
    private val vmReady = AtomicBoolean(false)

    private data class PendingSign(
        val latch: CountDownLatch = CountDownLatch(1),
        val proof: AtomicReference<String?> = AtomicReference(null),
        val error: AtomicReference<String?> = AtomicReference(null),
        val startedAtMs: Long = SystemClock.elapsedRealtime(),
    )

    private val pendingSigns = ConcurrentHashMap<Int, PendingSign>()

    /**
     * Starts the hidden WebView, waits for the public AI Studio `x-goog-api-key` to be sniffed,
     * and returns the bootstrap config.
     */
    fun bootstrapConfig(timeoutMs: Long = 20_000L): SniffedConfig {
        val startedAt = SystemClock.elapsedRealtime()
        logger.log(2, TAG, "HOST_START url=$BOOTSTRAP_URL timeoutMs=$timeoutMs")
        val initLatch = CountDownLatch(1)
        val initErr = AtomicReference<Throwable?>(null)
        main.post {
            runCatching { createWebViewOnMain() }
                .onFailure { initErr.set(it) }
            initLatch.countDown()
        }
        initLatch.await(5_000L, TimeUnit.MILLISECONDS)
        initErr.get()?.let {
            logger.log(0, TAG, "HOST_CREATE_FAILED: ${it.message}", it)
            throw it
        }

        val gotKey = keyReadyLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        if (!gotKey || sniffedApiKey.isBlank()) {
            logger.log(
                0,
                TAG,
                "KEY_SNIFF_TIMEOUT ms=$elapsed pageLoaded=$pageLoaded apiKeyPresent=${sniffedApiKey.isNotBlank()} " +
                    "visitIdPresent=${sniffedVisitId.isNotBlank()}",
            )
            throw IllegalStateException("AI_STUDIO_API_KEY_NOT_FOUND_TIMEOUT_${elapsed}ms")
        }

        val visitId = sniffedVisitId.ifBlank { AiStudioSessionAuthProvider.newVisitId() }
        logger.log(
            2,
            TAG,
            "BOOTSTRAP_CONFIG_OK ms=$elapsed apiKey=${AiStudioSessionAuthProvider.maskKey(sniffedApiKey)} " +
                "visitId=${visitId.take(8)}... authUser=$sniffedAuthUser sniffedTier=${sniffedG1Tier ?: "none"} " +
                "uaLen=${userAgent.length}",
        )
        return SniffedConfig(
            apiKey = sniffedApiKey,
            visitId = visitId,
            authUser = sniffedAuthUser,
            g1Tier = sniffedG1Tier,
            userAgent = userAgent,
        )
    }

    /**
     * Initializes the WAA/BotGuard VM inside the WebView using the resolved auth headers.
     */
    fun initWaaVm(apiKey: String, authorizationHeader: String, timeoutMs: Long = 20_000L) {
        if (vmReady.get()) return
        val startedAt = SystemClock.elapsedRealtime()
        logger.log(
            2,
            TAG,
            "WAA_INIT_START apiKey=${AiStudioSessionAuthProvider.maskKey(apiKey)} " +
                "authHeaderLen=${authorizationHeader.length} timeoutMs=$timeoutMs",
        )
        val js = "window.__AIS_WAA__ && window.__AIS_WAA__.initVm(" +
            "${JSONObject.quote(apiKey)}, ${JSONObject.quote(authorizationHeader)});"
        main.post {
            val wv = webView
            if (wv == null || closed.get()) {
                vmErrorRef.set("WEBVIEW_CLOSED_BEFORE_WAA_INIT")
                vmReadyLatch.countDown()
            } else {
                wv.evaluateJavascript(js, null)
            }
        }
        val finished = vmReadyLatch.await(timeoutMs, TimeUnit.MILLISECONDS)
        val elapsed = SystemClock.elapsedRealtime() - startedAt
        val err = vmErrorRef.get()
        if (!finished || !vmReady.get() || err != null) {
            val msg = err ?: "WAA_VM_INIT_TIMEOUT_${elapsed}ms"
            logger.log(0, TAG, "WAA_INIT_FAILED ms=$elapsed reason=$msg")
            throw IllegalStateException(msg)
        }
        logger.log(2, TAG, "WAA_INIT_COMPLETE ms=$elapsed")
    }

    /**
     * Produces a fresh `!`-prefixed WAA proof for `bindingPrompt` (serialized per protocol spec).
     */
    fun sign(bindingPrompt: String, timeoutMs: Long = 10_000L): String = synchronized(signLock) {
        if (closed.get()) throw IllegalStateException("WAA_HOST_CLOSED")
        if (!vmReady.get()) throw IllegalStateException("WAA_VM_NOT_READY")

        val digestHex = AiStudioSessionAuthProvider.sha256LowerHex(bindingPrompt)
        val reqId = signSeq.incrementAndGet()
        val pending = PendingSign()
        pendingSigns[reqId] = pending

        val js = "window.__AIS_WAA__ && window.__AIS_WAA__.sign($reqId, ${JSONObject.quote(digestHex)});"
        main.post {
            val wv = webView
            if (wv == null || closed.get()) {
                pending.error.set("WEBVIEW_CLOSED_DURING_SIGN")
                pending.latch.countDown()
            } else {
                wv.evaluateJavascript(js, null)
            }
        }

        val ok = pending.latch.await(timeoutMs, TimeUnit.MILLISECONDS)
        pendingSigns.remove(reqId)
        val elapsed = SystemClock.elapsedRealtime() - pending.startedAtMs
        val err = pending.error.get()
        val proof = pending.proof.get()
        if (!ok || err != null || proof.isNullOrBlank()) {
            val reason = err ?: "WAA_SIGN_TIMEOUT_${elapsed}ms"
            logger.log(
                0,
                TAG,
                "WAA_SIGN_FAILED reqId=$reqId ms=$elapsed promptLen=${bindingPrompt.length} reason=$reason",
            )
            throw IllegalStateException(reason)
        }
        if (reqId <= 5 || reqId % 25 == 0 || bindingPrompt.isNotEmpty()) {
            logger.log(
                3,
                TAG,
                "WAA_SIGN_OK reqId=$reqId ms=$elapsed promptLen=${bindingPrompt.length} " +
                    "digestPrefix=${digestHex.take(10)} proofPrefix=${proof.take(6)} proofLen=${proof.length}",
            )
        }
        return proof
    }

    fun close() {
        if (!closed.compareAndSet(false, true)) return
        logger.log(2, TAG, "HOST_CLOSE pendingSigns=${pendingSigns.size}")
        pendingSigns.values.forEach { p ->
            p.error.compareAndSet(null, "WAA_HOST_CLOSED")
            p.latch.countDown()
        }
        pendingSigns.clear()
        keyReadyLatch.countDown()
        vmReadyLatch.countDown()
        main.post {
            val wv = webView
            webView = null
            if (wv != null) {
                runCatching { wv.stopLoading() }
                runCatching { wv.removeJavascriptInterface(JS_BRIDGE_NAME) }
                runCatching { wv.loadUrl("about:blank") }
                runCatching { wv.destroy() }
            }
        }
    }

    @SuppressLint("SetJavaScriptEnabled")
    private fun createWebViewOnMain() {
        val wv = WebView(appContext)
        wv.settings.apply {
            javaScriptEnabled = true
            domStorageEnabled = true
            databaseEnabled = true
            cacheMode = WebSettings.LOAD_DEFAULT
            mediaPlaybackRequiresUserGesture = true
        }
        userAgent = wv.settings.userAgentString.orEmpty()

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            runCatching { wv.setRendererPriorityPolicy(WebView.RENDERER_PRIORITY_IMPORTANT, false) }
        }

        wv.addJavascriptInterface(JsBridge(), JS_BRIDGE_NAME)

        val supportsDocStart = WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
        if (supportsDocStart) {
            WebViewCompat.addDocumentStartJavaScript(
                wv,
                DOCUMENT_START,
                setOf("https://aistudio.google.com"),
            )
            logger.log(3, TAG, "DOC_START_SCRIPT_INSTALLED via=WebViewCompat")
        } else {
            logger.log(1, TAG, "DOC_START_SCRIPT_UNSUPPORTED fallback=onPageFinished")
        }

        wv.webChromeClient = object : WebChromeClient() {
            override fun onConsoleMessage(msg: ConsoleMessage): Boolean {
                val lvl = when (msg.messageLevel()) {
                    ConsoleMessage.MessageLevel.ERROR -> 1
                    ConsoleMessage.MessageLevel.WARNING -> 3
                    else -> return true
                }
                val text = msg.message().orEmpty()
                if (text.contains("AIS_WAA") || text.contains("waa") || text.contains("bg") || lvl == 1) {
                    logger.log(lvl, TAG, "WEBVIEW_CONSOLE[${msg.messageLevel()}] ${text.take(260)}")
                }
                return true
            }
        }

        wv.webViewClient = object : WebViewClient() {
            override fun onPageStarted(view: WebView, url: String?, favicon: android.graphics.Bitmap?) {
                logger.log(3, TAG, "PAGE_STARTED url=${url?.take(120)}")
            }

            override fun onPageFinished(view: WebView, url: String?) {
                pageLoaded = true
                logger.log(2, TAG, "PAGE_FINISHED url=${url?.take(120)}")
                if (!supportsDocStart) {
                    view.evaluateJavascript(DOCUMENT_START, null)
                }
                view.evaluateJavascript("window.__AIS_WAA__ && window.__AIS_WAA__.scanPageForKey();", null)
            }

            override fun onReceivedError(
                view: WebView,
                request: WebResourceRequest,
                error: WebResourceError,
            ) {
                if (request.isForMainFrame) {
                    logger.log(
                        0,
                        TAG,
                        "MAIN_FRAME_ERROR code=${error.errorCode} desc=${error.description} url=${request.url}",
                    )
                }
            }
        }

        webView = wv
        wv.loadUrl(BOOTSTRAP_URL)
    }

    private inner class JsBridge {
        @JavascriptInterface
        fun onEvent(jsonText: String) {
            val obj = runCatching { JSONObject(jsonText) }.getOrNull() ?: return
            val kind = obj.optString("kind", "")
            val payload = obj.optJSONObject("payload") ?: JSONObject()
            when (kind) {
                "HEADER_SNIFF" -> {
                    val key = payload.optString("apiKey", "").trim()
                    val visit = payload.optString("visitId", "").trim()
                    val authUser = payload.optString("authUser", "").trim()
                    val tier = payload.optString("g1Tier", "").trim()
                    val source = payload.optString("source", "unknown")
                    if (key.startsWith("AIza") && key.length >= 30 && sniffedApiKey.isBlank()) {
                        sniffedApiKey = key
                        logger.log(
                            2,
                            TAG,
                            "KEY_SNIFFED source=$source apiKey=${AiStudioSessionAuthProvider.maskKey(key)}",
                        )
                        keyReadyLatch.countDown()
                    }
                    if (visit.isNotEmpty() && sniffedVisitId.isBlank()) {
                        sniffedVisitId = visit
                        logger.log(3, TAG, "VISIT_ID_SNIFFED source=$source visitId=${visit.take(8)}...")
                    }
                    if (authUser.isNotEmpty()) {
                        sniffedAuthUser = authUser
                    }
                    if (tier.isNotEmpty()) {
                        sniffedG1Tier = tier
                        logger.log(2, TAG, "TIER_SNIFFED source=$source g1Tier=$tier")
                    }
                }

                "WAA_VM_READY" -> {
                    vmReady.set(true)
                    logger.log(
                        2,
                        TAG,
                        "WAA_VM_READY hash=${payload.optString("hash").take(16)} " +
                            "globalName=${payload.optString("globalName")} " +
                            "programLen=${payload.optInt("programLen")} ms=${payload.optLong("ms")}",
                    )
                    vmReadyLatch.countDown()
                }

                "WAA_VM_ERROR" -> {
                    val err = payload.optString("error", "WAA_VM_UNKNOWN_ERROR")
                    logger.log(0, TAG, "WAA_VM_ERROR stage=${payload.optString("stage")} error=$err detail=${payload.optString("detail").take(260)}")
                    vmErrorRef.compareAndSet(null, err)
                    vmReadyLatch.countDown()
                }

                "WAA_SIGN_RESULT" -> {
                    val reqId = payload.optInt("reqId", -1)
                    val proof = payload.optString("proof", "")
                    val pending = pendingSigns[reqId]
                    if (pending != null) {
                        pending.proof.set(proof)
                        pending.latch.countDown()
                    }
                }

                "WAA_SIGN_ERROR" -> {
                    val reqId = payload.optInt("reqId", -1)
                    val err = payload.optString("error", "WAA_SIGN_UNKNOWN_ERROR")
                    val pending = pendingSigns[reqId]
                    if (pending != null) {
                        pending.error.set(err)
                        pending.latch.countDown()
                    }
                }

                "DIAG" -> {
                    val lvl = payload.optInt("level", 3)
                    logger.log(lvl, TAG, "JS_${payload.optString("stage")} ${payload.optString("msg").take(300)}")
                }
            }
        }
    }

    companion object {
        private const val TAG = "AiStudioWaaHost"
        private const val JS_BRIDGE_NAME = "AIStudioWaaBridge"
        private const val BOOTSTRAP_URL = "https://aistudio.google.com/prompts/new_chat"

        val DOCUMENT_START: String = """
(function(){
  'use strict';
  if(window.__AIS_WAA__&&window.__AIS_WAA__.installed)return;

  const WAA_CREATE_URL='https://waa-pa.clients6.google.com/'+String.fromCharCode(36)+'rpc/google.internal.waa.v1.Waa/Create';
  const WAA_REQUEST_KEY='lmnUSbltwc5ULv48iKLX';

  const state={
    installed:true,
    apiKey:'',
    visitId:'',
    authUser:'',
    g1Tier:'',
    asyncSnapshotFn:null,
    vmHash:'',
    vmGlobalName:'',
    vmReady:false,
    initInFlight:false
  };

  function emit(kind,payload){
    try{
      const b=window.AIStudioWaaBridge;
      if(b&&typeof b.onEvent==='function'){
        b.onEvent(JSON.stringify({kind:kind,payload:payload||{}}));
      }
    }catch(_){}
  }

  function diag(stage,msg,level){
    emit('DIAG',{stage:stage,msg:String(msg||''),level:typeof level==='number'?level:3});
  }

  function recordHeader(name,value,source){
    const k=String(name||'').toLowerCase().trim();
    const v=String(value||'').trim();
    if(!v)return;
    let changed=false;
    if(k==='x-goog-api-key'&&v.startsWith('AIza')&&v.length>=30&&!state.apiKey){
      state.apiKey=v;changed=true;
    }else if(k==='x-aistudio-visit-id'&&!state.visitId){
      state.visitId=v;changed=true;
    }else if(k==='x-goog-authuser'&&!state.authUser){
      state.authUser=v;changed=true;
    }else if(k==='x-aistudio-g1-tier'&&!state.g1Tier){
      state.g1Tier=v;changed=true;
    }
    if(changed){
      emit('HEADER_SNIFF',{
        source:source,
        apiKey:state.apiKey,
        visitId:state.visitId,
        authUser:state.authUser,
        g1Tier:state.g1Tier
      });
    }
  }

  // Passive header sniffer on fetch
  try{
    const origFetch=window.fetch;
    if(typeof origFetch==='function'){
      window.fetch=function(input,init){
        try{
          const h=init&&init.headers;
          if(h){
            if(typeof h.forEach==='function'){
              h.forEach(function(val,key){recordHeader(key,val,'fetch');});
            }else if(Array.isArray(h)){
              for(let i=0;i<h.length;i++){
                if(Array.isArray(h[i])&&h[i].length>=2)recordHeader(h[i][0],h[i][1],'fetch');
              }
            }else if(typeof h==='object'){
              const keys=Object.keys(h);
              for(let i=0;i<keys.length;i++){recordHeader(keys[i],h[keys[i]],'fetch');}
            }
          }
        }catch(_){}
        return origFetch.apply(this,arguments);
      };
    }
  }catch(_){}

  // Passive header sniffer on XMLHttpRequest
  try{
    const origSetHeader=XMLHttpRequest.prototype.setRequestHeader;
    XMLHttpRequest.prototype.setRequestHeader=function(name,value){
      try{recordHeader(name,value,'xhr');}catch(_){}
      return origSetHeader.apply(this,arguments);
    };
  }catch(_){}

  function scanPageForKey(){
    if(state.apiKey)return true;
    try{
      const wiz=window.WIZ_global_data;
      if(wiz&&typeof wiz==='object'){
        const s=JSON.stringify(wiz);
        const m=s.match(/AIza[0-9A-Za-z_-]{35}/);
        if(m){recordHeader('x-goog-api-key',m[0],'wiz_global_data');return true;}
      }
    }catch(_){}
    try{
      const scripts=document.querySelectorAll('script');
      for(let i=0;i<scripts.length;i++){
        const t=scripts[i].textContent||'';
        if(t.indexOf('AIza')>=0){
          const m=t.match(/AIza[0-9A-Za-z_-]{35}/);
          if(m){recordHeader('x-goog-api-key',m[0],'inline_script');return true;}
        }
      }
    }catch(_){}
    try{
      const html=document.documentElement?document.documentElement.innerHTML:'';
      const m=html.match(/AIza[0-9A-Za-z_-]{35}/);
      if(m){recordHeader('x-goog-api-key',m[0],'html_scan');return true;}
    }catch(_){}
    return false;
  }

  function decodeBase64ToBytes(b64){
    let s=String(b64||'').replace(/-/g,'+').replace(/_/g,'/').replace(/\s+/g,'');
    while(s.length%4!==0)s+='=';
    const bin=atob(s);
    const bytes=new Uint8Array(bin.length);
    for(let i=0;i<bin.length;i++)bytes[i]=bin.charCodeAt(i);
    return bytes;
  }

  function normalizeSparseJson(raw){
    let out='',inStr=false,esc=false,prev='';
    for(let i=0;i<raw.length;i++){
      const c=raw[i];
      if(inStr){
        out+=c;
        if(esc)esc=false;
        else if(c==='\\')esc=true;
        else if(c==='"'){inStr=false;prev='"';}
        continue;
      }
      if(c==='"'){inStr=true;out+=c;prev='"';}
      else if(c===','){if(prev==='['||prev===',')out+='null';out+=',';prev=',';}
      else if(c===']'){if(prev===',')out+='null';out+=']';prev=']';}
      else{out+=c;if(!/\s/.test(c))prev=c;}
    }
    return out;
  }

  function extractChallengeFields(parsed){
    let interpreterUrl='';
    let interpreterJs='';
    let interpreterHash='';
    let program='';
    let globalName='';

    function unwrapString(v){
      if(typeof v==='string')return v;
      if(Array.isArray(v)){
        for(let i=0;i<v.length;i++){
          if(typeof v[i]==='string'&&v[i].length>0)return v[i];
        }
      }
      return '';
    }

    const shape=[];
    for(let i=0;i<parsed.length;i++){
      const v=parsed[i];
      const u=unwrapString(v);
      shape.push(i+':'+(v===null?'null':Array.isArray(v)?'arr('+v.length+')':typeof v+'('+String(v).length+')'));
      if(u.indexOf('/js/bg/')>=0){
        interpreterUrl=u;
      }
    }
    diag('WAA_CHALLENGE_SHAPE',shape.join(', '),2);

    // Canonical positions in Waa/Create decoded challenge array
    if(parsed.length>1&&!interpreterUrl){
      const s1=unwrapString(parsed[1]);
      if(s1.indexOf('/js/bg/')>=0||s1.indexOf('http')===0||s1.indexOf('//')===0)interpreterUrl=s1;
    }
    if(parsed.length>2){
      const s2=unwrapString(parsed[2]);
      if(s2.length>1000&&s2.indexOf('function')>=0)interpreterJs=s2;
    }
    if(parsed.length>3&&typeof parsed[3]==='string'&&parsed[3].length>=16&&parsed[3].length<=128){
      interpreterHash=parsed[3];
    }
    if(parsed.length>4&&typeof parsed[4]==='string'&&parsed[4].length>100){
      program=parsed[4];
    }
    if(parsed.length>5&&typeof parsed[5]==='string'&&/^[A-Za-z_$][A-Za-z0-9_$]{1,40}$/.test(parsed[5])){
      globalName=parsed[5];
    }

    // Resilient fallback scan if Google shifts indices
    if(!program){
      let best='';
      for(let i=0;i<parsed.length;i++){
        if(typeof parsed[i]==='string'&&parsed[i].length>best.length&&parsed[i].indexOf('/js/bg/')<0&&parsed[i].indexOf('function')<0){
          best=parsed[i];
        }
      }
      program=best;
    }
    if(!interpreterHash&&interpreterUrl){
      const m=interpreterUrl.match(/\/js\/bg\/([^/.?]+)\.js/);
      if(m)interpreterHash=m[1];
    }
    if(!interpreterUrl&&interpreterHash){
      interpreterUrl='https://www.google.com/js/bg/'+interpreterHash+'.js';
    }
    if(interpreterUrl&&interpreterUrl.indexOf('//')===0){
      interpreterUrl='https:'+interpreterUrl;
    }
    if(!globalName){
      for(let i=parsed.length-1;i>=0;i--){
        if(typeof parsed[i]==='string'&&/^[A-Za-z_$][A-Za-z0-9_$]{1,24}$/.test(parsed[i])&&parsed[i]!==interpreterHash){
          globalName=parsed[i];
          break;
        }
      }
    }
    return {
      interpreterUrl:interpreterUrl,
      interpreterJs:interpreterJs,
      interpreterHash:interpreterHash,
      program:program,
      globalName:globalName
    };
  }

  function loadInterpreterScript(url,inlineJs,hash){
    return new Promise(function(resolve,reject){
      if(inlineJs){
        try{
          const s=document.createElement('script');
          s.type='text/javascript';
          s.id='ais-bg-'+(hash||'inline');
          s.textContent=inlineJs;
          (document.head||document.documentElement).appendChild(s);
          resolve('inline');
          return;
        }catch(e){
          reject(new Error('INLINE_BG_EXEC_FAILED: '+e.message));
          return;
        }
      }
      if(!url){
        reject(new Error('MISSING_BG_INTERPRETER_URL'));
        return;
      }
      const existing=document.getElementById('ais-bg-'+hash);
      if(existing){resolve('cached');return;}
      const script=document.createElement('script');
      script.type='text/javascript';
      script.id='ais-bg-'+hash;
      script.async=true;
      script.src=url;
      script.onload=function(){resolve('network');};
      script.onerror=function(){reject(new Error('BG_SCRIPT_LOAD_ERROR url='+url));};
      (document.head||document.documentElement).appendChild(script);
    });
  }

  async function initVm(apiKey,authHeader){
    if(state.vmReady){
      emit('WAA_VM_READY',{hash:state.vmHash,globalName:state.vmGlobalName,programLen:0,ms:0});
      return;
    }
    if(state.initInFlight)return;
    state.initInFlight=true;
    const t0=Date.now();
    try{
      const headers={
        'Content-Type':'application/json+protobuf',
        'X-Goog-Api-Key':apiKey||state.apiKey,
        'X-User-Agent':'grpc-web-javascript/0.1'
      };
      if(authHeader)headers['Authorization']=authHeader;

      diag('WAA_CREATE_TX','POST '+WAA_CREATE_URL,2);
      const resp=await fetch(WAA_CREATE_URL,{
        method:'POST',
        credentials:'include',
        headers:headers,
        body:JSON.stringify([WAA_REQUEST_KEY])
      });
      const text=await resp.text();
      diag('WAA_CREATE_RX','status='+resp.status+' len='+text.length+' ms='+(Date.now()-t0),2);
      if(!resp.ok){
        throw new Error('WAA_CREATE_HTTP_'+resp.status+': '+text.slice(0,220));
      }

      const raw=JSON.parse(normalizeSparseJson(text));
      const obfuscated=Array.isArray(raw)&&typeof raw[1]==='string'?raw[1]:'';
      if(!obfuscated){
        throw new Error('WAA_CHALLENGE_MISSING_SLOT_1 len='+(Array.isArray(raw)?raw.length:0));
      }

      const bytes=decodeBase64ToBytes(obfuscated);
      for(let i=0;i<bytes.length;i++){
        bytes[i]=(bytes[i]+97)&255;
      }
      const decodedText=new TextDecoder('utf-8').decode(bytes);
      const parsed=JSON.parse(normalizeSparseJson(decodedText));
      const info=extractChallengeFields(parsed);
      diag(
        'WAA_CHALLENGE_PARSED',
        'hash='+(info.interpreterHash||'').slice(0,16)+' global='+info.globalName+' progLen='+(info.program||'').length+' url='+(info.interpreterUrl||''),
        2
      );
      if(!info.program||!info.globalName){
        throw new Error('WAA_CHALLENGE_INCOMPLETE global='+info.globalName+' progLen='+(info.program||'').length);
      }

      const loadMode=await loadInterpreterScript(info.interpreterUrl,info.interpreterJs,info.interpreterHash);
      diag('WAA_BG_LOADED','mode='+loadMode+' ms='+(Date.now()-t0),2);

      const vm=window[info.globalName];
      if(!vm||typeof vm.a!=='function'){
        throw new Error('WAA_VM_GLOBAL_MISSING name='+info.globalName+' type='+typeof vm);
      }

      let asyncFn=null;
      const setupCb=function(aFn){
        asyncFn=aFn;
      };
      await vm.a(
        info.program,
        setupCb,
        true,
        undefined,
        function(){},
        [[],[]],
        undefined,
        false,
        undefined
      );
      if(typeof asyncFn!=='function'){
        throw new Error('WAA_ASYNC_SNAPSHOT_FN_MISSING');
      }

      state.asyncSnapshotFn=asyncFn;
      state.vmHash=info.interpreterHash;
      state.vmGlobalName=info.globalName;
      state.vmReady=true;
      emit('WAA_VM_READY',{
        hash:info.interpreterHash,
        globalName:info.globalName,
        programLen:info.program.length,
        ms:Date.now()-t0
      });
    }catch(e){
      state.initInFlight=false;
      emit('WAA_VM_ERROR',{
        stage:'initVm',
        error:String(e&&e.message||e),
        detail:String(e&&e.stack||'').slice(0,260)
      });
    }
  }

  function sign(reqId,sha256Hex){
    try{
      if(!state.vmReady||typeof state.asyncSnapshotFn!=='function'){
        emit('WAA_SIGN_ERROR',{reqId:reqId,error:'WAA_VM_NOT_READY'});
        return;
      }
      state.asyncSnapshotFn(function(proof){
        if(typeof proof==='string'&&proof.length>0){
          emit('WAA_SIGN_RESULT',{reqId:reqId,proof:proof});
        }else{
          emit('WAA_SIGN_ERROR',{reqId:reqId,error:'WAA_EMPTY_PROOF type='+typeof proof});
        }
      },[{content:sha256Hex},undefined,undefined,undefined]);
    }catch(e){
      emit('WAA_SIGN_ERROR',{reqId:reqId,error:String(e&&e.message||e)});
    }
  }

  document.addEventListener('DOMContentLoaded',function(){scanPageForKey();});
  window.addEventListener('load',function(){scanPageForKey();});

  window.__AIS_WAA__={
    installed:true,
    scanPageForKey:scanPageForKey,
    initVm:initVm,
    sign:sign
  };
})();
        """.trimIndent()
    }
}
