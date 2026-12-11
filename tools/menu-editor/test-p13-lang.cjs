// P0.13 language selection: browser language without a manual choice, stored choice wins, English fallback.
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
async function main(){
  for(const file of FILES){
    const cases=[
      [["de-AT","en"],null,"de"],[["en-US","de"],null,"en"],[["fr-FR","de-DE","en"],null,"de"],
      [["fr-FR","es"],null,"en"],[[],null,"en"],[["de-DE"],"en","en"],[["en-US"],"de","de"]];
    for(const [langs,stored,want] of cases){
      const {dom,errors}=open(file,langs,stored);
      await delay(30);
      const w=dom.window;
      assert.deepEqual(errors,[],file+": startup errors");
      assert.equal(w.document.documentElement.lang,want,file+": "+JSON.stringify(langs)+" stored="+stored);
      assert.equal(w.document.querySelector("#langSeg .on").dataset.l,stored||"auto",file+": active segment");
      w.close();
    }
    // Auto clears the stored choice and follows the browser again
    const {dom}=open(file,["de-DE"],"en");
    await delay(30);
    const w=dom.window,seg=w.document.querySelector("#langSeg");
    assert.equal(w.document.documentElement.lang,"en");
    seg.querySelector('[data-l="auto"]').click();
    assert.equal(w.localStorage.getItem(KEYL),null,file+": auto removes the stored choice");
    assert.equal(w.document.documentElement.lang,"de",file+": auto follows the browser");
    seg.querySelector('[data-l="en"]').click();
    assert.equal(w.localStorage.getItem(KEYL),"en");
    assert.equal(w.document.documentElement.lang,"en");
    w.close();
  }
  console.log("P0.13 language selection tests PASS");
}
main().catch(e=>{console.error(e);process.exit(1)});
