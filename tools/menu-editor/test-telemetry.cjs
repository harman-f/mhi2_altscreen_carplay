// Telemetry tab regression tests (format v0, experimental).
// npm install --no-save --no-package-lock jsdom@24 jszip@3
// node tools/menu-editor/test-telemetry.cjs
const fs=require("node:fs");
const path=require("node:path");
const assert=require("node:assert/strict");
const {TextEncoder,TextDecoder}=require("node:util");
const {JSDOM,VirtualConsole}=require("jsdom");
const JSZip=require("jszip");
const html=fs.readFileSync(path.join(__dirname,"mibr-menu-editor-nav-views-mockup.html"),"utf8");
const catalogFile=JSON.parse(fs.readFileSync(path.join(__dirname,"telemetry-catalog.json"),"utf8"));
const errors=[],downloads=[],cloudWrites=[];
const PASSWORD="s3cret-Pa55-w0rd",AUTHKEY="tskey-auth-EXAMPLE-0123856789";
const virtualConsole=new VirtualConsole();
virtualConsole.on("jsdomError",e=>errors.push(String(e)));
const dom=new JSDOM(html,{url:"https://localhost.local/index.html",runScripts:"dangerously",virtualConsole,
  beforeParse(w){
    w.TextEncoder=TextEncoder;w.TextDecoder=TextDecoder;
    w.matchMedia=()=>({matches:false,addEventListener(){},removeEventListener(){}});
    w.scrollTo=()=>{};w.confirm=()=>true;
    let uid=0;
    w.URL.createObjectURL=blob=>{const url="blob:test-"+(++uid);downloads.push({url,blob});return url};
    w.URL.revokeObjectURL=()=>{};
    const original=w.HTMLAnchorElement.prototype.click;
    w.HTMLAnchorElement.prototype.click=function(){if(this.download)return;return original.call(this)};
    // Stand-in for the shared cloud document "menu/current"; records every payload that would leave the browser.
    w.claude={use(name){
      if(name!=="db")return Promise.resolve(null);
      return Promise.resolve({doc(){return {set(payload){cloudWrites.push(JSON.parse(JSON.stringify(payload)));return Promise.resolve()},onSnapshot(cb){cb({exists:false})}}}});
    }};
  }
});
const w=dom.window,d=w.document,$=s=>d.querySelector(s),$$=s=>Array.from(d.querySelectorAll(s));
const click=s=>{assert.ok($(s),"Missing "+s);$(s).click()};
const set=(s,val,event="change")=>{const e=$(s);assert.ok(e,"Missing "+s);if(e.type==="checkbox")e.checked=!!val;else e.value=val;e.dispatchEvent(new w.Event(event,{bubbles:true}))};
const delay=ms=>new Promise(resolve=>setTimeout(resolve,ms));
const clone=x=>JSON.parse(JSON.stringify(x));
// jsdom objects live in another realm; compare plain copies.
const T=()=>clone(w.MIBR_telemetry.get()),D=()=>clone(w.MIBR_telemetry.defaults()),P=()=>clone(w.MIBR_project.capture());
const SD="/net/mmx/fs/sda0/mibr-telemetry";
const DEFAULT_ON=["fuel_level","range","odometer","speed","outside_temperature","consumption_long_term","ignition","locked","position"];
/* doors/tailgate: event-driven on the unit (canlisten), the interval is only the refresh */
const DOORS=["door_driver","door_codriver","door_rear_left","door_rear_right","tailgate"];
const FAST=["engine_speed","boost_pressure","lateral_acceleration","longitudinal_acceleration"];
function expectedSignals(){
  return catalogFile.signals.map(s=>DOORS.includes(s.key)?{key:s.key,enabled:true,interval_s:300}:
    {key:s.key,enabled:DEFAULT_ON.includes(s.key),interval_s:DEFAULT_ON.includes(s.key)?30:FAST.includes(s.key)?5:60});
}
function fillValid(){
  set("#tl-broker","100.64.0.10:1883","input");
  set("#tl-mqtt_password",PASSWORD,"input");
}
async function main(){
  await delay(40);
  assert.deepEqual(errors,[],"Startup errors");

  // --- catalog ---
  assert.equal(catalogFile.schema,"mibr-telemetry-catalog/1");
  assert.equal(catalogFile.signals.length,46);
  const keys=catalogFile.signals.map(s=>s.key);
  assert.equal(new Set(keys).size,keys.length,"Catalog keys are unique");
  const cats=new Set(catalogFile.categories.map(c=>c.id));
  for(const s of catalogFile.signals){
    assert.ok(cats.has(s.category),s.key+" category");
    assert.ok(["sensor","binary_sensor","device_tracker"].includes(s.ha_component),s.key+" component");
    assert.equal(s.status,"candidate",s.key+" status");
    assert.ok(s.de&&s.en,s.key+" names");
    assert.deepEqual(Object.keys(s).filter(k=>!["device_class"].includes(k)).sort(),["category","de","default_enabled","default_interval_s","en","ha_component","key","status","unit"].sort(),s.key+" fields");
  }
  assert.deepEqual(JSON.parse($("#telemetryCatalog").textContent),catalogFile,"Embedded catalog matches telemetry-catalog.json");
  assert.deepEqual(clone(w.MIBR_telemetry.catalog()),catalogFile);

  // --- tab and defaults ---
  assert.equal($$("#tabs button").length,5);
  assert.ok($('#tabs [data-t=telemetry]'),"Telemetry tab button");
  click('#tabs [data-t=telemetry]');
  assert.ok($("#telemetry-layer"),"Telemetry tab renders");
  assert.equal($('#tabs [data-t=telemetry]').textContent,"Telemetrie");
  assert.equal($$("#telemetry-layer tbody tr").length,46,"One row per catalog entry");
  const cfg=T();
  assert.deepEqual({...cfg,signals:undefined},{version:0,vehicle_id:"mib",vehicle_name:"MIB",tailnet_hostname:"",control_url:"",broker:"",mqtt_user:"mib-car",
    topic_prefix:"mib",discovery_prefix:"homeassistant",mock:true,interval_s:30,signals:undefined});
  assert.deepEqual(cfg.signals,expectedSignals(),"Catalog defaults");
  assert.equal($("#tl-mock").checked,true,"Mock default on");
  assert.equal($("#tl-interval_s").value,"30");
  assert.equal($("#tl-tailnet_hostname").placeholder,"mib-mib");
  assert.equal($("#tl-mqtt_password").type,"password");
  assert.equal($("#tl-tailscale_authkey").type,"password");
  assert.ok($("#tl-broker").parentNode.textContent.includes("100.64.0.10:1883"),"Broker hint");
  assert.equal($("#tl-en-speed").checked,true);assert.equal($("#tl-en-engine_speed").checked,false);
  assert.equal($("#tl-iv-engine_speed").value,"5");assert.equal($("#tl-iv-oil_level").value,"60");

  // --- validation errors (DE/EN), export blocked ---
  assert.equal($("#tl-export").disabled,true,"Export blocked without broker/password");
  const msgDe=$("#tl-issues").textContent;
  assert.ok(msgDe.includes("Broker")&&msgDe.includes("MQTT-Passwort"),"German errors: "+msgDe);
  click('#langSeg [data-l=en]');
  assert.ok($("#tl-issues").textContent.includes("MQTT password is missing"),"English errors");
  assert.equal($('#tabs [data-t=telemetry]').textContent,"Telemetry");
  click('#langSeg [data-l=de]');
  set("#tl-broker","nohostport","input");
  assert.ok(w.MIBR_telemetry.issues().some(i=>i.field==="broker"));
  for(const bad of ["host:0","host:65536","host:abc",":1883","host:1883:2","100.64.0.10"]){
    set("#tl-broker",bad,"input");
    assert.ok(w.MIBR_telemetry.issues().some(i=>i.field==="broker"),"broker "+bad);
  }
  for(const good of ["100.64.0.10:1883","broker.tailnet.ts.net:8883","mqtt:1"]){
    set("#tl-broker",good,"input");
    assert.ok(!w.MIBR_telemetry.issues().some(i=>i.field==="broker"),"broker "+good);
  }
  set("#tl-vehicle_id","Bad ID","input");
  assert.ok(w.MIBR_telemetry.issues().some(i=>i.field==="vehicle_id"),"slug check");
  set("#tl-vehicle_id","mib","input");
  set("#tl-control_url","ftp://x","input");
  assert.ok(w.MIBR_telemetry.issues().some(i=>i.field==="control_url"));
  set("#tl-control_url","","input");
  assert.throws(()=>w.MIBR_telemetry.exportFiles(),/Broker|MQTT/);
  // intervals are clamped to 5..3600 by the controls and rejected by the model
  set("#tl-iv-speed","2");assert.equal($("#tl-iv-speed").value,"5");
  set("#tl-iv-speed","99999");assert.equal($("#tl-iv-speed").value,"3600");
  set("#tl-iv-speed","30");
  set("#tl-interval_s","1");assert.equal(T().interval_s,5);
  set("#tl-interval_s","30");
  assert.throws(()=>w.MIBR_telemetry.validate({interval_s:4}),/Intervall/);
  assert.throws(()=>w.MIBR_telemetry.validate({signals:[{key:"speed",interval_s:3601}]}),/Intervall/);
  assert.throws(()=>w.MIBR_telemetry.validate({mock:"yes"}));
  assert.throws(()=>w.MIBR_telemetry.validate([]));

  // --- toggles persist into the project JSON ---
  fillValid();
  set("#tl-vehicle_name","Testwagen","input");
  set("#tl-en-fuel_level",false);
  set("#tl-en-oil_level",true);set("#tl-iv-oil_level","120");
  click('[data-tl-cat=temperature][data-tl-all=on]');
  click('[data-tl-cat=fuel][data-tl-all=off]');
  set("#tl-mock",false);
  await delay(250);
  const project=P();
  assert.equal(project.schema,"mibr-project/1");assert.equal(project.version,1);
  const sig=k=>project.telemetry.signals.find(s=>s.key===k);
  assert.equal(sig("fuel_level").enabled,false);
  assert.equal(sig("fuel_warning").enabled,false);assert.equal(sig("range").enabled,false);
  assert.equal(sig("oil_level").enabled,true);assert.equal(sig("oil_level").interval_s,120);
  for(const k of ["outside_temperature","coolant_temperature","oil_temperature","gearbox_oil_temperature"])assert.equal(sig(k).enabled,true,k);
  assert.equal(project.telemetry.mock,false);
  assert.equal(project.telemetry.vehicle_name,"Testwagen");
  assert.equal(project.telemetry.broker,"100.64.0.10:1883");
  const stored=JSON.parse(w.localStorage.getItem("mibr-project/1:autosave"));
  assert.deepEqual(stored.telemetry,project.telemetry,"Browser backup carries the telemetry object");
  // project survives an apply round trip and is re-rendered
  w.MIBR_project.apply(clone(project));
  assert.deepEqual(T(),project.telemetry);
  assert.equal($("#tl-en-oil_level").checked,true);assert.equal($("#tl-mock").checked,false);

  // --- export: telemetry.json deep-equal fixture ---
  const expectedSig=expectedSignals().map(s=>{
    if(["fuel_level","fuel_warning","range"].includes(s.key))s.enabled=false;
    if(s.key==="oil_level"){s.enabled=true;s.interval_s=120}
    if(["outside_temperature","coolant_temperature","oil_temperature","gearbox_oil_temperature"].includes(s.key))s.enabled=true;
    return s});
  const expected={schema:0,vehicle_id:"mib",vehicle_name:"Testwagen",tailnet_hostname:"mib-mib",control_url:"",
    state_dir:SD+"/state",authkey_file:SD+"/tailscale_authkey",broker:"100.64.0.10:1883",mqtt_user:"mib-car",
    mqtt_password_file:SD+"/mqtt_password",topic_prefix:"mib",discovery_prefix:"homeassistant",mock_interval_s:30,
    tsnet_log_file:SD+"/logs/tsnet.log",mock:false,signals:expectedSig};
  let files=w.MIBR_telemetry.exportFiles();
  assert.deepEqual(Array.from(files,f=>f.path),["mibr-telemetry/telemetry.json","mibr-telemetry/mqtt_password"],"No authkey file when empty");
  assert.deepEqual(JSON.parse(files[0].text),expected);
  assert.deepEqual(Object.keys(JSON.parse(files[0].text)),Object.keys(expected),"Field order");
  assert.equal(files[0].text.endsWith("}\n"),true);
  assert.equal(files[1].text,PASSWORD);
  assert.ok(!files[0].text.includes(PASSWORD),"telemetry.json holds no password");
  // authkey present -> third file; custom host/prefixes
  set("#tl-tailscale_authkey",AUTHKEY,"input");
  set("#tl-tailnet_hostname","my-car","input");
  set("#tl-control_url","https://hs.example.net","input");
  files=w.MIBR_telemetry.exportFiles();
  assert.deepEqual(Array.from(files,f=>f.path),["mibr-telemetry/telemetry.json","mibr-telemetry/mqtt_password","mibr-telemetry/tailscale_authkey"]);
  assert.equal(files[2].text,AUTHKEY);
  const j=JSON.parse(files[0].text);
  assert.equal(j.tailnet_hostname,"my-car");assert.equal(j.control_url,"https://hs.example.net");
  assert.ok(!files[0].text.includes(AUTHKEY));
  // ZIP via the button
  const before=downloads.length;
  click("#tl-export");
  assert.equal(downloads.length,before+1,"ZIP download started");
  const zipBytes=w.MIBR_telemetry.exportZip();
  const zip=await JSZip.loadAsync(zipBytes);
  assert.deepEqual(Array.from(Object.keys(zip.files)).sort(),["mibr-telemetry/mqtt_password","mibr-telemetry/tailscale_authkey","mibr-telemetry/telemetry.json"]);
  assert.equal(await zip.file("mibr-telemetry/mqtt_password").async("string"),PASSWORD);
  assert.deepEqual(JSON.parse(await zip.file("mibr-telemetry/telemetry.json").async("string")).signals.length,46);

  // --- secrets never reach project JSON, browser storage or the cloud payload ---
  w.MIBR_menu.set(w.MIBR_menu.get());   // forces a menu save + cloud write
  set("#tl-vehicle_name","Testwagen 2","input");
  await delay(1000);
  assert.ok(cloudWrites.length>0,"Cloud stub received writes");
  const everything=[JSON.stringify(P()),JSON.stringify(cloudWrites)];
  for(let i=0;i<w.localStorage.length;i++)everything.push(w.localStorage.key(i)+"="+w.localStorage.getItem(w.localStorage.key(i)));
  for(let i=0;i<w.sessionStorage.length;i++)everything.push(w.sessionStorage.getItem(w.sessionStorage.key(i)));
  for(const blob of everything){
    assert.ok(!blob.includes(PASSWORD),"password leaked");
    assert.ok(!blob.includes(AUTHKEY),"authkey leaked");
    assert.ok(!/mqtt_password|tailscale_authkey/.test(blob),"secret field names leaked");
  }
  assert.ok(cloudWrites.every(c=>!("telemetry" in c)&&!JSON.stringify(c).includes("100.64.0.10")),"Cloud sync carries the menu only");
  const saved=JSON.stringify(P());
  assert.ok(!saved.includes("secret"),"project has no secret fields");
  // a project file that smuggles secrets in: they are dropped
  const smuggled=clone(project);smuggled.telemetry.mqtt_password="LEAK1";smuggled.telemetry.tailscale_authkey="LEAK2";
  w.MIBR_project.apply(smuggled);
  assert.ok(!JSON.stringify(T()).includes("LEAK"),"Unknown/secret keys dropped on load");
  assert.equal($("#tl-mqtt_password").value,PASSWORD,"In-memory secret survives a project load untouched");

  // --- backward compatibility: old project without telemetry still loads ---
  const old=clone(project);delete old.telemetry;
  w.MIBR_project.apply(old);
  assert.deepEqual(T(),D(),"Missing telemetry -> defaults");
  // invalid telemetry in a project is rejected and leaves state intact
  const broken=clone(project);broken.telemetry.interval_s=1;
  assert.throws(()=>w.MIBR_project.apply(broken),/Intervall/);
  assert.deepEqual(T(),D());
  // unknown signal keys are ignored (forward compatibility)
  const fwd=clone(project);fwd.telemetry.signals.push({key:"future_signal",enabled:true,interval_s:10});
  w.MIBR_project.apply(fwd);
  assert.equal(T().signals.length,46);

  // --- reset ---
  click("#tl-reset");
  assert.deepEqual(T(),D());
  assert.deepEqual(errors,[],"Runtime errors");
  console.log("telemetry tests: PASS");
}
main().catch(e=>{console.error(e);process.exit(1)});
