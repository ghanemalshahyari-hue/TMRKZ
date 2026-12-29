import { film, OUT } from './ui.mjs'; import { writeFileSync } from 'node:fs';
const { ok, open, b, done } = await film('crawl');
const users = 'p01.new p02.access p03.final p04.sites p05.req p06.h1 p07.h2 p08.ops p09.fin p10.fyi p11.act p12.view p13.other p14.admin p16.branch t.admin t.approver t.auditor t.facilities t.limited t.manager t.requester t.requester2'.split(' ');
const inv = {}; const queue = [...users];
await Promise.all(Array.from({ length: 5 }, async () => { for (let u; (u = queue.shift());) { try {
  const p = await open(u); const links = new Set(await p.locator('header.tz-top a[href^="#"]').evaluateAll((l) => l.map((a) => a.getAttribute('href'))));
  const m = p.getByTestId('more-button'); if (await m.count() && await m.first().isVisible() && (await m.first().boundingBox()).x > 0 && !['p01.new', 'p16.branch'].includes(u)) { await m.first().click(); await p.waitForTimeout(300); for (const h of await p.getByTestId('more-menu').locator('a').evaluateAll((l) => l.map((a) => a.getAttribute('href')))) links.add(h); await p.keyboard.press('Escape'); }
  inv[u] = {};
  for (const h of links) { p.trouble.length = 0; if (!h?.startsWith('#')) continue; const top = p.locator(`header.tz-top a[href="${h}"]:visible`); if (!(await top.count())) { await m.first().click(); await p.waitForTimeout(200); } await p.locator(`header.tz-top a[href="${h}"]:visible, [data-testid=more-menu] a[href="${h}"]:visible`).first().click(); await p.waitForTimeout(1700);
    const s = await p.evaluate(() => { const t = document.querySelector('main')?.innerText ?? ''; return { title: document.title, chars: t.length, denied: !!document.querySelector('.permission-denied'), wide: document.documentElement.scrollWidth - innerWidth, bad: (t.match(/undefined|NaN|\[object|null|Invalid Date/g) ?? []).join() , latin: [...new Set(t.match(/[A-Za-z]{4,}/g) ?? [])].slice(0, 12) }; });
    inv[u][h] = s; if (p.trouble.length || s.denied || s.bad || s.chars < 30 || s.wide > 1) ok(false, `${u} ${h}`, JSON.stringify({ ...s, latin: undefined, trouble: p.trouble })); }
  ok(true, `${u}: ${Object.keys(inv[u]).length} صفحة`); await p.context().close(); } catch (e) { for (const c of b.contexts()) for (const q of c.pages()) if (q.who === u) await q.screenshot({ path: OUT + 'crawl-' + u + '.png' }); ok(false, u, e.message.replace(/\s+/g, ' ').slice(0, 700)); } } }));
writeFileSync(OUT + 'crawl.json', JSON.stringify(inv, null, 1)); await done();
