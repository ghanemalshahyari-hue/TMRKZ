// Three screen fixes (owner, 30 Nov 2026), headless Edge against http://localhost:8088, changing no data:
//  1. the home map's «طبقات», «الفلاتر» and «عرض حسب» work;
//  2. the Keycloak card names the sign-in page's button «الدخول الآلي برقم الــــ U»;
//  3. «طلبات الصلاحية» says a moved applicant's request is moved to the new unit and offers «إعادة توجيه الطلب إلى …»
//     (the inbox and the decision are answered in the browser: the administrator holds no REVIEW and no such request exists here).
//   node tests/acceptance/screen-fixes.mjs
import { mkdirSync, readFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = fileURLToPath(new URL('../../', import.meta.url)).split(String.fromCharCode(92)).join('/');
const BASE = process.env.MOVER_URL ?? 'http://localhost:8088';
const OUT = ROOT + 'docs/evidence/screen-fixes-20261130/';
mkdirSync(OUT, { recursive: true });
const PW = readFileSync(ROOT + '.env', 'utf8').match(/^TMRKZ_PLATFORM_ADMIN_PASSWORD=(.*)$/m)[1].trim();
const { chromium } = await import(pathToFileURL(ROOT + 'tests/acceptance/node_modules/playwright-core/index.mjs').href);

let failures = 0;
const ok = (cond, label, extra = '') => {
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${label}${extra ? '  — ' + extra : ''}`);
  if (!cond) failures++;
};

const browser = await chromium.launch({ channel: 'msedge', headless: true });
const page = await (await browser.newContext({ viewport: { width: 1600, height: 1000 } })).newPage();
await page.goto(BASE + '/');
await page.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click({ timeout: 60000 });
await page.locator('#tm-username').fill('admin');
await page.locator('#tm-password').fill(PW);
await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
await page.waitForSelector('main#main', { timeout: 30000 });

// 1. the home map tools
await page.getByTestId('home-map-layers').waitFor({ timeout: 30000 });
await page.getByTestId('home-map-layers').click();
ok(await page.getByTestId('home-map-layers-pop').isVisible(), '«طبقات» opens «خلفية الخريطة»');
await page.getByTestId('home-map-layers-pop').getByText('طبيعة الأرض').click();
ok((await page.getByTestId('home-map-layers').getAttribute('class')).includes('is-on'), 'the terrain background is chosen and the button shows it');
await page.screenshot({ path: OUT + '1-layers.png' });
await page.getByTestId('home-map-filters').click();
ok(await page.getByTestId('home-map-filters-pop').isVisible(), '«الفلاتر» opens «المواقع المعروضة»');
await page.getByTestId('home-map-filters-pop').getByText('دون تمركز').click();
const narrowed = await page.getByTestId('home-map-narrowed').textContent().catch(() => '');
ok(narrowed.includes('يُعرض'), 'unchecking «دون تمركز» narrows the map and says how many sites it shows', narrowed.trim());
await page.screenshot({ path: OUT + '2-filters.png' });
await page.getByTestId('home-map-narrowed').getByText('إظهار الكل').click();
ok(!(await page.getByTestId('home-map-narrowed').isVisible().catch(() => false)), '«إظهار الكل» shows every site again');
await page.getByTestId('home-map-view').selectOption('state');
const byState = await page.getByTestId('home-map-narrowed').textContent().catch(() => '');
ok(byState.includes('يُعرض'), '«عرض حسب: حالة الطلب» shows the sites with a request under review', byState.trim());
await page.getByTestId('home-map-view').selectOption('sites');

// 2. the Keycloak card
await page.goto(BASE + '/#settings');
await page.getByTestId('settings-nav-identity').click({ timeout: 30000 });
await page.waitForTimeout(1500);
const identity = await page.locator('#settings-identity').textContent();
ok(identity.includes('الدخول الآلي برقم الــــ U') && !identity.includes('الدخول بالحساب المؤسسي'), 'the Keycloak card names the sign-in page\'s button');

// 3. a moved applicant in «طلبات الصلاحية» (answered in the browser)
await page.route('**/api/v1/me', async (r) => {
  const res = await r.fetch();
  const me = await res.json();
  me.permissions = [...new Set([...(me.permissions ?? []), 'REVIEW'])];
  await r.fulfill({ response: res, json: me });
});
const item = {
  requestId: '00000000-0000-0000-0000-00000000a001', taskId: '00000000-0000-0000-0000-00000000b001', number: 'AR-TEST-1', person: 'شخص للاختبار',
  employeeNo: 'T-1', unit: 'الوحدة السابقة', submittedAt: new Date().toISOString(), reason: 'سبب للاختبار', stage: 'الاعتماد النهائي', final: true,
  requested: [{ code: 'X', name: 'دور للاختبار' }], offered: [], extras: [], recommended: null, scope: null, route: [], personActive: true,
  movedTo: 'الوحدة الجديدة',
};
await page.route('**/api/v1/access-requests/inbox', (r) => r.fulfill({ json: [item] }));
let decision = null;
await page.route('**/api/v1/access-requests/*/decision', (r) => { decision = r.request().postDataJSON(); return r.fulfill({ json: { status: 'REROUTED' } }); });
await page.goto(BASE + '/#accessInbox');
await page.reload();
await page.getByTestId('access-item').waitFor({ timeout: 30000 });
const moved = await page.getByTestId('access-moved').textContent();
ok(moved.includes('الوحدة الجديدة') && moved.includes('إعادة توجيه الطلب') && !moved.includes('يُرفض ليقدّم'), 'the moved applicant\'s request is described as moved, not rejected');
ok(await page.getByTestId('access-reroute').isVisible(), '«إعادة توجيه الطلب إلى «الوحدة الجديدة»» is offered');
await page.getByTestId('access-item').screenshot({ path: OUT + '3-moved-applicant.png' });
await page.getByTestId('access-reroute').click();
await page.waitForTimeout(800);
ok(decision?.decision === 'REROUTE', 'the button sends REROUTE (the server moves the same request to the new unit)', JSON.stringify(decision));
await browser.close();
console.log(failures ? `\nScreen fixes FAILED (${failures})` : '\nScreen fixes PASSED');
process.exit(failures ? 1 : 0);
