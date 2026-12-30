// «تحديث بيانات المستخدمين» (ADR-159) on the fictional environment: one press reads everyone registered again; the settings end as they were.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { mkdirSync } from 'node:fs';
const { BASE, PASSWORD, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/people-refresh-20261230/'; mkdirSync(OUT, { recursive: true });
const b = await launch(); let failed = 0; const ok = (c, w, got = '') => (console.log((c ? 'PASS  ' : 'FAIL  ') + w + (c ? '' : ' — ' + got)), c || failed++);
const p = await (await newContext(b, { viewport: { width: 1440, height: 1000 } })).newPage(); p.setDefaultTimeout(15000); const errors = []; p.on('pageerror', (e) => errors.push(e.message));
const T = (i) => p.getByTestId(i); const text = async (l) => (await l.innerText()).replace(/\s+/g, ' ');
const saved = () => p.evaluate(async () => (await (await fetch('/api/v1/settings/integration/directory')).json()).source);
await signInManual(p, 'p14.admin'); if ((await saved()) === 'SAVED') throw new Error('a directory is saved here: this trial would remove it');
const card = T('integration-directory');
try {
  await p.goto(BASE + '/#settings'); await p.waitForTimeout(1000); await T('settings-nav-identity').click(); await T('directory-people').waitFor();
  await T('directory-refresh').click(); await T('directory-refresh-result').waitFor(); const first = await text(T('directory-refresh-result'));
  console.log('      ' + first.slice(0, 300)); ok(/حُدّث \d+ من \d+/.test(first), 'one press reads everyone and says what came', first);
  await T('directory-refresh-result').scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '1-refresh.png' });
  await card.getByLabel('اسم مستخدم للتجربة').fill('p13.other'); await card.getByLabel('كلمة مروره').fill(PASSWORD); await T('directory-test').click(); await T('directory-pick').waitFor();
  await card.getByLabel('متغير الرتبة', { exact: true }).selectOption('sn'); await card.getByLabel('متغير المنصب', { exact: true }).selectOption('cn');
  ok(await T('directory-refresh').isDisabled(), 'not with a choice that is not saved yet');
  ok(/حفظ الاختيار وتحديث المستخدمين/.test(await text(T('directory-pick-save'))), 'the save says that it reads everyone too');
  await T('directory-pick-save').click(); await p.getByText('حُفظ الاختيار وحُدّثت بيانات المستخدمين').first().waitFor(); await T('directory-refresh-result').waitFor();
  const then = await text(T('directory-refresh-result')); console.log('      ' + then.slice(0, 300)); ok(!/دون رتبة/.test(then), 'after the right variable: no rank is missing', then);
  const who = await p.evaluate(async () => { const r = await (await fetch('/api/v1/access/new-user/search?q=p05')).json(); return JSON.stringify(r.people?.[0] ?? r); });
  ok(/"rank":"[^"]+"/.test(who), 'the people screens show it without a new sign-in', who.slice(0, 200)); await p.screenshot({ path: OUT + '2-after.png' });
} catch (e) { ok(false, 'stopped', e.message.split('\n').slice(0, 4).join(' | ')); await p.screenshot({ path: OUT + 'fail.png' }); }
await p.evaluate(async () => { const c = document.cookie; await fetch('/api/v1/settings/integration/directory', { method: 'DELETE', headers: { 'X-Requested-With': 'mover' } }); return c; });
ok((await saved()) === 'ENV', 'the settings are as before', await saved()); await p.reload(); await p.waitForTimeout(1500); await T('directory-refresh').click(); await T('directory-refresh-result').waitFor().catch(() => {});
ok(!errors.length, 'no page error', errors.join(';')); await b.close(); console.log(failed ? failed + ' FAILED' : 'ALL PASSED'); process.exitCode = failed ? 1 : 0;
