import { launch, newContext, signInManual, BASE } from '../lib/browser.mjs';
const b=await launch(); const O='docs/evidence/logo-20261228/';
for (let i=0;i<20;i++){ const r=await fetch(BASE+'/api/v1/auth/status').then(x=>x.ok,()=>false); if(r)break; await new Promise(r=>setTimeout(r,3000)); }
for (const [n,t,w,h] of [['light','light',1440,860],['dark','dark',1440,860],['phone','light',390,800]]) {
 const c=await newContext(b,{viewport:{width:w,height:h}}); await c.addInitScript((x)=>localStorage.setItem('tmrkz-theme',x),t);
 const p=await c.newPage(); p.on('pageerror',e=>console.log(e.message)); await signInManual(p,'p05.req'); await p.waitForTimeout(3000); await p.screenshot({path:O+'home-'+n+'.png'}); console.log(n,'ok'); await c.close(); }
await b.close();
