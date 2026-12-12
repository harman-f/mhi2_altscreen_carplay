// P0.13 language selection: browser language without a manual choice, stored choice wins, English fallback;
// ten languages in a select (Auto + de, en, fr, it, nl, pl, cs, sk, hu, sl).
// npm install --no-save --no-package-lock jsdom@24 jszip@3
// node tools/menu-editor/test-p13-lang.cjs
const fs=require("node:fs");
const path=require("node:path");
const assert=require("node:assert/strict");
const {TextEncoder,TextDecoder}=require("node:util");
const {JSDOM,VirtualConsole}=require("jsdom");
const KEYL="mibr-menu-editor/2:lang";
const FILES=["mibr-menu-editor.html","mibr-menu-editor-nav-views-mockup.html"];
const delay=ms=>new Promise(r=>setTimeout(r,ms));
function open(file,languages,stored){
  const errors=[],vc=new VirtualConsole();vc.on("jsdomError",e=>errors.push(String(e)));
  const dom=new JSDOM(fs.readFileSync(path.join(__dirname,file),"utf8"),{url:"https://localhost.local/index.html",runScripts:"dangerously",virtualConsole:vc,
    beforeParse(w){
      Object.defineProperty(w.navigator,"languages",{value:languages,configurable:true});
      if(stored)w.localStorage.setItem(KEYL,stored);
      w.TextEncoder=TextEncoder;w.TextDecoder=TextDecoder;
      w.matchMedia=()=>({matches:false,addEventListener(){},removeEventListener(){}});w.scrollTo=()=>{};w.confirm=()=>true;}});
  return {dom,errors};
}
const NAMES={de:"Deutsch",en:"English",fr:"Français",it:"Italiano",nl:"Nederlands",pl:"Polski",cs:"Čeština",sk:"Slovenčina",hu:"Magyar",sl:"Slovenščina"};
function choose(w,value){const sel=w.document.querySelector("#langSeg");sel.value=value;sel.dispatchEvent(new w.Event("change",{bubbles:true}))}
async function main(){
  for(const file of FILES){
    const cases=[
      [["de-AT","en"],null,"de"],[["en-US","de"],null,"en"],[["fr-FR","de-DE","en"],null,"fr"],
      [["fr-CH","de-CH"],null,"fr"],[["pl-PL"],null,"pl"],[["cs-CZ"],null,"cs"],[["sk"],null,"sk"],[["hu-HU"],null,"hu"],
      [["sl-SI"],null,"sl"],[["it-IT"],null,"it"],[["nl-BE"],null,"nl"],
      [["es-ES","es"],null,"en"],[["fr-FR","es"],null,"fr"],[[],null,"en"],[["de-DE"],"en","en"],[["en-US"],"de","de"],[["en-US"],"pl","pl"]];
    for(const [langs,stored,want] of cases){
      const {dom,errors}=open(file,langs,stored);
      await delay(30);
      const w=dom.window;
      assert.deepEqual(errors,[],file+": startup errors");
      assert.equal(w.document.documentElement.lang,want,file+": "+JSON.stringify(langs)+" stored="+stored);
      const sel=w.document.querySelector("#langSeg");
      assert.equal(sel.tagName,"SELECT",file+": language control is a select");
      assert.equal(sel.value,stored||"auto",file+": selected option");
      w.close();
    }
    // the select offers Auto and the ten languages, each in its own name
    {
      const {dom}=open(file,["en-US"],null);
      await delay(30);
      const sel=dom.window.document.querySelector("#langSeg");
      assert.deepEqual(Array.from(sel.options).map(o=>[o.value,o.textContent]),[["auto","Auto"]].concat(Object.entries(NAMES)),file+": options");
      assert.equal(sel.value,"auto",file+": Auto is the default");
      dom.window.close();
    }
    // Auto clears the stored choice and follows the browser again
    const {dom,errors}=open(file,["de-DE"],"en");
    await delay(30);
    const w=dom.window;
    assert.equal(w.document.documentElement.lang,"en");
    choose(w,"auto");
    assert.equal(w.localStorage.getItem(KEYL),null,file+": auto removes the stored choice");
    assert.equal(w.document.documentElement.lang,"de",file+": auto follows the browser");
    assert.equal(w.document.querySelector("#appTitle").textContent,file.includes("mockup")?"MIB-Konfigurator":"MIBR Menü-Editor");
    choose(w,"en");
    assert.equal(w.localStorage.getItem(KEYL),"en");
    assert.equal(w.document.documentElement.lang,"en");
    assert.equal(w.document.querySelector("#appTitle").textContent,file.includes("mockup")?"MIB configurator":"MIBR menu editor");
    // translated texts come from the embedded overlay
    choose(w,"fr");
    assert.equal(w.localStorage.getItem(KEYL),"fr");
    assert.equal(w.document.documentElement.lang,"fr");
    assert.match(w.document.querySelector("#undo").textContent,/Annuler/,file+": French UI text");
    assert.notEqual(w.document.querySelector("#save").textContent,"Save file");
    choose(w,"pl");
    assert.equal(w.document.documentElement.lang,"pl");
    assert.notEqual(w.document.querySelector("#undo").textContent,"Undo",file+": Polish UI text differs from English");
    assert.equal(w.document.querySelector("#langSeg").value,"pl");
    assert.deepEqual(errors,[],file+": language switching errors");
    w.close();
    // catalog texts, help and a missing language fall back to English
    for(const l of ["fr","sl","hu"]){
      const {dom:d2,errors:e2}=open(file,["en"],l);
      await delay(30);
      const w2=d2.window,doc=w2.document;
      const help=doc.querySelector('[data-t="help"]');
      if(help)help.click();
      assert.ok(doc.body.textContent.length>1000,file+": "+l+" renders");
      assert.deepEqual(e2,[],file+": "+l+" errors");
      w2.close();
    }
  }
  console.log("P0.13 language selection tests PASS");
}
main().catch(e=>{console.error(e);process.exit(1)});
