// ADR-160: the whole way without HR, pressed through on the fictional environment (:8096). Units are made by hand, by name only; the
// directory's main unit and sub-unit are compared with them; two people are added by user number (one to their own unit, one elsewhere: «بالإنابة»); a third signs in and asks: the unit's
// manager agrees, then the system administrator gives the final approval. What the trial makes, it removes.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { mkdirSync } from 'node:fs';
import { spawnSync } from 'node:child_process';
const { BASE, PASSWORD, launch, newContext, signInManual, apiSession } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/no-hr-20261230/'; mkdirSync(OUT, { recursive: true });
const b = await launch(); let failed = 0, n = 0; const errors = [];
const ok = (c, w, got = '') => (console.log((c ? 'PASS  ' : 'FAIL  ') + w + (c ? '' : ' — ' + String(got).slice(0, 300))), c || failed++);
const ldap = (tool, input) => { const r = spawnSync('docker', ['exec', '-i', 'tmrkz-film-openldap-1', 'sh', '-c', `${tool} -x -H ldap://localhost -D "cn=admin,dc=tmrkz,dc=test" -w "$LDAP_ADMIN_PASSWORD"`], { input, encoding: 'utf8' }); if (r.status) throw new Error(r.stderr); };
const S = String(Date.now()).slice(-5), A = '7' + S, SUB = 'قسم الإمداد والتموين ' + S, MA = 'رئيسية أولى ' + S, MB = 'رئيسية ثانية ' + S;
const who = { mgr: 'u71' + S, act: 'u72' + S, ask: 'u73' + S }, dn = (u) => `uid=${u},ou=people,dc=tmrkz,dc=test`, b64 = (s) => Buffer.from(s).toString('base64');
const open = async (user) => { const p = await (await newContext(b, { viewport: { width: 1440, height: 1000 } })).newPage(); p.setDefaultTimeout(12000); p.on('pageerror', (e) => errors.push(e.message)); await signInManual(p, user); await p.waitForTimeout(1200); return p; };
const go = async (p, hash) => { await p.goto(BASE + '/#' + hash); await p.reload(); await p.waitForSelector('main#main'); await p.waitForTimeout(1200); };
const shot = (p, w) => p.screenshot({ path: `${OUT}${String(++n).padStart(2, '0')}-${w}.png`, fullPage: true });
const unit = async (p, name) => { await p.locator('.aw-find input').fill(name); await p.waitForTimeout(1200); await p.locator('.aw-hits [role=option]').first().click(); await p.getByTestId('aw-matrix').waitFor(); await p.waitForTimeout(1300); };
const row = (p, text) => p.getByTestId('aw-matrix').locator('tr', { hasText: text });
const admin = await open('p14.admin'); const T = (i) => admin.getByTestId(i); const root = await apiSession('p14.admin');
if ((await root.get('/settings/integration/directory')).body.source === 'SAVED') throw new Error('a directory is saved here: this trial would remove it');
const made = {}; let twin;
try {
  ldap('ldapadd', Object.entries(who).map(([k, u]) => `dn: ${dn(u)}\nobjectClass: inetOrgPerson\nuid: ${u}\ncn: ${u}\nsn:: ${b64({ mgr: 'مدير تجربة', act: 'منتدب تجربة', ask: 'طالب تجربة' }[k])}\nemployeeNumber: M${u}\ndepartmentNumber: ${A}\nphysicalDeliveryOfficeName:: ${b64(MA)}\nou:: ${b64(k === 'ask' ? SUB.replace('التموين', 'التمون') : SUB)}\nemployeeType:: ${b64('نقيب')}\ntitle:: ${b64('ضابط إداري')}\nuserPassword: ${PASSWORD}\n`).join('\n'));
  // 1. the units, by hand
  for (const [name, parent] of [[MA, ''], [MB, ''], [SUB, MA], [SUB, MB]]) {
    await go(admin, 'org'); await admin.getByRole('button', { name: '＋ وحدة جديدة' }).click(); const f = T('unit-form');
    await f.getByLabel('اسم الوحدة').fill(name);
    await f.locator('select').selectOption(parent ? { value: made[parent] } : ''); if (!parent) await T('unit-main').check(); await shot(admin, 'unit-window');
    const [r] = await Promise.all([admin.waitForResponse((x) => x.url().endsWith('/organizations') && x.request().method() === 'POST'), admin.locator('dialog[open] button.primary').click()]);
    const j = await r.json(); if (name === SUB && parent === MB) twin = j.id; else made[name] = j.id; await f.waitFor({ state: 'detached' });
  }
  ok(Object.keys(made).length === 3, 'units are made by hand, without HR and without typing any number');
  // 2. the directory's variables
  await go(admin, 'settings'); await T('settings-nav-identity').click(); const card = T('integration-directory');
  await card.getByLabel('اسم مستخدم للتجربة').fill(who.ask); await card.getByLabel('كلمة مروره').fill(PASSWORD); await T('directory-test').click(); await T('directory-pick').waitFor();
  for (const [l, v] of [['اسم الشخص', 'sn'], ['الرتبة', 'employeeType'], ['المنصب', 'title'], ['رقم الوحدة الرئيسية', 'departmentNumber'], ['اسم الوحدة الرئيسية', 'physicalDeliveryOfficeName'], ['اسم الوحدة الفرعية', 'ou']]) await card.getByLabel('متغير ' + l, { exact: true }).selectOption(v);
  await T('directory-pick-save').click(); await admin.getByText(/حُفظ الاختيار|حُفظت إعدادات/).first().waitFor(); ok(true, 'the variables are chosen and saved');
  // 3. added by user number, before they ever signed in
  const add = async (name, u, manager) => { await go(admin, 'permissions'); await unit(admin, name);
    await T('add-user').click(); await T('add-by-login').check(); await T('add-user-login').fill(u); await T('add-user-save').click(); await T('add-user-dialog').waitFor({ state: 'detached' });
    if (manager) { await admin.waitForTimeout(800); await T('add-manager').click(); await T('manager-search').fill(u); await T('manager-hit').first().click(); await T('manager-places').waitFor(); await admin.waitForTimeout(600); await T('manager-save').click(); await T('manager-dialog').waitFor({ state: 'detached' }); } };
  await add(MA, who.mgr, true); await add(MB, who.act); ok(true, 'two people are added without HR; one is made the unit\'s access manager');
  // 4. they sign in
  const act = await open(who.act); await act.context().close(); const mgr = await open(who.mgr);
  await go(admin, 'permissions'); await unit(admin, MB); const line = (await row(admin, 'منتدب تجربة').innerText()).replace(/\s+/g, ' ');
  ok(/بالإنابة/.test(line), 'added away from their own unit: «بالإنابة» after the first sign-in', line); ok(/نقيب/.test(line) && /ضابط إداري/.test(line) && line.includes('M' + who.act), 'rank, position and number come from the directory', line); await shot(admin, 'acting');
  // 5. somebody nobody added signs in and asks
  const ask = await open(who.ask); await go(ask, 'requestAccess'); const page = (await ask.locator('main').innerText()).replace(/\s+/g, ' ');
  ok(page.includes(SUB) && page.includes(MA), 'their own unit and main unit are known at once', page.slice(0, 300));
  await go(mgr, 'permissions'); await unit(mgr, SUB); ok(await row(mgr, 'طالب تجربة').count(), 'the unit\'s manager sees them in the unit without adding them'); await shot(mgr, 'manager-list');
  await ask.locator('[data-role=STATIONING_REQUESTER]').check(); await ask.getByRole('button', { name: 'إرسال طلب الصلاحية' }).click(); await ask.getByTestId('access-status').first().waitFor(); await ask.waitForTimeout(1000); await shot(ask, 'sent');
  const number = (await ask.locator('main').innerText()).match(/ص-\d{4}\/\d{4}/)?.[0]; ok(number, 'the request is sent'); const item = (p) => p.locator(`[data-testid=access-item][data-request="${number}"]`);
  await go(admin, 'accessInbox'); ok(!(await item(admin).count()), 'the administrator does not decide before the unit');
  const other = await open('p13.other'); await go(other, 'accessInbox'); ok(!(await other.locator('main').innerText()).includes(number), 'another unit\'s manager does not see it');
  await go(mgr, 'accessInbox'); await item(mgr).waitFor(); await shot(mgr, 'manager-review'); ok((await item(mgr).innerText()).includes('مطابقة تقريبية'), 'a slip in the unit\'s name is accepted and shown to the reviewer'); await item(mgr).getByTestId('access-approve').click(); await item(mgr).waitFor({ state: 'detached' }); ok(true, 'the unit\'s manager received it and agreed');
  ok(!(await (await apiSession(who.ask)).get('/me')).body.grants.length, 'nothing is given before the final approval');
  await go(admin, 'accessInbox'); await item(admin).waitFor(); await shot(admin, 'final'); await item(admin).getByTestId('access-approve').click(); await item(admin).waitFor({ state: 'detached' }); ok(true, 'the system administrator received it and approved');
  await ask.reload(); await ask.waitForTimeout(1500); ok((await (await apiSession(who.ask)).get('/me')).body.grants.some((g) => JSON.stringify(g).includes('STATIONING_REQUESTER')), 'the permission is in force'); await shot(ask, 'granted');
} catch (e) { ok(false, 'stopped', e.message.split('\n').slice(0, 4).join(' | ')); let i = 0; for (const c of b.contexts()) for (const p of c.pages()) await p.screenshot({ path: `${OUT}fail-${i++}.png` }).catch(() => {}); }
// as before: the settings, the units with everything under them, the directory's entries
await admin.evaluate(async () => { await fetch('/api/v1/settings/integration/directory', { method: 'DELETE', headers: { 'X-Requested-With': 'mover' } }); });
ok((await root.get('/settings/integration/directory')).body.source === 'ENV', 'the directory settings are as before');
const left = [made[SUB], twin, made[MA], made[MB]].filter(Boolean); console.log('made', JSON.stringify({ units: left, people: Object.values(who) }));
for (const id of left) { const d = await root.post('/start-fresh/units/delete', { unitIds: [id], reason: 'نهاية التجربة', confirm: 'حذف نهائي' }); ok(d.status === 200, 'a trial unit is removed', JSON.stringify(d.body)); }
ldap('ldapdelete', Object.values(who).map(dn).join('\n') + '\n');
ok(!errors.length, 'no page errors', errors.join(' | ')); await b.close();
console.log(failed ? failed + ' FAILED' : 'ALL PASSED'); process.exitCode = failed ? 1 : 0;
