// Node-only interactions with the actual packaged page. No codecs or browser APIs are tested.
"use strict";
const assert = require("node:assert/strict");
const fs = require("node:fs");
const path = require("node:path");
const vm = require("node:vm");
const read = name => fs.readFileSync(path.join(process.argv[2],name),"utf8");
const html = read("index.html");
const source = html.match(/<script>([\s\S]*?)<\/script>/)[1];

function load(storage = new Map()) {
  let blob, download, tick, focused;
  const elements = {}, events = {};
  function element(tagName) {
    return {
      tagName, children:[], paused:true, currentTime:0, duration:200,
      appendChild(e){this.children.push(e);},
      append(...args){this.children.push(...args);},
      replaceChildren(){this.children=[];},
      setAttribute(k,v){this[k]=v;},
      click(){if (tagName==="a") download=this.download; else this.onclick();},
      focus(){focused=this;}, blur(){focused=null;}, remove(){},
      setCustomValidity(message){this.error=message;}, reportValidity(){return !this.error;},
      pause(){this.paused=true;}, play(){this.paused=false;return Promise.resolve();}
    };
  }
  for (const [,tag,id] of html.matchAll(/<(\w+)[^>]* id="(\w+)"/g)) elements[id]=element(tag);
  const on = (name,fn) => events[name]=fn;
  const context = vm.createContext({
    window:{addEventListener:on}, document:{getElementById:id=>elements[id], createElement:element,
      body:element("body"), addEventListener:on},
    confirm:()=>true, requestAnimationFrame:fn=>tick=fn, setTimeout:()=>{},
    localStorage:{getItem:k=>storage.get(k), setItem:(k,v)=>storage.set(k,v)},
    Blob, URL:{createObjectURL:b=>{blob=b;return "local";}}
  });
  vm.runInContext(read("data.js"),context);
  vm.runInContext(source,context);
  const data=context.window.STROKES;
  assert.equal(elements.dataError.hidden,true);
  assert.equal(elements.suggestion.hidden,true);
  assert.equal(elements.suggestion.textContent,"");
  const keyboard = (key,opts={}) => {
    let prevented=false;
    events.keydown({key,target:focused,preventDefault(){prevented=true;},...opts});
    return prevented;
  };
  const warning = () => {
    let warned=false;
    events.beforeunload({preventDefault(){warned=true;}});
    return warned;
  };
  const csv = async () => {
    elements.export.click();
    assert.equal(download,"labels_"+data.person+".csv");
    assert.equal(warning(),false);
    return blob.text();
  };
  return {el:elements,keyboard,csv,data,warning,tick:()=>tick(),focus:()=>focused};
}

async function smoke() {
  const storage=new Map();
  const {el,keyboard:key,csv,data,warning,tick,focus}=load(storage);
  const first=data.sessions[0], item=first.items[0];
  assert.equal(el.video.src,first.video);
  assert.equal(el.list.children.length,first.items.length);
  el.video.onloadedmetadata();
  assert.equal(el.video.currentTime,Math.max(0,item.t_start-0.6));
  assert.equal(el.video.playbackRate,0.5);
  el.video.currentTime=item.t_end+0.6;
  tick();
  assert.equal(el.video.currentTime,Math.max(0,item.t_start-0.6));
  assert.equal(el.serve["aria-pressed"],String(item.serve));
  assert.ok(el.contact.textContent.includes(item.t_contact.toFixed(3)));
  el.contact.click();
  assert.equal(el.video.currentTime,item.t_contact);
  assert.equal(el.video.paused,true);
  assert.equal(el.low.hidden,item.contact_conf!=="low");
  const low=first.items.findIndex(r=>r.contact_conf==="low");
  if (low>=0) {
    el.list.children[low].click();
    assert.equal(el.low.hidden,false);
    assert.match(el.list.children[low].children[2].textContent,/低置信/);
    el.list.children[0].click();
  }
  el.speeds.children[0].click();
  assert.equal(el.video.playbackRate,0.25);
  key("Enter");
  assert.equal(warning(),false);
  assert.equal(el.labels.children.map(b=>b.children[0].textContent).join(""),"1234");
  assert.equal(el.backhand["aria-pressed"],"false");
  assert.equal(el.editor.hidden,true);
  key("3");
  assert.equal(el.editor.hidden,false);
  assert.equal(focus(),el.note);
  const before=el.current.textContent, time=el.video.currentTime;
  for (const k of [..."01234nBst ,.","ArrowLeft","ArrowRight"]) assert.equal(key(k),false);
  assert.equal(el.current.textContent,before);
  assert.equal(el.video.currentTime,time);
  assert.equal(el.progress.value,0);
  el.note.value=" ";
  key("Enter");
  assert.ok(el.note.error);
  el.note.value="反手,像是\"切球\"";
  el.note.oninput();
  assert.equal(key("Enter",{isComposing:true}),false);
  assert.equal(key("Escape",{keyCode:229}),false);
  assert.equal(el.editor.hidden,false);
  key("Escape");
  assert.equal(el.editor.hidden,true);
  assert.equal(warning(),false);
  el.seek.oninput({target:{value:"5.125"}});
  key("T");
  assert.equal(el.progress.value,0);
  assert.match(el.contact.textContent,/5\.125/);
  assert.ok(el.original.textContent.includes(item.t_contact.toFixed(3)));
  assert.match(load(storage).el.contact.textContent,/5\.125/);
  key(" ");
  assert.equal(el.video.currentTime,Math.max(0,item.t_start-0.6));
  key("s");
  assert.equal(load(storage).el.serve["aria-pressed"],String(!item.serve));
  if (item.serve) key("s");
  key("B");
  assert.equal(warning(),true);
  assert.equal(el.progress.value,0);
  assert.equal(load(storage).el.serve["aria-pressed"],"true");
  assert.equal(load(storage).el.backhand["aria-pressed"],"true");
  key("1");
  assert.equal(el.progress.value,1);
  assert.equal(warning(),true);
  const row=(await csv()).split("\r\n")[1].split(",");
  assert.deepEqual(row.slice(2,12),[item.id,String(item.t_start),String(item.t_contact),
    "5.125",item.cand_id,first.sensor,first.player,"loop","1","1"]);
  assert.equal(el.backhand["aria-pressed"],"false");
  assert.equal(load(storage).el.progress.value,1);
  key("ArrowLeft");
  key("b");
  assert.equal(el.backhand["aria-pressed"],"false");
  el.backhand.click();
  el.labels.children[2].click();
  el.note.value='反手,像是"切球"';
  key("Enter");
  assert.match(await csv(),/,other,1,1,"反手,像是""切球""",0,/);
  const restored=load(storage);
  restored.el.list.children[0].click();
  restored.keyboard("3");
  assert.ok(el.list.children[0].children[2].textContent.includes(restored.el.note.value));
  assert.equal(restored.el.note.value,'反手,像是"切球"');
  assert.equal(restored.el.backhand["aria-pressed"],"true");
  key("3");
  el.note.value="不要保存";
  key("Escape");
  assert.match(await csv(),/,other,1,1,"反手,像是""切球""",0,/);
  key("2");
  assert.match(await csv(),/,push,1,1,,0,/);
  el.ai.checked=true;
  el.ai.onchange();
  const ai=first.suggestions[item.id];
  if (ai) {
    assert.ok(el.suggestion.textContent.includes(ai.note));
    key("Enter");
    if (ai.label==="other") {
      assert.equal(el.note.value,ai.note);
      if (!el.note.value.trim()) el.note.value="动作不清";
      key("Enter");
    }
    assert.equal((await csv()).split("\r\n")[1].split(",")[9],ai.label);
  } else {
    assert.equal(el.suggestion.textContent,"本条无建议");
  }
  el.ai.checked=false;
  el.ai.onchange();
  const otherIndex=first.items.findIndex(r=>first.suggestions[r.id]?.label==="other");
  if (otherIndex>=0) {
    const review=load();
    const p=first.suggestions[first.items[otherIndex].id];
    review.el.list.children[otherIndex].click();
    review.keyboard("Enter");
    assert.equal(review.el.editor.hidden,true);
    review.el.ai.checked=true;
    review.el.ai.onchange();
    review.keyboard("Enter");
    assert.equal(review.el.editor.hidden,false);
    assert.equal(review.el.note.value,p.note);
    assert.equal(review.el.progress.value,0);
    review.el.confirmNote.click();
    const completed=p.note.trim() ? 1 : 0;
    assert.ok(review.el.total.textContent.startsWith("总进度 "+completed+" / "));
    review.el.session.value=first.session;
    review.el.session.onchange({target:review.el.session});
    assert.equal(review.el.progress.value,completed);
  }
  el.seek.oninput({target:{value:"5.123"}});
  key(".");
  assert.equal(el.video.currentTime,5.123+1/30);
  key(",");
  key("n");
  assert.match(el.current.textContent,/m1/);
  el.seek.oninput({target:{value:"5.234"}});
  key("t");
  key("2");
  assert.match(await csv(),/,m1,,,5\.234,,.*push,0,0,,1,/);
  el.list.children[0].click();
  el.remove.click();
  assert.doesNotMatch(await csv(),/,m1,/);
  if (data.sessions.length>1) {
    el.session.value=data.sessions[1].session;
    el.session.onchange({target:el.session});
    assert.equal(el.video.src,data.sessions[1].video);
    assert.equal(el.progress.value,0);
    el.video.onloadedmetadata();
  }
  el.video.onerror();
  assert.equal(el.mediaError.hidden,false);
  assert.equal(load(null).el.storageError.hidden,false);

  // Produce a synthetic return for a round trip through the real Python merger.
  const round=load();
  round.el.video.onloadedmetadata();
  round.el.seek.oninput({target:{value:item.t_contact+0.125}});
  round.keyboard("t");
  const count=data.sessions.reduce((n,s)=>n+s.items.length,0);
  for(let i=0;i<count;i++) {
    round.keyboard(String(i%4+1));
    if (i%4===2) {
      // Inject CRLF in the mock to exercise CSV escaping beyond single-line input.
      round.el.note.value='反手,"削球"\r\n遮挡';
      round.keyboard("Enter");
    }
  }
  assert.equal(round.el.jump.disabled,true);
  round.el.video.onloadedmetadata();
  round.el.seek.oninput({target:{value:"6.125"}});
  round.keyboard("n");
  round.keyboard("s");
  round.keyboard("b");
  round.keyboard("1");
  assert.equal(round.el.jump.disabled,true);
  process.stdout.write(await round.csv());
}
smoke().catch(e=>{console.error(e);process.exitCode=1;});
