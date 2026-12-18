package com.oai.geminilivetranslate.ui


object AiStudioWebSessionR14DirectLiveEngine {
    const val VERSION = "2026-09-18-web-session-r14.6-audio-stream-end-heartbeat"
    const val PREVIOUS_VERSION = "2026-09-18-web-session-r14.5-postsetup-heartbeat"
    const val FRAME_BYTES = 1_280
    const val FRAME_MS = 40

    val DOCUMENT_START = """
(function(){
  'use strict';
  if(window.__AIS_LIVE_DIRECT_ENGINE__&&window.__AIS_LIVE_DIRECT_ENGINE__.version){return;}

  const VERSION='2026-09-18-web-session-r14.6-audio-stream-end-heartbeat';
  const MAX_QUEUE=256;
  const state={
    armed:false,
    queue:[],
    latestVideo:'',
    videoEnqueued:0,
    videoReplaced:0,
    videoDropped:0,
    lastSentVideoSeq:0,
    lastStreamVideoAt:0,
    carrierRequests:0,
    carrierFrames:0,
    replacedFrames:0,
    rejectedFrames:0,
    droppedFrames:0,
    injectedRequests:0,
    injectedHttp2xx:0,
    injectedHttpError:0,
    injectedZeroStatusEnd:0,
    templateObserved:false,
    templateMime:'',
    templatePayloadChars:0,
    lastCarrierAt:0,
    lastReplaceAt:0,
    lastStatus:0,
    screenHeartbeatEnabled:false,
    screenSetupComplete:false,
    screenHeartbeatText:'',
    screenHeartbeatPending:false,
    screenTurnInFlight:false,
    screenHeartbeatsQueued:0,
    screenHeartbeatsInjected:0,
    screenAudioStreamEndsInjected:0,
    screenHeartbeatAudioCleared:0,
    screenHeartbeatProtocolErrors:0,
    screenTurnStallWarnings:0,
    lastScreenTurnStallLogAt:0,
    screenTurnCompletes:0,
    lastScreenHeartbeatAt:0,
    lastScreenAudioAt:0,
    interactionMode:false,
    domHeartbeatsSent:0,
    interactionReqShapesLogged:0,
    interactionStreamChunksLogged:0,
    interactionTextChunksLogged:0,
    interactionStreamWrapped:false,
    streamHeartbeatsInjected:0,
    screenVoiceName:'',
    screenSystemPrompt:'',
    streamSystemPromptSent:false,
    streamVoiceOverridden:false,
    schemaProbeStarted:false
  };

  function bridge(kind,payload){
    try{
      const b=window.AIStudioWebSessionLab;
      if(b&&typeof b.onJsEvent==='function')b.onJsEvent(JSON.stringify({kind:kind,payload:payload||{}}));
    }catch(_){}
  }
  function emit(kind,payload){bridge('R14_'+kind,payload||{});}
  function safeUrl(raw){
    try{const u=new URL(String(raw||''),location.href);return {host:String(u.host||''),path:String(u.pathname||'').slice(0,500)};}
    catch(_){return {host:'',path:''};}
  }
  function isBidi(raw){const u=safeUrl(raw);return /webchannel/i.test(u.host)&&/\/v1\/(?:bidiGenerateContent|createInteractionBidiStream)/i.test(u.path);}
  function isInteractionBidi(raw){const u=safeUrl(raw);return /webchannel/i.test(u.host)&&/\/v1\/createInteractionBidiStream/i.test(u.path);}
  function shapeVal(node,depth){
    const d=depth||0;if(d>5)return '...';
    if(node===null)return 'null';
    if(Array.isArray(node))return '['+node.slice(0,12).map(function(x){return shapeVal(x,d+1);}).join(',')+(node.length>12?',...':'')+']#'+node.length;
    if(typeof node==='string'){
      if(node.length<=36&&!/^[A-Za-z0-9+/=_-]{28,}$/.test(node))return JSON.stringify(node);
      if(/^audio\/|^image\//i.test(node))return JSON.stringify(node.slice(0,32));
      return 'str#'+node.length;
    }
    if(typeof node==='number')return String(node);
    if(typeof node==='boolean')return String(node);
    if(typeof node==='object'){
      const ks=Object.keys(node).sort().slice(0,15);
      return '{'+ks.map(function(k){return k+':'+shapeVal(node[k],d+1);}).join(',')+'}';
    }
    return typeof node;
  }
  function logInteractionReqShape(body,via,method){
    if(state.interactionReqShapesLogged>=3)return;
    if(body==null&&String(method||'').toUpperCase()!=='POST')return;
    try{
      state.interactionReqShapesLogged++;
      const t=body==null?'null':(typeof body==='string'?'string':(body instanceof URLSearchParams?'URLSearchParams':(body&&body.constructor&&body.constructor.name||typeof body)));
      let s=null;
      if(typeof body==='string')s=body;
      else if(body instanceof URLSearchParams)s=body.toString();
      else if(body instanceof ArrayBuffer||ArrayBuffer.isView(body)){
        try{s=new TextDecoder('utf-8').decode(body instanceof ArrayBuffer?new Uint8Array(body):body);}catch(_){}
      }
      let keys=[],reqShape='';
      if(typeof s==='string'&&s.length){
        if(s.charAt(0)==='['||s.charAt(0)==='{'){
          try{reqShape=shapeVal(JSON.parse(s),0).slice(0,500);}catch(_){reqShape='raw-json#'+s.length;}
        }else if(s.indexOf('=')>=0){
          try{
            const sp=new URLSearchParams(s);
            sp.forEach(function(_,k){if(keys.length<8)keys.push(k);});
            const d0=sp.get('req0___data__');
            if(d0){
              try{reqShape=shapeVal(JSON.parse(d0),0).slice(0,500);}catch(_){reqShape='req0-raw#'+d0.length;}
            }else{
              reqShape=s.slice(0,140).replace(/[A-Za-z0-9+/=]{32,}/g,'<b64>');
            }
          }catch(_){reqShape='qs-err#'+s.length;}
        }else{
          reqShape=s.slice(0,140).replace(/[A-Za-z0-9+/=]{32,}/g,'<b64>');
        }
      }
      emit('INTERACTION_REQ_SHAPE',{n:state.interactionReqShapesLogged,via:via||'?',method:String(method||''),bodyType:t,chars:typeof s==='string'?s.length:-1,keys:keys,reqShape:reqShape});
    }catch(_){}
  }
  function shapeStreamText(txt){
    const s=String(txt||'');
    const trimmed=s.trim();
    if(trimmed.charAt(0)==='['||trimmed.charAt(0)==='{'){
      try{return shapeVal(JSON.parse(trimmed),0).slice(0,800);}catch(_){return 'raw-json#'+trimmed.length;}
    }
    if(s.indexOf('req0___data__=')>=0){
      try{
        const sp=new URLSearchParams(s);
        const cnt=sp.get('count')||'';
        const ofs=sp.get('ofs')||'';
        const d0=sp.get('req0___data__');
        let sh0='';
        if(d0){try{sh0=shapeVal(JSON.parse(d0),0).slice(0,720);}catch(_){sh0='d0-raw#'+d0.length;}}
        let videoSh='';
        let i=0;
        while(i<30){
          const di=sp.get('req'+i+'___data__');
          if(!di)break;
          if(di.indexOf('image/jpeg')>=0||di.indexOf('image\/jpeg')>=0){
            try{videoSh=' video@req'+i+'='+shapeVal(JSON.parse(di),0).slice(0,200);}catch(_){}
            break;
          }
          i++;
        }
        return 'count='+cnt+' ofs='+ofs+' req0='+sh0+videoSh;
      }catch(_){return 'qs-err#'+s.length;}
    }
    return s.slice(0,220).replace(/[A-Za-z0-9+/=_-]{32,}/g,'<b64>');
  }
  function probeInteractionSchema(){
    if(state.schemaProbeStarted)return;
    state.schemaProbeStarted=true;
    try{
      const urls=[];
      const seen=new Set();
      function addUrl(u){
        try{
          const s=String(u||'');
          if(!s||seen.has(s))return;
          if(s.indexOf('.js')<0&&s.indexOf('/js/')<0)return;
          if(s.indexOf('aistudio.google.com')<0&&s.indexOf('gstatic.com')<0)return;
          seen.add(s);urls.push(s);
        }catch(_){}
      }
      try{const scripts=document.querySelectorAll('script[src]');for(let i=0;i<scripts.length;i++)addUrl(scripts[i].src);}catch(_){}
      try{
        if(typeof performance!=='undefined'&&typeof performance.getEntriesByType==='function'){
          const entries=performance.getEntriesByType('resource')||[];
          for(let i=0;i<entries.length;i++){
            const e=entries[i];
            if(e&&(e.initiatorType==='script'||String(e.name||'').indexOf('.js')>=0))addUrl(e.name);
          }
        }
      }catch(_){}
      const list=urls.slice(0,45);
      let idx=0,hits=0,checked=0,pendingFn='',fnFound=false;
      const MAX_HITS=12;
      function findDefPos(txt,name){
        if(!name)return -1;
        const pats=['function '+name+'(',name+'=function(',name+'=class ','class '+name+'{','class '+name+' ','var '+name+'=','const '+name+'='];
        for(let i=0;i<pats.length;i++){
          const p=txt.indexOf(pats[i]);
          if(p>=0)return p;
        }
        return -1;
      }
      function emitChunks(base,label,raw,maxParts){
        const clean=String(raw||'').replace(/\s+/g,' ');
        const step=720;
        for(let p=0;p<maxParts&&p*step<clean.length&&hits<MAX_HITS;p++){
          hits++;
          emit('STREAM_SCHEMA_PROBE',{hit:hits,file:base,needle:label,part:p+1,snippet:clean.slice(p*step,(p+1)*step)});
        }
      }
      function next(){
        if(idx>=list.length||hits>=MAX_HITS){
          emit('STREAM_SCHEMA_PROBE_DONE',{scriptsFound:urls.length,scriptsChecked:checked,hits:hits,fnFound:fnFound,pendingFn:pendingFn});
          return;
        }
        const u=list[idx++];
        const base=String(u.split('?')[0].split('/').pop()||'').slice(0,80);
        Promise.resolve().then(function(){
          return window.fetch(u,{cache:'force-cache',credentials:'omit'});
        }).then(function(r){
          if(!r||!r.ok)return '';
          return r.text();
        }).then(function(txt){
          checked++;
          if(typeof txt==='string'&&txt.length>0){
            const pos=txt.indexOf('createInteractionBidiStream');
            if(pos>=0){
              const win=txt.slice(pos,Math.min(txt.length,pos+900));
              const mSetup=win.match(/setup\([^)]*\)\{[^}]*=\s*([A-Za-z0-9_$]+)\(/);
              const mCodec=win.match(/createInteractionBidiStream[^;]{0,140},([A-Za-z0-9_$]+),Object\.assign/);
              const setupFn=mSetup&&mSetup[1]?mSetup[1]:'';
              const codecFn=mCodec&&mCodec[1]?mCodec[1]:'';
              if(setupFn){
                const fPos=findDefPos(txt,setupFn);
                if(fPos>=0){
                  fnFound=true;
                  emitChunks(base,'fn:'+setupFn,txt.slice(fPos,Math.min(txt.length,fPos+2160)),3);
                }else{
                  pendingFn=setupFn;
                }
              }
              if(codecFn&&hits<MAX_HITS){
                const cPos=findDefPos(txt,codecFn);
                if(cPos>=0){
                  emitChunks(base,'codec:'+codecFn,txt.slice(cPos,Math.min(txt.length,cPos+720)),1);
                }
              }
              const siNeedles=['systemInstruction','system_instruction'];
              for(let k=0;k<siNeedles.length&&hits<MAX_HITS;k++){
                const nd=siNeedles[k];
                let sPos=txt.indexOf(nd),cnt=0;
                while(sPos>=0&&cnt<2&&hits<MAX_HITS){
                  emitChunks(base,'si:'+nd,txt.slice(Math.max(0,sPos-200),Math.min(txt.length,sPos+450)),1);
                  cnt++;
                  sPos=txt.indexOf(nd,sPos+nd.length);
                }
              }
            }else if(pendingFn&&!fnFound&&hits<MAX_HITS){
              const fPos=findDefPos(txt,pendingFn);
              if(fPos>=0){
                fnFound=true;
                emitChunks(base,'fn:'+pendingFn,txt.slice(fPos,Math.min(txt.length,fPos+2160)),3);
              }
            }
          }
        }).catch(function(){}).then(function(){setTimeout(next,20);});
      }
      setTimeout(next,50);
    }catch(e){
      emit('STREAM_SCHEMA_PROBE_DONE',{error:String(e&&e.message||'err').slice(0,120)});
    }
  }
  function wrapInteractionReadableStream(body){
    try{
      if(!body||typeof body.pipeThrough!=='function'||typeof TransformStream!=='function')return body;
      state.interactionStreamWrapped=true;
      const decoder=new TextDecoder('utf-8',{fatal:false});
      const encoder=typeof TextEncoder==='function'?new TextEncoder():null;
      const ts=new TransformStream({
        transform:function(chunk,controller){
          let outChunk=chunk;
          try{
            const isBytes=chunk instanceof Uint8Array||ArrayBuffer.isView(chunk)||chunk instanceof ArrayBuffer;
            let bytes=-1,kind=chunk==null?'null':(chunk.constructor&&chunk.constructor.name||typeof chunk),txt='';
            if(isBytes){
              const view=chunk instanceof ArrayBuffer?new Uint8Array(chunk):new Uint8Array(chunk.buffer,chunk.byteOffset,chunk.byteLength);
              bytes=view.byteLength;
              txt=decoder.decode(view,{stream:false});
            }else if(typeof chunk==='string'){
              bytes=chunk.length;
              txt=chunk;
            }
            const hasSetup=txt.indexOf('models%2F')>=0||txt.indexOf('models/')>=0;
            if(hasSetup&&!state.schemaProbeStarted){setTimeout(probeInteractionSchema,1500);}
            const hasVideo=txt.indexOf('image%2Fjpeg')>=0||txt.indexOf('image/jpeg')>=0;
            if(hasSetup&&state.screenVoiceName&&txt.indexOf('req0___data__=')>=0&&(!isBytes||encoder)){
              try{
                const parts=txt.split('&');
                for(let j=0;j<parts.length;j++){
                  const seg=parts[j];
                  if(seg.indexOf('req0___data__=')===0){
                    const rawVal=seg.slice('req0___data__='.length);
                    const decoded=decodeURIComponent(rawVal.replace(/\+/g,'%20'));
                    const arr=JSON.parse(decoded);
                    if(Array.isArray(arr)&&Array.isArray(arr[0])&&arr[0].length>=3&&typeof arr[0][0]==='string'&&arr[0][0].indexOf('models/')===0){
                      const prevVoice=String(arr[0][2]||'');
                      const isLivePrebuilt=/^[A-Z][a-zA-Z]{1,31}$/.test(state.screenVoiceName);
                      if(!isLivePrebuilt){
                        emit('STREAM_VOICE_SKIPPED',{reason:'incompatible-regional-voice',requested:state.screenVoiceName,kept:prevVoice,model:arr[0][0]});
                      }else if(prevVoice!==state.screenVoiceName){
                        arr[0][2]=state.screenVoiceName;
                        parts[j]='req0___data__='+encodeURIComponent(JSON.stringify(arr));
                        const rebuilt=parts.join('&');
                        outChunk=isBytes?encoder.encode(rebuilt):rebuilt;
                        txt=rebuilt;
                        bytes=isBytes?outChunk.byteLength:outChunk.length;
                        state.streamVoiceOverridden=true;
                        emit('STREAM_VOICE_OVERRIDDEN',{from:prevVoice,to:state.screenVoiceName,model:arr[0][0],bytesAfter:bytes});
                      }else{
                        emit('STREAM_VOICE_OVERRIDDEN',{from:prevVoice,to:state.screenVoiceName,model:arr[0][0],unchanged:true});
                      }
                    }
                    break;
                  }
                }
              }catch(e){
                state.screenHeartbeatProtocolErrors++;
                emit('SCREEN_HEARTBEAT_PROTOCOL_ERROR',{count:state.screenHeartbeatProtocolErrors,name:String(e&&e.name||'Error'),message:String(e&&e.message||'').slice(0,240),via:'voice-override'});
              }
            }
            if(state.interactionStreamChunksLogged<4||hasSetup||(hasVideo&&state.interactionStreamChunksLogged<7)){
              state.interactionStreamChunksLogged++;
              const n=state.interactionStreamChunksLogged;
              emit('INTERACTION_STREAM_CHUNK',{n:n,bytes:bytes,kind:kind,setup:hasSetup,video:hasVideo,reqShape:shapeStreamText(txt)});
            }
            if(!hasSetup&&txt.indexOf('req0___data__=')>=0&&state.latestVideo&&(!isBytes||encoder)){
              try{
                const nowMs=Date.now();
                if(hasVideo){
                  const vparts=txt.split('&');
                  let vChanged=false,vSlot=-1,origChars=0;
                  for(let j=0;j<vparts.length;j++){
                    const seg=vparts[j];
                    if(/^req\d+___data__=/.test(seg)&&(seg.indexOf('image%2Fjpeg')>=0||seg.indexOf('image/jpeg')>=0)){
                      const eq=seg.indexOf('=');
                      const key=seg.slice(0,eq);
                      const decoded=decodeURIComponent(seg.slice(eq+1).replace(/\+/g,'%20'));
                      const arr=JSON.parse(decoded);
                      if(Array.isArray(arr)&&arr.length>=2&&Array.isArray(arr[1])&&arr[1].length>=2&&arr[1][0]==='image/jpeg'&&typeof arr[1][1]==='string'){
                        origChars=arr[1][1].length;
                        arr[1][1]=state.latestVideo;
                        vparts[j]=key+'='+encodeURIComponent(JSON.stringify(arr));
                        const m=key.match(/^req(\d+)/);
                        vSlot=m?Number(m[1]):-1;
                        vChanged=true;
                      }
                    }
                  }
                  if(vChanged){
                    const vrebuilt=vparts.join('&');
                    outChunk=isBytes?encoder.encode(vrebuilt):vrebuilt;
                    txt=vrebuilt;
                    bytes=isBytes?outChunk.byteLength:outChunk.length;
                    state.videoReplaced++;
                    state.lastSentVideoSeq=state.videoEnqueued;
                    state.lastStreamVideoAt=nowMs;
                    state.lastReplaceAt=nowMs;
                    if(state.videoReplaced<=3||state.videoReplaced%20===0){
                      emit('STREAM_VIDEO_REPLACED',{count:state.videoReplaced,mode:'replace',reqIndex:vSlot,origChars:origChars,freshChars:state.latestVideo.length,freshSeq:state.videoEnqueued});
                    }
                  }
                }else if(state.videoEnqueued>state.lastSentVideoSeq&&(nowMs-state.lastStreamVideoAt)>=1200){
                  const vparts=txt.split('&');
                  let vSlot=-1,vIdx=-1;
                  for(let j=vparts.length-1;j>=0;j--){
                    const seg=vparts[j];
                    if(/^req\d+___data__=/.test(seg)&&(seg.indexOf('audio%2Fpcm')>=0||seg.indexOf('audio/pcm')>=0)){
                      const m=seg.match(/^req(\d+)___data__=/);
                      if(m){vSlot=Number(m[1]);vIdx=j;break;}
                    }
                  }
                  if(vIdx>=0){
                    vparts[vIdx]='req'+vSlot+'___data__='+encodeURIComponent(JSON.stringify([null,['image/jpeg',state.latestVideo]]));
                    const vrebuilt=vparts.join('&');
                    outChunk=isBytes?encoder.encode(vrebuilt):vrebuilt;
                    txt=vrebuilt;
                    bytes=isBytes?outChunk.byteLength:outChunk.length;
                    state.videoReplaced++;
                    state.lastSentVideoSeq=state.videoEnqueued;
                    state.lastStreamVideoAt=nowMs;
                    state.lastReplaceAt=nowMs;
                    if(state.videoReplaced<=3||state.videoReplaced%20===0){
                      emit('STREAM_VIDEO_REPLACED',{count:state.videoReplaced,mode:'inject-bg',reqIndex:vSlot,freshChars:state.latestVideo.length,freshSeq:state.videoEnqueued});
                    }
                  }
                }
              }catch(e){
                state.screenHeartbeatProtocolErrors++;
                emit('SCREEN_HEARTBEAT_PROTOCOL_ERROR',{count:state.screenHeartbeatProtocolErrors,name:String(e&&e.name||'Error'),message:String(e&&e.message||'').slice(0,240),via:'video-replace'});
              }
            }
            if(!hasSetup&&txt.indexOf('req0___data__=')>=0){
              releaseScreenTurnIfIdle();
              if(state.screenHeartbeatEnabled&&state.screenSetupComplete&&state.screenHeartbeatPending&&!state.screenTurnInFlight&&state.screenHeartbeatText&&(!isBytes||encoder)){
                try{
                  const parts=txt.split('&');
                  let cnt='',ofs='',slot=-1,partIdx=-1;
                  for(let j=0;j<parts.length;j++){
                    const seg=parts[j];
                    if(seg.indexOf('count=')===0){cnt=seg.slice(6);continue;}
                    if(seg.indexOf('ofs=')===0){ofs=seg.slice(4);continue;}
                    if(partIdx<0&&/^req\d+___data__=/.test(seg)&&(seg.indexOf('audio%2Fpcm')>=0||seg.indexOf('audio/pcm')>=0)){
                      const m=seg.match(/^req(\d+)___data__=/);
                      if(m){slot=Number(m[1]);partIdx=j;}
                    }
                  }
                  if(partIdx>=0){
                    const seedPrompt=!state.streamSystemPromptSent&&!!state.screenSystemPrompt;
                    const payloadText=seedPrompt?('[HƯỚNG DẪN HỆ THỐNG]\n'+state.screenSystemPrompt+'\n\n[NHỊP QUAN SÁT]\n'+state.screenHeartbeatText):state.screenHeartbeatText;
                    parts[partIdx]='req'+slot+'___data__='+encodeURIComponent(JSON.stringify([null,null,payloadText]));
                    const rebuilt=parts.join('&');
                    outChunk=isBytes?encoder.encode(rebuilt):rebuilt;
                    if(seedPrompt)state.streamSystemPromptSent=true;
                    state.screenHeartbeatPending=false;
                    state.screenTurnInFlight=true;
                    state.lastScreenHeartbeatAt=Date.now();
                    state.screenHeartbeatsInjected++;
                    state.streamHeartbeatsInjected++;
                    emit('STREAM_HEARTBEAT_INJECTED',{count:state.streamHeartbeatsInjected,reqIndex:slot,batchCount:cnt,ofs:ofs,textChars:payloadText.length,promptSeeded:seedPrompt,bytesBefore:bytes,bytesAfter:isBytes?outChunk.byteLength:outChunk.length,enc:'uri'});
                  }
                }catch(e){
                  state.screenHeartbeatProtocolErrors++;
                  emit('SCREEN_HEARTBEAT_PROTOCOL_ERROR',{count:state.screenHeartbeatProtocolErrors,name:String(e&&e.name||'Error'),message:String(e&&e.message||'').slice(0,240),via:'transform-stream'});
                }
              }
            }
          }catch(_){}
          controller.enqueue(outChunk);
        }
      });
      return body.pipeThrough(ts);
    }catch(_){return body;}
  }
  function validFrame(v){
    const s=String(v||'');
    if(s.length<4||s.length>12000||s.length%4!==0)return false;
    return /^[A-Za-z0-9+/]+={0,2}$/.test(s);
  }
  function validVideo(v){
    const s=String(v||'');
    if(s.length<32||s.length>3000000||s.length%4!==0)return false;
    return /^[A-Za-z0-9+/]+={0,2}$/.test(s);
  }
  function findAudioSlot(node,path,depth){
    const d=depth||0;if(d>10||node==null)return null;
    try{
      if(Array.isArray(node)){
        for(let i=0;i+1<node.length;i++){
          if(typeof node[i]==='string'&&/^audio\/pcm(?:;|$)/i.test(node[i])&&typeof node[i+1]==='string'){
            return {parent:node,key:i+1,mimeParent:node,mimeKey:i,mime:String(node[i]),path:(path||[]).concat([i+1]),chars:String(node[i+1]).length};
          }
        }
        for(let i=0;i<node.length;i++){const hit=findAudioSlot(node[i],(path||[]).concat([i]),d+1);if(hit)return hit;}
      }else if(typeof node==='object'){
        const keys=Object.keys(node);
        for(let i=0;i<keys.length;i++){
          const k=keys[i];
          if((k==='mimeType'||k==='mime_type')&&typeof node[k]==='string'&&/^audio\/pcm(?:;|$)/i.test(node[k])){
            for(const dk of ['data','bytes','inlineData','inline_data']){
              if(typeof node[dk]==='string')return {parent:node,key:dk,mimeParent:node,mimeKey:k,mime:String(node[k]),path:(path||[]).concat([dk]),chars:String(node[dk]).length};
            }
          }
        }
        for(let i=0;i<keys.length;i++){const k=keys[i];const hit=findAudioSlot(node[k],(path||[]).concat([k]),d+1);if(hit)return hit;}
      }
    }catch(_){}
    return null;
  }
  function parseReq(raw){
    try{const parsed=JSON.parse(String(raw||''));const slot=findAudioSlot(parsed,[],0);return slot?{parsed:parsed,slot:slot}:null;}catch(_){return null;}
  }
  function rewriteEnvelope(body){
    if(typeof body!=='string'||body.indexOf('req')<0||body.indexOf('=')<0)return {body:body,carrierFrames:0,replaced:0,videoReplaced:0};
    let sp;try{sp=new URLSearchParams(body);}catch(_){return {body:body,carrierFrames:0,replaced:0,videoReplaced:0};}
    let carrierFrames=0,replaced=0,videoReplaced=0,heartbeatInjected=0;
    const names=[];sp.forEach(function(_,k){if(/^req\d+___data__$/.test(String(k||'')))names.push(String(k));});
    for(let i=0;i<names.length;i++){
      const name=names[i];const raw=sp.get(name);const p=parseReq(raw);if(!p)continue;
      carrierFrames++;
      if(!state.templateObserved){
        state.templateObserved=true;state.templateMime=p.slot.mime;state.templatePayloadChars=p.slot.chars;
        emit('AUDIO_TEMPLATE_CAPTURED',{mime:p.slot.mime,payloadChars:p.slot.chars,pathDepth:p.slot.path.length});
      }
      if(state.screenHeartbeatEnabled&&state.screenSetupComplete&&state.screenHeartbeatPending&&!state.screenTurnInFlight&&!heartbeatInjected){
        const realtime=Array.isArray(p.parsed)&&Array.isArray(p.parsed[2])?p.parsed[2]:null;
        if(realtime&&state.screenHeartbeatText){
          try{
            const audioPayloadCharsBefore=p.slot&&Number(p.slot.chars||0)||0;
            const audioPath=Array.isArray(p.slot&&p.slot.path)?p.slot.path:[];
            const audioRealtimeIndex=audioPath.length>1&&Number(audioPath[0])===2?Number(audioPath[1]):-1;
            const hadDirectAudioField=realtime.length>1&&realtime[1]!=null;
            const hadDetectedAudioField=audioRealtimeIndex>=0&&audioRealtimeIndex<realtime.length&&realtime[audioRealtimeIndex]!=null;
            while(realtime.length<5)realtime.push(null);

            // RealtimeInput protobuf fields are represented zero-based in this jspb array:
            // [0]=legacy mediaChunks(field 1), [1]=audio(field 2), [2]=audioStreamEnd(field 3),
            // [3]=video(field 4), [4]=text(field 5).
            // The synthetic microphone keeps sending silent PCM forever. A text heartbeat alone
            // therefore does not create an end-of-user-activity boundary. Convert exactly one
            // carrier request into a turn-boundary request: remove whichever realtime field
            // actually owns the detected PCM blob (legacy mediaChunks or audio), also clear the
            // direct audio field defensively, mark audioStreamEnd=true, and attach heartbeat text.
            // The next normal audio carrier reopens the stream as allowed by the Live protocol.
            if(audioRealtimeIndex===0||audioRealtimeIndex===1)realtime[audioRealtimeIndex]=null;
            realtime[1]=null;
            realtime[2]=true;
            realtime[4]=state.screenHeartbeatText;

            sp.set(name,JSON.stringify(p.parsed));
            heartbeatInjected++;
            state.screenHeartbeatsInjected++;
            state.screenAudioStreamEndsInjected++;
            if(hadDirectAudioField||hadDetectedAudioField||audioPayloadCharsBefore>0)state.screenHeartbeatAudioCleared++;
            state.screenHeartbeatPending=false;
            state.screenTurnInFlight=true;
            state.lastScreenHeartbeatAt=Date.now();
            emit('SCREEN_HEARTBEAT_TURN_BOUNDARY',{
              count:state.screenHeartbeatsInjected,
              textChars:state.screenHeartbeatText.length,
              realtimeAudioField:2,
              audioStreamEndField:3,
              realtimeTextField:5,
              audioFieldCleared:true,
              hadDirectAudioField:hadDirectAudioField,
              hadDetectedAudioField:hadDetectedAudioField,
              detectedAudioRealtimeIndex:audioRealtimeIndex,
              audioPathDepth:audioPath.length,
              audioPayloadCharsBefore:audioPayloadCharsBefore,
              requestOrdinal:state.carrierRequests+1
            });
            emit('SCREEN_HEARTBEAT_INJECTED',{
              count:state.screenHeartbeatsInjected,
              textChars:state.screenHeartbeatText.length,
              realtimeTextField:5,
              audioStreamEnd:true,
              audioFieldCleared:true,
              requestOrdinal:state.carrierRequests+1
            });
            continue;
          }catch(e){
            state.screenHeartbeatProtocolErrors++;
            emit('SCREEN_HEARTBEAT_PROTOCOL_ERROR',{
              count:state.screenHeartbeatProtocolErrors,
              name:String(e&&e.name||'Error'),
              message:String(e&&e.message||'').slice(0,400),
              requestOrdinal:state.carrierRequests+1
            });
          }
        }
      }
      if(state.armed&&state.latestVideo){
        const video=state.latestVideo;state.latestVideo='';
        p.slot.parent[p.slot.key]=video;
        p.slot.mimeParent[p.slot.mimeKey]='image/jpeg';
        sp.set(name,JSON.stringify(p.parsed));
        replaced++;videoReplaced++;state.videoReplaced++;state.lastReplaceAt=Date.now();
        emit('VIDEO_REPLACED',{jpegBase64Chars:video.length,carrierFrames:carrierFrames,totalVideoReplaced:state.videoReplaced,requestOrdinal:state.carrierRequests+1});
      }else if(state.armed&&state.queue.length){
        const next=state.queue.shift();
        p.slot.parent[p.slot.key]=next;
        sp.set(name,JSON.stringify(p.parsed));
        replaced++;state.replacedFrames++;state.lastReplaceAt=Date.now();
      }
    }
    if(carrierFrames){state.carrierRequests++;state.carrierFrames+=carrierFrames;state.lastCarrierAt=Date.now();}
    if(replaced){
      state.injectedRequests++;
      emit('MEDIA_REPLACED',{replaced:replaced,videoReplaced:videoReplaced,carrierFrames:carrierFrames,remaining:state.queue.length,totalReplaced:state.replacedFrames,totalVideoReplaced:state.videoReplaced,requestOrdinal:state.carrierRequests});
      return {body:sp.toString(),carrierFrames:carrierFrames,replaced:replaced,videoReplaced:videoReplaced,heartbeatInjected:heartbeatInjected};
    }
    if(heartbeatInjected){
      state.injectedRequests++;
      return {body:sp.toString(),carrierFrames:carrierFrames,replaced:0,videoReplaced:0,heartbeatInjected:heartbeatInjected};
    }
    return {body:body,carrierFrames:carrierFrames,replaced:0,videoReplaced:0,heartbeatInjected:0};
  }
  function describe(){
    return {ok:true,version:VERSION,armed:state.armed,queueDepth:state.queue.length,videoPending:!!state.latestVideo,videoEnqueued:state.videoEnqueued,videoReplaced:state.videoReplaced,videoDropped:state.videoDropped,carrierRequests:state.carrierRequests,carrierFrames:state.carrierFrames,replacedFrames:state.replacedFrames,rejectedFrames:state.rejectedFrames,droppedFrames:state.droppedFrames,injectedRequests:state.injectedRequests,injectedHttp2xx:state.injectedHttp2xx,injectedHttpError:state.injectedHttpError,injectedZeroStatusEnd:state.injectedZeroStatusEnd,templateObserved:state.templateObserved,templateMime:state.templateMime,templatePayloadChars:state.templatePayloadChars,lastCarrierAgeMs:state.lastCarrierAt?Date.now()-state.lastCarrierAt:-1,lastReplaceAgeMs:state.lastReplaceAt?Date.now()-state.lastReplaceAt:-1,lastStatus:state.lastStatus,screenHeartbeatEnabled:state.screenHeartbeatEnabled,screenSetupComplete:state.screenSetupComplete,screenHeartbeatPending:state.screenHeartbeatPending,screenTurnInFlight:state.screenTurnInFlight,screenHeartbeatsQueued:state.screenHeartbeatsQueued,screenHeartbeatsInjected:state.screenHeartbeatsInjected,screenAudioStreamEndsInjected:state.screenAudioStreamEndsInjected,screenHeartbeatAudioCleared:state.screenHeartbeatAudioCleared,screenHeartbeatProtocolErrors:state.screenHeartbeatProtocolErrors,screenTurnStallWarnings:state.screenTurnStallWarnings,screenTurnCompletes:state.screenTurnCompletes,lastScreenHeartbeatAgeMs:state.lastScreenHeartbeatAt?Date.now()-state.lastScreenHeartbeatAt:-1};
  }
  function enqueue(frames){
    const input=Array.isArray(frames)?frames:[frames];let accepted=0,rejected=0,dropped=0;
    for(let i=0;i<input.length;i++){
      const s=String(input[i]||'');
      if(!validFrame(s)){rejected++;state.rejectedFrames++;continue;}
      if(state.queue.length>=MAX_QUEUE){state.queue.shift();dropped++;state.droppedFrames++;}
      state.queue.push(s);accepted++;
    }
    if(accepted||rejected||dropped)emit('QUEUE',{accepted:accepted,rejected:rejected,dropped:dropped,queueDepth:state.queue.length});
    return {ok:true,accepted:accepted,rejected:rejected,dropped:dropped,queueDepth:state.queue.length,armed:state.armed};
  }
  function enqueueVideo(frame){const s=String(frame||'').replace(/\s+/g,'');if(!validVideo(s)){state.videoDropped++;emit('VIDEO_QUEUE',{accepted:0,rejected:1,videoDropped:state.videoDropped});return {ok:false,accepted:0,rejected:1,videoPending:!!state.latestVideo};}state.latestVideo=s;state.videoEnqueued++;if(state.videoEnqueued===1||state.videoEnqueued%20===0)emit('VIDEO_QUEUE',{accepted:1,videoPending:true,videoEnqueued:state.videoEnqueued,chars:s.length});return {ok:true,accepted:1,rejected:0,videoPending:true,videoEnqueued:state.videoEnqueued,videoDropped:state.videoDropped};}
  function configureScreenHeartbeat(enabled,text,voiceName,systemPrompt){
    state.screenHeartbeatEnabled=enabled===true;
    state.screenHeartbeatText=state.screenHeartbeatEnabled?String(text||'').trim().slice(0,4000):'';
    state.screenVoiceName=String(voiceName||'').trim().slice(0,64);
    state.screenSystemPrompt=state.screenHeartbeatEnabled?String(systemPrompt||'').trim().slice(0,12000):'';
    state.streamSystemPromptSent=false;
    state.streamVoiceOverridden=false;
    state.screenSetupComplete=false;
    if(!state.screenHeartbeatEnabled){state.screenHeartbeatPending=false;state.screenTurnInFlight=false;}
    emit('SCREEN_HEARTBEAT_CONFIG',{enabled:state.screenHeartbeatEnabled,setupComplete:false,textChars:state.screenHeartbeatText.length,voiceName:state.screenVoiceName,promptChars:state.screenSystemPrompt.length,realtimeTextField:5});
    return describe();
  }
  function markScreenSetupComplete(){
    if(!state.screenHeartbeatEnabled)return describe();
    if(!state.screenSetupComplete){
      state.screenSetupComplete=true;
      emit('SCREEN_SETUP_COMPLETE',{heartbeatEnabled:true});
    }
    return describe();
  }
  function markInteractionMode(){state.interactionMode=true;return describe();}
  function onScreenAudioActivity(){state.lastScreenAudioAt=Date.now();}
  function releaseScreenTurnIfIdle(){
    if(!state.screenTurnInFlight)return;
    const now=Date.now();
    const spokeThisTurn=state.lastScreenAudioAt>state.lastScreenHeartbeatAt;
    if(spokeThisTurn&&now-state.lastScreenAudioAt>=900){
      state.screenTurnInFlight=false;state.screenTurnCompletes++;state.lastScreenTurnStallLogAt=0;
      emit('SCREEN_TURN_COMPLETE',{count:state.screenTurnCompletes,reason:'audio-idle',injects:state.screenHeartbeatsInjected});
      return;
    }
    const maxWaitMs=spokeThisTurn?15000:4000;
    if(state.lastScreenHeartbeatAt>0&&now-state.lastScreenHeartbeatAt>=maxWaitMs){
      state.screenTurnInFlight=false;state.screenTurnCompletes++;state.lastScreenTurnStallLogAt=0;
      emit('SCREEN_TURN_COMPLETE',{count:state.screenTurnCompletes,reason:spokeThisTurn?'audio-timeout':'silent-timeout',injects:state.screenHeartbeatsInjected});
    }
  }
  function consumeDomHeartbeat(){
    releaseScreenTurnIfIdle();
    if(!state.screenHeartbeatEnabled||!state.screenSetupComplete||!state.screenHeartbeatPending||state.screenTurnInFlight||!state.screenHeartbeatText)return '';
    if(state.interactionStreamWrapped&&(state.streamHeartbeatsInjected>0||state.screenHeartbeatsQueued<5))return '';
    if(!state.interactionMode&&!(state.screenHeartbeatsInjected===0&&state.screenHeartbeatsQueued>=2))return '';
    return state.screenHeartbeatText;
  }
  function markDomHeartbeatSent(via){
    state.screenHeartbeatPending=false;state.screenTurnInFlight=true;state.lastScreenHeartbeatAt=Date.now();
    state.domHeartbeatsSent++;state.screenHeartbeatsInjected++;
    emit('SCREEN_HEARTBEAT_DOM_SENT',{count:state.domHeartbeatsSent,via:String(via||'dom'),textChars:state.screenHeartbeatText.length});
    return describe();
  }
  function queueScreenHeartbeat(){
    releaseScreenTurnIfIdle();
    if(!state.screenHeartbeatEnabled||!state.screenHeartbeatText||!state.screenSetupComplete)return {ok:false,enabled:state.screenHeartbeatEnabled,setupComplete:state.screenSetupComplete};
    state.screenHeartbeatPending=true;state.screenHeartbeatsQueued++;
    const now=Date.now();
    const inFlightAgeMs=state.screenTurnInFlight&&state.lastScreenHeartbeatAt?now-state.lastScreenHeartbeatAt:-1;
    if(state.screenTurnInFlight&&inFlightAgeMs>=5000&&(state.lastScreenTurnStallLogAt===0||now-state.lastScreenTurnStallLogAt>=5000)){
      state.lastScreenTurnStallLogAt=now;state.screenTurnStallWarnings++;
      emit('SCREEN_TURN_STALLED',{count:state.screenTurnStallWarnings,inFlightAgeMs:inFlightAgeMs,queued:state.screenHeartbeatsQueued,injects:state.screenHeartbeatsInjected,turnCompletes:state.screenTurnCompletes,http2xx:state.injectedHttp2xx,httpErrors:state.injectedHttpError,pending:state.screenHeartbeatPending});
    }
    if(state.screenHeartbeatsQueued===1||state.screenHeartbeatsQueued%20===0)emit('SCREEN_HEARTBEAT_QUEUED',{count:state.screenHeartbeatsQueued,inFlight:state.screenTurnInFlight,inFlightAgeMs:inFlightAgeMs});
    return {ok:true,pending:true,inFlight:state.screenTurnInFlight,inFlightAgeMs:inFlightAgeMs,queued:state.screenHeartbeatsQueued,injects:state.screenHeartbeatsInjected};
  }
  function onScreenTurnComplete(){
    if(!state.screenHeartbeatEnabled)return describe();
    const ageMs=state.lastScreenHeartbeatAt?Date.now()-state.lastScreenHeartbeatAt:-1;
    state.screenTurnInFlight=false;state.screenTurnCompletes++;state.lastScreenTurnStallLogAt=0;
    emit('SCREEN_TURN_COMPLETE',{count:state.screenTurnCompletes,pending:state.screenHeartbeatPending,turnAgeMs:ageMs,injects:state.screenHeartbeatsInjected});
    return describe();
  }
  function arm(enabled){state.armed=enabled!==false;emit('ARM',{armed:state.armed,queueDepth:state.queue.length,templateObserved:state.templateObserved});return describe();}
  function clearQueue(){const n=state.queue.length;state.queue.length=0;emit('QUEUE_CLEARED',{cleared:n});return describe();}
  function reset(){state.queue.length=0;state.latestVideo='';state.videoEnqueued=0;state.videoReplaced=0;state.videoDropped=0;state.lastSentVideoSeq=0;state.lastStreamVideoAt=0;state.armed=false;state.carrierRequests=0;state.carrierFrames=0;state.replacedFrames=0;state.rejectedFrames=0;state.droppedFrames=0;state.injectedRequests=0;state.injectedHttp2xx=0;state.injectedHttpError=0;state.injectedZeroStatusEnd=0;state.templateObserved=false;state.templateMime='';state.templatePayloadChars=0;state.lastCarrierAt=0;state.lastReplaceAt=0;state.lastStatus=0;state.screenHeartbeatEnabled=false;state.screenSetupComplete=false;state.screenHeartbeatText='';state.screenHeartbeatPending=false;state.screenTurnInFlight=false;state.screenHeartbeatsQueued=0;state.screenHeartbeatsInjected=0;state.screenAudioStreamEndsInjected=0;state.screenHeartbeatAudioCleared=0;state.screenHeartbeatProtocolErrors=0;state.screenTurnStallWarnings=0;state.lastScreenTurnStallLogAt=0;state.screenTurnCompletes=0;state.lastScreenHeartbeatAt=0;state.lastScreenAudioAt=0;state.interactionMode=false;state.domHeartbeatsSent=0;state.interactionReqShapesLogged=0;state.interactionStreamChunksLogged=0;state.interactionTextChunksLogged=0;state.interactionStreamWrapped=false;state.streamHeartbeatsInjected=0;state.screenVoiceName='';state.screenSystemPrompt='';state.streamSystemPromptSent=false;state.streamVoiceOverridden=false;emit('RESET',{version:VERSION});return describe();}

  try{
    const X=window.XMLHttpRequest;
    if(X&&X.prototype&&!X.prototype.__aisR14Wrapped){
      const nativeOpen=X.prototype.open;
      const nativeSend=X.prototype.send;
      X.prototype.open=function(method,url){this.__aisR14={raw:String(url||''),method:String(method||'GET').toUpperCase()};return nativeOpen.apply(this,arguments);};
      X.prototype.send=function(body){
        const xhr=this;const meta=xhr.__aisR14||{raw:'',method:'GET'};
        if(!isBidi(meta.raw))return nativeSend.apply(this,arguments);
        if(isInteractionBidi(meta.raw)){state.interactionMode=true;logInteractionReqShape(body,'xhr',meta.method);}
        const bodyText=typeof body==='string'?body:(body instanceof URLSearchParams?body.toString():body);
        const rewritten=rewriteEnvelope(bodyText);
        if(rewritten.replaced>0||rewritten.heartbeatInjected>0){
          let successLatched=false;
          let errorLatched=false;
          function observe(phase){
            try{
              const status=Number(xhr.status||0);
              if(status>0)state.lastStatus=status;
              if(!successLatched&&status>=200&&status<300&&xhr.readyState>=2){
                successLatched=true;
                state.injectedHttp2xx++;
                emit('INJECT_HTTP_2XX',{status:status,readyState:Number(xhr.readyState||0),phase:phase,replaced:rewritten.replaced,heartbeatInjected:rewritten.heartbeatInjected||0,queueDepth:state.queue.length,total2xx:state.injectedHttp2xx,screenTurnInFlight:state.screenTurnInFlight});
                return;
              }
              if(!successLatched&&!errorLatched&&status>=400&&xhr.readyState>=2){
                errorLatched=true;
                state.injectedHttpError++;
                emit('INJECT_HTTP_ERROR',{status:status,readyState:Number(xhr.readyState||0),phase:phase,replaced:rewritten.replaced,heartbeatInjected:rewritten.heartbeatInjected||0,queueDepth:state.queue.length,totalErrors:state.injectedHttpError,screenTurnInFlight:state.screenTurnInFlight});
              }
            }catch(_){}
          }
          try{xhr.addEventListener('readystatechange',function(){observe('readystatechange');});}catch(_){}
          try{xhr.addEventListener('progress',function(){observe('progress');});}catch(_){}
          try{xhr.addEventListener('loadend',function(){
            observe('loadend');
            if(!successLatched&&!errorLatched){
              const status=Number(xhr.status||0);
              if(status===0){state.injectedZeroStatusEnd++;emit('INJECT_ZERO_STATUS_END',{replaced:rewritten.replaced,queueDepth:state.queue.length,totalZeroStatus:state.injectedZeroStatusEnd});}
            }
          },{once:true});}catch(_){}
          return nativeSend.call(this,rewritten.body);
        }
        return nativeSend.apply(this,arguments);
      };
      X.prototype.__aisR14Wrapped=true;
      emit('HOOK',{target:'XMLHttpRequest'});
    }
  }catch(e){emit('HOOK_ERROR',{target:'XMLHttpRequest',name:String(e&&e.name||'Error')});}

  try{
    const nativeFetch=window.fetch;
    if(typeof nativeFetch==='function'&&!nativeFetch.__aisR14Wrapped){
      const wrappedFetch=function(input,init){
        let rawUrl='';
        try{rawUrl=typeof input==='string'?input:(input&&typeof input.url==='string'?input.url:'');}catch(_){}
        if(!isBidi(rawUrl))return nativeFetch.apply(this,arguments);
        let nextInput=input;
        let nextInit=init;
        let rewritten=null;
        let wrapMeta='';
        try{
          const fetchBody=init&&(typeof init.body==='string'?init.body:(init.body instanceof URLSearchParams?init.body.toString():null));
          if(typeof fetchBody==='string'){
            rewritten=rewriteEnvelope(fetchBody);
            if(rewritten.replaced>0||rewritten.heartbeatInjected>0){
              nextInit=Object.assign({},init,{body:init.body instanceof URLSearchParams?new URLSearchParams(rewritten.body):rewritten.body});
            }
          }else if(isInteractionBidi(rawUrl)){
            const initBody=init&&init.body!=null?init.body:null;
            const reqBody=!initBody&&input&&typeof input==='object'&&input.body!=null?input.body:null;
            const hasPipeInit=!!(initBody&&typeof initBody.pipeThrough==='function');
            const hasPipeReq=!!(reqBody&&typeof reqBody.pipeThrough==='function');
            const hasTS=typeof TransformStream==='function';
            if(hasPipeInit&&hasTS){
              nextInit=Object.assign({},init,{body:wrapInteractionReadableStream(initBody),duplex:init.duplex||'half'});
              wrapMeta='init-wrapped';
            }else if(hasPipeReq&&hasTS&&typeof Request==='function'){
              const reqInit={
                method:input.method||'POST',
                headers:input.headers,
                body:wrapInteractionReadableStream(reqBody),
                duplex:'half',
                mode:input.mode,
                credentials:input.credentials,
                cache:input.cache,
                redirect:input.redirect,
                referrer:input.referrer,
                referrerPolicy:input.referrerPolicy,
                integrity:input.integrity,
                signal:input.signal
              };
              nextInput=new Request(input.url,init?Object.assign({},reqInit,init,{body:reqInit.body,duplex:'half'}):reqInit);
              nextInit=undefined;
              wrapMeta='req-wrapped';
            }else{
              wrapMeta='skip:i='+(initBody?1:0)+',r='+(reqBody?1:0)+',pi='+(hasPipeInit?1:0)+',pr='+(hasPipeReq?1:0)+',ts='+(hasTS?1:0);
            }
          }
        }catch(e){nextInput=input;nextInit=init;wrapMeta='err:'+String(e&&e.name||'E')+':'+String(e&&e.message||'').slice(0,40);}
        if(isInteractionBidi(rawUrl)){
          state.interactionMode=true;
          const fm=(init&&init.method)||(input&&input.method)||'GET';
          const fb=(init&&init.body!=null)?init.body:(input&&typeof input==='object'&&input.body!=null?input.body:null);
          logInteractionReqShape(fb,'fetch:'+wrapMeta,fm);
        }
        const promise=nextInit===undefined?nativeFetch.call(this,nextInput):nativeFetch.call(this,nextInput,nextInit);
        if(isInteractionBidi(rawUrl)&&(wrapMeta==='init-wrapped'||wrapMeta==='req-wrapped')&&promise&&typeof promise.then==='function'){
          promise.then(function(res){
            try{
              const st=Number(res&&res.status||0);
              if(st>=400){
                emit('STREAM_FETCH_STATUS',{status:st,ok:!!(res&&res.ok),wrap:wrapMeta,injects:state.streamHeartbeatsInjected});
              }
            }catch(_){}
          },function(err){
            try{emit('STREAM_FETCH_STATUS',{status:-1,ok:false,wrap:wrapMeta,err:String(err&&err.message||err||'').slice(0,160)});}catch(_){}
          });
        }
        if(rewritten&&(rewritten.replaced>0||rewritten.heartbeatInjected>0)&&promise&&typeof promise.then==='function'){
          promise.then(function(res){
            try{
              const status=Number(res&&res.status||0);
              if(status>0)state.lastStatus=status;
              if(status>=200&&status<300){
                state.injectedHttp2xx++;
                emit('INJECT_HTTP_2XX',{status:status,readyState:4,phase:'fetch',replaced:rewritten.replaced,heartbeatInjected:rewritten.heartbeatInjected||0,queueDepth:state.queue.length,total2xx:state.injectedHttp2xx,screenTurnInFlight:state.screenTurnInFlight});
              }else if(status>=400){
                state.injectedHttpError++;
                emit('INJECT_HTTP_ERROR',{status:status,readyState:4,phase:'fetch',replaced:rewritten.replaced,heartbeatInjected:rewritten.heartbeatInjected||0,queueDepth:state.queue.length,totalErrors:state.injectedHttpError,screenTurnInFlight:state.screenTurnInFlight});
              }
            }catch(_){}
          }).catch(function(){});
        }
        return promise;
      };
      wrappedFetch.__aisR14Wrapped=true;
      window.fetch=wrappedFetch;
      emit('HOOK',{target:'fetch'});
    }
  }catch(e){emit('HOOK_ERROR',{target:'fetch',name:String(e&&e.name||'Error')});}

  window.__AIS_LIVE_DIRECT_ENGINE__={version:VERSION,describe:describe,enqueuePcmBase64:enqueue,enqueueVideoBase64:enqueueVideo,configureScreenHeartbeat:configureScreenHeartbeat,markScreenSetupComplete:markScreenSetupComplete,markInteractionMode:markInteractionMode,onScreenAudioActivity:onScreenAudioActivity,consumeDomHeartbeat:consumeDomHeartbeat,markDomHeartbeatSent:markDomHeartbeatSent,queueScreenHeartbeat:queueScreenHeartbeat,onScreenTurnComplete:onScreenTurnComplete,arm:arm,clearQueue:clearQueue,reset:reset};
  emit('ENGINE_INSTALLED',{version:VERSION,frameBytes:1280,frameMs:40,maxQueue:MAX_QUEUE,host:safeUrl(location.href).host});
})();
    """.trimIndent()
}
