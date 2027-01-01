// Permissions from the screens, by unit and by level, for people the directory alone knows (fictional environment, :8096). Parts, each about a
// minute: P=setup, then P=add, then P=enter, then P=change and P=clean. What is expected is what stands in the directory, word by word.
import { spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, readFileSync, writeFileSync } from 'node:fs';
import { BASE, PASSWORD, film } from './ui.mjs';
const { apiSession } = await import('../lib/browser.mjs');
const P = process.env.P, D = 'docs/evidence/full-ui-20270101/'; mkdirSync(D, { recursive: true });
const FILE = D + 'people.json', S = existsSync(FILE) && P !== 'setup' ? JSON.parse(readFileSync(FILE, 'utf8')).S : String(Date.now()).slice(-5);
const M = 'القيادة الرئيسية أ', A1 = 'إدارة الخدمات أ', A11 = 'قسم الحركة أ', U = (n) => 'شعبة أ' + n;
// who: unit in the directory, where they are added, the role, and how it is given [unit, mode, levels]
export const WHO = {
  reqone: { sub: U(1), at: U(1), rank: 'ملازم أول', title: 'ضابط تخطيط', name: 'سالم التجريبي الأول', role: 'STATIONING_REQUESTER', give: [A11, 'ONE'] },
  reqall: { sub: A11, at: A11, rank: 'نقيب', title: 'ضابط إداري', name: 'خالد التجريبي الثاني', role: 'STATIONING_REQUESTER', give: [A11, 'BRANCH'] },
  reqlvl: { sub: A1, at: A1, rank: 'رائد', title: 'رئيس فرع', name: 'راشد التجريبي الثالث', role: 'STATIONING_REQUESTER', give: [A1, 'LEVELS', [9]] },
  view: { sub: U(2), at: U(2), rank: 'رقيب', title: 'كاتب', name: 'ماجد التجريبي الرابع', role: 'POSTURE_VIEWER', give: [U(2), 'ONE'] },
  chain: { sub: A11, at: A11, rank: 'مقدم', title: 'رئيس القسم', name: 'حمد التجريبي الخامس', role: 'CHAIN_APPROVER', give: [A11, 'ONE'] },
  ops: { sub: A1, at: A1, rank: 'عقيد', title: 'مدير العمليات', name: 'سيف التجريبي السادس', role: 'UNIT_OPERATIONS_APPROVER', give: [M, 'BRANCH'] },
  fin: { sub: A1, at: A1, rank: 'عميد', title: 'المدير', name: 'علي التجريبي السابع', role: 'FINAL_APPROVER', give: [M, 'BRANCH'] },
  away: { sub: 'إدارة ب1', main: 'القيادة الرئيسية ب', at: U(3), rank: 'وكيل', title: 'منتدب', name: 'منصور التجريبي الثامن', role: 'POSTURE_VIEWER', give: [U(3), 'ONE'] },
  bare: { sub: U(4), at: U(4), name: 'ناصر التجريبي التاسع', role: null },
  lost: { sub: 'وحدة غير معروفة', main: 'قيادة غير معروفة', name: 'عمر التجريبي العاشر', rank: 'عريف', title: 'سائق', role: null },
};
for (const [k, w] of Object.entries(WHO)) { w.key = k; w.uid = 'x' + k + S; w.no = '9' + S + Object.keys(WHO).indexOf(k); w.main ??= M; }
const dn = (u) => `uid=${u},ou=people,dc=tmrkz,dc=test`, b64 = (s) => Buffer.from(s).toString('base64');
const ldap = (tool, input) => { const r = spawnSync('docker', ['exec', '-i', 'tmrkz-film-openldap-1', 'sh', '-c', `${tool} -x -H ldap://localhost -D "cn=admin,dc=tmrkz,dc=test" -w "$LDAP_ADMIN_PASSWORD"`], { input, encoding: 'utf8' }); if (r.status) throw new Error(r.stderr); };
const F = await film('access-' + P); const { ok, open, done } = F; const T = (p, i) => p.getByTestId(i); const flat = (s) => (s ?? '').replace(/\s+/g, ' ').trim();
const pic = (p, w) => p.screenshot({ path: `${D}${P}-${w}.png`, fullPage: true });
const go = async (p, h, w = 1500) => { await p.goto(BASE + '/#' + h); await p.reload(); await p.waitForSelector('main#main'); await p.waitForTimeout(w); };
const unit = async (p, name) => { await go(p, 'permissions', 900); await p.locator('.aw-find input').fill(name); await p.waitForTimeout(1000); await p.locator('.aw-hits [role=option]').filter({ has: p.locator('b', { hasText: name }) }).first().click(); await T(p, 'aw-matrix').waitFor(); await p.waitForTimeout(1100); };
const row = (p, w) => T(p, 'aw-matrix').locator('tbody tr', { hasText: w.uid });
const step = async (what, p, f) => { try { await f(); } catch (e) { ok(false, what + ' — توقف', e.message.split('\n').slice(0, 3).join(' | ')); await pic(p, 'fail-' + what.replace(/\s+/g, '-')).catch(() => 0); } const real = p.trouble.filter((t) => !/^403 GET/.test(t)); if (real.length) ok(false, what + ': خطأ خفي', [...new Set(real)].join(' || ')); p.trouble.length = 0; };
const queue = (list, n, f) => Promise.all(Array.from({ length: n }, async () => { for (let x; (x = list.shift());) await f(x); }));
const all = Object.values(WHO).filter((w) => !process.env.ONLY_WHO || process.env.ONLY_WHO.split(',').includes(w.key));
const LABEL = { ONE: 'هذه الوحدة فقط', BRANCH: 'الوحدة وما دونها', LEVELS: 'مستويات محددة' };
const parts = {
  setup: async () => {
    const root = await apiSession('p14.admin'); if ((await root.get('/settings/integration/directory')).body.source === 'SAVED') throw new Error('a directory is saved here: this trial would remove it');
    if (existsSync(FILE)) { const old = JSON.parse(readFileSync(FILE, 'utf8')).people; try { ldap('ldapdelete -c', old.map(dn).join('\n') + '\n'); } catch { /* already gone */ } }
    writeFileSync(FILE, JSON.stringify({ S, people: all.map((w) => w.uid) }));
    ldap('ldapadd', all.map((w) => `dn: ${dn(w.uid)}\nobjectClass: inetOrgPerson\nuid: ${w.uid}\ncn: ${w.uid}\nsn:: ${b64(w.name)}\nemployeeNumber: ${w.no}\nphysicalDeliveryOfficeName:: ${b64(w.main)}\nou:: ${b64(w.sub)}\n${w.rank ? `employeeType:: ${b64(w.rank)}\n` : ''}${w.title ? `title:: ${b64(w.title)}\n` : ''}userPassword: ${PASSWORD}\n`).join('\n'));
    const p = await open('p14.admin'); await step('متغيرات الدليل', p, async () => {
      await go(p, 'settings'); await T(p, 'settings-nav-identity').click(); const c = T(p, 'integration-directory'); await c.getByLabel('اسم مستخدم للتجربة').fill(WHO.reqone.uid); await c.getByLabel('كلمة مروره').fill(PASSWORD); await T(p, 'directory-test').click(); await T(p, 'directory-pick').waitFor();
      for (const [l, v, want] of [['اسم الشخص', 'sn', WHO.reqone.name], ['الرتبة', 'employeeType', WHO.reqone.rank], ['المنصب', 'title', WHO.reqone.title], ['اسم الوحدة الرئيسية', 'physicalDeliveryOfficeName', M], ['اسم الوحدة الفرعية', 'ou', U(1)]]) { const s = c.getByLabel('متغير ' + l, { exact: true }); await s.selectOption(v); const t = flat(await T(p, 'directory-pick').locator('tr').filter({ has: p.locator(`select[aria-label="متغير ${l}"]`) }).locator('td').last().innerText()); ok(t === want, `«${l}» يُقرأ كما في الدليل`, t); }
      await pic(p, 'variables'); await T(p, 'directory-pick-save').click(); await p.getByText(/حُفظ الاختيار|حُفظت إعدادات/).first().waitFor(); ok(true, 'حُفظت المتغيرات');
    }); },
  add: async () => { const list = all.filter((w) => w.at); await queue(list, 3, async (w) => {
    const p = await open('p14.admin'); await step('إضافة ' + w.key, p, async () => {
      await unit(p, w.at); if (!(await row(p, w).count())) { await T(p, 'add-user').click(); await T(p, 'add-by-login').check(); await T(p, 'add-user-login').fill(w.uid); await T(p, 'add-user-save').click(); await T(p, 'add-user-dialog').waitFor({ state: 'detached' }); } await row(p, w).waitFor(); await p.waitForTimeout(900);
      const before = flat(await row(p, w).innerText()); ok(!before.includes('undefined'), `${w.key}: أضيف برقم الـU قبل أول دخول`, before);
      if (!w.role) return;
      const cell = () => row(p, w).locator(`[data-cell=${w.role}]`); await cell().click(); await T(p, 'units-dialog').waitFor(); const d = T(p, 'units-dialog'); const [at, mode, levels] = w.give;
      if (at !== w.at) { await d.locator('.ud-tree input').first().fill(at); await p.waitForTimeout(1300); await d.locator('.ud-tree .ut-match').filter({ hasText: at }).first().locator('input[type=checkbox]').check(); await d.getByRole('button', { name: 'إزالة ' + w.at, exact: true }).click(); }
      await p.waitForTimeout(500); ok((await d.getByTestId('unit-row').count()) === 1, `${w.key}: وحدة واحدة مختارة`, await d.getByTestId('unit-row').allInnerTexts());
      await d.getByTestId('unit-row').locator('select').selectOption(mode); if (levels) { await p.waitForTimeout(500); for (const l of levels) await d.locator('.ud-levels label').filter({ hasText: new RegExp(`^\\s*${l}\\s*$`) }).locator('input').check(); } await p.waitForTimeout(900);
      const covered = flat(await T(p, 'unit-covered').innerText()); await pic(p, 'units-' + w.key); await T(p, 'units-save').click(); await T(p, 'units-dialog').waitFor({ state: 'detached' }); await p.waitForTimeout(1500);
      const t = flat(await cell().innerText()); ok(t.includes(at) && t.includes(LABEL[mode]), `${w.key}: الخلية تقول «${at} — ${LABEL[mode]}»`, t + ' / ' + covered); await pic(p, 'saved-' + w.key);
    }); await p.context().close(); }); },
  enter: async () => { await queue([...all], 4, async (w) => {
    const p = await open(w.uid); await step('أول دخول ' + w.key, p, async () => {
      const me = await p.evaluate(async () => (await fetch('/api/v1/me')).json()); const g = me.grants?.map((x) => x.roleCode).join() ?? '';
      ok(g === (w.role ?? ''), `${w.key}: صلاحيته بعد أول دخول هي ما أُعطي بالضبط`, g || 'لا شيء');
      ok(me.displayName === w.name && me.employeeNo === w.no, `${w.key}: الاسم والرقم من الدليل`, me.displayName + ' ' + me.employeeNo);
      ok((me.who?.rank ?? '') === (w.rank ?? '') && (me.who?.position ?? '') === (w.title ?? ''), `${w.key}: الرتبة والمنصب من الدليل`, JSON.stringify(me.who)); ok(me.who?.mainUnit === w.main && me.who?.unit === w.sub, `${w.key}: الوحدة الرئيسية والفرعية من الدليل`, JSON.stringify(me.who));
      await p.locator('.tz-avatar-btn').click(); const menu = flat(await p.locator('.tz-identity-pop').innerText()); for (const x of [w.name, w.no, w.rank, w.title, w.sub].filter(Boolean)) ok(menu.includes(x), `${w.key}: «${x}» في قائمته`, menu); await pic(p, 'menu-' + w.key); await p.keyboard.press('Escape');
      const nav = await p.locator('header.tz-top a[href^="#"]:visible').evaluateAll((l) => l.map((a) => a.innerText.trim()).filter(Boolean)); console.log('NAV', w.key, nav.join(' | '));
      if (w.role === 'STATIONING_REQUESTER') { await p.locator('[data-nav=RESTATIONING]').first().click(); await p.waitForTimeout(3500); const camps = await p.locator('[data-camp-pick]').allInnerTexts(); console.log('CAMPS', w.key, camps.map(flat).join(' | ')); await pic(p, 'camps-' + w.key); }
      if (!w.role) { await go(p, 'requestAccess'); const t = flat(await p.locator('main').innerText()); for (const x of [w.name, w.no, w.sub, w.main, w.rank, w.title].filter(Boolean)) ok(t.includes(x), `${w.key}: «${x}» في صفحة طلب الصلاحية`, t.slice(0, 500)); await pic(p, 'ask-' + w.key); }
    }); await p.context().close(); });
  },
  rows: async () => { await queue([...all], 3, async (w) => { const p = await open('p14.admin'); await step('جدول ' + w.key, p, async () => {
      if (!w.at) { await go(p, 'permissions'); const x = T(p, 'aw-without-unit'); await x.locator('summary').click(); const t = flat(await x.innerText()); ok(t.includes(w.uid) || t.includes(w.name), 'lost: في «دخلوا بلا وحدة»', t); await pic(p, 'lost'); return; }
      await unit(p, w.at); const r = row(p, w); const cells = (await r.locator('td').allInnerTexts()).map(flat); ok(cells[1] === w.no, `${w.key}: الرقم العسكري`, cells[1]); ok(cells[2] === (w.rank ?? '—'), `${w.key}: الرتبة`, cells[2]); ok(cells[3].startsWith(w.name), `${w.key}: الاسم`, cells[3]); ok(cells[4] === w.uid, `${w.key}: رقم الـU`, cells[4]); ok(cells[5] === (w.title ?? '—'), `${w.key}: المنصب`, cells[5]);
      ok(/بالإنابة/.test(cells[3]) === (w.sub !== w.at), `${w.key}: «بالإنابة» فقط لمن ليست وحدته`, cells[3]); ok(!/بدون موارد/.test(cells[3]), `${w.key}: لا يبقى «بدون موارد» بعد أول دخول`, cells[3]);
      await r.locator('.aw-name').click(); const c = T(p, 'account-card'); await c.waitFor(); await p.waitForTimeout(500); const t = flat(await c.innerText()); ok([w.sub, w.main, w.rank, w.title].filter(Boolean).every((x) => t.includes(x)) && /سجّل الدخول من قبل/.test(t), `${w.key}: بطاقة الحساب كاملة`, t); await pic(p, 'card-' + w.key);
    }); await p.context().close(); }); },
};
try { await parts[P](); } catch (e) { ok(false, 'توقف', e.message.slice(0, 400)); }
await done();
