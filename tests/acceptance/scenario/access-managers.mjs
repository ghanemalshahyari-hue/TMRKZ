// «مسؤول إدارة الوصول والصلاحيات» as «تنقل» (ADR-167) on the fictional environment (:8096): the window of three steps, the table
// over the users' permissions, the list of what a manager may give, editing, a delegate, and removing. Leaves nothing behind.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/access-managers-20261231/';
(await import('node:fs')).mkdirSync(OUT, { recursive: true });
const b = await launch();
let failed = 0;
const ok = (c, what, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + what + (c ? '' : ' — ' + got)), c || failed++);
const open = async (login, theme = 'light', width = 1440) => {
  const p = await (await newContext(b, { viewport: { width, height: 900 } })).newPage(); p.setDefaultTimeout(12000);
  p.on('pageerror', (e) => ok(false, 'no page error', e.message));
  await signInManual(p, login); await p.evaluate((t) => { document.documentElement.dataset.theme = t; }, theme); return p;
};
const unit = async (p, name) => {
  await p.goto(BASE + '/#permissions'); await p.getByTestId('access-workspace').waitFor(); await p.waitForTimeout(800);
  await p.locator('.aw-find input').fill(name); await p.locator('.aw-hits [role=option]').first().click(); await p.getByTestId('aw-matrix').waitFor(); await p.waitForTimeout(900);
};
const text = async (l) => (await l.innerText()).replace(/\s+/g, ' ');
const admin = await open('p14.admin'); const T = (i) => admin.getByTestId(i);
const shot = (p, w) => p.screenshot({ path: OUT + w + '.png' });
const UNIT = 'إدارة ب1', WHO = 'p05.req';
const line = (p) => p.locator('[data-testid=managers] tr[data-manager]').filter({ hasText: WHO });
const removeAll = async () => { while (await line(admin).count()) { await line(admin).first().getByTestId('manager-remove').click(); await T('ask-reason').fill('تجربة انتهت'); await T('ask-ok').click(); await admin.waitForTimeout(1500); } };
try {
  await unit(admin, UNIT); await removeAll();
  ok(!(await admin.locator('[data-testid=aw-matrix] th[data-col=UNIT_ACCESS_MANAGER]').count()), 'managing access is no longer a column of the users\' table');
  await T('add-manager').click(); const d = T('manager-dialog'); await d.waitFor();
  ok((await d.locator('.am-step.locked').count()) === 2, 'the second and third steps wait for the person'); ok(await T('manager-save').isDisabled(), 'nothing can be saved yet'); await shot(admin, '1-window');
  await T('manager-search').fill(WHO); await T('manager-hit').first().click(); await T('manager-places').waitFor(); await admin.waitForTimeout(900);
  const kinds = await d.locator('.am-place').evaluateAll((l) => l.map((x) => x.dataset.kind + ':' + x.innerText.replace(/\s+/g, ' ')));
  ok(kinds.some((k) => k.startsWith('OWN')) && (await d.locator('.am-place[data-kind=OWN] input').isChecked()), 'their own unit is chosen beforehand', kinds.join(' | '));
  ok(kinds.some((k) => k.startsWith('ABOVE')), 'the units above it are offered', kinds.join(' | '));
  const gives = await T('manager-gives').locator('input').count(); ok(gives > 1 && (await T('manager-gives').locator('input:checked').count()) === gives, 'what they may give is all ticked at first'); await shot(admin, '2-steps');
  await T('manager-gives').locator('input').evaluateAll((l) => l.forEach((x) => x.click())); ok(/إعطاءها/.test(await text(T('manager-say'))) && await T('manager-save').isDisabled(), 'nothing ticked to give is refused with words');
  await T('manager-gives').locator('input').first().click(); await d.locator('input[data-right=DELEGATE]').click();
  const own = await text(d.locator('.am-place[data-kind=OWN] span').first()); await T('manager-save').click(); await d.waitFor({ state: 'detached' }); await admin.waitForTimeout(1800);
  ok(await line(admin).count() === 1, 'the new manager is in the table above the users'); const row = await text(line(admin).first());
  ok(row.includes(own) && /يعطي فقط/.test(row) && /تفويض إدارة الصلاحيات/.test(row), 'the line says the unit, the rights and what they give', row);
  await line(admin).first().scrollIntoViewIfNeeded(); await shot(admin, '3-table');
  const at = await text(admin.locator('.aw-title h2'));
  await T('add-manager').click(); await T('manager-search').fill(WHO); await T('manager-hit').first().click(); await admin.waitForTimeout(900); await T('manager-save').click();
  ok(/بالفعل/.test(await text(T('manager-error'))), 'appointing the same person on the same unit again is refused'); await admin.keyboard.press('Escape');
  await line(admin).first().getByTestId('manager-edit').click(); await T('manager-places').waitFor(); await admin.waitForTimeout(800);
  ok(await d.locator('input[data-right=DELEGATE]').isChecked() && (await T('manager-gives').locator('input:checked').count()) === 1, 'editing opens on what they have'); await d.locator('input[data-scope=ONE]').click(); await shot(admin, '4-edit');
  await d.locator('input[data-scope=BRANCH]').click(); await d.locator('input[type=date]').fill('2027-01-31'); await T('manager-save').click(); await d.waitFor({ state: 'detached' }); await admin.waitForTimeout(1500);
  ok(/2027|٢٠٢٧/.test(await text(line(admin).first())), 'the end is shown', await text(line(admin).first()));
  // the manager's own screen
  const mgr = await open(WHO, 'dark'); await unit(mgr, at); ok(await line(mgr).count() && !(await line(mgr).getByTestId('manager-edit').count()), 'they see themselves and cannot edit themselves');
  await mgr.getByTestId('add-manager').click(); await mgr.getByTestId('manager-search').fill('p'); await mgr.getByTestId('manager-search').fill('p0'); await mgr.waitForTimeout(1500);
  if (await mgr.locator('[data-testid=manager-hit]:enabled').count()) {
    await mgr.locator('[data-testid=manager-hit]:enabled').first().click(); await mgr.waitForTimeout(900);
    ok((await mgr.getByTestId('manager-gives').locator('input').count()) === 1, 'a delegate is offered only what they give themselves'); ok(/نهاية صلاحيتك/.test(await text(mgr.getByTestId('manager-dialog'))), 'and only until their own end');
  } else ok(false, 'someone to delegate to');
  await shot(mgr, '5-dark-delegate'); await mgr.keyboard.press('Escape'); await mgr.waitForTimeout(400); await shot(mgr, '6-dark-table');
  const small = await open('p14.admin', 'light', 420); await unit(small, at); await small.getByTestId('add-manager').click(); await small.getByTestId('manager-dialog').waitFor();
  ok(await small.evaluate(() => document.documentElement.scrollWidth <= innerWidth), 'no sideways scroll on a phone'); await shot(small, '7-phone');
  await unit(admin, at); await removeAll(); ok(!(await line(admin).count()), 'removed again');
} catch (e) { ok(false, 'the journey', e.message.split('\n').slice(0, 3).join(' ')); await shot(admin, 'x').catch(() => {}); }
await b.close(); console.log(failed ? failed + ' FAILED' : 'ALL PASSED'); process.exit(failed ? 1 : 0);
