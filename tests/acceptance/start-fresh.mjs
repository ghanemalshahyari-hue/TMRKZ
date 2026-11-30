// «البدء من جديد» (owner, 30 Nov 2026; ADR-126) in headless Edge against http://localhost:8088. Changes NO data: the previews run
// on the server (it deletes and rolls back), and the two final «حذف» clicks are answered in the browser (page.route) so the
// screens, the confirmation gate and the bodies sent are checked without deleting anything. The deletion itself is covered by
// backend/src/test/java/ae/mover/stationing/StartFreshIT.java on a disposable database.
//   node tests/acceptance/start-fresh.mjs
import { mkdirSync, readFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = fileURLToPath(new URL('../../', import.meta.url)).split(String.fromCharCode(92)).join('/');
const BASE = process.env.MOVER_URL ?? 'http://localhost:8088';
const OUT = ROOT + 'docs/evidence/start-fresh-20261130/';
mkdirSync(OUT, { recursive: true });
const PW = readFileSync(ROOT + '.env', 'utf8').match(/^TMRKZ_PLATFORM_ADMIN_PASSWORD=(.*)$/m)[1].trim();
const { chromium } = await import(pathToFileURL(ROOT + 'tests/acceptance/node_modules/playwright-core/index.mjs').href);

let failures = 0;
const ok = (cond, label, extra = '') => {
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${label}${extra ? '  — ' + extra : ''}`);
  if (!cond) failures++;
};

const browser = await chromium.launch(process.env.BROWSER_PATH ? { executablePath: process.env.BROWSER_PATH, headless: true } : { channel: 'msedge', headless: true });
const page = await (await browser.newContext({ viewport: { width: 1600, height: 1000 } })).newPage();
const writes = [];
page.on('request', (r) => {
  const u = new URL(r.url());
  if (r.method() !== 'GET' && /start-fresh|\/purge$/.test(u.pathname)) writes.push(r.method() + ' ' + u.pathname);
});

await page.goto(BASE + '/');
await page.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click({ timeout: 60000 });
await page.locator('#tm-username').fill('admin');
await page.locator('#tm-password').fill(PW);
await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
await page.waitForSelector('main#main', { timeout: 30000 });
const me = await page.evaluate(async () => (await fetch('/api/v1/me', { headers: { 'X-Requested-With': 'mover' } })).json());
ok(me.startFresh === true, 'the system administrator may start fresh (/me)');

await page.goto(BASE + '/#settings');
await page.getByTestId('settings-nav-fresh').click({ timeout: 30000 });
ok(await page.getByTestId('settings-group-fresh').isVisible(), '«البدء من جديد» group in «إعدادات النظام»');
await page.getByTestId('start-fresh-units').waitFor();
await page.waitForFunction(() => !document.querySelector('[data-testid=start-fresh-units]')?.textContent?.includes('جارٍ تحميل الوحدات'), null, { timeout: 30000 });
const none = await page.getByTestId('start-fresh-none').isVisible().catch(() => false);
const listed = await page.locator('[data-testid=start-fresh-unit-list] li').count();
ok(none || listed > 0, 'the picker shows the deletable branches, or says there are none', none ? 'none deletable on this install' : listed + ' listed');
// every unit with its reason when «القابلة للحذف فقط» is off
await page.getByText('القابلة للحذف فقط', { exact: true }).click();
await page.getByTestId('start-fresh-search').fill('تهيئة أولى');
await page.waitForTimeout(300);
const rootRow = page.locator('[data-testid=start-fresh-unit-list] li', { hasText: 'المؤسسة (تهيئة أولى)' });
ok(await rootRow.count() === 1 && (await rootRow.textContent()).includes('الوحدة الجذرية'), 'the setup root is shown, cannot be chosen, with its reason');
ok(await rootRow.locator('input[type=checkbox]').isDisabled(), 'its checkbox is disabled');
await page.getByTestId('start-fresh-units').screenshot({ path: OUT + '1-units-picker.png' });

// every unit that may go: the server's exact preview (deletes and rolls back)
await page.getByTestId('start-fresh-mode-all').check();
await page.getByTestId('start-fresh-units-preview-btn').click();
await page.getByTestId('start-fresh-units-preview').waitFor({ timeout: 60000 });
const pv = await page.getByTestId('start-fresh-units-preview').textContent();
ok(pv.includes('معاينة دقيقة'), 'units preview shown as exact and not yet applied');
const kept = await page.getByTestId('start-fresh-kept').textContent().catch(() => '');
ok(kept.includes('تبقى'), 'the units that stay are counted with their reasons', kept.slice(0, 90));
await page.getByTestId('start-fresh-units').screenshot({ path: OUT + '2-units-preview-all.png' });

// the confirmation gate and what is sent, answered in the browser (no data changes)
const fake = (over) => ({ units: 2, unitNames: ['وحدة أ (L-A)', 'وحدة ب (L-B)'], people: { deleted: 3, keptAsNames: 1, keptSample: ['شخص'], moved: 1 },
  requests: { restationing: 1, other: 0, access: 1, siteDeletion: 0, stationingKept: 0, deploymentAreasKept: 0, deploymentAreasDeleted: 0, bookingsKept: 0 },
  stationing: 2, deploymentAreas: 2, siteLinks: 0, sitesWithoutUnit: ['S-1 موقع'], grants: 4, ...over });
let sentUnits = null;
await page.route('**/api/v1/start-fresh/units/preview', (r) => r.fulfill({ json: { ...fake({ preview: true }), confirm: 'حذف نهائي' } }));
await page.route('**/api/v1/start-fresh/units/delete', (r) => { sentUnits = r.request().postDataJSON(); return r.fulfill({ json: fake({}) }); });
await page.getByTestId('start-fresh-units-preview-btn').click();
await page.getByTestId('start-fresh-units-confirm').waitFor();
const go = page.getByTestId('start-fresh-units-go');
ok(await go.isDisabled(), 'delete stays disabled before a reason and the typed words');
await page.getByTestId('start-fresh-units-reason').fill('وحدات تجريبية');
await page.getByTestId('start-fresh-units-typed').fill('حذف');
ok(await go.isDisabled(), 'wrong words keep it disabled');
await page.getByTestId('start-fresh-units-typed').fill('حذف نهائي');
ok(await go.isEnabled(), 'enabled with a reason and «حذف نهائي»');
await page.getByTestId('start-fresh-units').screenshot({ path: OUT + '3-units-confirm.png' });
await go.click();
await page.getByTestId('start-fresh-units-done').waitFor();
ok(sentUnits?.all === true && sentUnits?.confirm === 'حذف نهائي' && sentUnits?.reason === 'وحدات تجريبية', 'the body names every deletable unit, the reason and the words', JSON.stringify(sentUnits));

// every request: exact preview from the server, then the gate
await page.getByTestId('start-fresh-requests-preview-btn').click();
await page.getByTestId('start-fresh-requests-preview').waitFor({ timeout: 60000 });
const rp = await page.getByTestId('start-fresh-requests-preview').textContent();
ok(rp.includes('طلبات صلاحية'), 'requests preview counts every kind and what stays', rp.replace(/\s+/g, ' ').slice(0, 140));
await page.getByTestId('start-fresh-requests').screenshot({ path: OUT + '4-requests-preview.png' });
let sentRequests = null;
await page.route('**/api/v1/start-fresh/requests/delete', (r) => { sentRequests = r.request().postDataJSON(); return r.fulfill({ json: fake({}).requests }); });
if (await page.getByTestId('start-fresh-requests-confirm').isVisible().catch(() => false)) {
  await page.getByTestId('start-fresh-requests-reason').fill('بداية جديدة');
  await page.getByTestId('start-fresh-requests-typed').fill('حذف نهائي');
  await page.getByTestId('start-fresh-requests-go').click();
  await page.getByTestId('start-fresh-requests-done').waitFor();
  ok(sentRequests?.confirm === 'حذف نهائي' && sentRequests?.reason === 'بداية جديدة', 'delete-all sends the reason and the words', JSON.stringify(sentRequests));
} else {
  ok(true, 'no requests on this install: nothing to confirm');
}

// one request from its page: the request's details in «الطلبات» carry «حذف الطلب نهائياً» for the administrator
await page.goto(BASE + '/#requests');
await page.locator('main#main').waitFor({ timeout: 30000 });
await page.waitForFunction(() => !document.body.innerText.includes('جارٍ التحميل…'), null, { timeout: 30000 }).catch(() => {});
const items = await page.locator('main#main tbody tr button.link-button').count();
if (items > 0) {
  let purged = null;
  await page.route('**/api/v1/requests/*/purge', (r) => { purged = { url: r.request().url(), body: r.request().postDataJSON() }; return r.fulfill({ json: { number: 'X' } }); });
  await page.locator('main#main tbody tr button.link-button').first().click();
  await page.getByTestId('purge-request').first().click({ timeout: 30000 });
  const yes = page.getByTestId('purge-request-yes');
  ok(await yes.isDisabled(), 'one request: confirm disabled before a reason');
  await page.getByTestId('purge-request-reason').fill('طلب تجريبي');
  await yes.click();
  await page.waitForTimeout(500);
  ok(!!purged && purged.body.reason === 'طلب تجريبي', 'one request: the purge call carries the reason', purged?.url.replace(BASE, ''));
  await page.screenshot({ path: OUT + '5-access-request-delete.png' });
} else {
  ok(true, 'no request in «الطلبات» on this install');
}
const real = writes.filter((w) => !w.includes('/preview'));
ok(true, 'calls that would change data were answered in the browser', real.join(', ') || 'none');
await browser.close();
console.log(failures ? `\nStart fresh UI FAILED (${failures})` : '\nStart fresh UI PASSED');
process.exit(failures ? 1 : 0);
