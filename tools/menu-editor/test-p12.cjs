// P0.12 vehicle values page (catalog 7): embedded catalogs equal function-catalog.json, the standard menu ends with
// the "Fahrzeugwerte" link, the menu preview opens the page with labels and dashes only (no invented values).
// npm install --no-save --no-package-lock jsdom@24
// node tools/menu-editor/test-p12.cjs
const fs=require("node:fs");
const path=require("node:path");
const assert=require("node:assert/strict");
const {TextEncoder,TextDecoder}=require("node:util");
const {JSDOM,VirtualConsole}=require("jsdom");
const read=f=>fs.readFileSync(path.join(__dirname,f),"utf8");
const catalog=JSON.parse(read("function-catalog.json"));
assert.equal(catalog.catalog,11,"catalog 11 (beta10.1)");
const entry=catalog.functions.find(f=>f.id==="vehicle.values");
assert.ok(entry&&entry.kind==="fixedpage"&&entry.parent==="root"&&entry.since===7,"vehicle.values: fixed page on the root level, since 7");
assert.equal(entry.de,"Fahrzeugwerte");assert.equal(entry.en,"Vehicle values");
/* the Connect page (module, catalog 10) follows Fahrzeugwerte in the catalog: Fahrzeugwerte is the last entry outside the Connect subtree */
const parentOf={};catalog.functions.forEach(f=>{parentOf[f.id]=f.parent});
const underConnect=id=>{for(let p=id;p&&p!=="root";p=parentOf[p])if(p==="connect")return true;return false};
const outside=catalog.functions.filter(f=>!underConnect(f.id));
assert.equal(outside.at(-1).id,"vehicle.values","last catalog entry outside the Connect page: the standard menu main level ends with it");
const std=read("standard-menu.txt").split("\n").filter(Boolean);
assert.equal(std[1],"catalog=11");
const mainLevel=std.filter(l=>l.split("\t")[1]==="root");
assert.equal(mainLevel.at(-2),"vehicle.values\troot\t-\t\t","standard menu: Fahrzeugwerte at the end of the main level (before the Connect page)");
assert.ok(/^connect\troot/.test(mainLevel.at(-1)),"standard menu: the Connect page closes the main level");
for(const f of ["mibr-menu-editor.html","mibr-menu-editor-nav-views-mockup.html"]){
  const m=read(f).match(/<script type="application\/json" id="catalogData">([\s\S]*?)<\/script>/);
  assert.ok(m,f+": embedded catalog");
  assert.deepEqual(JSON.parse(m[1]),catalog,f+": embedded catalog equals function-catalog.json");
}
const errors=[];
const vc=new VirtualConsole();vc.on("jsdomError",e=>errors.push(String(e)));
const dom=new JSDOM(read("mibr-menu-editor-nav-views-mockup.html"),{url:"https://localhost.local/index.html",runScripts:"dangerously",virtualConsole:vc,
  beforeParse(w){w.TextEncoder=TextEncoder;w.TextDecoder=TextDecoder;
    w.matchMedia=()=>({matches:false,addEventListener(){},removeEventListener(){}});w.scrollTo=()=>{};w.confirm=()=>true;}});
const w=dom.window,d=w.document;
const delay=ms=>new Promise(r=>setTimeout(r,ms));
const rows=()=>Array.from(d.querySelectorAll("#pv .pvl > .pr"));
const labels=()=>rows().map(x=>x.querySelector(".lbl").textContent);
async function main(){
  await delay(40);
  assert.deepEqual(errors,[],"startup errors");
  const main=labels();
  assert.equal(main.at(-1),"Connect","default menu preview: the Connect page closes the main level");
  assert.equal(main.at(-2),"Fahrzeugwerte","default menu preview: Fahrzeugwerte is the last main row before the Connect page");
  assert.equal(main.at(-3),"Version","after Version");
  rows().at(-2).dispatchEvent(new w.MouseEvent("click",{bubbles:true}));
  const page=labels();
  assert.ok(page.includes("Drehzahl: –")&&page.includes("Ladedruck (absolut): –")&&page.includes("Kühlmitteltemperatur: –"),"value rows show labels and dashes only");
  assert.ok(page.includes("Quelle: DSI  ·  keine Daten"),"status row");
  assert.equal(page.at(-1),"Min/Max zurücksetzen","action row last");
  assert.ok(!page.some(l=>/\d/.test(l.replace("(absolut)",""))),"no numbers in the preview: nothing invented");
  /* rows a later catalog moved to another page (registry `moves`): the catalog names old and new page; vacuous while no registry moves a row */
  const fs=require("fs"),cat=JSON.parse(fs.readFileSync(__dirname+"/function-catalog.json","utf8")),ids=new Set(cat.functions.map(f=>f.id));
  for(const f of cat.functions.filter(f=>f.moved)){
    assert.ok(f.moved.from&&f.moved.from!==f.parent&&ids.has(f.moved.from)&&ids.has(f.parent),"moved row "+f.id+": old and new page are catalog pages");
    assert.ok(f.moved.since>(f.since||1)-1&&f.moved.since<=cat.catalog,"moved row "+f.id+": moved in a known catalog");
  }
  console.log("P0.12 vehicle values page tests PASS");
}
main().catch(e=>{console.error(e);process.exit(1)});
