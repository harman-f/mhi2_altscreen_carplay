// P0.12 vehicle values page and the catalog-11 menu structure: embedded catalogs equal function-catalog.json, the standard menu has
// the six main entries (CarPlay, Navigation, Connect, Netzwerk, Fahrzeug, System), "Fahrzeugwerte" sits on the Fahrzeug page, the menu
// preview opens the page with labels and dashes only (no invented values). The three menu tabs of the editor (MIBR main menu,
// Connect long-press menu, extensions of native Skoda menus) cover every catalog row exactly once, with defaults and values.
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
assert.ok(entry&&entry.kind==="fixedpage"&&entry.parent==="vehicle_page"&&entry.since===7,"vehicle.values: fixed page on the Fahrzeug page, since 7");
assert.equal(entry.de,"Fahrzeugwerte");assert.equal(entry.en,"Vehicle values");
const std=read("standard-menu.txt").split("\n").filter(Boolean);
assert.equal(std[1],"catalog=11");
const mainLevel=std.filter(l=>l.split("\t")[1]==="root").map(l=>l.split("\t")[0]);
assert.deepEqual(mainLevel,["carplay_cp","nav_main","connect","network","vehicle_page","advanced"],"standard menu: six main entries CarPlay, Navigation, Connect, Netzwerk, Fahrzeug, System");
const under=(id,page)=>{const parentOf={};catalog.functions.forEach(f=>{parentOf[f.id]=f.parent});for(let p=id;p&&p!=="root";p=parentOf[p])if(p===page)return true;return false};
assert.ok(under("vehicle.values","vehicle_page"),"Fahrzeugwerte is below the Fahrzeug page");
assert.ok(under("vehicle.arrow_jump","vehicle_page")&&catalog.functions.find(f=>f.id==="vehicle.arrow_jump").kind==="toggle","arrow jump switch row is on the Fahrzeug page");
for(const f of ["mibr-menu-editor.html","mibr-menu-editor-nav-views-mockup.html"]){
  const m=read(f).match(/<script type="application\/json" id="catalogData">([\s\S]*?)<\/script>/);
  assert.ok(m,f+": embedded catalog");
  assert.deepEqual(JSON.parse(m[1]),catalog,f+": embedded catalog equals function-catalog.json");
}
const rowMeta=JSON.parse(read("row-meta.json"));
{
  const m=read("mibr-menu-editor-nav-views-mockup.html").match(/<script type="application\/json" id="rowMeta">([\s\S]*?)<\/script>/);
  assert.ok(m,"embedded row meta");assert.deepEqual(JSON.parse(m[1]),rowMeta,"embedded row meta equals row-meta.json");
  assert.deepEqual(rowMeta.rows.map(r=>r.id),catalog.functions.map(f=>f.id),"row meta lists every catalog row in catalog order");
  const tabs={main:0,connect:0,native:0};rowMeta.rows.forEach(r=>{tabs[r.tab]++});
  assert.deepEqual(tabs,{main:119,connect:22,native:16},"rows per tab");
  const tabOf=Object.fromEntries(rowMeta.rows.map(r=>[r.id,r.tab]));
  for(const id of ["connect","connect.pin","connect.section.server","connect.section.kontingente","connect.section.diagnose","traffic.today","diag.here","connect.status.error"])assert.equal(tabOf[id],"connect",id+" in the Connect tab");
  for(const id of ["popups","network.popup_internet","network.popup_sim_inserted","network.popup_sim_dataonly","network.popup_sim_sap","network.popup_carplay_media","network.popup_bt_audio_quality","network.sim_mode_on_carplay","network.wlansim","network.lteopen","nav.fuelprices","fuel.type","google.earth","google.streetview","streetview.radius","nav.destinations_ha"])assert.equal(tabOf[id],"native",id+" in the native-menu tab");
  for(const id of ["carplay_cp","cp.zoom","cp.fps","maxFPS","cp.phone","telemetry","vehicle.values","version","navi.quick"])assert.equal(tabOf[id],"main",id+" in the main-menu tab");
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
  assert.deepEqual(main,["CarPlay","Navigation","Connect","Netzwerk","Fahrzeug","System"],"default menu preview: the six main entries");
  rows().find(x=>x.querySelector(".lbl").textContent==="Fahrzeug").dispatchEvent(new w.MouseEvent("click",{bubbles:true}));
  assert.ok(labels().includes("Fahrzeugwerte"),"Fahrzeug page holds Fahrzeugwerte");
  rows().find(x=>x.querySelector(".lbl").textContent==="Fahrzeugwerte").dispatchEvent(new w.MouseEvent("click",{bubbles:true}));
  const page=labels();
  assert.ok(page.includes("Drehzahl: –")&&page.includes("Ladedruck (absolut): –")&&page.includes("Kühlmitteltemperatur: –"),"value rows show labels and dashes only");
  assert.ok(page.includes("Quelle: DSI  ·  keine Daten"),"status row");
  assert.equal(page.at(-1),"Min/Max zurücksetzen","action row last");
  assert.ok(!page.some(l=>/\d/.test(l.replace("(absolut)",""))),"no numbers in the preview: nothing invented");
  /* rows a later catalog moved to another page (registry `moves`): the catalog names old and new page; vacuous while no registry moves a row */
  const fs=require("fs"),cat=JSON.parse(fs.readFileSync(__dirname+"/function-catalog.json","utf8")),ids=new Set(cat.functions.map(f=>f.id));
  for(const f of cat.functions.filter(f=>f.moved)){
    assert.ok(f.moved.from&&f.moved.from!==f.parent&&(f.moved.from==="root"||ids.has(f.moved.from))&&(f.parent==="root"||ids.has(f.parent)),"moved row "+f.id+": old and new page are catalog pages or the main level");
    assert.ok(f.moved.since>(f.since||1)-1&&f.moved.since<=cat.catalog,"moved row "+f.id+": moved in a known catalog");
  }
  await tabs();
  assert.deepEqual(errors,[],"no runtime errors");
  console.log("P0.12 vehicle values page and menu tab tests PASS");
}
/* ---- the three menu tabs at the top of the menu editor ---- */
async function tabs(){
  const $=s=>d.querySelector(s),$$=s=>Array.from(d.querySelectorAll(s));
  const click=s=>{assert.ok($(s),"missing "+s);$(s).click()};
  const treeIds=()=>$$("#tree .row").map(r=>r.dataset.id);
  const tableIds=()=>$$("#rowTable tbody tr").map(r=>r.dataset.id);
  const cell=(id,n)=>$('#rowTable tr[data-id="'+id+'"]').children[n].textContent;
  const ctl=id=>$('#rowTable [data-rt-ctl="'+id+'"]');
  const fire=(e,v)=>{if(e.type==="checkbox")e.checked=v;else e.value=v;e.dispatchEvent(new w.Event("change",{bubbles:true}))};
  click('#tabs [data-t=menu]');
  assert.deepEqual($$("#menuSel button").map(b=>b.dataset.mt),["main","connect","native"],"three menu tabs");
  assert.deepEqual($$("#menuSel button").map(b=>b.firstChild.textContent),["MIBR-Hauptmenü","Connect-Langdruckmenü","Erweiterungen nativer Skoda-Menüs"]);
  assert.ok(d.documentElement.contains($("#menuWorkspaceControls #menuSel")),"tabs are part of the menu workspace at the top");
  assert.match($("#menuSelInfo").textContent,/sechs Einträge CarPlay, Navigation, Connect, Netzwerk, Fahrzeug und System/);
  // every catalog row is in exactly one tab
  const seen={};
  for(const t of ["main","connect","native"]){
    click("#menuSel [data-mt="+t+"]");
    assert.equal($("#menuSel .on").dataset.mt,t);
    for(const id of tableIds()){assert.ok(!seen[id],id+" listed in two tabs ("+seen[id]+", "+t+")");seen[id]=t}
  }
  assert.deepEqual(Object.keys(seen).sort(),catalog.functions.map(f=>f.id).sort(),"every catalog row is in one tab");
  // tab 1: six entries; Connect is an entry only (its rows are in tab 2); native rows are not listed
  click("#menuSel [data-mt=main]");
  assert.equal(tableIds().length,119);
  let ids=treeIds();
  for(const e of ["carplay_cp","nav_main","connect","network","vehicle_page","advanced"])assert.ok(ids.includes(e),"main tab shows "+e);
  assert.ok(!ids.includes("connect.pin")&&!ids.includes("popups")&&!ids.includes("network.wlansim")&&!ids.includes("nav.fuelprices"),"rows of the other tabs are not in the main tree");
  assert.ok($('#tree .row[data-id=connect]').classList.contains("ctx"),"Connect entry is context here");
  // renamed rows
  assert.equal(cell("cp.zoom",0).startsWith("Drehrad-Zoom im Cockpit"),true);
  assert.equal(cell("cp.fps",0).startsWith("FPS Hauptdisplay (Wireless)"),true);
  assert.equal(cell("maxFPS",0).startsWith("FPS Virtual Cockpit"),true);
  assert.match(cell("cp.phone",3),/Fahrzeug \(vehicle\)/,"cockpit phone default");
  assert.match(cell("cp.phone",2),/Fahrzeug \(vehicle\) \/ CarPlay \(carplay\)/);
  assert.match(cell("cp.phone",4),/options\.conf: cockpit_phone_mode/);
  {const c=ctl("cp.phone");assert.equal(c.value,"vehicle");fire(c,"carplay");assert.equal(w.MIBR_system.get().options.cockpitPhone,"carplay","table edit flows into the project");assert.equal(ctl("cp.phone").value,"carplay");fire(ctl("cp.phone"),"vehicle")}
  // tab 2: Connect page with its three sections
  click("#menuSel [data-mt=connect]");
  assert.equal(tableIds().length,22);
  ids=treeIds();
  for(const id of ["connect","connect.section.server","connect.local_server","connect.pin","connect.section.kontingente","traffic.today","connect.section.diagnose","diag.here","connect.restart_hint"])assert.ok(ids.includes(id),"connect tab shows "+id);
  assert.ok(!ids.includes("network.popup_internet")&&!ids.includes("telemetry"),"no rows of other tabs");
  assert.equal(cell("connect.pin",3),"1234","PIN default");
  assert.match(cell("connect.pin",4),/options\.conf: connect_pin/);
  assert.match(cell("connect.pin",2),/4\u20138 Ziffern/);
  assert.equal(ctl("connect.pin").value,"1234");
  fire(ctl("connect.pin"),"4711");assert.equal(w.MIBR_system.get().options.connectPin,"4711");
  fire(ctl("connect.pin"),"12");assert.equal(w.MIBR_system.get().options.connectPin,"4711","invalid PIN rejected, value kept");
  assert.equal(ctl("connect.pin").value,"4711");
  fire(ctl("connect.pin"),"1234");
  // tab 3: extensions of native menus, with the hosting pages dimmed
  click("#menuSel [data-mt=native]");
  assert.equal(tableIds().length,16);
  assert.match($("#menuSelInfo").textContent,/Netzwerk-Menü die Gruppe Pop-ups/);
  ids=treeIds();
  for(const id of ["nav_main","network","popups","network.popup_internet","network.popup_sim_inserted","network.popup_sim_dataonly","network.popup_sim_sap","network.popup_carplay_media","network.popup_bt_audio_quality","network.sim_mode_on_carplay","network.wlansim","nav.fuelprices","fuel.type","google.earth","google.streetview","streetview.radius","nav.destinations_ha"])assert.ok(ids.includes(id),"native tab shows "+id);
  assert.ok($("#tree .row[data-id=network]").classList.contains("ctx")&&$("#tree .row[data-id=nav_main]").classList.contains("ctx"),"hosts are context rows");
  assert.ok(!ids.includes("telemetry")&&!ids.includes("navigation.surface")&&!ids.includes("connect.pin"));
  const defs={"network.popup_internet":"Fragen (ask)","network.popup_sim_inserted":"Anzeigen (show)","network.popup_sim_dataonly":"Anzeigen (show)","network.popup_sim_sap":"Anzeigen (show)","network.popup_carplay_media":"Anzeigen (show)","network.popup_bt_audio_quality":"Anzeigen (show)","network.sim_mode_on_carplay":"wie Werk (stock)","nav.destinations_ha":"Aus (off)","google.streetview":"Aus (off)","nav.fuelprices":"Aus (off)","google.earth":"Aus (off)","fuel.type":"E10 (e10)","streetview.radius":"150 m (150)"};
  for(const [id,def] of Object.entries(defs))assert.equal(cell(id,3),def,"default of "+id);
  assert.match(cell("network.popup_internet",4),/features\/popup-internet\.conf \(popup_internet\)/);
  assert.match(cell("nav.destinations_ha",4),/options\.conf: nav_destinations_ha/);
  assert.match(cell("network.sim_mode_on_carplay",2),/wie Werk \(stock\) \/ Telefonie behalten \(keep\)/);
  assert.match(cell("network.popup_sim_sap",6),/Netzwerk > Pop-ups/,"place in the menu");
  fire(ctl("network.popup_internet"),"deny");assert.equal(w.MIBR_system.get().switches.popupInternet,"deny");
  fire(ctl("network.sim_mode_on_carplay"),"keep");assert.equal(w.MIBR_system.get().switches.simModeOnCarplay,"keep");
  assert.equal($("#sys-switches-popupInternet").value,"deny","the System (Einheit) form follows");
  fire(ctl("nav.destinations_ha"),true);assert.equal(w.MIBR_system.get().options.navDestinationsHa,true);
  assert.equal(w.MIBR_project.sdFiles("20260101T000000Z-00000000").find(f=>f.path.endsWith("popup-internet.conf")).text,"MIBR_POPUP_INTERNET/1\nrevision=1\nvalue=deny\n");
  w.MIBR_system.set({options:{},keys:{},switches:{}});
  assert.equal(w.MIBR_system.get().switches.popupInternet,"ask","reset to defaults");
  click("#menuSel [data-mt=main]");
  // build id
  assert.match(w.MIBR_BUILD_ID,/^1\.5\.0-beta\.27\+wireless10\.2 \/ catalog 11$/);
  assert.ok($("#buildId").textContent.includes(w.MIBR_BUILD_ID),"build id in the page header");
  assert.ok(w.MIBR_BUILD_ID.endsWith("catalog "+catalog.catalog),"build id names the catalog");
}
main().catch(e=>{console.error(e);process.exit(1)});
