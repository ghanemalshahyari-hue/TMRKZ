// The browser-only update of an old installation (ADR-158) on the throw-away copy of old-install.sh. Only what a person can press is pressed.
//   node tests/acceptance/update-center/from-browser.mjs <VM TMRKZ folder> <folder to choose> <picture prefix> [port]
import { readFileSync, mkdirSync } from 'node:fs';
import { chromium } from 'playwright-core';
const [VM, FOLDER, PRE, PORT = '8188'] = process.argv.slice(2); if (PORT === '8088') throw new Error('never the owner\'s copy');
const URL_ = `http://localhost:${PORT}`; const OUT = 'docs/evidence/ui-update-20261230/'; mkdirSync(OUT, { recursive: true });
const PW = /^TMRKZ_PLATFORM_ADMIN_PASSWORD=(.*)$/m.exec(readFileSync(VM + '/.env', 'utf8'))[1].trim();
const b = await chromium.launch({ channel: 'msedge', headless: true }); const p = await (await b.newContext({ locale: 'ar-AE', viewport: { width: 1440, height: 900 } })).newPage();
const shot = (n) => p.screenshot({ path: OUT + PRE + n + '.png' }); const t0 = Date.now(); const say = (...a) => console.log(((Date.now() - t0) / 1000).toFixed(0) + 's', ...a);
try {
  await p.goto(URL_); await p.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click({ timeout: 60000 }); await p.locator('#tm-username').fill('admin'); await p.locator('#tm-password').fill(PW);
  await p.getByRole('button', { name: 'تسجيل الدخول' }).click(); await p.waitForSelector('main#main', { timeout: 30000 });
  await p.goto(URL_ + '/#settings'); await p.waitForTimeout(1500);
  if (!(await p.getByTestId('update-center').count())) { const nav = p.getByText(/الصيانة والتحديث|مركز التحديث/).first(); say('pressing', await nav.innerText()); await nav.click(); }
  await p.getByTestId('update-center').waitFor({ timeout: 30000 }); await p.waitForTimeout(1500); say(await p.getByTestId('update-worker').innerText()); await shot('-1-page');
  await p.getByTestId('update-folder').setInputFiles(FOLDER);
  const state = () => p.getByTestId('update-state').getAttribute('data-state').catch(() => null);
  const until = async (list, s) => { const end = Date.now() + s * 1000; let x; while (Date.now() < end) { x = await state(); if (list.includes(x)) return x; await p.waitForTimeout(1500); } return 'waiting: ' + x; };
  say('compared:', await until(['COMPARED', 'REJECTED'], 90)); await p.waitForFunction(() => /\([1-9]\d*\)/.test(document.querySelector('[data-testid=update-approve]')?.textContent ?? ''), null, { timeout: 60000 }).catch(() => {});
  await p.waitForTimeout(1500); say(await p.getByTestId('update-counts').innerText());
  const rows = await p.locator('[data-testid=update-changes] tr[data-path]').evaluateAll((l) => l.map((r) => ({ path: r.dataset.path, change: r.dataset.change, on: r.querySelector('input').checked, note: r.lastElementChild.textContent })));
  say('rows', rows.length, 'ticked', rows.filter((r) => r.on).length, 'ticked deletions', rows.filter((r) => r.on && r.change === 'DELETED').map((r) => r.path));
  say('not ticked:', rows.filter((r) => !r.on).slice(0, 6), rows.filter((r) => !r.on).length); say('certificates listed:', rows.filter((r) => /\.pem$/.test(r.path)));
  await shot('-2-compared');
  for (const r of rows.filter((x) => !x.on && x.change !== 'DELETED' && /UpdateWorker|managed-paths/.test(x.path))) { say('ticking by hand', r.path); await p.locator(`tr[data-path="${r.path}"] input`).check(); }
  await p.getByTestId('update-upload').click({ timeout: 10000 }); await p.waitForFunction(() => document.querySelector('[data-testid=update-upload]')?.textContent.includes('(0)'), null, { timeout: 240000 }); say('uploaded');
  await p.getByTestId('update-reason').fill('تحديث تجريبي'); say(await p.getByTestId('update-approve').innerText()); await p.getByTestId('update-approve').scrollIntoViewIfNeeded(); await shot('-3-ready'); await p.getByTestId('update-approve').click();
  say('ended:', await until(['DONE', 'DONE_RESTART_REQUIRED', 'FAILED_ROLLED_BACK', 'REJECTED', 'ERROR'], 520)); await p.waitForTimeout(1500); await shot('-4-ended'); console.log(await p.getByTestId('update-progress').innerText().catch(() => ''));
} catch (e) { say('STOPPED', e.message.slice(0, 400)); await shot('-stopped'); process.exitCode = 1; } finally { await b.close(); }
