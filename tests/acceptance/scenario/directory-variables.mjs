// The variables of the directory chosen from the screen (ADR-152), on the fictional environment only: the test shows everything the
// directory returns, a wrong field is seen as wrong, the right variable is picked and saved, a sign-in reads it; then all is as before.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { mkdirSync } from 'node:fs';
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/ldap-20261230/'; mkdirSync(OUT, { recursive: true });
const b = await launch(); let failed = 0;
const ok = (c, w, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + w + (c ? '' : ' — ' + got)), c || failed++);
const { PASSWORD } = await import('../lib/browser.mjs');
const p = await (await newContext(b, { viewport: { width: 1440, height: 1000 } })).newPage(); p.setDefaultTimeout(12000);
const T = (i) => p.getByTestId(i); const card = T('integration-directory');
const text = async (l) => (await l.innerText()).replace(/\s+/g, ' ');
const pick = (label) => card.getByLabel('متغير ' + label, { exact: true });
const row = (label) => T('directory-pick').locator('tr', { has: p.locator('td:first-child', { hasText: new RegExp('^' + label + '$') }) });
const PW = process.env.DIR_PASSWORD ?? PASSWORD;
await signInManual(p, 'p14.admin');
const before = await p.evaluate(async () => (await (await fetch('/api/v1/settings/integration/directory')).json()).source);
if (before === 'SAVED') throw new Error('a directory is saved here: this trial would remove it');
try {
  await p.goto(BASE + '/#settings'); await p.waitForTimeout(1000); await T('settings-nav-identity').click();
  await card.getByLabel('اسم مستخدم للتجربة').fill('p13.other'); await card.getByLabel('كلمة مروره').fill(PW);
  await T('directory-test').click(); await T('directory-variables').waitFor();
  const n = await T('directory-variables').locator('tbody tr').count();
  ok(n > 8, 'one test shows every variable of the user', n);
  ok(/entryUUID/.test(await text(T('directory-variables'))), 'the stable identifier is among them');
  ok((await pick('اسم الدخول').inputValue()) === 'uid', 'the form starts from the names in force, not from other defaults', await pick('اسم الدخول').inputValue());
  await T('directory-test-result').waitFor(); ok(!/red/.test(await T('directory-test-result').getAttribute('class')), 'the same press tries the sign-in', await text(T('directory-test-result')));
  await T('directory-pick').scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '1-shown.png' });
  const opts = await pick('الرتبة').locator('option').allInnerTexts(); console.log('        ' + opts.slice(0, 6).join(' | '));
  const chosen = await pick('الرتبة').locator('option').evaluateAll((o) => o.map((x) => x.value).find((v) => v === 'sn' || v === 'title' || v === 'cn'));
  await pick('الرتبة').selectOption(chosen);
  ok((await text(row('الرتبة').locator('td').last())) === 'Other Branch', 'the chosen variable shows its real value at once', await text(row('الرتبة').locator('td').last()));
  ok(!/password|pwd/i.test(await text(T('directory-variables'))), 'no password, not even its hash, is listed');
  ok(/الرتبة/.test(await text(T('directory-pick-state'))), 'what is not saved yet is named');
  await p.screenshot({ path: OUT + '2-picked.png' });
  await T('directory-pick-save').click(); await p.getByText('حُفظت إعدادات الدليل المؤسسي').first().waitFor();
  ok(/المستخدم حالياً/.test(await text(T('directory-pick-state'))), 'saved, and in force', await text(T('directory-pick-state')));
  const q = await (await newContext(b)).newPage(); await signInManual(q, 'p13.other'); ok(true, 'the user still signs in'); await q.context().close();
  // a wrong login field: the entry is shown all the same, and said to be out of a sign-in's reach
  await card.locator('details.int-more summary').first().click();
  await card.getByLabel('سمة اسم الدخول').fill('sAMAccountName');
  await T('directory-test').click(); await p.getByText('لن يجده').waitFor();
  ok(/لا يوجد متغير/.test(await text(row('اسم الدخول'))), 'a wrong field is seen as wrong', await text(row('اسم الدخول')));
  await T('directory-pick').scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '3-wrong.png' });
  await pick('اسم الدخول').selectOption('uid'); ok(/p13\.other/.test(await text(row('اسم الدخول'))), 'and put right by choosing');
  await p.setViewportSize({ width: 390, height: 844 }); await T('directory-pick').scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '4-phone.png' });
  ok(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), 'the page does not scroll sideways on a phone');
} catch (e) { ok(false, 'stopped', e.message.split('\n').slice(0, 3).join(' ')); await p.screenshot({ path: OUT + 'x.png' }); }
const back = await p.evaluate(async () => (await fetch('/api/v1/settings/integration/directory', { method: 'DELETE', headers: { 'X-Requested-With': 'mover' } })).status); ok(back === 200, 'the settings are as before', back);
await b.close(); process.exitCode = failed ? 1 : 0;
