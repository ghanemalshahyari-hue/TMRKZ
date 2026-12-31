// «إضافة مستخدم» as «تنقل» (ADR-144), pressed through on the fictional environment (:8096): both ways, the landing row, a manager, a unit
// made, renamed and stopped, and the check of the directory's protected connection.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/access-20261229/';
const b = await launch();
const p = await (await newContext(b, { viewport: { width: 1440, height: 900 } })).newPage();
p.setDefaultTimeout(9000);
const errors = []; p.on('pageerror', (e) => errors.push(e.message));
let failed = 0, n = 0;
const T = (i) => p.getByTestId(i);
const ok = (c, what, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + what + (c ? '' : ' — ' + got)), c || failed++);
const shot = (w) => p.screenshot({ path: `${OUT}after-${++n}-${w}.png` });
const step = async (name, f) => { try { await f(); } catch (e) { ok(false, name, e.message.split('\n')[0]); await shot('x'); await p.keyboard.press('Escape'); } };
await signInManual(p, 'p14.admin'); await p.waitForTimeout(1200);
await p.goto(BASE + '/#permissions'); await p.reload(); await T('access-workspace').waitFor(); await p.waitForTimeout(1500);
ok(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'no sideways scroll on the page', await p.evaluate(() => document.documentElement.scrollWidth));
await shot('open');
const login = 'u9' + String(Date.now()).slice(-7);
await step('unit', async () => {
  await p.locator('.aw-find input').fill('إدارة ب1'); await p.waitForTimeout(1200);
  await p.locator('.aw-hits [role=option]').first().click(); await T('aw-matrix').waitFor(); await p.waitForTimeout(800);
  ok((await p.getByRole('tab', { selected: true }).innerText()) === 'إدارة الصلاحيات', 'the permission table opens at once'); await shot('unit');
});
await step('direct', async () => {
  await T('add-user').click(); await T('add-user-dialog').waitFor(); await shot('window');
  await T('add-user-search').fill(login); await p.keyboard.press('Enter'); await T('add-user-none').waitFor(); await shot('not-found');
  await T('add-user-switch').click(); ok((await T('add-user-login').inputValue()) === login, 'the number typed is carried over');
  await T('add-user-name').fill('مستخدم للتجربة'); await shot('by-login'); await T('add-user-save').click();
  await T('add-user-dialog').waitFor({ state: 'detached' }); const row = p.locator('tr.um-fresh', { hasText: login }); await row.waitFor(); await p.waitForTimeout(1200);
  ok(await row.evaluate((r) => r.contains(document.activeElement)), 'the new row is marked and its first permission has the focus'); await shot('landed');
  await T('aw-details').first().click(); await p.waitForTimeout(500); await shot('details'); await p.keyboard.press('Escape');
});
await step('number', async () => {
  await p.getByLabel('بحث داخل الوحدة المحددة').fill(''); await T('add-user').click(); await T('add-user-search').fill('p15.fyi'); await p.keyboard.press('Enter');
  await T('add-user-card').waitFor(); await shot('found'); await T('add-user-save').click(); await T('add-user-dialog').waitFor({ state: 'detached' });
  await p.locator('tr.um-fresh', { hasText: 'p15.fyi' }).waitFor(); ok(true, 'someone already in TMRKZ is added to this unit');
});
await step('invalid', async () => {
  await T('add-user').click(); await T('add-by-login').check(); await T('add-user-login').fill('عربي'); await T('add-user-save').click();
  ok(await T('add-user-error').isVisible(), 'a User ID that cannot be one is refused with words'); await p.keyboard.press('Escape');
});
await step('manager', async () => {
  await T('add-manager').click(); await T('add-user-search').fill(login); await p.locator('.au-search button').click(); await T('add-user-hit').first().click(); await p.waitForTimeout(500);
  await shot('manager'); await T('add-user-save').click(); await T('add-user-dialog').waitFor({ state: 'detached' }); await p.waitForTimeout(1500); await shot('manager-saved');
  ok(/حق|كامل|كل/.test(await p.locator('tr.um-fresh button.primary[data-cell=UNIT_ACCESS_MANAGER]').innerText()), 'the manager holds the role on the unit');
});
await step('unit made and removed', async () => {
  const name = 'فرع تجربة ' + login.slice(-4); await T('unit-sub').click(); const f = T('unit-form').locator('input');
  await f.nth(0).fill('T-' + login.slice(-4)); await f.nth(1).fill(name); await shot('unit-form'); await p.locator('dialog[open] button.primary').click();
  await p.locator('.aw-title h2', { hasText: name }).waitFor(); ok(true, 'a sub-unit is made and opened');
  await T('unit-edit').click(); await T('unit-form').locator('input').last().fill(name + ' معدلة'); await p.locator('dialog[open] button.primary').click();
  await p.locator('.aw-title h2', { hasText: 'معدلة' }).waitFor(); ok(true, 'renamed'); await p.waitForTimeout(800); await shot('unit-new');
  if (await T('unit-retire').count()) { await T('unit-retire').click(); await T('ask-reason').fill('تجربة انتهت'); await T('ask-ok').click(); await p.getByText('اختر وحدة للبدء').waitFor(); ok(true, 'stopped'); }
});
await step('from the units page', async () => {
  await p.evaluate(() => { location.hash = 'org'; }); await T('org-add-user').click(); await T('add-user-dialog').waitFor(); await p.waitForTimeout(800);
  ok(/permissions/.test(p.url()), 'the units page opens the same window'); await shot('from-org'); await p.keyboard.press('Escape');
});
await step('admins link', async () => { await T('aw-admins').click(); await p.waitForTimeout(1500); await shot('admins'); });
await step('probe', async () => {
  await T('settings-nav-identity').click(); await p.waitForTimeout(500); await T('directory-probe').click(); await T('directory-probe-result').waitFor();
  console.log('        ' + (await T('directory-probe-result').innerText()).replace(/\s+/g, ' ')); await T('directory-doctor').scrollIntoViewIfNeeded(); await shot('probe');
});
ok(!errors.length, 'no error on the pages', errors.join(' | '));
await b.close(); console.log(failed ? 'FAILED ' + failed : 'all passed'); process.exitCode = failed ? 1 : 0;
