// «مركز التحديث» without a command (owner, 30 Nov 2026; ADR-128), headless Edge against http://localhost:8088. The administrator
// only chooses a folder: a folder with no signature is read by the app, its list built and sent as an unsigned release, compared by
// the maintenance worker, and the approval stays closed until «أعتمد هذا الإصدار غير الموقّع» is ticked. Nothing is approved or
// applied here. Optional: SIGNED=<path to a signed TMRKZ folder> also chooses it and expects «موقّع ✓».
//   node tests/acceptance/update-unsigned.mjs
import { readFileSync } from 'node:fs';
import { fileURLToPath, pathToFileURL } from 'node:url';

const ROOT = fileURLToPath(new URL('../../', import.meta.url)).split(String.fromCharCode(92)).join('/');
const BASE = process.env.MOVER_URL ?? 'http://localhost:8088';
const OUT = ROOT + 'docs/evidence/update-unsigned-20261130/';
const FIXTURE = ROOT + 'tests/acceptance/update-center/fixture-unsigned';
const PW = readFileSync(ROOT + '.env', 'utf8').match(/^TMRKZ_PLATFORM_ADMIN_PASSWORD=(.*)$/m)[1].trim();
const { chromium } = await import(pathToFileURL(ROOT + 'tests/acceptance/node_modules/playwright-core/index.mjs').href);

let failures = 0;
const ok = (cond, label, extra = '') => {
  console.log(`${cond ? 'PASS' : 'FAIL'}  ${label}${extra ? '  — ' + extra : ''}`);
  if (!cond) failures++;
};

const browser = await chromium.launch({ channel: 'msedge', headless: true });
const page = await (await browser.newContext({ viewport: { width: 1500, height: 1000 } })).newPage();
let approveCalls = 0;
page.on('request', (r) => { if (r.method() === 'POST' && /\/updates\/sessions\/[^/]+\/approve$/.test(r.url())) approveCalls++; });
await page.goto(BASE + '/');
await page.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click({ timeout: 60000 });
await page.locator('#tm-username').fill('admin');
await page.locator('#tm-password').fill(PW);
await page.getByRole('button', { name: 'تسجيل الدخول' }).click();
await page.waitForSelector('main#main', { timeout: 30000 });

async function choose(dir) {
  await page.goto(BASE + '/#settings');
  await page.reload();
  await page.getByTestId('settings-nav-maintenance').click({ timeout: 30000 });
  await page.getByTestId('update-center').waitFor();
  const intro = await page.getByTestId('update-center').textContent();
  const at = intro.indexOf('make-release');
  ok(at < 0, 'the page asks to run nothing', at < 0 ? '' : intro.slice(Math.max(0, at - 120), at + 40));
  await page.getByTestId('update-folder').setInputFiles(dir);
  await page.getByTestId('update-session').waitFor({ timeout: 120000 });
  await page.waitForFunction(() => {
    const s = document.querySelector('[data-testid=update-state]')?.getAttribute('data-state');
    return s && !['RECEIVED', 'VERIFYING'].includes(s);
  }, null, { timeout: 180000 });
  return page.getByTestId('update-state').getAttribute('data-state');
}

// the parent folder is chosen (the TMRKZ folder sits inside it): the app finds it
const state = await choose(FIXTURE);
ok(state === 'COMPARED', 'the worker compared the unsigned release', state);
ok((await page.getByTestId('update-signed').textContent()).includes('غير موقّع'), 'the session says it is unsigned');
const counts = await page.getByTestId('update-counts').textContent().catch(() => '');
ok(/مضاف 1\b/.test(counts), 'the new file of the folder is listed as added', counts.replace(/\s+/g, ' ').slice(0, 120));
ok(await page.getByTestId('update-accept-unsigned').isVisible(), 'the acceptance box is shown');
const approve = page.getByTestId('update-approve');
const added = page.locator('[data-testid=update-changes] tr[data-change=ADDED] input[type=checkbox]');
if (await added.count()) {
  if (!(await added.first().isChecked())) await added.first().check();
}
await page.getByTestId('update-reason').fill('اختبار مجلد غير موقّع');
ok(await approve.isDisabled(), 'approval stays closed without the acceptance (and before upload)');
await page.getByTestId('update-accept-unsigned').locator('input').check();
await page.screenshot({ path: OUT + 'unsigned-session.png', fullPage: false });
ok(approveCalls === 0, 'nothing was approved or applied');

if (process.env.SIGNED) {
  const s2 = await choose(process.env.SIGNED);
  ok(['COMPARED', 'REJECTED'].includes(s2), 'the signed folder was read and compared', s2);
  const signed = await page.getByTestId('update-signed').textContent();
  ok(signed.includes('موقّع ✓') && s2 === 'COMPARED', 'the signed folder verifies on this installation', signed + ' · ' + (await page.getByTestId('update-message').textContent().catch(() => '')));
  await page.screenshot({ path: OUT + 'signed-session.png', fullPage: false });
}
await browser.close();
console.log(failures ? `\nUnsigned update FAILED (${failures})` : '\nUnsigned update PASSED');
process.exit(failures ? 1 : 0);
