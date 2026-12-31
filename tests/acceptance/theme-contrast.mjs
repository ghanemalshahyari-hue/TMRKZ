// Both colour themes on the real pages (owner, 6 Nov 2026): the switch, that the sign-in page shares the application's colours,
// and the contrast of every visible text, measured. Reads only; nothing is saved.
//
//   node tests/acceptance/theme-contrast.mjs     BROWSER_PATH (Chrome or Edge), UI_URL, OUT
import { mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';

const UI = process.env.UI_URL ?? 'http://localhost:8088';
const OUT = process.env.OUT ?? fileURLToPath(new URL('../../docs/evidence/theme/', import.meta.url));
mkdirSync(OUT, { recursive: true });
const PASSWORD = process.env.LOGIN_PASSWORD ?? (readFileSync(new URL('../../.env', import.meta.url), 'utf8').match(/^TMRKZ_PLATFORM_DEVELOPER_PASSWORD=(.*)$/m) ?? [])[1];
const { chromium } = createRequire(new URL('./package.json', import.meta.url))('playwright-core');
const results = [];
const ok = (pass, id, what, detail = '') => {
  results.push({ id, pass: !!pass, what, detail: String(detail).slice(0, 600) });
  console.log(`${pass ? 'PASS' : 'FAIL'} ${id} — ${what}${detail ? ' · ' + String(detail).slice(0, 260) : ''}`);
};
const VIEWS = (process.env.VIEWS ?? 'home,map,org,requests,review,calendar,stationing,restationing,workflow,forms,permissions,permissions/policy,settings,audit,reports,docs').split(',');

const { audit } = await import('./lib/contrast.mjs');

const browser = await chromium.launch({ ...(process.env.BROWSER_PATH ? { executablePath: process.env.BROWSER_PATH } : { channel: 'msedge' }), headless: true });
const context = await browser.newContext({ viewport: { width: 1440, height: 900 }, colorScheme: 'dark' });
const page = await context.newPage();
const errors = [];
page.on('pageerror', (e) => errors.push(e.message.slice(0, 200)));

await page.goto(UI + '/');
await page.waitForSelector('.tm-card');
ok((await page.evaluate(() => document.documentElement.dataset.theme)) === 'light', 'T01', 'with no choice, the sand');
const sand = await page.evaluate(() => getComputedStyle(document.querySelector('.tm')).backgroundColor);
ok(sand === 'rgb(249, 247, 237)', 'T01a', 'the sign-in page is the original sand', sand);
await page.getByTestId('theme-toggle').click();
ok((await page.evaluate(() => document.documentElement.dataset.theme)) === 'dark', 'T02', 'the sign-in page has the switch');
const groundDark = await page.evaluate(() => getComputedStyle(document.querySelector('.tm')).backgroundColor);
await page.screenshot({ path: OUT + 'A-signin-dark.png' });
const signDark = await page.evaluate(audit);
ok(signDark.low.length === 0, 'T03', 'sign-in, dark: contrast', signDark.low.join(' | '));
await page.getByTestId('theme-toggle').click();
const groundLight = await page.evaluate(() => getComputedStyle(document.querySelector('.tm')).backgroundColor);
await page.screenshot({ path: OUT + 'A-signin-light.png' });
const signLight = await page.evaluate(audit);
ok(signLight.low.length === 0, 'T04', 'sign-in, light: contrast', signLight.low.join(' | '));

await page.goto(UI + '/api/v1/auth/oidc/start');
await page.waitForSelector('#kc-form-login', { timeout: 30000 });
ok((await page.evaluate(() => document.documentElement.getAttribute('data-theme'))) === 'light', 'T05', 'the identity sign-in page keeps the choice');
await page.locator('#tm-theme').click();
ok((await page.evaluate(() => document.documentElement.getAttribute('data-theme'))) === 'dark', 'T06', 'and has the switch');
await page.screenshot({ path: OUT + 'B-identity-dark.png' });
await page.fill('#username', process.env.LOGIN ?? 'developer');
await page.fill('#password', PASSWORD);
await page.click('#kc-login');
await page.waitForSelector('main#main', { timeout: 30000 });
ok((await page.evaluate(() => document.documentElement.dataset.theme)) === 'dark', 'T07', 'the application keeps the choice after signing in');
const insideDark = await page.evaluate(() => getComputedStyle(document.body).backgroundColor);
ok(insideDark === groundDark, 'T08', 'dark: the sign-in ground and the application are one colour', `${groundDark} · ${insideDark}`);

for (const theme of ['dark', 'light']) {
  await page.evaluate((t) => localStorage.setItem('tmrkz-theme', t), theme);
  await page.goto(UI + '/#home');
  await page.reload();
  await page.waitForSelector('main#main');
  for (const view of VIEWS) {
    await page.goto(UI + '/#' + view);
    if (view.includes('/')) await page.reload(); // a tab is read when the page opens
    await page.waitForTimeout(1500);
    if (view === 'permissions') {
      // «إدارة الصلاحيات والوحدات» (ADR-058): one unit's matrix
      const workspace = page.getByTestId('access-workspace');
      await workspace.getByLabel('ابحث عن وحدة بالاسم').fill(process.env.MATRIX_UNIT ?? 'عمليات');
      await workspace.locator('.aw-find .aw-hits button').first().click();
      await workspace.getByRole('tab', { name: 'إدارة الصلاحيات' }).click();
      await page.waitForTimeout(1500);
    }
    const name = view.replace('/', '-');
    await page.screenshot({ path: OUT + `${theme}-${name}.png` });
    const a = await page.evaluate(audit);
    ok(a.low.length === 0 && a.brightPanels.length === 0, `${theme}/${view}`, `${a.measured} texts`, [...a.low, ...a.brightPanels.map((b) => 'bright panel ' + b)].join(' | '));
  }
}
await page.goto(UI + '/#home');
await page.waitForSelector('main#main');
const insideLight = await page.evaluate(() => getComputedStyle(document.querySelector('.tz-main')).backgroundColor + '|' + getComputedStyle(document.body).backgroundColor);
ok(insideLight.includes(groundLight), 'T09', 'light: the sign-in ground and the application are one colour', `${groundLight} · ${insideLight}`);
ok(errors.length === 0, 'T10', 'no browser errors', errors.join(' | '));
writeFileSync(OUT + 'results.json', JSON.stringify({ at: new Date().toISOString(), results }, null, 1) + '\n');
await browser.close();
const failed = results.filter((r) => !r.pass);
console.log(`${results.length - failed.length}/${results.length} passed`);
process.exit(failed.length ? 1 : 0);
