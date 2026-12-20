(function(){
  'use strict';
  if(window.__AIS_VOICE_CATALOG__&&window.__AIS_VOICE_CATALOG__.installed)return;

  const KNOWN=new Set([
    'fola','puck','charon','kore','fenrir','aoede','leda','orus','zephyr',
    'achernar','achird','algenib','algieba','alnilam','autonoe','callirrhoe',
    'despina','enceladus','erinome','gacrux','iapetus','laomedeia','pulcherrima',
    'rasalgethi','sadachbia','sadaltager','schedar','sulafat','umbriel',
    'vindemiatrix','zubenelgenubi'
  ]);
  const REGIONAL_RX=/^[a-z]{2,3}-[a-z]{2,4}-[a-z0-9][a-z0-9_-]{1,56}$/i;
  const LANG_RX=/^[a-z]{2,3}-[a-z]{2,4}$/i;
  const GENDER_RX=/^(male|female|neutral|masculine|feminine|man|woman)$/i;
  const SINGLE_VOICE_RX=/^[A-Z][a-zA-Z0-9_-]{1,40}$/;

  const netVoicesMap=new Map();
  const domVoicesMap=new Map();
  let netHits=0,domHits=0,openedSettings=false,openedVoice=false,voiceLibrarySeen=false;

  function cleanText(v,n){return String(v||'').replace(/\s+/g,' ').trim().slice(0,n||140);}
  function inferLang(id,lang){
    const l=cleanText(lang,24);
    if(LANG_RX.test(l))return l;
    const m=String(id||'').match(/^([a-z]{2,3}-[a-z]{2,4})-/i);
    return m?m[1]:'';
  }
  function addVoice(id,displayName,languageCode,gender,accent,description,fromNet){
    const cleanId=cleanText(id,80).replace(/^voices\//i,'');
    if(!cleanId||cleanId.length<2||cleanId.length>72)return;
    if(/^(true|false|null|none|default|auto|voice|voices|audio|speech|model|models|english|vietnamese)$/i.test(cleanId))return;
    if(/\s{2,}/.test(cleanId)||/[{}[\]<>\/\\]/.test(cleanId))return;
    const key=cleanId.toLowerCase();
    const targetMap=fromNet?netVoicesMap:domVoicesMap;
    const existing=targetMap.get(key);
    const disp=cleanText(displayName,80)||cleanId;
    const lang=inferLang(cleanId,languageCode);
    const gen=cleanText(gender,32);
    const acc=cleanText(accent,48);
    const desc=cleanText(description,120);
    if(!existing){
      targetMap.set(key,{id:cleanId,displayName:disp,languageCode:lang,gender:gen,accent:acc,description:desc});
      if(fromNet)netHits++;else domHits++;
    }else{
      if(!existing.languageCode&&lang)existing.languageCode=lang;
      if(!existing.gender&&gen)existing.gender=gen;
      if(!existing.accent&&acc)existing.accent=acc;
      if(!existing.description&&desc)existing.description=desc;
      if(existing.displayName===existing.id&&disp!==cleanId)existing.displayName=disp;
    }
  }

  function looksLikeVoiceId(s){
    if(typeof s!=='string')return false;
    const t=s.trim();
    if(t.length<3||t.length>64)return false;
    if(KNOWN.has(t.toLowerCase()))return true;
    if(REGIONAL_RX.test(t))return true;
    return false;
  }

  function extractFromTree(node,depth,budget){
    if(budget.n<=0||depth>14||node==null||typeof node!=='object')return;
    budget.n--;
    if(Array.isArray(node)){
      if(node.length>=5&&node.length<=3500){
        let knownCount=0,regCount=0;
        const limit=Math.min(node.length,40);
        for(let i=0;i<limit;i++){
          const x=node[i];
          if(typeof x==='string'){
            const low=x.trim().toLowerCase();
            if(KNOWN.has(low))knownCount++;
            else if(REGIONAL_RX.test(x.trim()))regCount++;
          }
        }
        if(knownCount>=3||regCount>=3){
          for(let i=0;i<node.length;i++){
            const x=node[i];
            if(typeof x==='string'&&(KNOWN.has(x.trim().toLowerCase())||REGIONAL_RX.test(x.trim())||SINGLE_VOICE_RX.test(x.trim()))){
              addVoice(x.trim(),x.trim(),'','','','',true);
            }
          }
          return;
        }
      }
      if(node.length>=1&&node.length<=18&&typeof node[0]==='string'&&looksLikeVoiceId(node[0])){
        let disp='',lang='',gen='',desc='';
        for(let i=1;i<node.length;i++){
          const v=node[i];
          if(typeof v==='string'){
            const t=v.trim();
            if(!t)continue;
            if(!lang&&LANG_RX.test(t))lang=t;
            else if(!gen&&GENDER_RX.test(t))gen=t;
            else if(!disp&&t.length<=48&&!REGIONAL_RX.test(t)&&!/^https?:\/\//i.test(t))disp=t;
            else if(!desc&&t.length<=120&&!/^https?:\/\//i.test(t))desc=t;
          }else if(Array.isArray(v)&&!lang){
            for(let j=0;j<v.length&&j<4;j++){
              if(typeof v[j]==='string'&&LANG_RX.test(v[j].trim())){lang=v[j].trim();break;}
            }
          }
        }
        addVoice(node[0],disp||node[0],lang,gen,'',desc,true);
      }
      for(let i=0;i<node.length&&budget.n>0;i++){
        if(node[i]&&typeof node[i]==='object')extractFromTree(node[i],depth+1,budget);
      }
      return;
    }
    const rawId=node.voiceName||node.voice_name||node.voiceId||node.voice_id||node.id||node.name;
    if(typeof rawId==='string'&&rawId.trim()){
      const hasVoiceMeta=
        node.voiceName!=null||node.voice_name!=null||node.voiceId!=null||node.voice_id!=null||
        node.languageCode!=null||node.language_code!=null||node.gender!=null||node.accent!=null||
        node.audioUrl!=null||node.previewUrl!=null||node.sampleAudioUrl!=null||
        String(rawId).indexOf('voices/')===0||looksLikeVoiceId(rawId);
      if(hasVoiceMeta){
        const disp=node.displayName||node.display_name||node.label||node.title||rawId;
        const lang=node.languageCode||node.language_code||(Array.isArray(node.languageCodes)?node.languageCodes[0]:'')||(Array.isArray(node.language_codes)?node.language_codes[0]:'');
        const gen=node.gender||node.ssmlGender||node.ssml_gender||'';
        const acc=node.accent||node.locale||'';
        const desc=node.description||node.style||node.tone||'';
        addVoice(rawId,disp,lang,gen,acc,desc,true);
      }
    }
    const keys=Object.keys(node);
    for(let i=0;i<keys.length&&budget.n>0;i++){
      const child=node[keys[i]];
      if(child&&typeof child==='object')extractFromTree(child,depth+1,budget);
    }
  }

  function maybeParsePayload(url,text){
    try{
      if(!text||text.length<40||text.length>15000000)return;
      const u=String(url||'').toLowerCase();
      const urlHit=/voice|speech|tts|speaker|catalog|listvoices|list_voices/.test(u);
      const bodyHit=urlHit||text.indexOf('Fola')>=0||text.indexOf('Puck')>=0||text.indexOf('Charon')>=0||text.indexOf('vi-vn-')>=0||text.indexOf('en-us-')>=0||text.indexOf('prebuiltVoice')>=0||text.indexOf('voiceName')>=0;
      if(!bodyHit)return;
      let cleaned=text.trim();
      if(cleaned.indexOf(")]}'")===0)cleaned=cleaned.slice(4).trim();
      if(!(cleaned[0]==='{'||cleaned[0]==='['))return;
      const parsed=JSON.parse(cleaned);
      extractFromTree(parsed,0,{n:150000});
    }catch(_){}
  }

  try{
    const nf=window.fetch;
    if(typeof nf==='function'&&!nf.__aisVoiceHook){
      const wf=function(input,init){
        const reqUrl=typeof input==='string'?input:(input&&typeof input.url==='string'?input.url:'');
        const p=nf.apply(this,arguments);
        if(p&&typeof p.then==='function'){
          p.then(function(res){
            try{
              if(res&&typeof res.clone==='function'){
                res.clone().text().then(function(t){maybeParsePayload(reqUrl||res.url,t);}).catch(function(){});
              }
            }catch(_){}
          }).catch(function(){});
        }
        return p;
      };
      wf.__aisVoiceHook=true;
      window.fetch=wf;
    }
  }catch(_){}

  try{
    const X=window.XMLHttpRequest;
    if(X&&X.prototype&&X.prototype.open&&!X.prototype.open.__aisVoiceHook){
      const origOpen=X.prototype.open,origSend=X.prototype.send;
      X.prototype.open=function(m,u){try{this.__aisVoiceUrl=String(u||'');}catch(_){}return origOpen.apply(this,arguments);};
      X.prototype.open.__aisVoiceHook=true;
      X.prototype.send=function(){
        try{
          this.addEventListener('load',function(){
            try{
              if(this.responseType===''||this.responseType==='text'){
                maybeParsePayload(this.__aisVoiceUrl||this.responseURL,this.responseText);
              }
            }catch(_){}
          });
        }catch(_){}
        return origSend.apply(this,arguments);
      };
    }
  }catch(_){}

  function tag(el){try{return String(el&&el.tagName||'').toUpperCase();}catch(_){return '';}}
  function attr(el,n){try{return el&&el.getAttribute?cleanText(el.getAttribute(n)||'',140):'';}catch(_){return '';}}
  function role(el){return attr(el,'role').toLowerCase();}
  function label(el){
    try{return cleanText([attr(el,'aria-label'),attr(el,'placeholder'),attr(el,'data-testid'),attr(el,'name'),attr(el,'id'),cleanText(el&&el.textContent||'',180)].filter(Boolean).join(' '),280).toLowerCase();}catch(_){return '';}
  }
  function isVisible(el){
    try{
      if(!el||!el.isConnected)return false;
      const st=window.getComputedStyle(el);
      if(st&&(st.display==='none'||st.visibility==='hidden'||st.opacity==='0'))return false;
      const r=el.getBoundingClientRect();
      return r.width>0&&r.height>0;
    }catch(_){return false;}
  }
  function ancMeta(el){
    const parts=[];let cur=el&&el.parentElement;
    for(let i=0;i<6&&cur&&cur!==document.body;i++,cur=cur.parentElement){
      parts.push([tag(cur),attr(cur,'id'),attr(cur,'class'),attr(cur,'aria-label'),role(cur)].filter(Boolean).join(' '));
    }
    return cleanText(parts.join(' '),320).toLowerCase();
  }
  function collectNodes(){
    const roots=[document],seen=new Set(),all=[];
    while(roots.length&&all.length<6000){
      const root=roots.shift();if(!root||seen.has(root))continue;seen.add(root);
      let nodes=[];try{nodes=Array.from(root.querySelectorAll('*'));}catch(_){}
      for(let i=0;i<nodes.length&&all.length<6000;i++){
        const el=nodes[i];all.push(el);
        try{if(el.shadowRoot)roots.push(el.shadowRoot);}catch(_){}
      }
    }
    return all;
  }

  function scanVoiceLibraryCards(){
    try{
      const lib=document.querySelector('ms-voice-library, .voice-library-panel-content');
      if(lib&&isVisible(lib))voiceLibrarySeen=true;
      const cards=document.querySelectorAll('.voice-card[data-voice-name], ms-voice-library .voice-card');
      for(let i=0;i<cards.length;i++){
        const card=cards[i];
        if(!isVisible(card))continue;
        const nameEl=card.querySelector('.voice-name');
        const subEl=card.querySelector('.voice-subtitle');
        const name=cleanText(attr(card,'data-voice-name')||(nameEl?nameEl.textContent:''),64);
        const sub=subEl?cleanText(subEl.textContent,120):'';
        if(name)addVoice(name,name,'','','',sub,false);
      }
      const curNameEl=document.querySelector('.current-voice-name');
      if(curNameEl&&isVisible(curNameEl)){
        const curName=cleanText(curNameEl.textContent,64);
        if(curName)addVoice(curName,curName,'','','','',false);
      }
    }catch(_){}
  }

  function scan(){
    scanVoiceLibraryCards();
    const all=collectNodes();
    if(domVoicesMap.size<2){
      const domCandidates=[];
      for(let i=0;i<all.length;i++){
        const el=all[i];
        if(!isVisible(el))continue;
        const t=tag(el),r=role(el);
        if(!(t==='MAT-OPTION'||t==='OPTION'||r==='option'||r==='menuitem'))continue;
        const am=ancMeta(el);
        if(!/cdk-overlay|listbox|mat-mdc-select-panel|mat-select-panel|voice|menu/.test(am)&&t!=='MAT-OPTION'&&t!=='OPTION')continue;
        const raw=cleanText(el.textContent||attr(el,'aria-label')||'',120);
        if(!raw||raw.length>90)continue;
        const firstToken=raw.split(/[\s(•,|—–-]+/)[0]||'';
        if(KNOWN.has(firstToken.toLowerCase())||REGIONAL_RX.test(raw.split(/\s+/)[0]||'')){
          domCandidates.push(raw);
        }else if(openedVoice&&SINGLE_VOICE_RX.test(firstToken)&&!/^(gemini|english|vietnamese|japanese|korean|chinese|french|german|spanish|none|default|auto|low|medium|high)$/i.test(firstToken)){
          domCandidates.push(raw);
        }
      }
      if(domCandidates.length>=2){
        for(let i=0;i<domCandidates.length;i++){
          const raw=domCandidates[i];
          const parts=raw.split(/\s+[•—–-]\s+|\s*\(/);
          const mainName=cleanText(parts[0]||raw,64);
          const extra=parts.length>1?cleanText(parts.slice(1).join(' ').replace(/\)$/,''),100):'';
          addVoice(mainName,mainName,'','','',extra,false);
        }
      }
    }
    if(!openedVoice){
      let voiceCtrl=null;
      try{
        const trig=document.querySelector('button[data-test-id="voice-library-trigger"], button.voice-library-card');
        if(trig&&isVisible(trig))voiceCtrl=trig;
      }catch(_){}
      if(!voiceCtrl){
        for(let i=0;i<all.length;i++){
          const el=all[i];if(!isVisible(el))continue;
          const t=tag(el),r=role(el),hp=attr(el,'aria-haspopup').toLowerCase();
          if(!(t==='SELECT'||t==='MAT-SELECT'||r==='combobox'||r==='listbox'||hp==='listbox'||hp==='menu'||t==='BUTTON'))continue;
          const l=label(el),am=ancMeta(el);
          if(/gemini-|\bmodel\b|temperature|media.?resolution|thinking|safety|language|camera|microphone|\bmic\b|share.?screen|\bstart\b|\bstop\b|play.?current.?voice|play.?voice|voice.?sample|play_arrow|preview|listen/.test(l))continue;
          const hasV=/voice_selection|\bvoice\b/.test(l)||/\bvoice\b|ms-voice|voice-select|voice-picker/.test(am)||/\b(fola|puck|charon|kore|fenrir|aoede|leda|orus|zephyr)\b/.test(l);
          if(hasV&&(t!=='BUTTON'||/voice_selection|\bvoice\b/.test(l)||/\bvoice\b/.test(am)||!!hp)){voiceCtrl=el;if(/voice_selection/.test(l))break;}
        }
      }
      if(voiceCtrl){
        openedVoice=true;
        try{voiceCtrl.click();}catch(_){}
      }else if(!openedSettings){
        for(let i=0;i<all.length;i++){
          const el=all[i];if(!isVisible(el))continue;
          const t=tag(el),r=role(el);
          if(!(t==='BUTTON'||r==='button'))continue;
          const l=label(el);
          if(/run.?settings|toggle.?run.?settings|\btune\b/.test(l)){
            openedSettings=true;
            try{el.click();}catch(_){}
            break;
          }
        }
      }
    }
    const list=[];
    const primaryMap=(domVoicesMap.size>=2||voiceLibrarySeen)?domVoicesMap:netVoicesMap;
    primaryMap.forEach(function(v){list.push(v);});
    list.sort(function(a,b){return a.displayName.localeCompare(b.displayName);});
    return {ok:true,count:list.length,netHits:netHits,domHits:domHits,openedSettings:openedSettings,openedVoice:openedVoice,voices:list};
  }

  window.__AIS_VOICE_CATALOG__={installed:true,scan:scan};
})();
