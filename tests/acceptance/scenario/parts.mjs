// «أجزاء المناطق» and «مسافة الأمان» (ADR-148, ADR-149), pressed through on the fictional environment (:8096). STEP=parts|distance|host runs one of the three.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/parts-20261229/', ONLY = process.env.STEP ?? '';
const b = await launch();
let failed = 0;
const errors = [];
const ok = (c, what, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + what + (c ? '' : ' — ' + got)), c || failed++);
const open = async (who, o = {}) => {
  const p = await (await newContext(b, { viewport: { width: 1440, height: 900 }, ...o })).newPage();
  p.setDefaultTimeout(9000); p.on('pageerror', (e) => errors.push(e.message));
  await signInManual(p, who); await p.waitForTimeout(800); return p;
};
const shot = (p, w) => p.screenshot({ path: `${OUT}${w}.png` });
const step = async (name, p, f) => { console.log(name); try { await f(); } catch (e) { ok(false, name, e.message.split('\n')[0]); await shot(p, 'x-' + name.replace(/\W+/g, '').slice(0, 12)); } };
const T = (p, i) => p.getByTestId(i);
const get = (p, u) => p.evaluate((x) => fetch('/api/v1' + x).then((r) => r.json()), u);
const idOf = async (p, name) => (await get(p, '/organizations/search?q=' + encodeURIComponent(name)))[0].id;
const unitPage = async (p, name) => { await p.goto(BASE + '/#org/' + (await idOf(p, name))); await p.locator('.org-identity h2', { hasText: name }).waitFor(); await p.waitForTimeout(600); };
const divide = async (p, name) => { await unitPage(p, name); await T(p, 'lp-open').first().click(); await T(p, 'lp-dialog').waitFor(); await p.waitForTimeout(1500); };
/** Points of the parts map, as a share of its width and height from the middle: one is a press, two are a pull. */
const hand = async (p, ...pts) => { const c = await T(p, 'lp-map').locator('canvas').boundingBox(), at = ([x, y]) => [c.x + c.width * (0.5 + x), c.y + c.height * (0.5 + y)];
  await p.mouse.move(...at(pts[0])); await p.mouse.down(); if (pts[1]) await p.mouse.move(...at(pts[1]), { steps: 8 }); if (pts[2]) await shot(p, pts[2]); await p.mouse.up(); await p.waitForTimeout(900); };
const pieces = (p) => T(p, 'lp-pieces').locator('li').count();
const unit = (p, name) => T(p, 'lp-unit').filter({ hasText: name }).first().click();
const tool = (p, k) => p.locator(`[data-tool=${k}]`).click();
const clean = async (p) => { while (await p.locator('[data-testid=lp-part] button', { hasText: 'إنهاء' }).count()) { const k = await T(p, 'lp-part').count(); await p.locator('[data-testid=lp-part] button', { hasText: 'إنهاء' }).first().click(); await p.getByLabel('سبب الإنهاء').fill('تنظيف التجربة'); await p.getByText('أنهِ الجزء').click(); await p.waitForFunction((x) => document.querySelectorAll('[data-testid=lp-part]').length < x, k); await p.waitForTimeout(300); } };
const MAIN = 'القيادة الرئيسية أ', MOVES = 'شعبة أ5';

if (!ONLY || ONLY === 'parts') {
  const o = await open('p08.ops');
  await step('the camp is cut', o, async () => {
    await divide(o, MAIN); await clean(o); await shot(o, '01-open');
    await hand(o, [-0.4, 0.02], [0.4, -0.04], '02-cutting'); ok(await pieces(o) === 2, 'one pull cuts the land in two', String(await pieces(o))); await shot(o, '03-two');
    await hand(o, [0.03, -0.42], [-0.01, 0]); ok(await pieces(o) === 3, 'a second one cuts only the piece it crosses', String(await pieces(o)));
    await tool(o, 'CIRCLE'); await hand(o, [0, 0.2], [0.05, 0.2], '04-circle'); ok(await pieces(o) === 4, 'a circle is cut out of its piece', String(await pieces(o)));
    await T(o, 'lp-undo').click(); ok(await pieces(o) === 3, 'and taken back');
    await tool(o, 'CUT'); await hand(o, [-0.48, -0.48], [-0.47, 0.4]); ok(await pieces(o) === 3, 'a line beside the land cuts nothing'); await o.waitForTimeout(300);
    const l = await T(o, 'lp-unit').allInnerTexts(); console.log('        ' + l.slice(0, 8).join(' | ')); ok(l.length > 1, 'its own units are listed');
    await unit(o, MOVES); await unit(o, l.find((x) => !x.includes(MOVES))); await o.waitForTimeout(600); await shot(o, '05-given'); ok((await T(o, 'lp-save').innerText()).includes('الجزأين'), 'two presses gave two pieces', await T(o, 'lp-save').innerText());
    while (await pieces(o).catch(() => 0) > 1 && await T(o, 'lp-undo').isEnabled()) await T(o, 'lp-undo').click();
    await o.locator('[data-equal="4"]').click(); await o.waitForTimeout(800); ok(await pieces(o) === 4, 'four equal pieces with one press'); console.log('        ' + (await T(o, 'lp-pieces').locator('small').allInnerTexts()).join(' | '));
    await unit(o, MOVES); await o.waitForTimeout(600); await shot(o, '06-equal'); await T(o, 'lp-save').click(); await T(o, 'lp-part').waitFor(); await o.waitForTimeout(900); await shot(o, '07-saved'); ok(await T(o, 'lp-part').count() === 1, 'saved without any approval');
  });
  const r = await open('p05.req');
  await step('the unit starts its request to it', r, async () => {
    await unitPage(r, MOVES); await T(r, 'lp-received').waitFor(); await shot(r, '08-unit'); ok(await T(r, 'lp-received').count() === 1, 'the unit shows its part');
    await T(r, 'lp-request').click(); await r.waitForURL(/restationing/); await r.waitForTimeout(4500); await shot(r, '08-request');
    const id = r.url().match(/[0-9a-f-]{36}/)[0], c = await get(r, `/restationing-requests/${id}/checks`);
    ok(!c.problems.some((x) => /يتداخل|تتداخل/.test(x)), 'its own part does not block its request', c.problems.join(' | '));
    ok(await r.evaluate((x) => fetch('/api/v1/restationing-requests/' + x, { method: 'DELETE', headers: { 'X-Requested-With': 'mover' } }).then((q) => q.ok), id), 'the trial draft is removed');
  });
  const v = await open('p08.ops', { viewport: { width: 390, height: 844 } });
  await step('phone', v, async () => { await divide(v, MAIN); await v.locator('[data-equal="2"]').click(); await v.waitForTimeout(800); await shot(v, '09-phone'); ok(await v.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), 'nothing runs off the side on a phone'); });
  await step('ended with a reason', o, async () => { await o.reload(); await divide(o, MAIN); await clean(o); ok(await T(o, 'lp-part').count() === 0, 'the parts are ended'); });
}
if (!ONLY || ONLY === 'distance') {
  const { at, frame } = await import('./ui.mjs');
  const s = await open('p14.admin');
  await step('the limits in the policy', s, async () => {
    await s.goto(BASE + '/#stationingPolicy'); await T(s, 'policy-separation').waitFor(); const f = T(s, 'policy-separation').locator('input'), check = s.getByRole('button', { name: 'فحص على الخادم' });
    await f.nth(0).fill('700'); await f.nth(1).fill('200'); await check.click(); await s.locator('.rs-verdict').waitFor(); ok((await s.locator('main').innerText()).includes('مسافة التنبيه يجب أن تكون أكبر'), 'a warning distance below the first limit is refused');
    await f.nth(1).fill('3000'); await f.nth(1).blur(); await check.click(); await s.locator('.rs-verdict.ok').waitFor(); await T(s, 'policy-separation').scrollIntoViewIfNeeded(); await shot(s, '10-policy');
    const reason = s.locator('label', { hasText: 'سبب' }).locator('input, textarea').last(); await reason.fill('تجربة مسافة الأمان'); await s.getByRole('button', { name: 'نشر نسخة جديدة' }).click(); await s.waitForTimeout(2500);
    ok((await get(s, '/stationing/policy')).inForce.values.separation?.warnM === 3000, 'the new version is in force');
  });
  const p = await open('p05.req');
  await step('the distance while placing a site', p, async () => {
    await p.locator('[data-nav=RESTATIONING]').first().click(); await p.waitForTimeout(3500); await p.locator('.sw-steps li').first().locator('button').click(); await p.waitForTimeout(800); await p.locator('[data-camp-pick]').first().click(); await p.waitForTimeout(800); await T(p, 'areas-next').click(); await p.waitForTimeout(1500);
    const NEAR = [56.00925, 24.80325], place = async (x, y) => { await frame(p, [NEAR, [x, y]]); await T(p, 'place-site').click(); const q = await at(p, x, y); await p.mouse.click(q.x, q.y); await p.waitForTimeout(1500); };
    await place(56.0265, 24.8033); const t = await T(p, 'near-site').innerText(); console.log('        ' + t); await shot(p, '11-warn'); ok(await T(p, 'near-site').getAttribute('data-level') === 'WARN' && /SITE-07/.test(t), 'inside the warning distance: named by number, with the metres', t);
    await place(56.0152, 24.8033); const t2 = await T(p, 'near-site').innerText(); console.log('        ' + t2); await shot(p, '12-block'); ok(await T(p, 'near-site').getAttribute('data-level') === 'BLOCK', 'nearer than the limit is marked', t2);
ok(await T(p, 'areas-next').isDisabled() && /أقرب من مسافة الأمان \(/.test(await p.locator('main').innerText()), 'the next step is held, with the reason');
  });
}
if (!ONLY || ONLY === 'host') {
  const { at, frame } = await import('./ui.mjs'), HOST = 'إدارة ب1', NEAR = [56.00925, 24.80325];
  const send = (p, m, u, body) => p.evaluate(([m, u, body]) => fetch('/api/v1' + u, { method: m, headers: { 'X-Requested-With': 'mover', 'Content-Type': 'application/json' }, body: body && JSON.stringify(body) }).then(async (r) => ({ s: r.status, b: await r.json().catch(() => null) })), [m, u, body]);
  const a = await open('p02.access'), p = await open('p05.req');
  await step('on the host land', p, async () => {
    const unit = await idOf(p, 'شعبة أ1'), host = (await get(a, `/organizations/${unit}/attachment-hosts?q=` + encodeURIComponent(HOST))).find((x) => x.name === HOST).id;
    const made = await send(a, 'POST', `/organizations/${unit}/attachments`, { hostId: host, includeDescendants: false }); ok(made.s === 200, 'attached for the trial', JSON.stringify(made));
    try {
      await p.locator('[data-nav=RESTATIONING]').first().click(); await p.waitForTimeout(3500); await p.locator('.sw-steps li').first().locator('button').click(); await p.waitForTimeout(800); await p.locator('[data-camp-pick]').first().click(); await p.waitForTimeout(800); await T(p, 'areas-next').click(); await p.waitForTimeout(1500);
      await frame(p, [NEAR]); await T(p, 'place-site').click(); const q = await at(p, ...NEAR); await p.mouse.click(q.x, q.y); await p.waitForTimeout(2500); await shot(p, '20-host');
      ok(await T(p, 'host-site').count() === 1 && !(await T(p, 'occupied-site').count()), 'the host land is not refused, and its approval is announced', await T(p, 'chips-site').innerText().catch(() => 'nothing placed'));
      const l = await get(p, '/restationing-requests'), d = (l.items ?? l).filter((x) => x.state === 'DRAFT').sort((x, y) => (x.updatedAt < y.updatedAt ? 1 : -1))[0], c = await get(p, `/restationing-requests/${d.id}/checks`);
      ok(c.route.some((x) => x.label.includes('صاحب الأرض')) && !c.siteConflicts.length, 'the approval of the land owner is on the route', c.route.map((x) => x.label).join(' > ')); console.log('        ' + c.route.map((x) => x.label + (x.unit ? ` (${x.unit.name})` : '')).join(' > '));
    } finally { console.log('        ended: ' + (await send(a, 'POST', `/unit-attachments/${made.b.id}/end`, {})).s); }
  });
}
ok(!errors.length, 'no error on the pages', errors.join(' | '));
await b.close(); console.log(failed ? 'FAILED ' + failed : 'all passed'); process.exitCode = failed ? 1 : 0;
