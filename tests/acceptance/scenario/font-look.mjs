// The application's font and the name beside the mark (ADR-154), looked at on the fictional environment (:8096): the font really drawn,
// words cut off or pages wider than the window, and pictures. LABEL=before|after names the pictures.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { writeFileSync } from 'node:fs';
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const L = process.env.LABEL ?? 'after', OUT = `docs/evidence/font-20261230/${L}-`; const b = await launch(); const report = {};
const look = (p) => p.evaluate(() => {
  const cut = []; for (const e of document.querySelectorAll('header *, main *')) { if (e.children.length || !e.textContent.trim() || !e.getClientRects().length) continue; const c = getComputedStyle(e); if (e.scrollWidth > e.clientWidth + 1 && c.overflow !== 'visible' && c.display !== 'inline' && !/auto|scroll/.test(c.overflowX)) cut.push(e.textContent.trim().slice(0, 50)); }
  return { wide: document.documentElement.scrollWidth - innerWidth, top: document.querySelector('header')?.offsetHeight, cut };
});
const s = await (await newContext(b)).newPage(); await s.goto(BASE + '/'); await s.waitForTimeout(1500); await s.screenshot({ path: OUT + 'signin.png' });
await s.getByText('الدخول الآلي برقم الــــ U').click(); await s.locator('#username').waitFor(); await s.waitForTimeout(1200); await s.screenshot({ path: OUT + 'signin-auto.png' });
const pages = ['home', 'posture', 'siteSetup', 'restationing', 'org', 'accessInbox', 'permissions', 'settings', 'audit'];
const run = async (label, view, scheme) => { const c = await newContext(b, { viewport: view, colorScheme: scheme }); const p = await c.newPage(); await signInManual(p, 'p14.admin');
  if (scheme === 'dark') await p.evaluate(() => { document.documentElement.dataset.theme = 'dark'; });
  for (const h of pages) { await p.goto(BASE + '/#' + h); await p.waitForTimeout(1700); report[label + ' ' + h] = await look(p); if (label !== 'mid' || h === 'home') await p.screenshot({ path: `${OUT}${label}-${h}.png` }); }
  report[label + ' font'] = await p.evaluate(() => [...document.fonts].filter((f) => f.status === 'loaded').map((f) => f.family + ' ' + f.weight).join(', ')); };
await Promise.all([run('wide', { width: 1440, height: 900 }, 'light'), run('mid', { width: 1280, height: 720 }, 'light'), run('phone', { width: 390, height: 844 }, 'dark')]);
await b.close(); writeFileSync(OUT + 'report.json', JSON.stringify(report, null, 1));
for (const [k, v] of Object.entries(report)) console.log(k, typeof v === 'string' ? v : `wide=${v.wide} top=${v.top} cut=${v.cut.length} ${v.cut.slice(0, 5).join(' / ')}`);
