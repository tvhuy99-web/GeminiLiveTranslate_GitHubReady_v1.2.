// Run with node tools/test-live-screen.cjs from the repository root.
const assert = require('node:assert/strict');
const vm = require('node:vm');
const fs = require('node:fs');
const source = name => fs.readFileSync('app/src/main/java/com/oai/geminilivetranslate/ui/AiStudioWebSession'+name+'.kt','utf8').split('"""')[1];
const channel = 'https://webchannel-example.clients6.google.com/v1/createInteractionBidiStream?SID=private';
function fixture() {
  let now = 100000;
  const jobs = new Map(), events = [], nodes = [];
  const ctx = vm.createContext({
    XMLHttpRequest:class {
      constructor(){this.listeners={};}
      addEventListener(type,fn){(this.listeners[type]??=[]).push(fn);}
      open(){}
      send(body){
        this.body=body;this.status=200;
        for(const ready of [2,3,4]){
          this.readyState=ready;
          for(const fn of this.listeners.readystatechange||[])fn();
        }
      }
    },
    URL, URLSearchParams, TextDecoder, Event, KeyboardEvent: Event, location:new URL('https://aistudio.google.com/'),
    navigator:{}, document:{querySelectorAll:()=>nodes}, addEventListener(){},
    Date:{now:()=>now}, getComputedStyle:()=>({}), setInterval(){},
    fetch:async()=>({status:ctx.status||200}),
    setTimeout(fn,delay){jobs.set(fn,now+delay);return fn;},clearTimeout(fn){jobs.delete(fn);},
    AIStudioWebSessionLab:{onJsEvent:s=>events.push(JSON.parse(s))}
  });
  ctx.window=ctx;
  vm.runInContext(source('R14DirectLiveEngine'),ctx);
  vm.runInContext(source('R19ScreenVideoBridge').replace('  window.__AIS_R19_SCREEN_VIDEO__={',
    '  window.test={state,sceneChanged,prepareScreenControls,pumpDomHeartbeat,recordPageError,syncProactiveToggle,frame(){firstFrameAt=Date.now();state.framesDrawn++;}}; window.__AIS_R19_SCREEN_VIDEO__={'),ctx);
  const d=ctx.__AIS_LIVE_DIRECT_ENGINE__, t=ctx.test;
  d.configureScreenHeartbeat(true,'Quan sát tiếp');
  d.markScreenSetupComplete();
  d.queueScreenHeartbeat();
  d.queueScreenHeartbeat();
  assert.equal(d.consumeDomHeartbeat(),'');
  d.markInteractionMode();
  t.state.enabled=true;
  t.frame();
  function element(tagName,label){
    const node={tagName,isConnected:true,value:'',getAttribute:k=>k==='aria-label'?label:'',
      getBoundingClientRect:()=>({width:80,height:25,bottom:40,right:80,top:15}),
      dispatchEvent(){},focus(){},click(){this.clicked=true;}};
    nodes.push(node);
    return node;
  }
  const input=element('TEXTAREA','Type a message');
  const send=element('BUTTON','Send');
  function tick(ms){
    const end=now+ms;
    while(true){
      const next=[...jobs].sort((a,b)=>a[1]-b[1])[0];
      if(!next||next[1]>end)break;
      jobs.delete(next[0]);now=next[1];next[0]();
    }
    now=end;
  }
  return {ctx,t,d,events,nodes,send,input,tick,element,pump:t.pumpDomHeartbeat};
}
async function run(){
  {
    const {ctx,t,tick,input,send,pump,events}=fixture();
    send.getAttribute=k=>k==='aria-label'?'Run':'';
    ctx.__AIS_R19_SCREEN_VIDEO__.setProactiveVideo(true,'gemini-live-1','Describe');
    tick(6100);pump();tick(500);
    assert(send.clicked);
    await ctx.fetch(channel,{method:'POST',body:new URLSearchParams({req0___data__:input.value})});
    input.value='';
    for(let i=0;i<10;i++){tick(10000);pump();}
    assert.equal(events.filter(e=>e.kind==='R19_DOM_HEARTBEAT_ATTEMPT').length,1);
    assert.equal(t.state.domHeartbeatsSent,1);
  }
  {
    const {ctx,t,tick,input,pump,element}=fixture();
    const system=element('TEXTAREA','System instructions');
    const audio=element('INPUT','Proactive audio');audio.type='checkbox';
    ctx.__AIS_R19_SCREEN_VIDEO__.setProactiveVideo(true,'gemini-live-duplex-1','Observe');
    assert.equal(system.value,'Observe');assert(!audio.clicked);
    tick(20000);pump();assert.equal(input.value,'');
    const pixels=new Uint8Array(1024);
    assert(t.sceneChanged(pixels));tick(9000);assert(!t.sceneChanged(pixels));
    const overlay=pixels.slice();overlay.fill(200,0,128);assert(!t.sceneChanged(overlay));
    assert(t.sceneChanged(overlay.fill(240)));
  }
  {
    const {ctx}=fixture();
    vm.runInContext(source('R17ProductionBootstrap').replace('  installModelGuard();installSyntheticGum();',
      '  window.setupTest={state,rewriteSetupBody};installModelGuard();installSyntheticGum();'),ctx);
    const {state,rewriteSetupBody}=ctx.setupTest;
    Object.assign(state,{targetModel:'gemini-live-1',screenDescription:true,proactiveVideo:true,systemPrompt:'Observe'});
    const patch=(obj,url)=>JSON.parse(new URLSearchParams(rewriteSetupBody(new URLSearchParams({req0___data__:JSON.stringify(obj)}),url)).get('req0___data__'));
    const live=patch({event_type:'interaction.create',model:'gemini-live-1',generation_config:{audio_config:{input_stream:'audio/pcm;rate=16000'}}},channel);
    assert.equal(live.system_instruction,'Observe');assert(!live.proactivity);assert(!live.generationConfig);
    const bidi=patch({setup:{model:'models/gemini-live-1'}},channel.replace('createInteractionBidiStream','bidiGenerateContent'));
    assert(bidi.setup.proactivity.proactiveVideo);
    assert.equal(bidi.setup.systemInstruction.parts[0].text,'Observe');
    const chat={event_type:'input',text:'gemini-4-live'};
    assert.deepEqual(patch(chat,channel),chat);
  }
  {
    const {ctx,input,tick,pump,t}=fixture();
    const xhr=new ctx.XMLHttpRequest();
    xhr.open('POST',channel);
    const raw=new URLSearchParams({req0___data__:JSON.stringify([null,null,[['audio/pcm','AAAA']]])}).toString();
    xhr.send(raw);
    assert.equal(xhr.body,raw);
    tick(3000);pump();tick(500);
    xhr.open('POST',channel);
    xhr.send(new TextEncoder().encode('req1___data__='+encodeURIComponent(input.value)));
    assert.equal(t.state.domHeartbeatsSent,1);
  }
  for(const status of [200,400]){
    const {ctx,t,d,events,send,input,tick,pump}=fixture();
    pump();assert.equal(input.value,'');
    await ctx.fetch(channel,{method:'POST',body:'req0___data__=image%2Fjpeg'});
    send.disabled=true;
    pump();tick(200);assert(!send.clicked);
    send.disabled=false;tick(200);assert(send.clicked);
    assert.equal(t.state.domHeartbeatsSent,0);
    await ctx.fetch(channel,{method:'POST',body:'unrelated'});
    assert.equal(t.state.domHeartbeatsSent,0);
    ctx.status=status;
    await ctx.fetch(channel,{method:'POST',body:new URLSearchParams({req0___data__:JSON.stringify([input.value])})});
    assert.equal(t.state.domHeartbeatsSent,status===200?1:0);
    assert.equal(events.filter(e=>e.kind==='R19_LIVE_HTTP_ERROR').length,status===400?1:0);
    assert(!JSON.stringify(events).includes('SID=private'));
    if(status===200){
      tick(13000);d.onScreenAudioActivity();d.queueScreenHeartbeat();
      assert.equal(d.consumeDomHeartbeat(),'');
      tick(2300);assert.equal(d.consumeDomHeartbeat(),'Quan sát tiếp');
    }
  }
  {
    const {t,input,tick,pump,nodes}=fixture();
    nodes.pop();tick(3000);pump();tick(11000);
    assert.equal(t.state.domHeartbeatsSent,0);assert.equal(input.value,'');
    t.state.startObservedAt=1;
    t.recordPageError('PAGE_ERROR_UI','Something went wrong');
    assert(!t.state.cameraBlockedByPageError);
  }
  {
    const {input,tick,pump,send}=fixture();
    input.value='draft';tick(3000);pump();tick(3000);assert.equal(input.value,'draft');
    input.value='';pump();input.value='new draft';tick(400);
    assert(!send.clicked);assert.equal(input.value,'new draft');
  }
  {
    const {t,element,tick,pump,input}=fixture();
    t.state.proactiveVideo=true;
    const toggle=element('INPUT','Proactive video');toggle.type='checkbox';
    t.syncProactiveToggle();assert(toggle.clicked);assert(!t.state.proactiveSynced);
    toggle.checked=true;t.syncProactiveToggle();assert(t.state.proactiveSynced);
    tick(3000);pump();assert.equal(input.value,'');
  }
  {
    const text=[],audio=[];
    const frame=obj=>{const json=JSON.stringify(obj);return json.length+'\n'+json;};
    const stream=frame({event_type:'output.transcript.delta',text:'Xin chào'})+
      frame({event_type:'output.audio.append',data:'AAAA'})+'20\n[';
    const bytes=new TextEncoder().encode(stream);
    let pos=0;
    const reader={async read(){return pos<bytes.length?{value:bytes.slice(pos,++pos),done:false}:{done:true};}};
    const ctx=vm.createContext({
      URL,TextDecoder,location:new URL('https://aistudio.google.com/'),
      fetch:async()=>({status:200,clone:()=>({body:{getReader:()=>reader}})}),
      AIStudioWebLiveOutput:{onText:(k,v)=>text.push(v),onAudioChunk:(m,v)=>audio.push(v)}
    });
    ctx.window=ctx;
    vm.runInContext(source('R16LiveOutputEngine'),ctx);
    await ctx.fetch(channel);
    await new Promise(resolve=>setImmediate(resolve));
    assert.deepEqual(text,['Xin chào']);
    assert.deepEqual(audio,['AAAA']);
    assert.equal(ctx.__AIS_LIVE_OUTPUT_ENGINE__.describe().parseErrors,1);
  }
  console.log('Live screen bridge regression checks passed');
}
run().catch(e=>{console.error(e);process.exitCode=1;});
