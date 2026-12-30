// «إلحاق الوحدة» (ADR-146), pressed through on the fictional environment (:8096): the main unit attaches one of its units, the host sees it
// and is told, the end is changed, and the attachment is ended.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/attach-20261229/';
const b = await launch();
let failed = 0, n = 0;
const errors = [];
const ok = (c, what, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + what + (c ? '' : ' — ' + got)), c || failed++);
const open = async (who, o = {}) => {
  const p = await (await newContext(b, { viewport: { width: 1440, height: 900 }, ...o })).newPage();
  p.setDefaultTimeout(9000); p.on('pageerror', (e) => errors.push(e.message));
  await signInManual(p, who); await p.waitForTimeout(1000); return p;
};
const shot = (p, w) => p.screenshot({ path: `${OUT}${String(++n).padStart(2, '0')}-${w}.png` });
const step = async (name, p, f) => { try { await f(); } catch (e) { ok(false, name, e.message.split('\n')[0]); await shot(p, 'x'); } };
const UNIT = 'شعبة أ5', HOST = 'القيادة الرئيسية ب';
const unitPage = async (p, name) => {
  await p.goto(BASE + '/#org'); await p.getByTestId('org-page-tree').waitFor(); await p.locator('.org-tree input[type=search]').fill(name); await p.waitForTimeout(800);
  await p.locator('.org-tree').getByText(name, { exact: true }).first().click(); await p.locator('.org-identity h2', { hasText: name }).waitFor(); await p.waitForTimeout(700);
};
const T = (p, i) => p.getByTestId(i);
const fromPermissions = async (p, name) => {
  await p.goto(BASE + '/#permissions'); await T(p, 'access-workspace').waitFor(); await p.locator('.aw-find input').fill(name); await p.waitForTimeout(1200);
  await p.locator('.aw-hits [role=option]').first().click(); await T(p, 'unit-attach').click(); await T(p, 'unit-attachments').waitFor(); await p.waitForTimeout(600);
};
const endAll = async (p) => { while (await T(p, 'attachment-end').count()) { const k = await T(p, 'attachment-end').count(); await T(p, 'attachment-end').first().click(); await T(p, 'ask-ok').click(); await p.waitForFunction((x) => document.querySelectorAll('[data-testid=attachment-end]').length < x, k); await p.waitForTimeout(400); } };
const a = await open('p02.access');
await step('a new one, from the main unit', a, async () => {
  await fromPermissions(a, 'القيادة الرئيسية أ'); await endAll(a); await T(a, 'attach-tab-new').click(); await a.waitForTimeout(800); await shot(a, 'new');
  await T(a, 'attach-unit').locator('input[type=search]').fill(UNIT); await a.waitForTimeout(900); await shot(a, 'search-unit'); await T(a, 'attach-unit').getByText(UNIT, { exact: true }).first().click();
  await T(a, 'attach-host').waitFor(); await a.waitForTimeout(900); await shot(a, 'host-tree'); ok((await T(a, 'attach-host').innerText()).includes(HOST), 'the hosts are listed from the main units, without a search');
  await T(a, 'attach-host').getByText(HOST, { exact: true }).first().click(); await T(a, 'attach-branch').check(); await T(a, 'attach-note').fill('أمر تجريبي 12'); await shot(a, 'filled');
  await T(a, 'attach-save').click(); await T(a, 'attachment-row').first().waitFor(); await shot(a, 'attached'); ok(await T(a, 'attachment-row').count() === 1, 'it is on the list of the same window');
});
await step('a unit with nothing below it', a, async () => {
  await a.keyboard.press('Escape'); await fromPermissions(a, UNIT); ok((await T(a, 'unit-attached-to').innerText()).includes(HOST), 'the chip beside the unit names the host');
  await T(a, 'attach-tab-new').click(); await T(a, 'attach-host').waitFor(); ok((await T(a, 'attach-unit').innerText()).includes(UNIT), 'the unit is already chosen'); await shot(a, 'leaf');
  await T(a, 'attach-host').locator('input[type=search]').fill('الرئيسية'); await a.waitForTimeout(900); await shot(a, 'host-search');
});
await step('the end is changed', a, async () => {
  await T(a, 'attach-tab-out').click(); await T(a, 'attachment-edit').click(); await T(a, 'attach-ends').fill(new Date(Date.now() + 4 * 36e5 + 3 * 864e5).toISOString().slice(0, 10)); await shot(a, 'edit');
  await T(a, 'attach-save').click(); await a.locator('[data-testid=attachment-row][data-soon]').waitFor(); ok(true, 'three days left is marked');
});
const h = await open('p13.other');
await step('the host', h, async () => {
  const bell = await h.evaluate(() => fetch('/api/v1/notifications').then((r) => r.json())); const mine = (bell.items ?? bell).filter((x) => /إلحاق|أُلحقت/.test(x.title));
  ok(mine.length >= 1, 'the host is told'); await h.goto(BASE + '/' + mine[0].link); await T(h, 'unit-has-attached').waitFor(); await shot(h, 'host'); ok((await T(h, 'unit-has-attached').innerText()).includes(UNIT), 'the alert opens the host, naming the unit');
  await T(h, 'unit-attach').click(); await T(h, 'attach-tab-in').click(); await T(h, 'attachment-row').waitFor(); await shot(h, 'host-window'); ok(!(await T(h, 'attachment-end').count()), 'the host reads it and does not change it');
});
await step('the operations approver', h, async () => { const o = await open('p08.ops'); await unitPage(o, UNIT); ok(await T(o, 'unit-attached-to').count() === 1, 'sees where the unit is');
  await T(o, 'unit-attach').click(); await o.waitForTimeout(500); ok(!(await T(o, 'attach-tab-new').count()), 'and cannot attach without managing its access'); });
await step('phone, dark', a, async () => {
  const v = await open('p02.access', { viewport: { width: 390, height: 844 } }); await v.evaluate(() => localStorage.setItem('tmrkz-theme', 'dark'));
  await v.goto(BASE + '/' + (await a.evaluate(() => fetch('/api/v1/organizations/search?q=' + encodeURIComponent('شعبة أ5')).then((r) => r.json()).then((l) => '#org/' + l[0].id)))); await v.reload();
  await T(v, 'unit-attach').click(); await T(v, 'attach-tab-new').click(); await v.waitForTimeout(900); await shot(v, 'phone');
  ok(await v.evaluate(() => { const r = document.querySelector('[data-testid=unit-attachments]'); return r.scrollWidth <= r.clientWidth && document.documentElement.scrollWidth <= innerWidth + 1; }), 'nothing runs off the side on a phone');
});
await step('end', a, async () => { await endAll(a); ok((await a.getByTestId('attachments-past').count()) === 1, 'ended with one confirmation, and kept in the record'); await shot(a, 'ended'); });
ok(!errors.length, 'no error on the pages', errors.join(' | '));
await b.close(); console.log(failed ? 'FAILED ' + failed : 'all passed'); process.exitCode = failed ? 1 : 0;
