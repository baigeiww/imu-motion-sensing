// Exercise the generated inline script without a browser or any packages.
// This checks the controls and the mapping from marker pixels to video time.
// It does not exercise native media decoding, layout, or browser file access.
const assert = require('node:assert/strict');
const fs = require('node:fs');
const vm = require('node:vm');
const dir = __dirname + '/../../docs/demo/';
const html = fs.readFileSync(dir + 'index.html', 'utf8');
const elements = Object.fromEntries([...html.matchAll(/id="(\w+)"/g)].map(([,id]) =>
  [id, {checked:true, blur(){}}]));
const {session,player,video,rate} = elements;
const rows = Array.from({length:2}, () => ({cells: [{},{},{},{}]}));
const context = new Proxy({}, {get:(o,k)=>o[k] ?? (()=>{})});
const canvas = {clientWidth:980,clientHeight:260,getContext:()=>context};
const document = {
  getElementById: id=>elements[id],
  querySelector: ()=>canvas,
  querySelectorAll: ()=>rows,
  addEventListener: (name,fn)=>{ document[name]=fn; }
};
session.add = option=>{ session.value ??= option.value; };
player.value = 'left';
rate.value = '1';
Object.assign(video, {
  currentTime:0, readyState:1, paused:true,
  play(){ this.paused=false; this.onplay(); return Promise.resolve(); },
  pause(){ this.paused=true; this.onpause(); }
});
const env = vm.createContext({
  document, window:{}, getComputedStyle:()=>({getPropertyValue:k=>k}),
  Option:class {constructor(_,value){this.value=value;}},
  ResizeObserver:class {constructor(fn){this.observe=fn;}},
  requestAnimationFrame:()=>1, cancelAnimationFrame(){}
});
vm.runInContext(fs.readFileSync(dir+'data.js','utf8'),env);
const run = code=>vm.runInContext(code,env);
run(html.match(/<script>([\s\S]+?)<\/script>/)[1]);
const key = key=>document.keydown({key,target:{tagName:'BODY'},preventDefault(){}});
let groups=0;
for (const [name,s] of Object.entries(env.window.REPLAY.sessions)) {
  session.value=name;
  session.onchange();
  assert.equal(video.src,s.video);
  for (const [side,p] of Object.entries(s.players)) {
    player.value=side;
    player.onchange();
    video.onloadedmetadata();
    for (const [i,k] of ['imu','vision'].entries()) {
      const scores=p.scores[k];
      assert.deepEqual(rows[i].cells.slice(1).map(c=>c.textContent),
                       [scores.matched,scores.missed,scores.extra]);
    }
    key(' ');
    assert.equal(video.paused,false);
    key(' ');
    assert.equal(video.paused,true);
    const t=video.currentTime;
    key('ArrowRight');
    assert.equal(video.currentTime,t+1/30);
    key('ArrowLeft');
    assert.ok(Math.abs(video.currentTime-t)<1e-8);
    for (const v of ['.25','.5','1']) {
      rate.value=v;
      rate.onchange({target:rate});
      assert.equal(video.playbackRate,Number(v));
    }
    for (const [i,k] of ['human','imu','vision'].entries()) {
      const h=run('hits').find(h=>h.y===18+i*21);
      assert.ok(h && p[k].includes(h.t));
      canvas.onclick({offsetX:h.x,offsetY:h.y});
      assert.equal(video.currentTime,h.t);
      elements[k].checked=false;
      elements[k].onchange();
      assert.ok(!run('hits').some(other=>other.y===h.y));
      elements[k].checked=true;
      elements[k].onchange();
    }
    elements.seek.oninput({target:{value:'0'}});
    for (const t of p.human) { key('J'); assert.equal(video.currentTime,t); }
    for (const t of p.human.slice(0,-1).reverse()) { key('k'); assert.equal(video.currentTime,t); }
    groups++;
  }
}
console.log(groups,'session/player control checks passed (mock DOM)');
