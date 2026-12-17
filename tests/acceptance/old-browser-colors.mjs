// The cards keep their background in the browser the VM's users have (Edge 105, no color-mix(); ADR-136). Looks only, changes nothing.
//   BASE=http://localhost:8099 SESSION=<session> CHROMIUM=<a Chromium 105 chrome.exe> OUT=<folder> node tests/acceptance/old-browser-colors.mjs
import { chromium } from 'playwright-core';
import { mkdirSync } from 'node:fs';

const { BASE = 'http://localhost:8088', SESSION, CHROMIUM, OUT, THEME = 'light', TAG = 'after' } = process.env;
if (OUT) mkdirSync(OUT, { recursive: true });
const browser = await chromium.launch({ executablePath: CHROMIUM, headless: true, args: ['--use-gl=swiftshader', '--ignore-gpu-blocklist', '--enable-webgl'] });
console.log('browser', browser.version());
const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'ar' });
await context.addCookies([{ name: 'MOVER_SESSION', value: SESSION, url: BASE }]);
await context.addInitScript((t) => localStorage.setItem('tmrkz-theme', t), THEME);
const page = await context.newPage();
let failed = 0;
const alpha = (c) => (c === 'transparent' ? 0 : Number(/rgba\([^)]*,\s*([\d.]+)\)/.exec(c)?.[1] ?? 1));
const pages = [
  ['posture', ['.tz-posture-rail, .pos-rail, [data-testid="posture-rail"]', '[data-testid="posture-layers"], .pos-layers']],
  ['home', []], ['org', []], ['restationing', []], ['settings', []], ['access', []],
];
for (const [hash] of pages) {
  await page.goto(BASE + '/#' + hash);
  await page.reload();
  await page.waitForTimeout(6000);
  // every element whose stylesheet asks for a mixed background must paint one
  const found = await page.evaluate(() => {
    const rules = [];
    const read = (list) => {
      for (const r of list) {
        if (r.cssRules && r.type !== 1) read(r.cssRules);
        if (r.type === 1 && /color-mix|--mix-/.test(r.cssText) && /background(-color)?:[^;]*(color-mix|--mix-)/.test(r.cssText)) rules.push(r.selectorText);
      }
    };
    for (const s of document.styleSheets) try { read(s.cssRules); } catch { /* another origin */ }
    const out = [];
    for (const sel of new Set(rules)) {
      if (/:(hover|focus|active|before|after)|::/.test(sel)) continue;
      for (const el of document.querySelectorAll(sel)) {
        const box = el.getBoundingClientRect();
        if (box.width < 4 || box.height < 4) continue;
        const c = getComputedStyle(el);
        out.push({ sel: sel.slice(0, 70), bg: c.backgroundColor, image: c.backgroundImage !== 'none', w: Math.round(box.width), h: Math.round(box.height) });
        break;
      }
    }
    return { mix: CSS.supports('color', 'color-mix(in srgb, red, red)'), out };
  });
  const clear = found.out.filter((x) => alpha(x.bg) === 0 && !x.image);
  console.log(`${hash}: ${found.out.length} mixed backgrounds on screen, transparent: ${clear.length}; color-mix known: ${found.mix}`);
  for (const c of clear) console.log('   transparent', JSON.stringify(c));
  failed += clear.length;
  if (OUT) await page.screenshot({ path: `${OUT}/${TAG}-${hash}-${THEME}.png` });
}
await browser.close();
console.log(failed ? `FAILED: ${failed} backgrounds missing` : 'all backgrounds painted');
process.exitCode = failed ? 1 : 0;
