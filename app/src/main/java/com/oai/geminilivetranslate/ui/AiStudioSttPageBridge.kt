package com.oai.geminilivetranslate.ui


object AiStudioSttPageBridge {
    const val VERSION = "2026-12-17-stt-word-timing"

    val DOCUMENT_START: String = """
        (function() {
          'use strict';
          if (window.__AIS_STT_PAGE__ && window.__AIS_STT_PAGE__.version === '$VERSION') return;

          const state={
            fileChooserServed:false,
            fileName:'',
            fileMime:'',
            fileSize:-1,
            fileServedAt:0,
            baselineLines:null,
            runStartedAt:0,
            lastRunGestureAt:0,
            network2xxSeen:false,
            preNetworkObserved:false,
            preNetworkDelta:'',
            lastBodyDelta:'',
            bodyDeltaStableScans:0
          };

          function emit(kind,payload){
            try{
              if(window.AIStudioWebSessionLab&&window.AIStudioWebSessionLab.onJsEvent){
                window.AIStudioWebSessionLab.onJsEvent(JSON.stringify({t:Date.now(),kind:kind,payload:payload||{}}));
              }
            }catch(_){}
          }

          function visible(el){
            try{
              if(!el||!el.isConnected)return false;
              const r=el.getBoundingClientRect(),s=getComputedStyle(el);
              return r.width>=1&&r.height>=1&&s.display!=='none'&&s.visibility!=='hidden';
            }catch(_){return false;}
          }

          function txt(el){
            try{
              return [
                el.textContent||'',
                el.getAttribute&&el.getAttribute('aria-label')||'',
                el.getAttribute&&el.getAttribute('title')||''
              ].join(' ').replace(/\s+/g,' ').trim();
            }catch(_){return '';}
          }

          function model(raw){
            return String(raw||'').trim().replace(/^models\//i,'').slice(0,140);
          }

          function surface(){
            let m='';
            try{m=model(new URL(location.href).searchParams.get('model'));}catch(_){}
            const zero=!!document.querySelector('ms-stt-zero-state');
            const input=!!document.querySelector('input[data-test-upload-file-input],input[type="file"][accept*="audio"]');
            let title=false;
            try{
              title=/turn speech to transcriptions/i.test(String(document.body&&document.body.innerText||'').slice(0,120000));
            }catch(_){}
            return{urlModel:m,zeroState:zero,audioInput:input,title:title,stt:zero||input||title};
          }

          function sttContext(el){
            try{
              let n=el;
              for(let i=0;n&&i<10;i++,n=n.parentElement){
                const tag=String(n.tagName||'').toLowerCase(),
                  cls=String(n.className||''),
                  id=String(n.id||''),
                  test=String((n.getAttribute&&n.getAttribute('data-test-id'))||'')+' '+
                    String((n.getAttribute&&n.getAttribute('data-testid'))||'');
                if(tag.indexOf('ms-stt')===0||/\b(stt|transcrib|transcription)\b/i.test(cls+' '+id+' '+test))return true;
              }
            }catch(_){}
            return false;
          }

          function actionMeta(el){
            try{
              return [
                String(el.id||''),
                String(el.className||''),
                String((el.getAttribute&&el.getAttribute('name'))||''),
                String((el.getAttribute&&el.getAttribute('data-test-id'))||''),
                String((el.getAttribute&&el.getAttribute('data-testid'))||'')
              ].join(' ').replace(/\s+/g,' ').trim();
            }catch(_){return '';}
          }

          function runLike(el){
            if(!el)return false;
            const t=txt(el),m=actionMeta(el);
            return sttContext(el) &&
              (/\b(transcribe|start transcription|start transcribing)\b/i.test(t) ||
               /\b(stt-transcribe|transcrib|run|start)\b/i.test(m));
          }

          function runButton(){
            let nodes=[];
            try{nodes=document.querySelectorAll('button,[role="button"],input[type="button"],input[type="submit"]');}catch(_){}
            let best=null,score=-9999;
            const ranked=[];
            for(let i=0;i<nodes.length&&i<2600;i++){
              const el=nodes[i];
              if(!visible(el))continue;
              const t=txt(el),m=actionMeta(el),ctx=sttContext(el);
              let s=0;
              if(/^(start transcription|start transcribing|transcribe|start|begin|run|generate|bắt đầu|chép lời|phiên âm|chạy)$/i.test(t))s+=6500;
              else if(/\b(start transcription|start transcribing|transcribe|transcription|start|begin|run|generate|bắt đầu|chép lời|phiên âm|chạy)\b/i.test(t))s+=2600;
              if(/\b(run|start|transcrib|generate|submit)\b/i.test(m))s+=2600;
              if(ctx)s+=900;
              if(String(el.tagName||'')==='BUTTON')s+=300;
              if(/skip to main content|upload|record audio|\brecord\b|drive|settings|tune|search|microphone|\bmic\b|share prompt|new chat|view more actions|toggle navigation/i.test(t))s-=9000;
              if(/upload|record|drive|settings|search|nav|menu/i.test(m)&&!/run|start|transcrib|generate|submit/i.test(m))s-=3500;
              const disabled=!!(el.disabled||(el.getAttribute&&el.getAttribute('aria-disabled')==='true'));
              if(disabled)s-=5000;
              ranked.push({s:s,label:t.slice(0,180),meta:m.slice(0,220),tag:String(el.tagName||''),ctx:ctx,disabled:disabled});
              if(s>score){best=el;score=s;}
            }
            ranked.sort(function(a,b){return b.s-a.s;});
            return{el:best,score:score,candidates:ranked.slice(0,8)};
          }

          function point(el){
            if(!el)return{ok:false,error:'NO_TARGET'};
            try{
              const vw=Math.max(1,innerWidth||document.documentElement.clientWidth||1),
                vh=Math.max(1,innerHeight||document.documentElement.clientHeight||1);
              let r=el.getBoundingClientRect();
              let scrolled=false;
              const centerX=r.left+r.width*.5,centerY=r.top+r.height*.5;
              if(r.top<1||r.bottom>vh-1||r.left<1||r.right>vw-1||centerX<0||centerX>vw||centerY<0||centerY>vh){
                try{
                  el.scrollIntoView({block:'center',inline:'center',behavior:'instant'});
                  scrolled=true;
                }catch(_){
                  try{el.scrollIntoView();scrolled=true;}catch(__){}
                }
                r=el.getBoundingClientRect();
              }
              if(r.width<1||r.height<1)return{ok:false,error:'TARGET_ZERO_SIZE',label:txt(el).slice(0,160),scrolled:scrolled};
              const l=Math.max(0,r.left),t=Math.max(0,r.top),rr=Math.min(vw,r.right),bb=Math.min(vh,r.bottom);
              if(rr-l<2||bb-t<2){
                return{
                  ok:false,error:'TARGET_OUT_OF_VIEW',label:txt(el).slice(0,160),scrolled:scrolled,
                  rect:{left:r.left,top:r.top,right:r.right,bottom:r.bottom,width:r.width,height:r.height},
                  viewport:{width:vw,height:vh}
                };
              }
              const xs=[.5,.35,.65,.2,.8],ys=[.5,.35,.65,.2,.8];
              let firstHit=null,firstX=(l+rr)*.5,firstY=(t+bb)*.5;
              for(let yi=0;yi<ys.length;yi++){
                for(let xi=0;xi<xs.length;xi++){
                  const x=l+(rr-l)*xs[xi],y=t+(bb-t)*ys[yi],hit=document.elementFromPoint(x,y);
                  if(!firstHit){firstHit=hit;firstX=x;firstY=y;}
                  if(hit&&(hit===el||el.contains(hit))){
                    return{
                      ok:true,error:'',xRatio:x/vw,yRatio:y/vh,label:txt(el).slice(0,160),scrolled:scrolled,
                      hit:{tag:String(hit.tagName||''),label:txt(hit).slice(0,160)},
                      rect:{left:r.left,top:r.top,right:r.right,bottom:r.bottom,width:r.width,height:r.height},
                      viewport:{width:vw,height:vh}
                    };
                  }
                }
              }
              return{
                ok:false,error:'TARGET_COVERED',xRatio:firstX/vw,yRatio:firstY/vh,label:txt(el).slice(0,160),scrolled:scrolled,
                hit:firstHit?{tag:String(firstHit.tagName||''),label:txt(firstHit).slice(0,160)}:null,
                rect:{left:r.left,top:r.top,right:r.right,bottom:r.bottom,width:r.width,height:r.height},
                viewport:{width:vw,height:vh}
              };
            }catch(e){return{ok:false,error:String(e)}}
          }

          function clean(s){
            s=String(s||'').replace(/\s+/g,' ').trim();
            if(!s)return'';
            if(/^(turn speech to transcriptions|record or provide audio.*|click or drop file here|audio files only|upload|drive|record audio|run|start transcription|start transcribing|transcribe|generate|playground)$/i.test(s))return'';
            return s;
          }

          function errorish(s){
            s=clean(s);
            if(!s||s.length>240)return false;
            return /(something went wrong|an error occurred|error occurred|request failed|failed to|try again|not have permission|permission denied|forbidden|no api key selected|api key required|quota|unable to|couldn['’]t|cannot|can['’]t process)/i.test(s);
          }

          function statusish(s){
            s=clean(s);
            if(!s)return false;
            return /^(processing|transcribing|transcription in progress|transcription complete|transcription completed|completed|copy|copy transcript|download|download transcript|play|pause|loading|working|đang xử lý|đang phiên âm|đã hoàn tất)$/i.test(s);
          }

          function captureBaseline(){
            const set=new Set();
            try{
              String(document.body&&document.body.innerText||'').split(/\r?\n/).forEach(function(x){
                x=clean(x);
                if(x)set.add(x);
              });
            }catch(_){}
            state.baselineLines=set;
          }

          // AI Studio renders an entire turn as one .stt-content. The time range
          // next to it is not a list of word timings.
          function studioText(){
            return Array.from(document.querySelectorAll('.stt-turn .stt-text.stt-content'))
              .map(function(n){return String(n.innerText||n.textContent||'').trim();})
              .filter(Boolean).join('\n');
          }

          function configureWordTimes(){
            function toggle(id,label){
              return document.querySelector('[data-test-id="'+id+'"] button[aria-checked],button[aria-label="'+label+'"][aria-checked]');
            }
            const smart=toggle('polishedTranscriptToggle','Smart transcription');
            const words=toggle('wordTimestampsToggle','Word timestamps');
            if(smart&&smart.getAttribute('aria-checked')==='true'){
              if(!smart.disabled)smart.click();
              return 'disabling-smart';
            }
            if(!words)return 'not-visible';
            if(words.getAttribute('aria-checked')==='true')return 'enabled';
            if(!words.disabled)words.click();
            return 'enabling';
          }

          function timeMs(value){
            if(typeof value==='string'&&/^\d+(\.\d+)?s$/.test(value))
              return Math.round(Number(value.slice(0,-1))*1000);
            if(Array.isArray(value)&&value.length<=2){
              value={seconds:value[0],nanos:value[1]};
            }
            if(!value||typeof value!=='object'||(value.seconds==null&&value.nanos==null))return null;
            if([value.seconds,value.nanos].some(function(v){return v!=null&&
              (typeof v!=='number'&&typeof v!=='string'||!/^\d+$/.test(String(v)));}))return null;
            const sec=Number(value.seconds==null?0:value.seconds),ns=Number(value.nanos==null?0:value.nanos);
            if(!Number.isInteger(sec)||sec<0||!Number.isInteger(ns)||ns<0||ns>=1000000000)return null;
            return sec*1000+Math.round(ns/1000000);
          }

          function wordSpan(node){
            let token,start,end;
            if(Array.isArray(node)){
              // Protobuf JSON arrays contain a word and a pair of Duration fields.
              if(node.length<3||node.length>20)return null;
              const times=node.map(timeMs).filter(function(t){return t!==null;});
              if(times.length!==2)return null;
              start=times[0];end=times[1];
              token=node.find(function(v){return typeof v==='string'&&timeMs(v)===null&&v.trim()&&!/^spk:\d+$/.test(v);});
            }else{
              token=node.word||node.text;
              start=timeMs(node.startOffset??node.start_offset??node.startTime??node.start_time);
              end=timeMs(node.endOffset??node.end_offset??node.endTime??node.end_time);
            }
            if(typeof token!=='string'||!token.trim()||start===null||end===null||end<=start||end>1801000)return null;
            return [token.trim(),start,end];
          }

          function readWordTimes(raw){
            const words=[];
            function walk(node,depth){
              if(!node||typeof node!=='object'||depth>48)return;
              const span=wordSpan(node);
              if(span){words.push(span);return;}
              if(Array.isArray(node))node.forEach(function(v){walk(v,depth+1);});
              else Object.keys(node).forEach(function(k){walk(node[k],depth+1);});
            }
            const data=String(raw||'').replace(/^\s*\)\]\}'[^\n]*\n/,'').trim();
            if(!data)return words;
            let root;
            try{root=JSON.parse(data);}catch(_){
              // Some responses use individual length-prefixed or SSE records.
              for(const line of data.split(/\r?\n/)){
                const json=line.replace(/^data:\s*/,'').trim();
                if(!json||json==='[DONE]'||/^\d+$/.test(json))continue;
                try{walk(JSON.parse(json),0);}catch(_){return [];}
              }
              return words;
            }
            walk(root,0);
            return words;
          }

          function dedicatedTranscript(){
            const candidates=[];
            let nodes=[];
            try{
              nodes=document.querySelectorAll(
                'ms-stt-transcription,ms-transcription,'+
                '[data-test-id*="transcript"],[data-testid*="transcript"],'+
                '[class*="transcript"],[class*="transcription"],[aria-label*="transcript"]'
              );
            }catch(_){}
            for(let i=0;i<nodes.length&&i<1800;i++){
              if(!visible(nodes[i]))continue;
              const t=clean(nodes[i].innerText||nodes[i].textContent||'');
              if(t.length>=2&&!errorish(t))candidates.push({t:t,s:t.length+1000});
            }
            candidates.sort(function(a,b){return b.s-a.s;});
            return candidates.length?candidates[0].t:'';
          }

          function bodyDelta(){
            const candidates=[];
            try{
              const base=state.baselineLines||new Set();
              String(document.body&&document.body.innerText||'').split(/\r?\n/).forEach(function(line){
                const t=clean(line);
                if(t.length>=2&&!base.has(t)&&!errorish(t)&&!statusish(t))candidates.push({t:t,s:t.length});
              });
            }catch(_){}
            candidates.sort(function(a,b){return b.s-a.s;});
            return candidates.length?candidates[0].t:'';
          }

          function observeRunGesture(kind,ev){
            try{
              let el=ev&&ev.target&&ev.target.nodeType===1?ev.target:null;
              for(let i=0;el&&i<6&&!runLike(el);i++)el=el.parentElement;
              if(!runLike(el))return;
              const out={
                kind:String(kind||'').slice(0,24),
                trusted:!!ev.isTrusted,
                detail:Number(ev.detail||0),
                pointerType:String(ev.pointerType||'').slice(0,24),
                key:String(ev.key||'').slice(0,24),
                label:txt(el).slice(0,120),
                msSincePrevious:state.lastRunGestureAt?Date.now()-state.lastRunGestureAt:-1
              };
              state.lastRunGestureAt=Date.now();
              emit('R30_STT_RUN_GESTURE',out);
            }catch(_){}
          }

          ['pointerdown','touchstart','mousedown','pointerup','touchend','mouseup','click','keydown'].forEach(function(kind){
            try{
              document.addEventListener(kind,function(ev){observeRunGesture(kind,ev);},true);
            }catch(_){}
          });

          const api={
            version:'$VERSION',
            acceptTranscription:function(raw){
              if(!state.runStartedAt)return;
              state.received=true;
              state.words=[];
              state.words=readWordTimes(raw);
            },

            pageState:function(expected){
              try{
                const s=surface(),e=model(expected),modelOk=!e||!s.urlModel||s.urlModel===e,
                  out={
                    ok:true,ready:!!(s.stt&&modelOk),wordTimes:s.stt&&!state.runStartedAt?configureWordTimes():"unchanged",expectedModel:e,urlModel:s.urlModel,
                    sttSurface:s.stt,zeroState:s.zeroState,audioInput:s.audioInput,title:s.title,
                    path:String(location.pathname||'').slice(0,300)
                  };
                emit('R28_STT_PAGE_STATE',out);
                return out;
              }catch(e){
                const out={
                  ok:false,ready:false,error:'PAGE_STATE_EXCEPTION',message:String(e),
                  path:String(location.pathname||'').slice(0,300)
                };
                emit('R28_STT_PAGE_STATE_ERROR',out);
                return out;
              }
            },

            uploadTarget:function(){
              let nodes=[];
              try{nodes=document.querySelectorAll('button.upload-file-menu-item,button[aria-label="Upload"],button,[role="button"]');}catch(_){}
              let best=null,score=-9999;
              for(let i=0;i<nodes.length&&i<1800;i++){
                const el=nodes[i];
                if(!visible(el))continue;
                const t=txt(el);
                let s=0;
                if(el.matches&&el.matches('button.upload-file-menu-item'))s+=6000;
                if(/^upload$/i.test(t))s+=4500;
                else if(/\bupload\b/i.test(t))s+=1800;
                if(/record|drive|run|search/i.test(t))s-=3500;
                if(s>score){best=el;score=s;}
              }
              const out=point(best);
              out.score=score;
              emit('R28_STT_UPLOAD_TARGET',{
                ok:out.ok,error:out.error||'',score:score,label:out.label||'',scrolled:!!out.scrolled,
                hit:out.hit||null,rect:out.rect||null,viewport:out.viewport||null
              });
              return out;
            },

            markFileChooserServed:function(name,mime,size){
              state.fileChooserServed=true;
              state.fileName=String(name||'').slice(0,260);
              state.fileMime=String(mime||'').slice(0,180);
              state.fileSize=Number(size||-1);
              state.fileServedAt=Date.now();
              const out={ok:true,name:state.fileName,mime:state.fileMime,size:state.fileSize};
              emit('R28_STT_FILE_CHOOSER_SERVED',out);
              return out;
            },

            fileState:function(expectedName){
              const name=String(expectedName||state.fileName||'');
              let nameVisible=false,busy=false;
              try{
                const body=String(document.body&&document.body.innerText||'').slice(-180000);
                nameVisible=!!name&&body.indexOf(name)>=0;
                busy=/uploading|processing|preparing|đang\s*tải|đang\s*xử\s*lý/i.test(body.slice(-40000));
              }catch(_){}
              const r=runButton(),
                disabled=!!(r.el&&(r.el.disabled||(r.el.getAttribute&&r.el.getAttribute('aria-disabled')==='true'))),
                runReady=!!(r.el&&r.score>=1800&&!disabled),
                settled=state.fileChooserServed&&Date.now()-state.fileServedAt>=700,
                ready=!!(state.fileChooserServed&&runReady&&!busy&&(nameVisible||settled)),
                out={
                  ok:true,present:state.fileChooserServed,ready:ready,busy:busy,nameVisible:nameVisible,
                  runReady:runReady,runScore:r.score,runLabel:r.el?txt(r.el).slice(0,160):'',
                  runCandidates:r.candidates,servedMs:state.fileChooserServed?Date.now()-state.fileServedAt:-1
                };
              emit('R28_STT_FILE_STATE',out);
              return out;
            },

            runTarget:function(){
              const mode=configureWordTimes();
              if(mode==='disabling-smart'||mode==='enabling')return {ok:false,error:mode};
              state.words=[];
              state.received=false;
              state.previousText='';
              state.stableText=0;
              const r=runButton(),out=point(r.el);
              out.score=r.score;
              out.candidates=r.candidates;
              out.activationPolicy='native-touch-only';
              let base=-1;
              try{base=Number(window.__AIS_WEB_SESSION__&&window.__AIS_WEB_SESSION__.captureCount||0);}catch(_){}
              out.baselineCaptureCount=base;
              captureBaseline();
              state.runStartedAt=Date.now();
              state.network2xxSeen=false;
              state.preNetworkObserved=false;
              state.preNetworkDelta='';
              state.lastBodyDelta='';
              state.bodyDeltaStableScans=0;
              emit('R28_STT_RUN_TARGET',{
                ok:out.ok,error:out.error||'',score:r.score,label:out.label||'',scrolled:!!out.scrolled,
                activationPolicy:out.activationPolicy,candidates:r.candidates,baselineCaptureCount:base,
                hit:out.hit||null,rect:out.rect||null,viewport:out.viewport||null
              });
              return out;
            },

            resultState:function(){
              const transcript=studioText(),dedicated=transcript||dedicatedTranscript(),delta=bodyDelta();
              let net=null,status=-1,responseChars=0,partial=true,netOk=false;
              try{
                net=window.__AIS_WEB_SESSION__&&window.__AIS_WEB_SESSION__.getLastSafeResponse
                  ?window.__AIS_WEB_SESSION__.getLastSafeResponse():null;
                if(net){
                  status=Number(net.status||-1);
                  responseChars=Number(net.responseChars||0);
                  partial=!!net.partial;
                  netOk=!!net.ok;
                }
              }catch(_){}
              const terminal=!!(net&&netOk&&!partial);
              const failed=!!(net&&status>=400);
              const progressiveNetworkSuccess=!!(net&&netOk&&status>=200&&status<300&&responseChars>0);
              let networkGateReset=false;
              if(!progressiveNetworkSuccess){
                state.preNetworkObserved=true;
                state.preNetworkDelta=delta;
                state.network2xxSeen=false;
                state.lastBodyDelta='';
                state.bodyDeltaStableScans=0;
              }else if(!state.network2xxSeen){
                state.network2xxSeen=true;
                if(!state.preNetworkObserved)state.preNetworkDelta='';
                state.lastBodyDelta='';
                state.bodyDeltaStableScans=0;
                networkGateReset=true;
                emit('R32_STT_RESULT_NETWORK_GATE',{
                  status:status,responseChars:responseChars,partial:partial,
                  preNetworkObserved:state.preNetworkObserved,
                  preNetworkDeltaChars:state.preNetworkDelta.length,
                  preNetworkDeltaPreview:state.preNetworkDelta.slice(0,120)
                });
              }
              const changedAfterNetwork=!!(
                delta&&state.network2xxSeen&&
                (!state.preNetworkObserved||!state.preNetworkDelta||delta!==state.preNetworkDelta)
              );
              if(state.network2xxSeen&&!networkGateReset&&changedAfterNetwork){
                if(delta===state.lastBodyDelta){
                  state.bodyDeltaStableScans+=1;
                }else{
                  state.lastBodyDelta=delta;
                  state.bodyDeltaStableScans=1;
                }
              }else if(state.network2xxSeen&&!networkGateReset){
                state.lastBodyDelta='';
                state.bodyDeltaStableScans=0;
              }
              const deltaStable=!!(changedAfterNetwork&&state.bodyDeltaStableScans>=2);
              const deltaUsable=!!(delta&&deltaStable&&progressiveNetworkSuccess&&!failed&&!errorish(delta)&&!statusish(delta));
              let text='',source='';
              if(dedicated){
                text=dedicated;
                source='stt-dom';
              }else if(deltaUsable){
                text=delta;
                source=terminal?'body-delta-after-network-success':'body-delta-stable-during-partial-200';
              }
              if(text&&text===state.previousText)state.stableText++;
              else state.stableText=0;
              state.previousText=text;
              const ready=!!(state.received&&text&&state.stableText>=(transcript?1:3));
              const out={
                ready:ready,words:ready?(state.words||[]):[],
                ok:true,text:text,textChars:text.length,source:source,status:status,
                responseChars:responseChars,partial:partial,networkOk:netOk,terminal:terminal,failed:failed,
                dedicatedChars:dedicated.length,bodyDeltaChars:delta.length,
                bodyDeltaStableScans:state.bodyDeltaStableScans,deltaUsable:deltaUsable,
                network2xxSeen:state.network2xxSeen,networkGateReset:networkGateReset,
                preNetworkDeltaChars:state.preNetworkDelta.length,changedAfterNetwork:changedAfterNetwork,
                deltaPreview:delta.slice(0,120),
                elapsedMs:state.runStartedAt?Date.now()-state.runStartedAt:-1
              };
              emit('R28_STT_RESULT_STATE',{
                ok:true,textChars:out.textChars,source:out.source,status:status,responseChars:responseChars,
                partial:partial,networkOk:netOk,terminal:terminal,failed:failed,
                dedicatedChars:out.dedicatedChars,bodyDeltaChars:out.bodyDeltaChars,
                bodyDeltaStableScans:out.bodyDeltaStableScans,deltaUsable:out.deltaUsable,
                network2xxSeen:out.network2xxSeen,networkGateReset:out.networkGateReset,
                preNetworkDeltaChars:out.preNetworkDeltaChars,changedAfterNetwork:out.changedAfterNetwork,
                deltaPreview:out.deltaPreview,elapsedMs:out.elapsedMs
              });
              return out;
            }
          };

          window.__AIS_STT_PAGE__=api;
          emit('R28_STT_BRIDGE_INSTALLED',{
            version:api.version,path:String(location.pathname||'').slice(0,300),
            runActivationPolicy:'native-touch-only'
          });
        })();
    """.trimIndent()
}
