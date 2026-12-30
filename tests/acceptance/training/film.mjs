// Step-by-step pictures for the training deck: each picture with the exact place of the control the person presses.
import { writeFileSync } from 'node:fs';
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('training environment only');
export const { BASE, PASSWORD, launch, newContext, signInManual, apiSession } = await import('../lib/browser.mjs');
const OUT = new URL('../../../docs/evidence/training-20261228/' + (process.env.FILM_SET ?? 'v4') + '/raw/', import.meta.url).pathname.replace(/^\/([A-Z]:)/, '$1');
/** the header's own buttons from the left: 0 account, 1 notifications, 2 help, 3 appearance, 4 search */
export const hdr = async (p, k) => [p.locator('.tz-avatar-btn'), p.getByRole('button', { name: /الإشعارات/ }), p.getByTestId('help-button'), p.getByTestId('theme-toggle'), p.locator('.tz-search')][k].first();
export const film = async (act) => {
  const b = await launch(); const log = {};
  const save = () => writeFileSync(OUT + act + '.json', JSON.stringify(log, null, 1));
  const open = async (u) => { const p = await (await newContext(b, { viewport: { width: 1360, height: 800 }, deviceScaleFactor: 2 })).newPage(); p.setDefaultTimeout(9000); if (u) { await signInManual(p, u); await p.waitForTimeout(2200); } return p; };
  const box = async (l) => { const r = await l.boundingBox(); return r && [r.x, r.y, r.width, r.height].map((v) => Math.round(v)); };
  /** picture `name`; `targets` = locators or [x,y,w,h] to mark */
  const shot = async (p, name, ...targets) => {
    const boxes = [];
    for (const t of targets) { if (Array.isArray(t)) boxes.push(t); else { const l = t.first(); await l.scrollIntoViewIfNeeded(); const r0 = await l.boundingBox(); if (r0 && r0.y + r0.height > 690 && r0.height < 500) await l.evaluate((e) => e.scrollIntoView({ block: 'center' })); await p.waitForTimeout(200); boxes.push(await box(l)); } }
    const n = act + '-' + name; await p.screenshot({ path: OUT + n + '.png' }); log[n] = { boxes }; save(); console.log(n, JSON.stringify(boxes));
  };
  /** picture with the control marked, then press it */
  const tap = async (p, name, l, wait = 900) => { await shot(p, name, l); await l.first().click(); await p.waitForTimeout(wait); };
  const type = async (p, name, l, text) => { await l.first().click(); await l.first().fill(text); await p.waitForTimeout(300); await shot(p, name, l); };
  const go = async (p, h, w = 2500) => { await p.goto(BASE + '/#' + h); await p.reload(); await p.waitForSelector('main#main'); await p.waitForTimeout(w); };
  const nav = (p, t) => p.locator('a.tz-nav-item', { hasText: t });
  const scene = async (n, f) => { try { await f(); } catch (e) { console.log('FAILED', n, e.message.split('\n').slice(0, 3).join(' | ')); } };
  return { b, open, shot, tap, type, go, nav, scene, box, save, done: () => b.close() };
};
