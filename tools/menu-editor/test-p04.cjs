// Browser-level regression smoke test for the P0.4 standalone menu editor.
// Usage: npm install --no-save jsdom@24 && node tools/menu-editor/test-p04.cjs
const fs = require("node:fs");
const {TextEncoder,TextDecoder} = require("node:util");
const path = require("node:path");
const assert = require("node:assert/strict");
const {JSDOM, VirtualConsole} = require("jsdom");

const html = fs.readFileSync(path.join(__dirname, "mibr-menu-editor-nav-views-mockup.html"),"utf8");
const failures = [];
const vc = new VirtualConsole();
vc.on("jsdomError", err => failures.push(String(err)));
const dom = new JSDOM(html, {
  url:"https://localhost.local/mibr-menu-editor.html",
  runScripts:"dangerously",
  virtualConsole:vc,
  beforeParse(window){Object.defineProperty(window.navigator,"languages",{value:["de-DE"],configurable:true});
    window.TextEncoder=TextEncoder;
    window.TextDecoder=TextDecoder;
    window.matchMedia = () => ({matches:false, addEventListener(){},removeEventListener(){}});
    window.scrollTo = () => {};
    window.confirm = () => true;
  }
});
const {window:w} = dom, d=w.document;
const query=s=>d.querySelector(s);
const click=s=>{const e=query(s);assert.ok(e, "Missing element: "+s);e.click();return e};
const change=(s,val,event="change")=>{
  const e=query(s);assert.ok(e, "Missing input: "+s);e.value=val;
  e.dispatchEvent(new w.Event(event,{bubbles:true}));return e;
};
async function main(){
  await new Promise(resolve=>setTimeout(resolve,20));
  assert.deepEqual(failures,[],"Startup runtime exception");
  assert.equal(query("#appTitle").textContent,"MIB-Konfigurator");
  assert.equal(d.querySelectorAll("#tabs button").length,4);
  assert.ok(d.querySelectorAll("#tree .row").length>=12,"Missing existing menu tree (six main entries plus the open CarPlay page)");
  assert.equal(d.querySelectorAll("#menuSel button").length,3,"three menu tabs at the top of the menu editor");
  assert.deepEqual(Array.from(d.querySelectorAll("#menuSel button")).map(b=>b.dataset.mt),["main","connect","native"]);
  assert.ok(query("#buildId").textContent.includes("catalog 11"),"build id in the header");
  assert.ok(query("#menuTools")&&!query("#menuTools").hidden);
  assert.ok(query("#menuWorkspaceControls").contains(query("#menuTools")), "Menu toolbar must be owned by menu workspace");
  assert.ok(query("#menuWorkspaceControls").contains(query("#menuSections")), "Menu sub-navigation must be owned by menu workspace");
  assert.ok(!query("#menuWorkspaceControls").hidden, "Menu workspace should be visible at startup");
  assert.ok(!query("header").contains(query("#menuTools")), "Menu toolbar cannot be in global header");
  assert.equal(w.getComputedStyle(query("#menuWorkspaceControls")).display === "none",false);
  assert.ok(query("#menuTools").contains(query("#save")), "Menu save must stay in menu workspace");
  assert.ok(query("#menuTools").contains(query("#load")), "Menu load must stay in menu workspace");
  assert.ok(query("#menuSections [data-pane=preview]"));
  click('#menuSections [data-pane=file]');
  assert.ok(query("#filetext").textContent.startsWith("MIBR_MENU/1"),"Legacy menu output missing");
  assert.ok(query("#filetext").textContent.includes("crc32="));
  click('#menuSections [data-pane=preview]');
  assert.ok(query("#pv"),"Menu preview missing");

  click('#tabs [data-t=nav]');
  assert.equal(query("#menuTools").hidden,true);
  assert.equal(query("#menuWorkspaceControls").hidden,true);
  assert.equal(query("#menuSections").hidden,true);
  assert.equal(w.getComputedStyle(query("#menuWorkspaceControls")).display,"none", "Menu tools visually leaked into View configurator");
  assert.ok(query("#navv-layer").contains(query("#navv-json")), "View profile export must be owned by View configurator");
  assert.ok(query(".navv-filebar").contains(query("#navv-import")), "Legacy View profile import remains available");
  assert.ok(query(".navv-filebar").contains(query("#navv-conf")), "View profile .conf export missing");
  assert.ok(query(".navv-filebar").closest("#legacyViewFiles"), "Legacy view files belong in an advanced section");
  assert.equal(query("#navv-layer").hidden,false);
  assert.ok(query("#navv-center-svg"),"Center cockpit SVG missing");
  assert.equal(query("#navv-cluster").hidden,true,"Legacy preview must be hidden in Center view");
  assert.equal(JSON.parse(query("#navv-out").textContent).schema,"mibr.nav-view-profiles/3");

  click('#tabs [data-t=safe]');
  assert.ok(query(".sa-menu"),"Dedicated Safe Area is missing");
  d.querySelectorAll(".sa-views button")[2].click(); // Select Center, not default Full
  change("#sa-x","400","input");
  assert.equal(w.MIBR_views.get().views.center.safeArea.x,400,"Standalone Safe Area should update project state");
  click('#tabs [data-t=nav]');
  click('[data-navv-view=wide]');
  let profile;
  profile=JSON.parse(query("#navv-out").textContent);
  assert.equal(profile.views.center.safeArea.x,400,"Safe area did not become part of the view profile");
  assert.ok(profile.views.wide.safeArea.w>100,"Wide safe area missing");
  change("#navv-mode","custom");
  assert.ok(query('[data-navv-section=native][data-navv-key=topText]')&&!query('[data-navv-section=native][data-navv-key=topText]').disabled);
  assert.equal(query("#navv-wide-svg").style.display,"block","Wide view shows only its active SVG on iOS");
  assert.equal(query("#navv-center-svg").style.display,"none","Center SVG must be genuinely hidden, not a JS-only SVG property");

  click('#tabs [data-t=help]');
  assert.equal(query("#menuWorkspaceControls").hidden,true, "Menu controls leaked into help tab");
  assert.ok(query("#vbody").textContent.includes("THIRD_PARTY_NOTICES.md"),"Attribution not visible");
  {const sel=query('#langSeg');sel.value='en';sel.dispatchEvent(new sel.ownerDocument.defaultView.Event('change',{bubbles:true}))}
  assert.equal(query("#appTitle").textContent,"MIB configurator");
  click('#themeSeg [data-theme-choice=dark]');
  assert.equal(d.documentElement.getAttribute("data-theme"),"dark");
  click('#tabs [data-t=menu]');
  assert.ok(!query("#menuTools").hidden);
  assert.ok(!query("#menuWorkspaceControls").hidden, "Menu tools did not return on menu tab");
  assert.notEqual(w.getComputedStyle(query("#menuWorkspaceControls")).display,"none");
  /* retired catalog IDs (gps.demo): a saved menu that still holds them restores without them, in both editors */
  const saved=JSON.stringify({v:2,brand:"skoda",name:"",tree:[{id:"advanced",c:[{id:"gps.demo"},{id:"sd_log"}]},{id:"gps.demo"}],unused:[{id:"gps.demo"}]});
  const restored=async(file,openFile)=>{
    const errs=[];const vc2=new VirtualConsole();vc2.on("jsdomError",x=>errs.push(String(x)));
    const dm=new JSDOM(fs.readFileSync(path.join(__dirname,file),"utf8"),{url:"https://localhost.local/"+file,runScripts:"dangerously",virtualConsole:vc2,
      beforeParse(win){Object.defineProperty(win.navigator,"languages",{value:["de-DE"],configurable:true});win.TextEncoder=TextEncoder;win.TextDecoder=TextDecoder;win.matchMedia=()=>({matches:false,addEventListener(){},removeEventListener(){}});win.scrollTo=()=>{};win.confirm=()=>true;win.localStorage.setItem("mibr-menu-editor/2",saved)}});
    await new Promise(resolve=>setTimeout(resolve,20));
    const doc=dm.window.document;doc.querySelector(openFile).click();
    const txt=doc.querySelector("#filetext").textContent;
    assert.deepEqual(errs,[],file+": runtime exception");
    assert.ok(!/^gps\.demo\t/m.test(txt),file+": gps.demo kept after restore");
    assert.ok(/^sd_log\tadvanced\t/m.test(txt),file+": sibling of retired ID lost");
    assert.ok(/^crc32=[0-9a-f]{8}$/m.test(txt),file+": menu file not built");
    dm.window.close();
  };
  await restored("mibr-menu-editor-nav-views-mockup.html","#menuSections [data-pane=file]");
  await restored("mibr-menu-editor.html","#tabs [data-t=file]");
  await new Promise(resolve=>setTimeout(resolve,20));
  assert.deepEqual(failures,[],"Runtime exceptions during interactions");
  w.close();
  process.stdout.write("P0.4 smoke tests PASS\n");
}
main().catch(err=>{process.stderr.write(err.stack+"\n"+failures.join("\n")+"\n");process.exitCode=1;w.close()});
