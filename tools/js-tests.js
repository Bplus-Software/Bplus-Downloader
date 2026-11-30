const vm=require('vm'),fs=require('fs');
const A='/home/sandbox/bpd/app/src/main/assets/';
function mk(host,cfgOn,fetchImpl){
  const store={};const sheets=[];
  const w={location:{hostname:host,pathname:'/watch',search:''},localStorage:{getItem:k=>store[k]||null,setItem:(k,v)=>store[k]=v},
   setInterval:()=>1,clearInterval(){},setTimeout:()=>1,MutationObserver:function(){this.observe=()=>{}},
   CSSStyleSheet:function(){this.cssRules=[];this.insertRule=function(c){if(c.indexOf('BAD')>=0)throw new Error('bad');this.cssRules.push(c)}},
   document:{documentElement:{},querySelectorAll:()=>[],querySelector:()=>null,adoptedStyleSheets:[]},
   Response:class{constructor(b,i){this.b=b;this.status=i.status;this.headers=i.headers;this.ok=true}},
   __bplusCfg:{on:()=>cfgOn,ytOn:()=>cfgOn,cosmetic:()=>JSON.stringify(['.a','.b','BAD(','.c']),yt:()=>JSON.stringify({version:7,fields:['adPlacements','playerAds'],selectors:['.x']})},
   fetch:fetchImpl};
  w.window=w;w.self=w;return {ctx:vm.createContext(w),w,sheets};
}
let fails=0;const ok=(c,m)=>{console.log((c?'PASS ':'FAIL ')+m);if(!c)fails++;};
(async()=>{
 // cosmetic: bad selector isolated
 let e=mk('example.com',true);vm.runInContext(fs.readFileSync(A+'cosmetic.js','utf8'),e.ctx);
 const sh=e.w.document.adoptedStyleSheets[0];
 ok(sh&&sh.cssRules.length>=2,'cosmetic adds rules ('+(sh&&sh.cssRules.length)+')');
 ok(e.w.__bplusCos.bad===1,'one bad selector isolated, others kept');
 e=mk('example.com',false);vm.runInContext(fs.readFileSync(A+'cosmetic.js','utf8'),e.ctx);
 ok(!e.w.__bplusCos,'paused site: cosmetic does nothing');
 // yt: fetch prune
 const body=JSON.stringify({videoDetails:{id:1},streamingData:{x:1},adPlacements:[1],playerAds:[2],keep:3});
 const mkRes=(txt,ct)=>({ok:true,status:200,statusText:'OK',headers:{get:()=>ct},clone(){return{text:async()=>txt}}});
 let y=mk('m.youtube.com',true,async(u)=>mkRes(body,'application/json'));
 vm.runInContext(fs.readFileSync(A+'yt_block.js','utf8'),y.ctx);
 ok(y.w.__bplusDiag.rules===7,'rules version read from bridge');
 let r=await y.w.fetch('https://m.youtube.com/youtubei/v1/player?key=1');
 let o=JSON.parse(r.b);
 ok(o.adPlacements===undefined&&o.playerAds===undefined&&o.keep===3&&o.videoDetails,'player response pruned, playback fields kept');
 ok(y.w.__bplusDiag.fetchStripped===2,'diag counts stripped');
 // untouched cases
 const orig=mkRes('{"foo":1,"adPlacements":[1]}','application/json');
 y=mk('m.youtube.com',true,async()=>orig);vm.runInContext(fs.readFileSync(A+'yt_block.js','utf8'),y.ctx);
 r=await y.w.fetch('https://m.youtube.com/youtubei/v1/player');ok(r===orig,'non-player JSON returned unchanged');
 const html=mkRes('<html>','text/html');y=mk('m.youtube.com',true,async()=>html);vm.runInContext(fs.readFileSync(A+'yt_block.js','utf8'),y.ctx);
 r=await y.w.fetch('https://m.youtube.com/youtubei/v1/player');ok(r===html,'non-JSON unchanged');
 const bad=mkRes('{broken','application/json');y=mk('m.youtube.com',true,async()=>bad);vm.runInContext(fs.readFileSync(A+'yt_block.js','utf8'),y.ctx);
 r=await y.w.fetch('https://m.youtube.com/youtubei/v1/player');ok(r===bad,'broken JSON unchanged');
 const clean=mkRes(JSON.stringify({videoDetails:{}}),'application/json');y=mk('m.youtube.com',true,async()=>clean);vm.runInContext(fs.readFileSync(A+'yt_block.js','utf8'),y.ctx);
 r=await y.w.fetch('https://m.youtube.com/youtubei/v1/player');ok(r===clean,'no ad fields: original response object returned');
 const other=mkRes(body,'application/json');y=mk('m.youtube.com',true,async()=>other);vm.runInContext(fs.readFileSync(A+'yt_block.js','utf8'),y.ctx);
 r=await y.w.fetch('https://m.youtube.com/youtubei/v1/browse');ok(r===other,'other endpoints untouched');
 y=mk('m.youtube.com',false,async()=>other);vm.runInContext(fs.readFileSync(A+'yt_block.js','utf8'),y.ctx);
 ok(!y.w.__bplusYt,'paused/off: yt script does not run');
 y=mk('m.youtube.com',true,async()=>{throw new Error('net')});vm.runInContext(fs.readFileSync(A+'yt_block.js','utf8'),y.ctx);
 let threw=false;try{await y.w.fetch('https://m.youtube.com/youtubei/v1/player')}catch(e){threw=true}
 ok(threw,'network errors still propagate unchanged');
 process.exit(fails?1:0);
})();
