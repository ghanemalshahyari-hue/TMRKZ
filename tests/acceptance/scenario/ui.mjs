// Helpers of the UI-only scenario: every action is a click, a key or the wheel. The page is read, never told what to do.
import { appendFileSync, mkdirSync } from 'node:fs';
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only: MOVER_URL=http://localhost:8096');
export const { BASE, PASSWORD, launch, newContext, signInManual } = await import('../lib/browser.mjs');
export const OUT = 'docs/evidence/scenario-20261228/';
mkdirSync(OUT, { recursive: true });
let seed = Number(process.env.SEED ?? 20261228) + [...process.argv[1]].reduce((a, c) => a + c.charCodeAt(0), 0);
export const rnd = () => { seed = (seed * 1103515245 + 12345) % 2147483648; return seed / 2147483648; };
export const pick = (l) => l[Math.floor(rnd() * l.length)];
export const between = (a, b) => a + rnd() * (b - a);
export const film = async (name) => {
  const b = await launch(); let failed = 0, n = 0;
  const ok = (c, what, extra = '') => { const line = { chain: name, ok: !!c, what, extra: String(extra).slice(0, 300) }; appendFileSync(OUT + 'results.jsonl', JSON.stringify(line) + '\n'); console.log(`${c ? 'PASS' : 'FAIL'}  ${what}${extra ? '  — ' + line.extra : ''}`); if (!c) failed++; return !!c; };
  const open = async (u, o = {}) => {
    const c = await newContext(b, { viewport: { width: 1440, height: 860 }, acceptDownloads: true, ...o }); const p = await c.newPage(); p.setDefaultTimeout(10000); p.who = u; p.trouble = []; p.on('crash', () => { p.trouble.push('crash: ' + p.url()); console.log('CRASH', u, p.url().replace(BASE, ''), new Date().toLocaleTimeString()); });
    p.on('pageerror', (e) => p.trouble.push('js: ' + e.message)); p.on('response', async (r) => { if (r.status() >= 400 && !(r.status() === 401 && r.url().endsWith('/me'))) p.trouble.push(r.status() + ' ' + r.request().method() + ' ' + r.url().replace(BASE, '') + ' ' + (await r.text().catch(() => '')).slice(0, 160)); });
    if (u) { await signInManual(p, u); await p.waitForTimeout(1200); } return p; };
  const shot = async (p, what) => { const f = `${name}-${String(++n).padStart(2, '0')}-${what}.png`; await p.screenshot({ path: OUT + f }); return f; };
  const nav = async (p, t) => { const top = p.locator('a.tz-nav-item', { hasText: t }); if (await top.count()) await top.first().click(); else { await p.getByTestId('more-button').click(); await p.getByTestId('more-menu').getByText(t, { exact: true }).click(); } await p.waitForTimeout(2000); };
  const reload = async (p, w = 2500) => { await p.reload(); await p.waitForSelector('main#main'); await p.waitForTimeout(w); };
  const scene = async (what, f) => { if (process.env.ONLY && !new RegExp(process.env.ONLY).test(what)) return; try { await f(); } catch (e) { ok(false, what + ' — توقف', e.message.split('\n').slice(0, 4).join(' | ')); for (const c of b.contexts()) for (const p of c.pages()) await p.screenshot({ path: `${OUT}fail-${name}-${what.replace(/\W+/g, '') || 'x'}-${p.who}.png` }).catch(() => 0); } for (const c of b.contexts()) { for (const p of c.pages()) if (p.trouble?.length) ok(false, `${what}: خطأ في الصفحة (${p.who})`, [...new Set(p.trouble)].join(' || ')); await c.close(); } };
  return { b, ok, open, shot, nav, reload, scene, done: async () => { await b.close(); console.log(failed ? failed + ' FAILED' : 'ALL PASSED'); process.exitCode = failed ? 1 : 0; } };
};
const map = `Array.from(document.querySelectorAll('div')).find((d) => d.tmrkzMap).tmrkzMap`;
/** where a place on the ground stands on the screen (read only) */
export const at = (p, lng, lat) => p.evaluate(`(()=>{const m=${map};const q=m.project([${lng},${lat}]);const r=m.getCanvas().getBoundingClientRect();return {x:r.left+q.x,y:r.top+q.y,l:r.left,t:r.top,r:r.right,b:r.bottom,z:m.getZoom()}})()`);
/** wheel and drag until every place is comfortably on the screen */
export const frame = async (p, pts, size = 0) => { for (let i = 0; i < 14; i++) { const q = []; for (const x of pts) q.push(await at(p, ...x)); const m = q[0], cx = (m.l + m.r) / 2, cy = (m.t + m.b) / 2; const ax = q.reduce((s, k) => s + k.x, 0) / q.length, ay = q.reduce((s, k) => s + k.y, 0) / q.length;
  const w = Math.max(...q.map((k) => k.x)) - Math.min(...q.map((k) => k.x)), h = Math.max(...q.map((k) => k.y)) - Math.min(...q.map((k) => k.y));
  if (Math.hypot(ax - cx, ay - cy) > 60) { const s = Math.min(1, 250 / Math.hypot(ax - cx, ay - cy)); await p.mouse.move(cx, cy); if (Math.hypot(ax - cx, ay - cy) > 900) { await p.mouse.wheel(0, 300); await p.waitForTimeout(700); continue; } await p.mouse.down(); await p.mouse.move(cx + (cx - ax) * s, cy + (cy - ay) * s, { steps: 8 }); await p.waitForTimeout(120); await p.mouse.up(); await p.waitForTimeout(500); continue; }
  if (w > (m.r - m.l) * .6 || h > (m.b - m.t) * .55) { await p.mouse.move(cx, cy); await p.mouse.wheel(0, 200); await p.waitForTimeout(700); continue; }
  if (size && Math.max(w, h) < size) { await p.mouse.move(cx, cy); await p.mouse.wheel(0, -250); await p.waitForTimeout(700); continue; } return; } };
export const click = async (p, q, wait = 700) => { await p.mouse.move(q.x - 25, q.y + 8); await p.mouse.move(q.x, q.y, { steps: 4 }); await p.mouse.click(q.x, q.y); await p.waitForTimeout(wait); };

/** On «إدارة الصلاحيات والوحدات»: the person is added to the unit, and the window that gives one more role is opened for them (ADR-144). */
export async function giveRole(p, login, unit) {
  const T = (i) => p.getByTestId(i);
  await p.locator('.aw-find input').fill(unit); await p.waitForTimeout(1500);
  await p.locator('.aw-hits [role=option]').filter({ has: p.locator('b', { hasText: unit }) }).first().click(); await T('aw-matrix').waitFor(); await p.waitForTimeout(1000);
  await T('add-user').click(); await T('add-user-search').fill(login); await p.keyboard.press('Enter'); await T('add-user-card').waitFor(); await T('add-user-save').click();
  const row = p.locator('tr.um-fresh', { hasText: login }); await row.waitFor(); await p.waitForTimeout(800);
  await row.getByTestId('aw-details').click(); await T('aw-edit-roles').click(); await T('permission-add').click(); await T('add-user-other').waitFor(); await p.waitForTimeout(700);
}
