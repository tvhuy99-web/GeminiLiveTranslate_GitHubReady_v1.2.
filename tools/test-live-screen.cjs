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
    URL, URLSearchParams, Event, KeyboardEvent: Event, location:new URL('https://aistudio.google.com/'),
    navigator:{}, document:{querySelectorAll:()=>nodes}, addEventListener(){},
    Date:{now:()=>now}, getComputedStyle:()=>({}), setInterval(){},
    fetch:async()=>({status:ctx.status||200}),
    setTimeout(fn,delay){jobs.set(fn,now+delay);return fn;},clearTimeout(fn){jobs.delete(fn);},
    AIStudioWebSessionLab:{onJsEvent:s=>events.push(JSON.parse(s))}
  });
  ctx.window=ctx;
  vm.runInContext(source('R14DirectLiveEngine'),ctx);
  vm.runInContext(source('R19ScreenVideoBridge').replace('  window.__AIS_R19_SCREEN_VIDEO__={',
    '  window.test={state,pumpDomHeartbeat,recordPageError,syncProactiveToggle,frame(){firstFrameAt=Date.now();state.framesDrawn++;}}; window.__AIS_R19_SCREEN_VIDEO__={'),ctx);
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
  console.log('Live screen bridge regression checks passed');
}
run().catch(e=>{console.error(e);process.exitCode=1;});
