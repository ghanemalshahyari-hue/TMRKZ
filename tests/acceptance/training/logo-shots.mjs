import { chromium } from 'playwright-core';
const OUT='docs/evidence/logo-20261228/'; const B=process.env.MOVER_URL??'http://localhost:8088';
for (const [n,o] of [['edge',{channel:'msedge'}],['c105',{executablePath:'ops/local/.generated/chromium105/x/chrome-win/chrome.exe'}]]) {
  const b=await chromium.launch({headless:true,...o});
  for (const [t,w,h] of [['light',1440,860],['dark',1366,700],['light',390,800]]) {
    const c=await b.newContext({viewport:{width:w,height:h},locale:'ar'}); await c.addInitScript((x)=>localStorage.setItem('tmrkz-theme',x),t);
    const p=await c.newPage(); await p.goto(B+'/'); await p.waitForSelector(".tz-logo",{timeout:8000}).catch(()=>console.log("no logo")); await p.waitForTimeout(800);
    console.log(n,t,w,h, await p.evaluate(()=>[document.documentElement.scrollHeight-innerHeight, document.querySelector('link[rel=icon]').href, JSON.stringify(document.querySelector('.tm-card').getBoundingClientRect())]));
    await p.screenshot({path:`${OUT}${n}-${t}-${w}.png`}); await c.close();
  } await b.close(); }
