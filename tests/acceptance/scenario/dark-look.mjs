// ADR-165: the dark theme of «تنقل» and «موسوعة» on every page of TMRKZ: the shared colours, the contrast of every visible text,
// and no old graphite left. One sign-in, four pages at a time. Reads only; fictional environment (:8096).
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { mkdirSync } from 'node:fs';
import { audit } from '../lib/contrast.mjs';
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = process.env.OUT ?? 'docs/evidence/dark-20261231/'; mkdirSync(OUT, { recursive: true });
let failed = 0; const ok = (c, w, got = '') => (console.log((c ? 'PASS  ' : 'FAIL  ') + w + (c ? '' : ' — ' + String(got).slice(0, 900))), c || failed++);
const SHARED = { '--tz-bg': '#0e1319', '--tz-panel': '#171d25', '--tz-panel-2': '#1d252f', '--tz-line': '#2c3644', '--tz-text': '#e6e9ee', '--tz-muted': '#98a3b3', '--accent': '#c29a5b', '--green': '#62c590', '--orange': '#e3ae45', '--red': '#f1887f', '--blue': '#86b9ea' };
const VIEWS = (process.env.VIEWS ?? 'home,map,org,requests,review,calendar,stationing,restationing,stationingPolicy,workflow,forms,permissions,settings,audit,reports,docs').split(',');
const b = await launch(); const ctx = await newContext(b, { viewport: { width: 1440, height: 1000 } });
const first = await ctx.newPage(); first.setDefaultTimeout(30000);
await signInManual(first, 'p14.admin'); await first.waitForSelector('main#main');
await first.evaluate(() => localStorage.setItem('tmrkz-theme', 'dark')); await first.reload(); await first.waitForSelector('main#main');
const got = await first.evaluate((names) => Object.fromEntries(names.map((n) => [n, getComputedStyle(document.documentElement).getPropertyValue(n).trim()])), Object.keys(SHARED));
for (const [n, v] of Object.entries(SHARED)) ok(got[n] === v, `${n} is ${v}`, got[n]);
/** a surface whose red is clearly above its blue is what is left of the graphite (gold fills are lighter or more vivid) */
const warm = () => [...new Set([...document.querySelectorAll('body *')].filter((e) => e.checkVisibility?.() && !e.closest('canvas,svg,img')).map((e) => { const c = (getComputedStyle(e).backgroundColor.match(/[\d.]+/g) ?? []).map(Number); return c.length === 3 && c[0] < 75 && c[0] - c[2] > 3 && c[0] - c[2] < 14 ? `${e.tagName}.${e.className} rgb(${c})` : ''; }).filter(Boolean))].slice(0, 6);
const queue = [...VIEWS];
await Promise.all([1, 2, 3, 4].map(async () => {
  const p = await ctx.newPage(); p.setDefaultTimeout(30000);
  for (let v; (v = queue.shift());) {
    await p.goto(BASE + '/#' + v); await p.reload(); await p.waitForSelector('main#main'); await p.waitForTimeout(2500);
    await p.screenshot({ path: OUT + v + '.png' });
    const a = await p.evaluate(audit), w = await p.evaluate(warm);
    ok(!a.low.length && !a.brightPanels.length && !w.length, `${v}: ${a.measured} texts`, [...a.low, ...a.brightPanels.map((x) => 'bright ' + x), ...w.map((x) => 'warm ' + x)].join(' | '));
  }
}));
await b.close();
const c2 = await (await launch()), s = await (await newContext(c2, { viewport: { width: 1440, height: 900 } })).newPage(); s.setDefaultTimeout(30000);
await s.goto(BASE + '/'); await s.waitForSelector('.tm-card'); await s.evaluate(() => localStorage.setItem('tmrkz-theme', 'dark')); await s.reload(); await s.waitForSelector('.tm-card'); await s.waitForTimeout(800);
await s.screenshot({ path: OUT + 'signin.png' }); let a = await s.evaluate(audit); ok(!a.low.length, 'sign-in page', a.low.join(' | '));
await s.goto(BASE + '/api/v1/auth/oidc/start'); await s.waitForSelector('#kc-form-login');
if ((await s.evaluate(() => document.documentElement.getAttribute('data-theme'))) !== 'dark') await s.locator('#tm-theme').click();
await s.waitForTimeout(500); await s.screenshot({ path: OUT + 'identity.png' }); a = await s.evaluate(audit); ok(!a.low.length, 'identity sign-in page', a.low.join(' | '));
const ground = await s.evaluate(() => getComputedStyle(document.documentElement).getPropertyValue('--tm-ground').trim()); ok(ground === '#0e1319', 'identity sign-in page has the shared ground', ground);
await c2.close(); console.log(failed ? failed + ' FAILED' : 'ALL PASSED'); process.exit(failed ? 1 : 0);
