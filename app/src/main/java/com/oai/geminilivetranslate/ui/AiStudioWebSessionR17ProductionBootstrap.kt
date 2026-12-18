package com.oai.geminilivetranslate.ui


object AiStudioWebSessionR17ProductionBootstrap {
    const val VERSION = "2026-09-17-r17.11-start-before-camera-progress"
    const val TRANSLATE_MODEL = "gemini-4-live-translate"
    const val TRANSCRIBE_MODEL = "gemini-transcribe-live-1"
    const val SCREEN_DESCRIPTION_MODEL = "gemini-live-1"
    const val TARGET_MODEL = "function-specific"

    val DOCUMENT_START: String = """
(function(){
  'use strict';
  if(window.__AIS_R17_PRODUCTION__&&window.__AIS_R17_PRODUCTION__.version)return;

  const VERSION='2026-09-17-r17.11-start-before-camera-progress';
  const TRANSLATE_MODEL='gemini-4-live-translate';
  const TRANSCRIBE_MODEL='gemini-transcribe-live-1';
  const SCREEN_DESCRIPTION_MODEL='gemini-live-1';
  const state={
    configured:false,transcribeOnly:false,screenDescription:false,targetLanguage:'vi',targetModel:TRANSLATE_MODEL,echoTargetLanguage:false,systemPrompt:'',voiceName:'',proactiveVideo:false,
    instructionApplied:false,streamSelected:false,modelSeen:false,modelVerified:false,modelRouteRequested:false,
    languageUiSelected:false,languageAttempts:0,translationGuardRequests:0,translationConfigSeen:false,targetLanguageVerified:false,
    targetLanguageRewriteRequests:0,targetLanguageRewriteCount:0,lastLanguageStrategy:'none',setupObserved:false,
    carrierActive:false,syntheticCarrier:false,syntheticErrors:0,pageOutputMuted:false,authRequired:false,
    stage:'boot',lastBlocker:'not-configured',lastAction:'',lastActionAt:0,lastTickAt:0,
    deepElements:0,interactiveControls:0,shadowRoots:0,frameDocuments:0,discoveryScans:0,
    streamScans:0,streamCandidates:0,streamAttempts:0,modelScans:0,modelCandidates:0,modelAttempts:0,modelSearchAttempts:0,
    startScans:0,startCandidates:0,startAttempts:0,startAckTimeouts:0,startStableScans:0,lastStartSignature:'',modelGuardInstalled:false,modelGuardRequests:0,
    screenVideoWaitScans:0,modelRewriteRequests:0,modelRewriteCount:0,routeKind:'other',
    instructionAttempts:0,instructionUiOpened:false,instructionAppliedAt:0,instructionCloseAttempted:false,closeOverlayAttempts:0,instructionSkipped:false,
    voiceApplied:false,voiceAttempts:0,voiceUiOpened:false,voiceDropdownOpened:false,voiceSearchFilled:false,voiceAppliedAt:0,voiceSkipped:false
  };
  let synthetic=null,carrierGain=null,carrierContext=null,carrierOscillator=null,lastDiscoverySignature='';
  const clickTimes=new WeakMap();

  function diag(kind,payload){
    try{const b=window.AIStudioWebSessionLab;if(b&&typeof b.onJsEvent==='function')b.onJsEvent(JSON.stringify({kind:'R17_'+kind,payload:payload||{}}));}catch(_){}
  }
  function safeText(v,n){return String(v||'').replace(/\s+/g,' ').trim().slice(0,n||260);}
  function tag(el){try{return String(el&&el.tagName||'').toUpperCase();}catch(_){return '';}}
  function attr(el,name){try{return el&&el.getAttribute?safeText(el.getAttribute(name)||'',180):'';}catch(_){return '';}}
  function role(el){return attr(el,'role').toLowerCase();}
  function label(el){
    try{return safeText([attr(el,'aria-label'),attr(el,'placeholder'),attr(el,'data-testid'),attr(el,'name'),attr(el,'id'),safeText(el&&el.title||'',100),safeText(el&&el.value||'',160),safeText(el&&el.textContent||'',260)].filter(Boolean).join(' '),420).toLowerCase();}catch(_){return '';}
  }
  function isInteractive(el){
    const t=tag(el),r=role(el);if(t==='BUTTON'||t==='A'||t==='INPUT'||t==='TEXTAREA'||t==='SELECT'||t==='OPTION')return true;
    return r==='button'||r==='tab'||r==='option'||r==='menuitem'||r==='combobox'||r==='link'||r==='listbox'||!!attr(el,'aria-haspopup');
  }
  function collectDeep(){
    state.discoveryScans++;const roots=[document],seen=new Set(),all=[],interactive=[];let shadow=0,frames=0;
    while(roots.length&&all.length<6000){
      const root=roots.shift();if(!root||seen.has(root))continue;seen.add(root);let nodes=[];
      try{nodes=Array.from(root.querySelectorAll('*'));}catch(_){}
      for(let i=0;i<nodes.length&&all.length<6000;i++){
        const el=nodes[i];all.push(el);if(isInteractive(el))interactive.push(el);
        try{if(el.shadowRoot){roots.push(el.shadowRoot);shadow++;}}catch(_){}
        try{const t=tag(el);if((t==='IFRAME'||t==='FRAME')&&el.contentDocument){roots.push(el.contentDocument);frames++;}}catch(_){}
      }
    }
    state.deepElements=all.length;state.interactiveControls=interactive.length;state.shadowRoots=shadow;state.frameDocuments=frames;
    return {all:all,interactive:interactive};
  }
  function detectRoute(){
    try{const p=String(location.pathname||'').toLowerCase();if(p.indexOf('live')>=0)return 'live';if(p.indexOf('stream')>=0)return 'stream';if(p.indexOf('realtime')>=0)return 'realtime';}catch(_){}
    return 'other';
  }
  function routeModel(){try{return String(new URL(location.href).searchParams.get('model')||'').replace(/^models\//,'').toLowerCase();}catch(_){return '';}}
  function routeHasTargetModel(){return routeModel()===String(state.targetModel||'').toLowerCase().replace(/^models\//,'');}
  function clickElement(el,reason){
    try{
      if(!el)return false;const now=Date.now(),previous=Number(clickTimes.get(el)||0);if(previous&&now-previous<1600)return false;clickTimes.set(el,now);
      if(typeof el.click==='function')el.click();else{const w=el.ownerDocument&&el.ownerDocument.defaultView?el.ownerDocument.defaultView:window;el.dispatchEvent(new w.MouseEvent('click',{bubbles:true,cancelable:true,view:w}));}
      state.lastAction=reason;state.lastActionAt=now;diag('AUTO_ACTION',{reason:reason,tag:tag(el)||'none',role:role(el)||'none'});return true;
    }catch(e){diag('AUTO_ACTION_ERROR',{reason:reason,name:String(e&&e.name||'Error')});return false;}
  }
  function setupSeen(){try{const e=window.__AIS_LIVE_OUTPUT_ENGINE__;return !!(e&&typeof e.describe==='function'&&Number(e.describe().setupCompleteEvents||0)>0);}catch(_){return false;}}
  function startScore(el){
    const l=label(el),r=role(el),t=tag(el);if(!l||attr(el,'disabled')||attr(el,'aria-disabled')==='true'||l.indexOf('stop')>=0)return 0;
    if(!(t==='BUTTON'||t==='A'||r==='button'||r==='menuitem'||r==='tab'||r==='link'))return 0;
    let s=0;if(/\b(start|begin|connect|talk|speak|join)\b/.test(l))s+=9;if(l.indexOf('go live')>=0||l.indexOf('start session')>=0||l.indexOf('start live')>=0)s+=10;
    if(l.indexOf('microphone')>=0||l.indexOf(' mic')>=0)s+=5;if(l.indexOf('live')>=0||l.indexOf('stream')>=0)s+=2;return s;
  }
  function startProgressEvidence(){
    try{const o=window.__AIS_LIVE_OUTPUT_ENGINE__;const d=o&&typeof o.describe==='function'?o.describe():null;if(d&&Number(d.setupCompleteEvents||0)>0)return {progress:true,kind:'server-setup'};}catch(_){}
    try{const s=window.__AIS_R19_SCREEN_VIDEO__;const d=s&&typeof s.describe==='function'?s.describe():null;if(state.screenDescription&&d&&d.postStartProgress)return {progress:true,kind:'screen-'+String(d.postStartProgressKind||'media')};}catch(_){}
    try{const l=window.__AIS_R183_LANGUAGE__;const d=l&&typeof l.describe==='function'?l.describe():null;if(d&&(d.targetLanguageVerified||Number(d.rewriteRequests||0)>0||Number(d.translateSetupRequests||0)>0))return {progress:true,kind:'language-setup'};}catch(_){}
    try{const r=window.__AIS_LIVE_DIRECT_ENGINE__;const d=r&&typeof r.describe==='function'?r.describe():null;if(d&&(d.templateObserved||Number(d.carrierRequests||0)>0))return {progress:true,kind:'carrier-template'};}catch(_){}
    return {progress:false,kind:'none'};
  }
  function isVisibleEl(el){
    try{
      if(!el||!el.isConnected)return false;
      const st=window.getComputedStyle(el);
      if(st&&(st.display==='none'||st.visibility==='hidden'||st.opacity==='0'))return false;
      const r=el.getBoundingClientRect();
      return r.width>0&&r.height>0;
    }catch(_){return false;}
  }
  function ancestorMeta(el){
    const parts=[];
    let cur=el&&el.parentElement;
    for(let i=0;i<6&&cur&&cur!==document.body;i++,cur=cur.parentElement){
      parts.push([tag(cur),attr(cur,'id'),attr(cur,'class'),attr(cur,'aria-label'),attr(cur,'data-testid'),role(cur)].filter(Boolean).join(' '));
    }
    return safeText(parts.join(' '),420).toLowerCase();
  }
  function findSystemInstructionTextarea(snapshot){
    let best=null;
    for(let i=0;i<snapshot.interactive.length;i++){
      const el=snapshot.interactive[i];
      if(tag(el)!=='TEXTAREA'||el.disabled||el.readOnly)continue;
      const l=label(el),am=ancestorMeta(el);
      const isSysLabel=/system.?instruction|system.?prompt|optional tone|style instructions|custom.?instruction/.test(l);
      const isSysAnc=/system.?instruction|ms-system-instructions|system_instruction/.test(am);
      if(!isSysLabel&&!isSysAnc&&/type something|start typing|ask anything|send a message|chat input/.test(l))continue;
      let sc=0,via='';
      if(isSysLabel){sc+=100;via='label';}
      if(isSysAnc){sc+=90;via=via?via+'+anc':'anc';}
      if(state.instructionUiOpened&&/dialog|drawer|sheet|panel|sidenav|settings|modal|cdk-overlay/.test(am)){sc+=50;via=via||'overlay';}
      if(sc<50)continue;
      if(isVisibleEl(el))sc+=15;
      if(!best||sc>best.score)best={el:el,score:sc,via:via};
    }
    return best;
  }
  function findSystemInstructionOpener(snapshot){
    let best=null;
    for(let i=0;i<snapshot.interactive.length;i++){
      const el=snapshot.interactive[i];
      const t=tag(el),r=role(el);
      if(!(t==='BUTTON'||t==='A'||r==='button'||r==='tab'||r==='menuitem'))continue;
      if(el.disabled||attr(el,'disabled')||attr(el,'aria-disabled')==='true')continue;
      if(!isVisibleEl(el))continue;
      const l=label(el);
      if(!l||/delete|remove|clear|trash|account|profile|api.?key|history|sign.?out|logout|feedback|help|docs|documentation|passport|gallery|apps|camera|webcam|microphone|\bmic\b|share screen|\bstart\b|\bstop\b|record/.test(l))continue;
      let sc=0,kind='';
      if(/system.?instruction|system.?prompt/.test(l)){sc=120;kind='system-instructions';}
      else if(/run.?settings|toggle.?run.?settings/.test(l)){sc=80;kind='run-settings';}
      else if(/\btune\b|model.?settings|live.?settings/.test(l)||(/settings/.test(l)&&!/privacy|cookie|notification|billing/.test(l))){sc=55;kind='settings';}
      if(sc>0&&(!best||sc>best.score))best={el:el,score:sc,kind:kind,label:l.slice(0,90)};
    }
    return best;
  }
  function findOverlayCloseButton(snapshot){
    let best=null;
    for(let i=0;i<snapshot.interactive.length;i++){
      const el=snapshot.interactive[i];
      const t=tag(el),r=role(el);
      if(!(t==='BUTTON'||r==='button'))continue;
      if(el.disabled||attr(el,'aria-disabled')==='true'||!isVisibleEl(el))continue;
      const l=label(el),am=ancestorMeta(el);
      if(/\bcancel\b/.test(l))continue;
      const inCdk=/cdk-overlay|dialog|modal/.test(am);
      const inPanel=/drawer|sheet|panel|sidenav|settings|system.?instruction|voice/.test(am);
      const hasMatClose=el.hasAttribute&&el.hasAttribute('mat-dialog-close');
      const isConfirm=/\b(apply|save|done|confirm|select|ok)\b/.test(l)&&!/voice_selection/.test(l);
      let sc=0;
      if(attr(el,'aria-label').toLowerCase()==='close panel')sc=180;
      else if((inCdk||inPanel)&&isConfirm)sc=170;
      else if(hasMatClose)sc=130;
      else if(inCdk&&/\b(close|dismiss|back|arrow_back)\b/.test(l))sc=120;
      else if(inPanel&&/\b(close|dismiss|back|arrow_back)\b/.test(l))sc=100;
      else if(attr(el,'aria-expanded')==='true'&&/system.?instruction|run.?settings|\btune\b|settings/.test(l))sc=80;
      if(sc>0&&(!best||sc>best.score))best={el:el,score:sc,label:l.slice(0,60)};
    }
    return best?best.el:null;
  }
  function closeInstructionOverlay(snapshot){
    state.closeOverlayAttempts++;
    const closeBtn=findOverlayCloseButton(snapshot);
    if(closeBtn){
      clickElement(closeBtn,'close-system-instructions');
      if(state.closeOverlayAttempts>=3)state.instructionCloseAttempted=true;
      return true;
    }
    try{document.dispatchEvent(new KeyboardEvent('keydown',{key:'Escape',code:'Escape',keyCode:27,bubbles:true}));}catch(_){}
    state.instructionCloseAttempted=true;
    return false;
  }
  function needsVoiceSelection(){return !!(state.screenDescription&&state.voiceName&&!state.voiceApplied&&!state.voiceSkipped);}
  function tryApplySystemInstructions(snapshot,hasStartControl){
    if(!state.screenDescription||!state.systemPrompt||state.instructionSkipped||state.startAttempts>0)return false;
    if(state.instructionApplied){
      if(needsVoiceSelection())return false;
      if(state.instructionUiOpened&&!state.instructionCloseAttempted){
        closeInstructionOverlay(snapshot);
        state.lastBlocker='closing-system-instructions';
        return true;
      }
      if(state.instructionAppliedAt&&Date.now()-state.instructionAppliedAt<900){
        state.lastBlocker='settling-system-instructions';
        return true;
      }
      return false;
    }
    if(!hasStartControl&&!state.instructionUiOpened)return false;
    const taHit=findSystemInstructionTextarea(snapshot);
    if(taHit&&taHit.el){
      try{
        const ta=taHit.el;
        const desc=Object.getOwnPropertyDescriptor(window.HTMLTextAreaElement.prototype,'value');
        try{ta.focus();}catch(_){}
        if(desc&&typeof desc.set==='function')desc.set.call(ta,state.systemPrompt);
        else ta.value=state.systemPrompt;
        ta.dispatchEvent(new Event('input',{bubbles:true,cancelable:true}));
        ta.dispatchEvent(new Event('change',{bubbles:true,cancelable:true}));
        try{ta.blur();}catch(_){}
        const actual=String(ta.value||'');
        if(actual.trim().length>=Math.min(20,state.systemPrompt.length)){
          state.instructionApplied=true;
          state.instructionAppliedAt=Date.now();
          diag('SYSTEM_INSTRUCTION_APPLIED',{chars:state.systemPrompt.length,valueChars:actual.length,via:taHit.via,openedUi:state.instructionUiOpened,attempts:state.instructionAttempts});
          if(state.instructionUiOpened&&!state.instructionCloseAttempted&&!needsVoiceSelection()){closeInstructionOverlay(snapshot);}
          state.lastBlocker='settling-system-instructions';
          return true;
        }
      }catch(e){
        diag('SYSTEM_INSTRUCTION_SKIPPED',{attempts:state.instructionAttempts,reason:'fill-error',name:String(e&&e.name||'Error'),message:String(e&&e.message||'').slice(0,160)});
        state.instructionSkipped=true;
        return false;
      }
    }
    state.instructionAttempts++;
    const opener=findSystemInstructionOpener(snapshot);
    if(opener&&opener.el&&state.instructionAttempts<=4){
      if(clickElement(opener.el,'open-'+opener.kind)){
        state.instructionUiOpened=true;
        diag('SYSTEM_INSTRUCTION_OPEN',{attempt:state.instructionAttempts,kind:opener.kind,label:opener.label});
      }
      state.lastBlocker='opening-system-instructions';
      return true;
    }
    if(state.instructionAttempts>=6){
      state.instructionSkipped=true;
      const samples=[];
      for(let i=0;i<snapshot.interactive.length&&samples.length<14;i++){
        const el=snapshot.interactive[i];
        if(!isVisibleEl(el))continue;
        const t=tag(el),l=label(el);
        if((t==='BUTTON'||t==='TEXTAREA'||role(el)==='button')&&l)samples.push(t+':'+l.slice(0,48));
      }
      diag('SYSTEM_INSTRUCTION_SKIPPED',{attempts:state.instructionAttempts,uiOpened:state.instructionUiOpened,reason:'textarea-not-found',sampleControls:samples});
      if(state.instructionUiOpened&&!state.instructionCloseAttempted&&!needsVoiceSelection()){closeInstructionOverlay(snapshot);return true;}
      return false;
    }
    state.lastBlocker='waiting-system-instructions';
    return true;
  }
  function voiceWordRegex(v){
    const clean=String(v||'').trim().toLowerCase().replace(/[^a-z0-9_ -]/g,'').replace(/[.*+?^()|[\]\\]/g,'\\$&');
    return new RegExp('(?:^|[^a-z0-9_-])'+clean+'(?:$|[^a-z0-9_-])');
  }
  function findVoiceLibraryTrigger(){
    try{
      const el=document.querySelector('button[data-test-id="voice-library-trigger"], button.voice-library-card');
      if(el&&isVisibleEl(el)&&!el.disabled&&attr(el,'aria-disabled')!=='true'){
        const nameEl=el.querySelector('.voice-name');
        const curName=safeText(nameEl?nameEl.textContent:el.textContent,80).replace(/voice_selection/i,'').trim();
        return {el:el,currentName:curName};
      }
    }catch(_){}
    return null;
  }
  function isVoiceLibraryOpen(){
    try{
      const el=document.querySelector('ms-voice-library, .voice-library-panel-content');
      return !!(el&&isVisibleEl(el));
    }catch(_){return false;}
  }
  function getVoiceLibraryCurrentName(){
    try{
      const el=document.querySelector('ms-voice-library .current-voice-name, .voice-library-panel-content .current-voice-name');
      if(el&&isVisibleEl(el))return safeText(el.textContent,80).trim();
    }catch(_){}
    return '';
  }
  function findVoiceLibraryCardButton(voice){
    const target=String(voice||'').trim().toLowerCase();
    if(!target)return null;
    try{
      const cards=document.querySelectorAll('.voice-card[data-voice-name], ms-voice-library .voice-card');
      for(let i=0;i<cards.length;i++){
        const card=cards[i];
        if(!isVisibleEl(card))continue;
        const nameAttr=safeText(attr(card,'data-voice-name'),80).toLowerCase();
        const nameEl=card.querySelector('.voice-name');
        const nameTxt=safeText(nameEl?nameEl.textContent:'',80).toLowerCase();
        if(nameAttr===target||nameTxt===target){
          const btn=card.querySelector('button.voice-card-content');
          if(btn&&isVisibleEl(btn)&&!btn.disabled)return {el:btn,label:nameAttr||nameTxt};
        }
      }
    }catch(_){}
    return null;
  }
  function findVoiceSearchInput(snapshot){
    try{
      const direct=document.querySelector('ms-input-field.voice-search-input input, input[aria-label="Search voices"]');
      if(direct&&isVisibleEl(direct)&&!direct.disabled&&!direct.readOnly)return direct;
    }catch(_){}
    const pool=snapshot.all||snapshot.interactive;
    for(let i=0;i<pool.length;i++){
      const el=pool[i];
      if(tag(el)!=='INPUT'||el.disabled||el.readOnly||!isVisibleEl(el))continue;
      const tp=attr(el,'type').toLowerCase();
      if(tp&&tp!=='text'&&tp!=='search')continue;
      const l=label(el),am=ancestorMeta(el);
      if(/cdk-overlay|listbox|mat-mdc-select-panel|mat-select-panel|dropdown|menu|voice|dialog/.test(am)||/search|filter|voice/.test(l)){
        return el;
      }
    }
    return null;
  }
  function isInsideSelectTrigger(el){
    try{
      if(el.closest&&el.closest('mat-select,select,[role="combobox"],.mat-mdc-select-trigger,.select-tooltip-wrapper'))return true;
    }catch(_){}
    const cls=attr(el,'class').toLowerCase();
    return /select-tooltip-wrapper|mat-mdc-select-value|mat-mdc-select-min-line|mat-mdc-select-trigger/.test(cls);
  }
  function findVoiceOption(snapshot,voice){
    const rx=voiceWordRegex(voice);
    const lowerVoice=String(voice||'').trim().toLowerCase();
    let best=null;
    const pool=snapshot.all||snapshot.interactive;
    for(let i=0;i<pool.length;i++){
      const el=pool[i];
      if(!isVisibleEl(el))continue;
      const t=tag(el),r=role(el);
      if(t==='INPUT'||t==='TEXTAREA'||t==='SELECT'||t==='MAT-SELECT'||r==='combobox')continue;
      if(isInsideSelectTrigger(el))continue;
      if(el.disabled||attr(el,'aria-disabled')==='true')continue;
      const isStd=t==='MAT-OPTION'||t==='OPTION'||t==='MAT-LIST-OPTION'||t==='MAT-LIST-ITEM'||r==='option'||r==='menuitem'||r==='radio';
      if(!isStd)continue;
      const rawTxt=safeText(el.textContent||attr(el,'aria-label')||'',140).toLowerCase();
      if(!rawTxt||rawTxt.length>110||!rx.test(rawTxt))continue;
      let sc=130;
      if(t==='MAT-OPTION'||r==='option'||t==='MAT-LIST-OPTION')sc+=50;
      if(rawTxt===lowerVoice)sc+=45;
      if(!best||sc>best.score)best={el:el,score:sc,label:rawTxt.slice(0,80)};
    }
    return best;
  }
  function findVoiceControl(snapshot){
    const knownVoice=/\b(fola|puck|charon|kore|fenrir|aoede|leda|orus|zephyr|achernar|achird|algenib|algieba|alnilam|autonoe|callirrhoe|despina|enceladus|erinome|gacrux|iapetus|laomedeia|pulcherrima|rasalgethi|sadachbia|sadaltager|schedar|sulafat|umbriel|vindemiatrix|zubenelgenubi)\b/;
    let best=null;
    const pool=snapshot.all||snapshot.interactive;
    for(let i=0;i<pool.length;i++){
      const el=pool[i];
      if(!isVisibleEl(el))continue;
      const t=tag(el),r=role(el),hp=attr(el,'aria-haspopup').toLowerCase();
      if(!(t==='SELECT'||t==='MAT-SELECT'||r==='combobox'||r==='listbox'||hp==='listbox'||hp==='menu'||t==='BUTTON'))continue;
      if(el.disabled||attr(el,'disabled')||attr(el,'aria-disabled')==='true')continue;
      const l=label(el),am=ancestorMeta(el);
      if(/gemini-|\bmodel\b|temperature|media.?resolution|thinking|safety|language|camera|microphone|\bmic\b|share.?screen|\bstart\b|\bstop\b|play.?current.?voice|play.?voice|voice.?sample|play_arrow|preview|listen/.test(l))continue;
      const isVoiceSelectionBtn=/voice_selection/.test(l);
      if(state.voiceDropdownOpened&&isVoiceSelectionBtn)continue;
      const hasVoiceLabel=/\bvoice\b|voice_selection/.test(l);
      const hasVoiceAnc=/\bvoice\b|ms-voice|voice-select|voice-picker/.test(am);
      const hasKnownVoice=knownVoice.test(l);
      if(!hasVoiceLabel&&!hasVoiceAnc&&!hasKnownVoice)continue;
      if(t==='BUTTON'&&!hasVoiceLabel&&!hasVoiceAnc&&!hp)continue;
      let sc=0;
      if(isVoiceSelectionBtn)sc+=140;
      if(hasVoiceLabel)sc+=100;
      if(hasVoiceAnc)sc+=90;
      if(hasKnownVoice)sc+=80;
      if(t==='MAT-SELECT'||t==='SELECT'||r==='combobox')sc+=65;
      if(hp==='listbox')sc+=30;
      if(!best||sc>best.score)best={el:el,score:sc,label:l.slice(0,100),tag:t,role:r};
    }
    return best;
  }
  function findSettingsPanelOpener(snapshot){
    let best=null;
    for(let i=0;i<snapshot.interactive.length;i++){
      const el=snapshot.interactive[i];
      const t=tag(el),r=role(el);
      if(!(t==='BUTTON'||t==='A'||r==='button'||r==='tab'||r==='menuitem'))continue;
      if(el.disabled||attr(el,'disabled')||attr(el,'aria-disabled')==='true'||!isVisibleEl(el))continue;
      const l=label(el);
      if(!l||/delete|remove|clear|trash|account|profile|api.?key|history|sign.?out|logout|feedback|help|docs|camera|webcam|microphone|\bmic\b|share screen|\bstart\b|\bstop\b|record/.test(l))continue;
      let sc=0;
      if(/run.?settings|toggle.?run.?settings/.test(l))sc=120;
      else if(/\btune\b|model.?settings|live.?settings/.test(l))sc=90;
      else if(/settings/.test(l)&&!/privacy|cookie|notification|billing/.test(l))sc=60;
      if(sc>0&&(!best||sc>best.score))best={el:el,score:sc,label:l.slice(0,90)};
    }
    return best;
  }
  function tryApplyVoiceSelection(snapshot,hasStartControl){
    if(!state.screenDescription||!state.voiceName||state.startAttempts>0)return false;
    if(state.voiceSkipped){
      if((state.instructionUiOpened||state.voiceUiOpened||isVoiceLibraryOpen())&&!state.instructionCloseAttempted){
        closeInstructionOverlay(snapshot);
        state.lastBlocker='closing-voice-settings';
        return true;
      }
      return false;
    }
    if(state.voiceApplied){
      if((state.instructionUiOpened||state.voiceUiOpened||isVoiceLibraryOpen())&&!state.instructionCloseAttempted){
        closeInstructionOverlay(snapshot);
        state.lastBlocker='closing-voice-settings';
        return true;
      }
      if(state.voiceAppliedAt&&Date.now()-state.voiceAppliedAt<700){
        state.lastBlocker='settling-voice-selection';
        return true;
      }
      return false;
    }
    if(!hasStartControl&&!state.instructionUiOpened&&!state.voiceUiOpened&&!isVoiceLibraryOpen())return false;

    const targetLower=String(state.voiceName||'').trim().toLowerCase();
    const libOpen=isVoiceLibraryOpen();
    if(libOpen){
      const curName=getVoiceLibraryCurrentName().toLowerCase();
      if(curName&&curName===targetLower){
        state.voiceApplied=true;
        state.voiceAppliedAt=Date.now();
        diag('VOICE_UI_APPLIED',{voice:state.voiceName,via:'voice-library-current',label:curName,attempts:state.voiceAttempts});
        closeInstructionOverlay(snapshot);
        state.lastBlocker='settling-voice-selection';
        return true;
      }
      const cardBtn=findVoiceLibraryCardButton(state.voiceName);
      if(cardBtn&&cardBtn.el){
        if(clickElement(cardBtn.el,'select-voice-card')){
          state.voiceApplied=true;
          state.voiceAppliedAt=Date.now();
          diag('VOICE_UI_APPLIED',{voice:state.voiceName,via:'voice-card-content',label:cardBtn.label,tag:tag(cardBtn.el),cls:attr(cardBtn.el,'class').slice(0,80),attempts:state.voiceAttempts});
          state.lastBlocker='settling-voice-selection';
          return true;
        }
      }
      if(!state.voiceSearchFilled){
        const searchEl=findVoiceSearchInput(snapshot);
        if(searchEl){
          try{
            const desc=Object.getOwnPropertyDescriptor(window.HTMLInputElement.prototype,'value');
            try{searchEl.focus();}catch(_){}
            if(desc&&typeof desc.set==='function')desc.set.call(searchEl,state.voiceName);
            else searchEl.value=state.voiceName;
            searchEl.dispatchEvent(new Event('input',{bubbles:true,cancelable:true}));
            searchEl.dispatchEvent(new Event('change',{bubbles:true,cancelable:true}));
            state.voiceSearchFilled=true;
            diag('VOICE_UI_SEARCH',{voice:state.voiceName});
            state.lastBlocker='searching-voice-option';
            return true;
          }catch(_){}
        }
      }
      state.voiceAttempts++;
      if(state.voiceAttempts>=8){
        state.voiceSkipped=true;
        diag('VOICE_UI_SKIPPED',{attempts:state.voiceAttempts,uiOpened:true,dropdownOpened:true,reason:'voice-card-not-found',requested:state.voiceName});
        closeInstructionOverlay(snapshot);
        return true;
      }
      state.lastBlocker='waiting-voice-card';
      return true;
    }

    const trigger=findVoiceLibraryTrigger();
    if(trigger&&trigger.el){
      if(trigger.currentName&&trigger.currentName.toLowerCase()===targetLower){
        state.voiceApplied=true;
        state.voiceAppliedAt=Date.now();
        diag('VOICE_UI_APPLIED',{voice:state.voiceName,via:'voice-library-already-selected',label:trigger.currentName,attempts:state.voiceAttempts});
        if((state.instructionUiOpened||state.voiceUiOpened)&&!state.instructionCloseAttempted){closeInstructionOverlay(snapshot);}
        state.lastBlocker='settling-voice-selection';
        return true;
      }
      state.voiceAttempts++;
      if(state.voiceAttempts<=6){
        if(clickElement(trigger.el,'open-voice-library')){
          state.voiceDropdownOpened=true;
          state.voiceUiOpened=true;
          diag('VOICE_UI_OPEN',{attempt:state.voiceAttempts,via:'voice-library-trigger',label:trigger.currentName});
        }
        state.lastBlocker='opening-voice-library';
        return true;
      }
    }

    const opt=findVoiceOption(snapshot,state.voiceName);
    if(opt&&opt.el){
      if(clickElement(opt.el,'select-voice-option')){
        state.voiceApplied=true;
        state.voiceAppliedAt=Date.now();
        diag('VOICE_UI_APPLIED',{voice:state.voiceName,via:'option-click',label:opt.label,tag:tag(opt.el),role:role(opt.el),attempts:state.voiceAttempts});
        state.lastBlocker='settling-voice-selection';
        return true;
      }
    }
    const ctrl=findVoiceControl(snapshot);
    if(ctrl&&ctrl.el){
      if(!state.voiceDropdownOpened&&voiceWordRegex(state.voiceName).test(ctrl.label)){
        state.voiceApplied=true;
        state.voiceAppliedAt=Date.now();
        diag('VOICE_UI_APPLIED',{voice:state.voiceName,via:'already-selected',label:ctrl.label,attempts:state.voiceAttempts});
        if((state.instructionUiOpened||state.voiceUiOpened)&&!state.instructionCloseAttempted){closeInstructionOverlay(snapshot);}
        state.lastBlocker='settling-voice-selection';
        return true;
      }
      if(ctrl.tag==='SELECT'){
        const rx=voiceWordRegex(state.voiceName);
        const opts=ctrl.el.options||[];
        for(let i=0;i<opts.length;i++){
          const ot=safeText(opts[i].textContent||opts[i].value||'',80).toLowerCase();
          if(rx.test(ot)){
            ctrl.el.value=opts[i].value;
            ctrl.el.dispatchEvent(new Event('input',{bubbles:true,cancelable:true}));
            ctrl.el.dispatchEvent(new Event('change',{bubbles:true,cancelable:true}));
            state.voiceApplied=true;
            state.voiceAppliedAt=Date.now();
            diag('VOICE_UI_APPLIED',{voice:state.voiceName,via:'native-select',label:ot,attempts:state.voiceAttempts});
            state.lastBlocker='settling-voice-selection';
            return true;
          }
        }
      }
      state.voiceAttempts++;
      if(state.voiceAttempts<=6){
        if(clickElement(ctrl.el,'open-voice-dropdown')){
          state.voiceDropdownOpened=true;
          diag('VOICE_UI_OPEN',{attempt:state.voiceAttempts,via:'voice-control',tag:ctrl.tag,role:ctrl.role,label:ctrl.label});
        }
        state.lastBlocker='opening-voice-dropdown';
        return true;
      }
    }
    state.voiceAttempts++;
    if(!state.instructionUiOpened&&!state.voiceUiOpened&&state.voiceAttempts<=4){
      const opener=findSettingsPanelOpener(snapshot);
      if(opener&&opener.el){
        if(clickElement(opener.el,'open-voice-settings')){
          state.voiceUiOpened=true;
          diag('VOICE_UI_OPEN',{attempt:state.voiceAttempts,via:'settings-panel',label:opener.label});
        }
        state.lastBlocker='opening-voice-settings';
        return true;
      }
    }
    if(state.voiceAttempts>=8){
      state.voiceSkipped=true;
      diag('VOICE_UI_SKIPPED',{attempts:state.voiceAttempts,uiOpened:state.instructionUiOpened||state.voiceUiOpened,dropdownOpened:state.voiceDropdownOpened,reason:state.voiceDropdownOpened?'option-not-found':'voice-control-not-found',requested:state.voiceName});
      if((state.instructionUiOpened||state.voiceUiOpened)&&!state.instructionCloseAttempted){closeInstructionOverlay(snapshot);return true;}
      return false;
    }
    state.lastBlocker='waiting-voice-selection';
    return true;
  }
  function tryStart(snapshot){
    state.startScans++;if(setupSeen()){state.setupObserved=true;state.stage='setup-complete';state.lastBlocker='none';return;}
    if(!state.streamSelected){state.lastBlocker='waiting-stream';return;}if(!state.modelSeen&&!state.modelGuardInstalled){state.lastBlocker='waiting-model';return;}
    const now=Date.now();
    if(state.lastAction==='start-live'&&state.lastActionAt){
      const age=now-state.lastActionAt,progress=startProgressEvidence(),limit=progress.progress?12000:10000;
      if(age<limit){state.stage='start-clicked';state.lastBlocker=progress.progress?'waiting-start-ack-progress-'+progress.kind:'waiting-start-ack';return;}
      state.startAckTimeouts++;diag('START_ACK_TIMEOUT',{attempt:state.startAttempts,ageMs:age,ackTimeouts:state.startAckTimeouts,progress:progress.progress,progressKind:progress.kind,limitMs:limit});
      state.lastAction='start-ack-timeout';state.lastActionAt=0;state.startStableScans=0;state.lastStartSignature='';
    }
    const scored=[];for(let i=0;i<snapshot.interactive.length;i++){const score=startScore(snapshot.interactive[i]);if(score>=7)scored.push({el:snapshot.interactive[i],score:score});}
    scored.sort(function(a,b){return b.score-a.score;});state.startCandidates=scored.length;
    if(tryApplySystemInstructions(snapshot,scored.length>0)){return;}
    if(tryApplyVoiceSelection(snapshot,scored.length>0)){return;}
    if(!scored.length){state.startStableScans=0;state.lastStartSignature='';state.lastBlocker='start-control-not-found';return;}
    const best=scored[0],sig=[tag(best.el),role(best.el),label(best.el).slice(0,180)].join('|');
    if(sig===state.lastStartSignature)state.startStableScans++;else{state.lastStartSignature=sig;state.startStableScans=1;}
    if(state.startStableScans<2){state.lastBlocker='waiting-start-stable';return;}
    if(state.startAttempts<6){
      state.startAttempts++;
      if(clickElement(best.el,'start-live')){
        state.stage='start-clicked';state.lastBlocker='waiting-start-ack';
        if(state.screenDescription){state.carrierActive=false;state.syntheticCarrier=false;diag('SCREEN_REAL_MEDIA_START',{syntheticCarrier:false,startBeforeCamera:true});}
        else buildSyntheticCarrier();
        diag('START_ATTEMPT',{attempt:state.startAttempts,score:best.score,stableScans:state.startStableScans,screenDescription:state.screenDescription});return;
      }
    }
    state.lastBlocker=state.startAttempts>=6?'start-retries-exhausted':'start-control-not-found';
  }
  function applyVoiceConfig(gc,voice){
    if(!voice||!gc||typeof gc!=='object'||Array.isArray(gc))return 0;
    const sk=Object.prototype.hasOwnProperty.call(gc,'speech_config')?'speech_config':'speechConfig';
    const vk=sk==='speech_config'?'voice_config':'voiceConfig';
    const pk=sk==='speech_config'?'prebuilt_voice_config':'prebuiltVoiceConfig';
    const nk=sk==='speech_config'?'voice_name':'voiceName';
    let sc=gc[sk];if(!sc||typeof sc!=='object'||Array.isArray(sc)){sc={};gc[sk]=sc;}
    let vc=sc[vk];if(!vc||typeof vc!=='object'||Array.isArray(vc)){vc={};sc[vk]=vc;}
    let pvc=vc[pk];if(!pvc||typeof pvc!=='object'||Array.isArray(pvc)){pvc={};vc[pk]=pvc;}
    if(String(pvc[nk]||'')!==voice){pvc[nk]=voice;return 1;}
    return 0;
  }
  function patchTranslationTree(node,depth){
    const d=depth||0;if(d>12||node==null||typeof node!=='object')return {changed:0,seen:0};let changed=0,seen=0;
    if(Array.isArray(node)){for(let i=0;i<node.length;i++){const r=patchTranslationTree(node[i],d+1);changed+=r.changed;seen+=r.seen;}return {changed:changed,seen:seen};}
    const model=typeof node.model==='string'?String(node.model).toLowerCase():'';
    if(model.indexOf(TRANSLATE_MODEL)>=0){
      const gk=Object.prototype.hasOwnProperty.call(node,'generation_config')?'generation_config':'generationConfig';let gc=node[gk];
      if(!gc||typeof gc!=='object'||Array.isArray(gc)){gc={};node[gk]=gc;changed++;}
      const tk=Object.prototype.hasOwnProperty.call(gc,'translation_config')?'translation_config':'translationConfig';let tc=gc[tk];
      if(!tc||typeof tc!=='object'||Array.isArray(tc)){tc={};gc[tk]=tc;changed++;}
      const lk=Object.prototype.hasOwnProperty.call(tc,'target_language_code')?'target_language_code':'targetLanguageCode';
      const ek=Object.prototype.hasOwnProperty.call(tc,'echo_target_language')?'echo_target_language':'echoTargetLanguage';seen++;
      if(String(tc[lk]||'')!==state.targetLanguage){tc[lk]=state.targetLanguage;changed++;}
      if(Boolean(tc[ek])!==Boolean(state.echoTargetLanguage)){tc[ek]=Boolean(state.echoTargetLanguage);changed++;}
      changed+=applyVoiceConfig(gc,state.voiceName);
      if(state.systemPrompt){
        const sik=Object.prototype.hasOwnProperty.call(node,'system_instruction')?'system_instruction':'systemInstruction';
        node[sik]={parts:[{text:String(state.systemPrompt)}]};state.instructionApplied=true;changed++;
      }
    }
    const direct=[['translationConfig','targetLanguageCode','echoTargetLanguage'],['translation_config','target_language_code','echo_target_language']];
    for(let i=0;i<direct.length;i++){
      const cfg=node[direct[i][0]];if(cfg&&typeof cfg==='object'&&!Array.isArray(cfg)){seen++;if(String(cfg[direct[i][1]]||'')!==state.targetLanguage){cfg[direct[i][1]]=state.targetLanguage;changed++;}if(Boolean(cfg[direct[i][2]])!==Boolean(state.echoTargetLanguage)){cfg[direct[i][2]]=Boolean(state.echoTargetLanguage);changed++;}}
    }
    const keys=Object.keys(node);for(let i=0;i<keys.length;i++){const r=patchTranslationTree(node[keys[i]],d+1);changed+=r.changed;seen+=r.seen;}
    return {changed:changed,seen:seen};
  }
  function shapeJspb(node,depth){
    const d=depth||0;if(d>6)return '...';
    if(node===null||node===undefined)return 'null';
    if(typeof node==='string')return node.length<=40?JSON.stringify(node):'str#'+node.length;
    if(typeof node==='number'||typeof node==='boolean')return String(node);
    if(Array.isArray(node)){
      if(node.length<=6)return '['+node.map(function(x){return shapeJspb(x,d+1);}).join(',')+']';
      const items=[];
      for(let i=0;i<node.length&&items.length<24;i++){
        if(node[i]!==null&&node[i]!==undefined)items.push(i+':'+shapeJspb(node[i],d+1));
      }
      return '{#'+node.length+' '+items.join(',')+'}';
    }
    if(typeof node==='object'){
      const ks=Object.keys(node).slice(0,12);
      return '{'+ks.map(function(k){return k+':'+shapeJspb(node[k],d+1);}).join(',')+'}';
    }
    return typeof node;
  }
  function patchTranslationJspbSetup(node,depth){
    const d=depth||0;if(d>6||!Array.isArray(node))return {changed:0,seen:0,voiceChanged:0,promptChanged:0};
    if(typeof node[0]==='string'&&node[0].toLowerCase().indexOf(TRANSLATE_MODEL)>=0){
      let changed=0,voiceChanged=0,promptChanged=0;
      if(state.voiceName){
        if(!Array.isArray(node[1]))node[1]=[];
        const gc=node[1];
        while(gc.length<=15)gc.push(null);
        if(!Array.isArray(gc[15]))gc[15]=[];
        const sc=gc[15];
        if(!Array.isArray(sc[0]))sc[0]=[];
        const vc=sc[0];
        if(!Array.isArray(vc[0]))vc[0]=[];
        const pvc=vc[0];
        if(String(pvc[0]||'')!==state.voiceName){pvc[0]=state.voiceName;changed++;voiceChanged++;}
      }
      if(state.systemPrompt){
        while(node.length<=2)node.push(null);
        node[2]=[[[null,String(state.systemPrompt)]]];
        state.instructionApplied=true;changed++;promptChanged++;
      }
      return {changed:changed,seen:1,voiceChanged:voiceChanged,promptChanged:promptChanged};
    }
    let changed=0,seen=0,voiceChanged=0,promptChanged=0;
    for(let i=0;i<node.length;i++){
      if(Array.isArray(node[i])){
        const r=patchTranslationJspbSetup(node[i],d+1);
        changed+=r.changed;seen+=r.seen;voiceChanged+=r.voiceChanged;promptChanged+=r.promptChanged;
      }
    }
    return {changed:changed,seen:seen,voiceChanged:voiceChanged,promptChanged:promptChanged};
  }
  function patchScreenDescriptionTree(node,depth){
    const d=depth||0;if(d>12||node==null||typeof node!=='object')return {changed:0,seen:0};let changed=0,seen=0;
    if(Array.isArray(node)){for(let i=0;i<node.length;i++){const r=patchScreenDescriptionTree(node[i],d+1);changed+=r.changed;seen+=r.seen;}return {changed:changed,seen:seen};}
    const model=typeof node.model==='string'?String(node.model).toLowerCase().replace(/^models\//,''):'';
    if(model&&model===String(state.targetModel||'').toLowerCase().replace(/^models\//,'')){
      seen++;
      const gk=Object.prototype.hasOwnProperty.call(node,'generation_config')?'generation_config':'generationConfig';let gc=node[gk];
      if(!gc||typeof gc!=='object'||Array.isArray(gc)){gc={};node[gk]=gc;changed++;}
      const rk=Object.prototype.hasOwnProperty.call(gc,'response_modalities')?'response_modalities':'responseModalities';gc[rk]=['AUDIO'];changed++;
      changed+=applyVoiceConfig(gc,state.voiceName);
      for(const k of ['translationConfig','translation_config']){if(Object.prototype.hasOwnProperty.call(gc,k)){delete gc[k];changed++;}}
      const sk=Object.prototype.hasOwnProperty.call(node,'system_instruction')?'system_instruction':'systemInstruction';
      node[sk]={parts:[{text:String(state.systemPrompt||'')}]};state.instructionApplied=true;changed++;
      const ok=Object.prototype.hasOwnProperty.call(node,'output_audio_transcription')?'output_audio_transcription':'outputAudioTranscription';node[ok]={};changed++;
      for(const k of ['inputAudioTranscription','input_audio_transcription']){if(Object.prototype.hasOwnProperty.call(node,k)){delete node[k];changed++;}}
      const ck=Object.prototype.hasOwnProperty.call(node,'context_window_compression')?'context_window_compression':'contextWindowCompression';
      if(!node[ck]||typeof node[ck]!=='object'){node[ck]={slidingWindow:{}};changed++;}
      if(state.proactiveVideo && String(state.targetModel||'').toLowerCase()!=='gemini-live-duplex-1'){
        const pk=Object.prototype.hasOwnProperty.call(node,'proactivity')?'proactivity':'proactivity';
        node[pk]={proactiveAudio:true,proactiveVideo:true};changed++;
      }
    }
    const keys=Object.keys(node);for(let i=0;i<keys.length;i++){const r=patchScreenDescriptionTree(node[keys[i]],d+1);changed+=r.changed;seen+=r.seen;}
    return {changed:changed,seen:seen};
  }
  function rewriteSetupBody(body){
    try{
      let params=null,asString=false;if(typeof body==='string'){params=new URLSearchParams(body);asString=true;}else if(body instanceof URLSearchParams){params=new URLSearchParams(body.toString());}else return body;
      let anyChanged=false,modelRewrites=0,translationChanges=0,translationSeen=0,jspbVoiceChanges=0,jspbPromptChanges=0,beforeShape='',screenChanges=0,screenSeen=0,touched=false;const updates=[];
      params.forEach(function(value,key){
        const keyText=String(key);if(keyText.indexOf('req')!==0||keyText.indexOf('___data__')<0)return;if(String(value).indexOf('audio/pcm')>=0)return;
        let next=String(value),changed=false;
        if(next.toLowerCase().indexOf(state.targetModel.toLowerCase())>=0){state.modelSeen=true;state.modelVerified=true;}
        else{
          const replaced=next.replace(/(models\/)?gemini-[a-z0-9._-]*(?:live|translate|transcribe)[a-z0-9._-]*/ig,function(match,prefix){modelRewrites++;return (prefix?'models/':'')+state.targetModel;});
          if(replaced!==next){next=replaced;changed=true;state.modelSeen=true;state.modelVerified=true;}
        }
        if(state.screenDescription){
          touched=true;
          try{const parsed=JSON.parse(next);const result=patchScreenDescriptionTree(parsed,0);screenChanges+=result.changed;screenSeen+=result.seen;if(result.seen>0){state.modelSeen=true;state.modelVerified=true;}if(result.changed>0){next=JSON.stringify(parsed);changed=true;}}catch(_){}
        }else if(!state.transcribeOnly&&next.toLowerCase().indexOf(TRANSLATE_MODEL)>=0){
          touched=true;state.translationGuardRequests++;
          try{
            const parsed=JSON.parse(next);
            if(!beforeShape)beforeShape=shapeJspb(parsed,0).slice(0,900);
            const result=patchTranslationTree(parsed,0);
            translationChanges+=result.changed;translationSeen+=result.seen;
            if(result.seen>0){
              state.translationConfigSeen=true;state.targetLanguageVerified=true;
              state.lastLanguageStrategy=result.changed>0?'named-config-rewrite':'named-config-already-correct';
            }else if(Array.isArray(parsed)){
              const jr=patchTranslationJspbSetup(parsed,0);
              if(jr.changed>0){
                translationChanges+=jr.changed;jspbVoiceChanges+=jr.voiceChanged;jspbPromptChanges+=jr.promptChanged;
                next=JSON.stringify(parsed);changed=true;
                state.lastLanguageStrategy='jspb-voice-prompt-rewrite';
              }
            }
            if(result.changed>0){next=JSON.stringify(parsed);changed=true;}
          }catch(_){}
        }
        if(changed){updates.push([key,next]);anyChanged=true;}
      });
      for(let i=0;i<updates.length;i++)params.set(updates[i][0],updates[i][1]);
      if(touched)state.modelGuardRequests++;if(modelRewrites>0){state.modelRewriteRequests++;state.modelRewriteCount+=modelRewrites;}if(translationChanges>0){state.targetLanguageRewriteRequests++;state.targetLanguageRewriteCount+=translationChanges;}
      if(state.screenDescription&&touched)diag('SCREEN_SETUP_GUARD',{targetModel:state.targetModel,modelVerified:state.modelVerified,screenSeen:screenSeen,screenChanges:screenChanges,promptChars:String(state.systemPrompt||'').length});
      if(!state.screenDescription&&touched)diag('TRANSLATION_CONFIG_GUARD',{targetLanguageCode:state.targetLanguage,verified:state.targetLanguageVerified,configSeen:state.translationConfigSeen,rewriteCount:state.targetLanguageRewriteCount,strategy:state.lastLanguageStrategy,voiceName:state.voiceName,jspbVoiceChanges:jspbVoiceChanges,jspbPromptChanges:jspbPromptChanges,instructionApplied:state.instructionApplied,promptChars:String(state.systemPrompt||'').length,beforeShape:beforeShape});
      if(touched||modelRewrites>0)diag('MODEL_REQUEST_GUARD',{targetModel:state.targetModel,verified:state.modelVerified,rewriteCount:state.modelRewriteCount,screenDescription:state.screenDescription});
      return anyChanged?(asString?params.toString():params):body;
    }catch(_){return body;}
  }
  function installModelGuard(){
    try{
      const X=window.XMLHttpRequest;if(!X||!X.prototype)return;const p=X.prototype;if(p.send&&p.send.__aisR176SetupGuard){state.modelGuardInstalled=true;return;}
      const currentOpen=p.open,currentSend=p.send;p.open=function(method,url){try{this.__aisR176Url=String(url||'');}catch(_){}return currentOpen.apply(this,arguments);};
      const isBidiUrl=function(u){const s=String(u||'');return s.indexOf('/v1/bidiGenerateContent')>=0||s.indexOf('/v1/createInteractionBidiStream')>=0;};
      const wrapped=function(body){let next=body;try{if(isBidiUrl(this.__aisR176Url))next=rewriteSetupBody(body);}catch(_){}return currentSend.call(this,next);};
      wrapped.__aisR176SetupGuard=true;p.send=wrapped;
      const nf=window.fetch;
      if(typeof nf==='function'&&!nf.__aisR176SetupGuard){
        const wf=function(input,init){
          let nextInit=init;
          try{
            const rawUrl=typeof input==='string'?input:(input&&typeof input.url==='string'?input.url:'');
            if(isBidiUrl(rawUrl)&&init&&init.body!=null){
              const nb=rewriteSetupBody(init.body);
              if(nb!==init.body)nextInit=Object.assign({},init,{body:nb});
            }
          }catch(_){}
          return nf.call(this,input,nextInit);
        };
        wf.__aisR176SetupGuard=true;window.fetch=wf;
      }
      state.modelGuardInstalled=true;diag('HOOK',{target:'bidi-model-language-guard'});
    }catch(e){diag('HOOK_ERROR',{target:'bidi-model-language-guard',name:String(e&&e.name||'Error')});}
  }
  function buildSyntheticCarrier(){
    if(state.screenDescription){state.syntheticCarrier=false;return null;}
    if(synthetic)return synthetic;
    try{
      const C=window.AudioContext||window.webkitAudioContext;if(!C)throw new Error('AudioContext unavailable');carrierContext=new C({sampleRate:16000});carrierOscillator=carrierContext.createOscillator();carrierGain=carrierContext.createGain();
      const dest=carrierContext.createMediaStreamDestination();carrierOscillator.type='sine';carrierOscillator.frequency.value=173;carrierGain.gain.value=0;carrierOscillator.connect(carrierGain);carrierGain.connect(dest);carrierOscillator.start();
      try{const p=carrierContext.resume();if(p&&typeof p.catch==='function')p.catch(function(){});}catch(_){}synthetic=dest.stream;state.syntheticCarrier=true;diag('SYNTHETIC_CARRIER_READY',{tracks:synthetic.getAudioTracks().length,sampleRate:carrierContext.sampleRate||0});return synthetic;
    }catch(e){state.syntheticErrors++;diag('SYNTHETIC_CARRIER_ERROR',{count:state.syntheticErrors,name:String(e&&e.name||'Error')});return null;}
  }
  function setCarrierActive(enabled){
    if(state.screenDescription){state.carrierActive=false;state.syntheticCarrier=false;return describe();}
    state.carrierActive=!!enabled;try{if(!carrierGain)buildSyntheticCarrier();if(carrierGain)carrierGain.gain.setTargetAtTime(enabled?0.018:0,carrierContext.currentTime,0.01);if(carrierContext&&carrierContext.state==='suspended'){const p=carrierContext.resume();if(p&&typeof p.catch==='function')p.catch(function(){});}}catch(_){}return describe();
  }
  function installSyntheticGum(){
    try{const md=navigator.mediaDevices;if(!md||typeof md.getUserMedia!=='function'||md.getUserMedia.__aisR176Synthetic)return;const native=md.getUserMedia.bind(md);const wrapped=function(constraints){try{if(state.screenDescription)return native(constraints);const c=constraints||{};if(!!c.audio&&!c.video){const stream=buildSyntheticCarrier();if(stream)return Promise.resolve(stream);}}catch(_){}return native(constraints);};wrapped.__aisR176Synthetic=true;md.getUserMedia=wrapped;diag('HOOK',{target:'getUserMedia-synthetic',screenDescriptionBypass:true});}catch(e){diag('HOOK_ERROR',{target:'getUserMedia-synthetic',name:String(e&&e.name||'Error')});}
  }
  function installOutputMute(){
    try{const A=window.AudioNode&&window.AudioNode.prototype;if(!A||typeof A.connect!=='function'||A.connect.__aisR176Muted)return;const native=A.connect,muteByContext=new WeakMap();const wrapped=function(destination){try{const name=destination&&destination.constructor&&destination.constructor.name||'';if(name==='AudioDestinationNode'&&this.context&&typeof this.context.createGain==='function'){let g=muteByContext.get(this.context);if(!g){g=this.context.createGain();g.gain.value=0;native.call(g,destination);muteByContext.set(this.context,g);}state.pageOutputMuted=true;return native.call(this,g);}}catch(_){}return native.apply(this,arguments);};wrapped.__aisR176Muted=true;A.connect=wrapped;diag('HOOK',{target:'webaudio-output-mute'});}catch(e){diag('HOOK_ERROR',{target:'webaudio-output-mute',name:String(e&&e.name||'Error')});}
  }
  function detectAuth(){try{const h=String(location.hostname||'').toLowerCase();state.authRequired=h.indexOf('accounts.google.')>=0||h==='accounts.google.com';}catch(_){}}
  function reportDiscovery(){
    const signature=[state.stage,state.lastBlocker,state.streamSelected,state.modelSeen,state.modelVerified,state.targetLanguageVerified,state.setupObserved,state.startCandidates,state.startAttempts,state.modelGuardRequests,state.modelRewriteRequests,state.routeKind].join('|');
    if(signature===lastDiscoverySignature)return;lastDiscoverySignature=signature;
    diag('DISCOVERY',{stage:state.stage,blocker:state.lastBlocker,deepElements:state.deepElements,interactiveControls:state.interactiveControls,shadowRoots:state.shadowRoots,frameDocuments:state.frameDocuments,startCandidates:state.startCandidates,startAttempts:state.startAttempts,modelSeen:state.modelSeen,modelVerified:state.modelVerified,targetLanguageVerified:state.targetLanguageVerified,translationGuardRequests:state.translationGuardRequests,modelGuardInstalled:state.modelGuardInstalled,modelGuardRequests:state.modelGuardRequests,modelRewriteRequests:state.modelRewriteRequests,routeKind:state.routeKind});
  }
  function tick(){
    state.lastTickAt=Date.now();detectAuth();if(state.authRequired){state.stage='auth';state.lastBlocker='auth-required';return;}if(window.top!==window)return;
    state.routeKind=detectRoute();state.streamScans++;state.streamSelected=state.routeKind==='live'||state.routeKind==='stream'||state.routeKind==='realtime';
    state.modelScans++;if(routeHasTargetModel()){state.modelSeen=true;state.modelRouteRequested=true;}if(!state.configured){state.stage='boot';state.lastBlocker='not-configured';return;}
    if(!state.streamSelected){state.stage='route';state.lastBlocker='waiting-live-route';reportDiscovery();return;}
    const snapshot=collectDeep();tryStart(snapshot);reportDiscovery();
  }
  function configure(targetLanguage,transcribeOnly,echoTargetLanguage,requestedModel,screenDescription,systemPrompt,voiceName,proactiveVideo){
    state.targetLanguage=safeText(targetLanguage||'vi',60)||'vi';state.transcribeOnly=!!transcribeOnly;state.screenDescription=!!screenDescription;state.echoTargetLanguage=echoTargetLanguage===true;state.systemPrompt=String(systemPrompt||'').trim().slice(0,20000);state.voiceName=safeText(voiceName||'',120);state.proactiveVideo=proactiveVideo===true;
    if(state.screenDescription){state.carrierActive=false;state.syntheticCarrier=false;}
    const requested=safeText(requestedModel||'',160).replace(/^models\//,'');state.targetModel=state.screenDescription?(requested||SCREEN_DESCRIPTION_MODEL):(state.transcribeOnly?TRANSCRIBE_MODEL:TRANSLATE_MODEL);
    state.configured=true;state.stage='discover';state.lastBlocker='waiting-start';state.modelSeen=routeHasTargetModel();state.modelRouteRequested=state.modelSeen;state.modelVerified=false;state.targetLanguageVerified=state.transcribeOnly||state.screenDescription;
    diag('FUNCTION_MODEL',{transcribeOnly:state.transcribeOnly,screenDescription:state.screenDescription,targetModel:state.targetModel,targetLanguageCode:state.targetLanguage,echoTargetLanguage:state.echoTargetLanguage,promptChars:state.systemPrompt.length,syntheticCarrierAllowed:!state.screenDescription,startBeforeCamera:state.screenDescription});tick();return describe();
  }
  function describe(){
    return {ok:true,version:VERSION,targetModel:state.targetModel,configured:state.configured,transcribeOnly:state.transcribeOnly,targetLanguage:state.targetLanguage,echoTargetLanguage:state.echoTargetLanguage,
      instructionApplied:state.instructionApplied,streamSelected:state.streamSelected,modelSeen:state.modelSeen,modelVerified:state.modelVerified,modelRouteRequested:state.modelRouteRequested,modelSearchAttempts:state.modelSearchAttempts,
      languageUiSelected:state.languageUiSelected,languageAttempts:state.languageAttempts,translationGuardRequests:state.translationGuardRequests,translationConfigSeen:state.translationConfigSeen,targetLanguageVerified:state.targetLanguageVerified,
      targetLanguageRewriteRequests:state.targetLanguageRewriteRequests,targetLanguageRewriteCount:state.targetLanguageRewriteCount,lastLanguageStrategy:state.lastLanguageStrategy,setupObserved:state.setupObserved||setupSeen(),
      carrierActive:state.carrierActive,syntheticCarrier:state.syntheticCarrier,syntheticErrors:state.syntheticErrors,pageOutputMuted:state.pageOutputMuted,authRequired:state.authRequired,stage:state.stage,lastBlocker:state.lastBlocker,
      deepElements:state.deepElements,interactiveControls:state.interactiveControls,shadowRoots:state.shadowRoots,frameDocuments:state.frameDocuments,discoveryScans:state.discoveryScans,
      streamScans:state.streamScans,streamCandidates:state.streamCandidates,streamAttempts:state.streamAttempts,modelScans:state.modelScans,modelCandidates:state.modelCandidates,modelAttempts:state.modelAttempts,
      startScans:state.startScans,startCandidates:state.startCandidates,startAttempts:state.startAttempts,startAckTimeouts:state.startAckTimeouts,startStableScans:state.startStableScans,screenVideoWaitScans:state.screenVideoWaitScans,modelGuardInstalled:state.modelGuardInstalled,modelGuardRequests:state.modelGuardRequests,modelRewriteRequests:state.modelRewriteRequests,modelRewriteCount:state.modelRewriteCount,
      routeKind:state.routeKind,lastAction:state.lastAction,lastActionAgeMs:state.lastActionAt?Date.now()-state.lastActionAt:-1,lastTickAgeMs:state.lastTickAt?Date.now()-state.lastTickAt:-1};
  }
  function resetAutomation(){state.startAttempts=0;state.startCandidates=0;state.startAckTimeouts=0;state.startStableScans=0;state.screenVideoWaitScans=0;state.lastStartSignature='';state.setupObserved=false;state.lastAction='';state.lastActionAt=0;state.instructionApplied=false;state.instructionAttempts=0;state.instructionUiOpened=false;state.instructionAppliedAt=0;state.instructionCloseAttempted=false;state.closeOverlayAttempts=0;state.instructionSkipped=false;state.voiceApplied=false;state.voiceAttempts=0;state.voiceUiOpened=false;state.voiceDropdownOpened=false;state.voiceSearchFilled=false;state.voiceAppliedAt=0;state.voiceSkipped=false;state.stage='discover';state.lastBlocker='waiting-start';tick();return describe();}

  installModelGuard();installSyntheticGum();installOutputMute();
  window.__AIS_R17_PRODUCTION__={version:VERSION,configure:configure,setCarrierActive:setCarrierActive,describe:describe,resetAutomation:resetAutomation};
  setInterval(tick,700);setTimeout(tick,0);setTimeout(tick,900);setTimeout(tick,2200);
  diag('ENGINE_INSTALLED',{version:VERSION,top:window.top===window,modelGuardInstalled:state.modelGuardInstalled,screenCameraGate:false,startBeforeCamera:true});
})();
    """.trimIndent()
}
