// Empty screen and map failure (owner, 30 Nov 2026: the VM's home page stayed empty under the top bar, even after Ctrl+F5).
// Headless Edge against the running app (default http://localhost:8088, platform admin from .env):
//   (a) a normal launch: the home page shows, no «لم تظهر هذه الشاشة» panel — also not on the sign-in page;
//   (b) a browser without WebGL2: the home page keeps its cards and lists, the map's own box says why there is no map, and
//       no screen-wide «تعذر عرض هذه الشاشة»;
//   (c) a screen that never fills (its script file held back): the panel opens after ~8 s with the browser's facts.
// Screens: docs/evidence/vm-empty-home-20261130/after-*.png.   node tests/acceptance/empty-screen.mjs
import { mkdirSync, readFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = fileURLToPath(new URL('../../', import.meta.url)).split(String.fromCharCode(92)).join('/');
const BASE = process.env.MOVER_URL ?? 'http://localhost:8088';
const OUT = ROOT + 'docs/evidence/vm-empty-home-20261130/';
mkdirSync(OUT, { recursive: true });
const PW = readFileSync(ROOT + '.env', 'utf8').match(/^TMRKZ_PLATFORM_ADMIN_PASSWORD=(.*)$/m)[1].trim();
const { chromium } = await import(pathToFileURL(ROOT + 'tests/acceptance/node_modules/playwright-core/index.mjs').href);

let failures = 0;
const ok = (cond, label, extra = '') => {
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${label}${extra ? '  — ' + extra : ''}`);
  if (!cond) failures++;
};

async function signIn(page) {
  await page.goto(BASE + '/');
  await page.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click({ timeout: 60000 });
  await page.locator('#tm-username').fill('admin');
  await page.locator('#tm-password').fill(PW);
  await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
  await page.waitForSelector('main#main', { timeout: 30000 });
}
const panel = (page) => page.locator('[data-testid=screen-watch]');

// (a) normal launch
{
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const page = await (await browser.newContext({ viewport: { width: 1920, height: 1000 } })).newPage();
  await page.goto(BASE + '/');
  await page.waitForTimeout(10000);
  ok((await panel(page).count()) === 0, '(a) sign-in page: no panel after 10 s');
  await signIn(page);
  await page.waitForTimeout(10000);
  ok((await page.locator('main#main').innerText()).includes('منصة إدارة التمركز'), '(a) home page shows its content');
  ok((await panel(page).count()) === 0, '(a) home page: no panel after 10 s');
  ok((await page.locator('[data-testid=map-unavailable]').count()) === 0, '(a) the map draws (no map notice)');
  await page.screenshot({ path: OUT + 'after-a-normal.png' });
  await browser.close();
}

// (b) no WebGL2
{
  const browser = await chromium.launch({ channel: 'msedge', headless: true, args: ['--disable-webgl', '--disable-webgl2', '--disable-3d-apis'] });
  const page = await (await browser.newContext({ viewport: { width: 1920, height: 1000 } })).newPage();
  await signIn(page);
  ok(!(await page.evaluate(() => !!document.createElement('canvas').getContext('webgl2'))), '(b) this browser has no WebGL2');
  await page.waitForSelector('[data-testid=map-unavailable]', { timeout: 20000 }).catch(() => {});
  await page.waitForTimeout(2000);
  const main = await page.locator('main#main').innerText();
  ok(!main.includes('تعذر عرض هذه الشاشة'), '(b) no screen-wide error card');
  ok(main.includes('منصة إدارة التمركز') && main.includes('الوحدات'), '(b) home cards and figures still show');
  const notice = page.locator('.tz-dash-mapbox [data-testid=map-unavailable]');
  ok((await notice.count()) === 1, '(b) the notice is inside the map box', (await notice.innerText().catch(() => '')).replace(/\s+/g, ' ').slice(0, 90));
  ok((await panel(page).count()) === 0, '(b) no empty-screen panel (the screen has content)');
  await page.screenshot({ path: OUT + 'after-b-no-webgl.png' });
  await browser.close();
}

// (c) a screen that never fills: its page script is held back
{
  const browser = await chromium.launch({ channel: 'msedge', headless: true });
  const page = await (await browser.newContext({ viewport: { width: 1920, height: 1000 } })).newPage();
  await signIn(page);
  await page.waitForTimeout(3000);
  await page.route(/\/assets\/(SiteSetupPage|PosturePage)-[^/]+\.js$/, () => {
    /* never answered */
  });
  const target = (await page.locator('a[href="#siteSetup"], a[href^="#siteSetup"]').count()) ? '#siteSetup' : '#posture';
  await page.evaluate((h) => (location.hash = h), target);
  await page.waitForTimeout(5000);
  ok((await panel(page).count()) === 0, `(c) ${target}: no panel before 8 s`);
  await page.waitForSelector('[data-testid=screen-watch]', { timeout: 10000 }).catch(() => {});
  const text = (await panel(page).innerText().catch(() => '')).replace(/\s+/g, ' ');
  ok(text.includes('لم تظهر هذه الشاشة'), `(c) ${target}: the panel opens after ~8 s`);
  ok(text.includes('WebGL2') && text.includes('index-') && text.includes('Edg/'), '(c) the panel names WebGL2, the build and the browser', text.slice(0, 140));
  ok((await page.getByRole('button', { name: 'إعادة تحميل الصفحة' }).count()) === 1 && (await page.getByRole('button', { name: 'نسخ التفاصيل' }).count()) === 1, '(c) reload and copy buttons');
  await page.screenshot({ path: OUT + 'after-c-empty-screen.png' });
  await page.unroute(/\/assets\/(SiteSetupPage|PosturePage)-[^/]+\.js$/);
  await page.evaluate(() => (location.hash = '#home'));
  await page.waitForTimeout(2500);
  ok((await panel(page).count()) === 0, '(c) the panel closes once a screen shows content');
  await browser.close();
}

console.log(failures ? `\nEmpty screen checks FAILED (${failures})` : '\nEmpty screen checks PASSED');
process.exit(failures ? 1 : 0);
