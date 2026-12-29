// Close-ups, the skipped level and the requests page as a person with units sees it (training environment only).
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('training environment only');
const { BASE, launch, newContext, signInManual, apiSession } = await import('../lib/browser.mjs');
const OUT = new URL('../../../docs/evidence/training-20261228/shots/', import.meta.url).pathname.replace(/^\/([A-Z]:)/, '$1');
const ids = JSON.parse(process.env.IDS);
const b = await launch();
const open = async (u) => { const p = await (await newContext(b, { viewport: { width: 1360, height: 850 }, deviceScaleFactor: 2 })).newPage(); await signInManual(p, u); return p; };
const go = async (p, h, w = 2800) => { await p.goto(BASE + '/#' + h); await p.reload(); await p.waitForSelector('main#main'); await p.waitForTimeout(w); };
const el = async (p, sel, n) => { try { await p.locator(sel).first().screenshot({ path: OUT + n + '.png', timeout: 5000 }); console.log('ok', n); } catch (e) { console.log('FAILED', n, e.message.split('\n')[0]); } };
const full = async (p, n) => { await p.screenshot({ path: OUT + n + '.png' }); console.log('ok', n); };
const safe = (n, f) => f().catch((e) => console.log('FAILED', n, e.message.split('\n')[0]));
let skipped;
await safe('skip-data', async () => {
  const rq = await apiSession('p05.req'), h1 = await apiSession('p06.h1');
  const list = (await rq.get('/restationing-requests')).body; const old = list.find((r) => r.state === 'ACTIVATED_PERMANENT');
  const c = (await rq.get('/restationing-requests/' + old.id)).body;
  const shift = (g) => ({ ...g, coordinates: g.coordinates.map((r) => r.map(([x, y]) => [x - 0.09, y])) });
  const made = await rq.post('/restationing-requests', { requestingUnitId: c.requestingUnit.id, purpose: 'RESTATIONING', content: { ...c.content, reason: 'نقل الشعبة إلى موقع أقرب', site: { geometry: shift(c.content.site.geometry), copiedFrom: null, shape: 'DRAWN' }, primary: shift(c.content.primary), alternative: shift(c.content.alternative) } });
  if (made.status !== 200) throw new Error(JSON.stringify(made.body)); skipped = made.body.id;
  for (const [s, path, body] of [[rq, 'submit', {}], [h1, 'decision', { decision: 'APPROVE', reason: 'موافق' }]]) { const r = await s.post(`/restationing-requests/${skipped}/${path}`, body); if (r.status !== 200) throw new Error(path + JSON.stringify(r.body)); }
});
await Promise.all([
  safe('both', async () => { const p = await open('p12.view'); await p.waitForTimeout(1500); await p.locator('a.tz-nav-item', { hasText: 'متابعة الطلبات' }).click(); await p.waitForTimeout(3500); await full(p, 'both-requests'); await p.locator('.tz-drawer-toggle').first().click(); await p.waitForTimeout(600); await full(p, 'both-requests-open'); }),
  safe('req', async () => { const p = await open('p05.req'); await p.waitForTimeout(1500); await el(p, 'header:has(a.tz-nav-item)', 'close-bar'); await go(p, 'restationing/' + ids.returned); await el(p, '.tz-context-body', 'close-returned');
    if (skipped) { await go(p, 'restationing/' + skipped); await full(p, 'skipped'); await el(p, '.tz-strip, .tz-route, [class*=route-strip]', 'close-skipped'); const h = p.getByText('السجل الكامل').first(); if (await h.count()) { await h.click(); await p.waitForTimeout(700); await full(p, 'skipped-history'); } }
    await go(p, 'restationing?filter=all'); await el(p, '.tz-drawer', 'close-list');
    await p.locator('[data-nav=RESTATIONING]').click(); await p.waitForTimeout(3500); await p.locator('[data-camp-pick]').nth(1).click().catch(() => {}); await p.waitForTimeout(900); await full(p, 'move-1'); await p.getByText('التالي').first().click(); await p.waitForTimeout(1800); await full(p, 'move-2'); }),
  safe('dec', async () => { const p = await open('p06.h1'); await go(p, 'restationing/' + ids.first); await el(p, '.rs-actions', 'close-decide'); await go(p, 'review'); await el(p, '[data-testid=approvals-decide]', 'close-approvals'); }),
]);
await b.close();
