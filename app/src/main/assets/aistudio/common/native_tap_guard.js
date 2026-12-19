(function(){
  'use strict';
  if(window.__AIS_NATIVE_START_TAP__&&window.__AIS_NATIVE_START_TAP__.version)return;
  const VERSION='2026-09-18-r18.12-per-purpose-touch-debounce';
  const bridge=window.AIStudioNativeTapBridge;
  if(!bridge)return;

  function safeText(v,n){return String(v||'').replace(/\s+/g,' ').trim().slice(0,n||160);}
  function attr(el,name){try{return el&&el.getAttribute?safeText(el.getAttribute(name)||'',120):'';}catch(_){return '';}}
  function role(el){return attr(el,'role').toLowerCase();}
  function tag(el){try{return String(el&&el.tagName||'').toUpperCase();}catch(_){return '';}}
  function label(el){
    try{return safeText([attr(el,'aria-label'),attr(el,'data-testid'),attr(el,'name'),attr(el,'id'),safeText(el&&el.title||'',80),safeText(el&&el.value||'',100),safeText(el&&el.textContent||'',180)].filter(Boolean).join(' '),320).toLowerCase();}catch(_){return '';}
  }
  function isInteractive(el){
    const r=role(el),t=tag(el);
    return t==='BUTTON'||t==='A'||r==='button'||r==='menuitem'||r==='tab'||r==='link';
  }
  function startLike(el){
    const l=label(el);if(!l||!isInteractive(el)||/\b(stop|end|disconnect|leave)\b/.test(l))return false;
    return /\b(start|begin|connect|talk|speak|join)\b/.test(l)||l.indexOf('go live')>=0||l.indexOf('start session')>=0||l.indexOf('start live')>=0;
  }
  function shareScreenLike(el){
    const l=label(el);if(!l||!isInteractive(el))return false;
    if(/stop sharing|stop share|end sharing|turn off screen/.test(l))return false;
    return /share screen|screen share|share your screen|present screen|share display|share window|share tab|present now|chia sẻ màn hình/.test(l);
  }
  function cameraLike(el){
    const l=label(el);if(!l||!isInteractive(el))return false;
    if(/turn camera off|turn off camera|disable camera|stop camera|camera enabled/.test(l))return false;
    return /turn camera on|turn on camera|enable camera|start camera|\bcamera\b|\bwebcam\b|máy ảnh|share video|start video/.test(l);
  }
  function tapPurpose(el){
    if(shareScreenLike(el))return 'share-screen';
    if(cameraLike(el))return 'camera-input';
    if(startLike(el))return 'start-live';
    return '';
  }
  function clickableAncestor(node){
    let el=node&&node.nodeType===1?node:null;
    for(let i=0;i<7&&el;i++,el=el.parentElement){if(tapPurpose(el))return el;}
    return null;
  }
  function reportGesture(kind,ev){
    try{
      const el=clickableAncestor(ev&&ev.target);if(!el)return;
      let active=false,hasBeenActive=false;
      try{
        const ua=navigator.userActivation;
        active=!!(ua&&ua.isActive);
        hasBeenActive=!!(ua&&ua.hasBeenActive);
      }catch(_){}
      bridge.reportStartGesture(JSON.stringify({
        kind:kind,
        trusted:!!ev.isTrusted,
        tag:tag(el)||'none',
        role:role(el)||'none',
        purpose:tapPurpose(el)||'unknown',
        userActivationActive:active,
        userActivationHasBeenActive:hasBeenActive,
        pointerType:safeText(ev&&ev.pointerType||'',24),
        detail:Number(ev&&ev.detail||0),
        button:Number(ev&&ev.button||0),
        buttons:Number(ev&&ev.buttons||0)
      }));
    }catch(_){}
  }
  ['pointerdown','touchstart','mousedown','pointerup','touchend','mouseup','click'].forEach(function(kind){
    try{document.addEventListener(kind,function(ev){reportGesture(kind,ev);},true);}catch(_){}
  });

  const proto=window.HTMLElement&&window.HTMLElement.prototype;
  const nativeClick=proto&&proto.click;
  if(proto&&typeof nativeClick==='function'&&!nativeClick.__aisNativeStartTapWrapped){
    const wrapped=function(){
      try{
        const purpose=tapPurpose(this);
        if(purpose){
          let r=this.getBoundingClientRect();
          if(r&&r.width>1&&r.height>1){
            const vw=Math.max(1,window.innerWidth||document.documentElement.clientWidth||1);
            const vh=Math.max(1,window.innerHeight||document.documentElement.clientHeight||1);
            let cx=r.left+r.width/2,cy=r.top+r.height/2;
            if(cx<0||cy<0||cx>vw||cy>vh){
              try{this.scrollIntoView({block:'center',inline:'center'});}catch(_){}
              r=this.getBoundingClientRect();cx=r.left+r.width/2;cy=r.top+r.height/2;
            }
            if(cx>=0&&cy>=0&&cx<=vw&&cy<=vh){
              bridge.requestNativeTap(JSON.stringify({xRatio:cx/vw,yRatio:cy/vh,tag:tag(this)||'none',role:role(this)||'none',purpose:purpose}));
              return;
            }
          }
        }
      }catch(_){}
      return nativeClick.apply(this,arguments);
    };
    wrapped.__aisNativeStartTapWrapped=true;
    proto.click=wrapped;
  }
  window.__AIS_NATIVE_START_TAP__={version:VERSION};
})();
