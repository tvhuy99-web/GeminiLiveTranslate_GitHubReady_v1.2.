package com.oai.geminilivetranslate.ui

/** Lean, error-only diagnostics for AI Studio screen-description WebView sessions. */
object AiStudioWebSessionR20ForensicDiagnostics {
    const val VERSION = "2026-09-18-r20.3-error-only-lean-forensic"
    const val PREVIOUS_VERSION = "2026-09-18-r20.2-compact-high-signal-forensic"

    val DOCUMENT_START: String = """
(function(){
  'use strict';
  if(window.__AIS_R20_FORENSIC__&&window.__AIS_R20_FORENSIC__.version)return;

  const VERSION='2026-09-18-r20.3-error-only-lean-forensic';
  const MAX_CONSOLE_ERRORS=10;
  const state={xhrErrors:0,fetchErrors:0,consoleErrors:0,installedAt:Date.now()};

  function active(){
    try{
      if(/gemini-live-1(?![a-z0-9_-])/i.test(String(location.href||'')))return true;
      const r=window.__AIS_R19_SCREEN_VIDEO__;
      const d=r&&typeof r.describe==='function'?r.describe():null;
      return !!(d&&d.enabled);
    }catch(_){return false;}
  }
  function bridge(kind,payload){
    if(!active())return;
    try{const b=window.AIStudioWebSessionLab;if(b&&typeof b.onJsEvent==='function')b.onJsEvent(JSON.stringify({kind:'R19_FORENSIC_'+kind,payload:payload||{}}));}catch(_){}
  }
  function secretName(name){return /authorization|cookie|set-cookie|x-goog-api-key|api[-_]?key|access[-_]?token|id[-_]?token|\x24httpheaders|^sid$|^gsessionid$/i.test(String(name||''));}
  function safeUrl(raw){
    try{
      const u=new URL(String(raw||''),location.href);
      const params=[];
      u.searchParams.forEach(function(v,k){
        const rv=String(v||''),sensitive=secretName(k)||/authorization|sapisid|x-goog-api-key/i.test(rv);
        params.push(encodeURIComponent(k)+'='+encodeURIComponent(sensitive?'<redacted>':rv.slice(0,80)));
      });
      return (u.origin+u.pathname+(params.length?'?'+params.join('&'):'')).slice(0,300);
    }catch(_){return String(raw||'').slice(0,300);}
  }
  function relevant(raw){const s=String(raw||'').toLowerCase();return s.indexOf('bidigeneratecontent')>=0||s.indexOf('createinteractionbidistream')>=0||s.indexOf('webchannel')>=0||s.indexOf('generativelanguage')>=0;}

  try{
    const X=window.XMLHttpRequest;
    if(X&&X.prototype&&!X.prototype.__aisR20Forensic){
      const p=X.prototype,nOpen=p.open,nSend=p.send;
      p.open=function(method,url){
        this.__aisR20={method:String(method||'GET'),url:String(url||''),relevant:relevant(url)};
        return nOpen.apply(this,arguments);
      };
      p.send=function(){
        const xhr=this,m=xhr.__aisR20;
        if(m&&m.relevant){
          const onFail=function(evName){
            let status=0;try{status=Number(xhr.status||0);}catch(_){}
            if(evName==='loadend'&&status>0&&status<400)return;
            if(evName==='loadend'&&status===0)return;
            state.xhrErrors++;
            if(state.xhrErrors<=10)bridge('XHR_ERROR',{event:evName,method:m.method,status:status,url:safeUrl(m.url)});
          };
          ['error','timeout','loadend'].forEach(function(name){try{xhr.addEventListener(name,function(){onFail(name);});}catch(_){}});
        }
        return nSend.apply(this,arguments);
      };
      p.__aisR20Forensic=true;
    }
  }catch(_){}

  try{
    const nFetch=window.fetch;
    if(typeof nFetch==='function'&&!nFetch.__aisR20Forensic){
      const wFetch=function(input,init){
        let url='',method='GET';
        try{url=typeof input==='string'?input:String(input&&input.url||'');method=String(init&&init.method||input&&input.method||'GET');}catch(_){}
        const rel=relevant(url);
        return nFetch.apply(this,arguments).then(function(resp){
          if(rel){
            const status=Number(resp&&resp.status||0);
            if(status>=400){
              state.fetchErrors++;
              if(state.fetchErrors<=10)bridge('FETCH_ERROR',{method:method,status:status,url:safeUrl(resp.url||url)});
            }
          }
          return resp;
        },function(err){
          if(rel&&String(err&&err.name||'')!=='AbortError'){
            state.fetchErrors++;
            if(state.fetchErrors<=10)bridge('FETCH_ERROR',{method:method,name:String(err&&err.name||''),msg:String(err&&err.message||err||'').slice(0,200),url:safeUrl(url)});
          }
          throw err;
        });
      };
      wFetch.__aisR20Forensic=true;window.fetch=wFetch;
    }
  }catch(_){}

  try{
    const md=navigator.mediaDevices;
    if(md&&typeof md.getUserMedia==='function'&&!md.getUserMedia.__aisR20Forensic){
      const n=md.getUserMedia.bind(md);
      const w=function(c){return n(c).catch(function(e){if(active())bridge('GUM_REJECT',{name:String(e&&e.name||''),msg:String(e&&e.message||e||'').slice(0,200)});throw e;});};
      w.__aisR20Forensic=true;md.getUserMedia=w;
    }
    if(md&&typeof md.getDisplayMedia==='function'&&!md.getDisplayMedia.__aisR20Forensic){
      const n=md.getDisplayMedia.bind(md);
      const w=function(c){return n(c).catch(function(e){if(active())bridge('DISPLAY_REJECT',{name:String(e&&e.name||''),msg:String(e&&e.message||e||'').slice(0,200)});throw e;});};
      w.__aisR20Forensic=true;md.getDisplayMedia=w;
    }
  }catch(_){}

  try{
    const nErr=console&&console.error;
    if(typeof nErr==='function'&&!nErr.__aisR20Forensic){
      const w=function(){
        if(active()&&state.consoleErrors<MAX_CONSOLE_ERRORS){
          state.consoleErrors++;
          const args=[];for(let i=0;i<arguments.length&&i<4;i++){try{args.push(typeof arguments[i]==='string'?arguments[i]:JSON.stringify(arguments[i]));}catch(_){args.push(String(arguments[i]));}}
          bridge('CONSOLE_ERROR',{n:state.consoleErrors,msg:args.join(' | ').slice(0,400)});
        }
        return nErr.apply(this,arguments);
      };
      w.__aisR20Forensic=true;console.error=w;
    }
  }catch(_){}

  try{window.addEventListener('error',function(ev){if(active())bridge('WINDOW_ERROR',{msg:String(ev&&ev.message||'').slice(0,240),line:Number(ev&&ev.lineno||0)});},true);}catch(_){}
  try{window.addEventListener('unhandledrejection',function(ev){if(active()){const r=ev&&ev.reason;bridge('UNHANDLED_REJECTION',{name:String(r&&r.name||''),msg:String(r&&r.message||r||'').slice(0,240)});}},true);}catch(_){}

  window.__AIS_R20_FORENSIC__={version:VERSION,describe:function(){return {ok:true,version:VERSION,active:active(),xhrErrors:state.xhrErrors,fetchErrors:state.fetchErrors,consoleErrors:state.consoleErrors,ageMs:Date.now()-state.installedAt};}};
})();
    """.trimIndent()
}
