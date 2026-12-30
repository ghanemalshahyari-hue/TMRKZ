// The owner's changes of 17 Dec 2026 (ADR-136) pressed through on the screen. IT CHANGES DATA AND DELETES UNITS: only on a throw-away copy.
//   BASE=http://localhost:8099 SESSION=<a developer's session> [CHROMIUM=<chrome.exe>] [OUT=<folder>] node tests/acceptance/people-units.mjs
import { chromium } from 'playwright-core';
import { mkdirSync } from 'node:fs';

const { BASE = '', SESSION, CHROMIUM, OUT, KEEP } = process.env;
if (!BASE || /:8088(\/|$)/.test(BASE)) throw new Error('This run deletes units: give the address of a throw-away copy, never the installation itself.');
if (OUT) mkdirSync(OUT, { recursive: true });
const browser = await chromium.launch({ ...(CHROMIUM ? { executablePath: CHROMIUM } : { channel: 'msedge' }), headless: true, args: ['--use-gl=swiftshader', '--ignore-gpu-blocklist'] });
const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, locale: 'ar' });
await context.addCookies([{ name: 'MOVER_SESSION', value: SESSION, url: BASE }]);
const page = await context.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(e.message));
let n = 0;
let failed = 0;
const ok = (cond, what) => (console.log((cond ? '  ok    ' : '  FAIL  ') + what), cond || failed++, n++);
const shot = (name) => OUT && page.screenshot({ path: `${OUT}/${name}.png` });
const id = (t) => page.locator(`[data-testid="${t}"]`);
const api = (path) => page.evaluate((p) => fetch('/api/v1' + p).then((r) => r.json()), path);
const ask = async (reason) => (await id('ask-reason').fill(reason), await id('ask-ok').click());
console.log('browser', browser.version());
const login = 'u77' + String(Date.now()).slice(-6);
const name = 'مستخدم للتجربة ' + login.slice(3);

await page.goto(BASE + '/#org');
await id('org-page-tree').waitFor();
await page.locator('[data-testid="org-page-tree"]').getByText('المؤسسة (تهيئة أولى)').first().click();

// 1. someone nobody found, added as a new user from the unit's own page
await id('org-add-user').click();
await id('add-user-dialog').waitFor();
await id('add-user-search').fill(login);
await page.keyboard.press('Enter');
await id('add-user-none').waitFor();
await shot('1-not-found');
await id('add-user-switch').click();
ok((await id('add-user-login').inputValue()) === login, 'the number typed is kept for the new user');
await id('add-user-login').fill('عربي');
await id('add-user-save').click();
ok(await id('add-user-error').isVisible(), 'a User ID that cannot be one is refused with an explanation');
await id('add-user-login').fill(login);
await id('add-user-name').fill(name);
await shot('2-new-user');
await id('add-user-save').click();
await id('add-user-dialog').waitFor({ state: 'detached', timeout: 8000 }).catch(async () => { await shot('x-refused'); throw new Error('not added: ' + (await id('add-user-error').allInnerTexts()).join()); });
// a role with a title and an end date: from the person's details
await page.locator('tr.um-fresh', { hasText: login }).getByTestId('aw-details').click();
await id('aw-edit-roles').click();
await id('permission-add').click();
await page.locator('[data-role="STATIONING_REQUESTER"]').click();
if (await id('add-user-unit').innerText() === 'لم تُختر وحدة بعد') await id('add-user-tree').getByText('المؤسسة').first().click();
await id('add-user-dates').locator('summary').click();
await id('add-user-dates').locator('input').first().fill('ضابط مناوب');
await id('add-user-dates').locator('input[type="date"]').nth(1).fill('2027-12-31');
await shot('3-ready');
await id('add-user-save').click();
await page.waitForTimeout(1500);
await page.goto(BASE + '/#org');
await page.reload();
await id('org-page-tree').waitFor();
await page.locator('[data-testid="org-page-tree"]').getByText('المؤسسة (تهيئة أولى)').first().click();
const row = page.locator('tr', { hasText: name });
await row.first().waitFor();
ok((await row.first().innerText()).includes('2027'), 'the new user stands in the unit with the end date given');

// 2. their permission is changed, then taken back, from the table
await row.first().locator('[data-testid="org-edit-roles"]').click();
await id('permission-row').first().waitFor();
await id('permission-edit').first().click();
ok(await id('permission-save').isDisabled(), 'nothing to save before something is changed');
await id('permission-role').selectOption('POSTURE_VIEWER');
await id('permission-until').fill('');
await id('permission-reason').fill('تغيير العمل');
await shot('4-change-permission');
await id('permission-save').click();
await page.locator('[data-testid="permission-row"][data-role="POSTURE_VIEWER"]').waitFor();
ok((await id('permission-row').count()) === 1, 'one permission became the other');
ok((await id('permission-row').first().innerText()).includes('مستمرة'), 'its end was cleared');
await id('permission-remove').click();
await ask('انتهت الحاجة');
await page.getByText('لا صلاحيات له الآن').waitFor();
ok(true, 'the permission was taken back');
await page.locator('[data-testid="permissions-dialog"]').locator('xpath=ancestor::dialog').getByRole('button', { name: 'تم' }).click();

// 3. «مديرو النظام»: the same window; what may not be changed says why
await page.goto(BASE + '/#settings');
await id('settings-nav-admins').click();
await id('admin-edit').first().waitFor();
await id('admin-edit').first().click();
await id('permission-row').first().waitFor();
ok((await id('permission-lock').count()) >= 1, 'a platform account: its lasting permissions say why they stay');
await shot('5-administrator');
await page.keyboard.press('Escape');

// 4. the main unit is found in the database and declared, with no HR
await page.goto(BASE + '/#org');
await id('org-main-units').click();
await id('main-units-count').waitFor();
await shot('6-main-units');
await id('main-units-search').fill('لا وحدة بهذا الاسم');
await id('main-units-none').waitFor();
ok(true, 'a unit that is not in the database: said so');
await id('main-units-search').fill('LOCAL-ROOT');
await id('main-units-declare').waitFor();
await id('main-units-declare').click();
await ask('وحدة رئيسية للتجربة');
await page.locator('[data-testid="main-units-row"][data-main="true"]').waitFor();
ok(true, 'declared a main unit');
await shot('7-declared');
await id('main-units-row').getByRole('button', { name: 'فتح' }).click();
await page.locator('[data-testid="main-unit-card"][data-kind="MAIN"]').waitFor();
ok(await id('main-unit-undo').isVisible(), 'its own page says so and can take it back');
await id('main-unit-undo').click();
await ask('تجربة انتهت');
await page.locator('[data-testid="main-unit-card"][data-kind="MAIN"]').waitFor({ state: 'detached' });

// 5. the trial units of HR go with everything that belongs to them
if (!KEEP) {
  await page.locator('[data-testid="org-page-tree"]').getByText('Level 1 (تجريبي)').first().click();
  await page.waitForTimeout(800);
  await id('org-delete').click();
  await id('start-fresh-stop-hr').waitFor();
  ok(await id('delete-unit-preview').isDisabled(), 'HR units: nothing is counted before switching the source off is accepted');
  await id('start-fresh-stop-hr').locator('input').check();
  let t = Date.now();
  await id('delete-unit-preview').click();
  await id('start-fresh-units-preview').waitFor({ timeout: 110000 });
  console.log('        preview', ((Date.now() - t) / 1000).toFixed(1) + 's');
  ok((await api('/organizations/main-units?q=HR-100000')).found.length === 1, 'the preview changed nothing');
  await shot('8-delete-preview');
  await id('delete-unit-reason').fill('وحدات تجريبية');
  await id('delete-unit-typed').fill('حذف نهائي');
  t = Date.now();
  await id('delete-unit-go').click();
  await id('start-fresh-units-done').waitFor({ timeout: 110000 });
  console.log('        deletion', ((Date.now() - t) / 1000).toFixed(1) + 's');
  await shot('9-deleted');
  const left = await api('/organizations/main-units?q=');
  ok(left.units === 1, 'one unit is left: the first-setup root (' + left.units + ')');
  ok((await api('/hr/source')).enabled === false, 'the trial HR source is switched off');
  await id('delete-unit-dialog').locator('xpath=ancestor::dialog').getByRole('button', { name: 'تم' }).click();
  await page.waitForTimeout(1500);
  ok(!(await id('org-page-tree').innerText()).includes('Level 1'), 'it left the tree');
  await shot('10-after');
  ok((await page.evaluate(() => fetch('/api/v1/me').then((r) => r.status))) === 200, 'the administrator is still signed in');
}
ok(!errors.length, 'no error on the pages' + (errors.length ? ': ' + errors.slice(0, 3).join(' | ') : ''));
await browser.close();
console.log(failed ? `FAILED ${failed} of ${n}` : `all ${n} passed`);
process.exitCode = failed ? 1 : 0;
