// «إدارة الطلبات» (ADR-143) from the screens only, on the fictional environment: a request waits at a unit, reaches an approver
// added later, and is directed from the hierarchy when it is stuck. ONLY="…" runs some scenes; NUM=… continues with one request.
import { mkdirSync } from 'node:fs';
import { film, at, frame, click } from './ui.mjs';
const F = await film('direct'); const { ok, open, nav, reload, scene, done } = F;
const D = 'docs/evidence/direct-20261228/'; mkdirSync(D, { recursive: true });
let n = 0; let num = process.env.NUM; let access = process.env.ACCESS;
const B = 'القيادة الرئيسية ب'; const A1 = 'إدارة الخدمات أ';
const T = (p, i) => p.getByTestId(i);
const pic = (p, w) => p.screenshot({ path: `${D}${String(++n).padStart(2, '0')}-${w}.png` });
const main = (p) => p.locator('main').innerText();
const flat = (s) => s.replace(/\s+/g, ' ').slice(0, 280);
const go = async (p, h, w = 2500) => { await p.evaluate((x) => { location.hash = x; }, h); await p.waitForTimeout(w); };
const clean = (p) => ok(!p.trouble.length, p.who + ': دون أخطاء خفية', p.trouble.join(' ; '));

/** «إيقاف الحساب» or «تفعيل الحساب» from the account card, found by the login */
const account = async (p, login, on) => {
  await go(p, 'home', 800); await nav(p, 'مركز الصلاحيات'); await p.locator('.aw-find').waitFor(); const find = p.locator('.aw-find');
  await find.getByRole('radio', { name: 'الأشخاص' }).click(); await find.locator('input').first().fill(login); await p.waitForTimeout(1500);
  await find.getByRole('option').first().click(); await p.waitForTimeout(2500);
  await p.locator('tr', { hasText: login }).locator('.aw-name').first().click(); await p.waitForTimeout(1200);
  const b = T(p, 'ac-toggle'); const want = on ? 'تفعيل الحساب' : 'إيقاف الحساب';
  if ((await b.innerText()) === want) {
    await b.click(); await p.waitForTimeout(800);
    if (!on) { const d = p.locator('dialog[open]').last(); await d.locator('textarea, input').last().fill('تجربة طلب بلا معتمد'); await d.locator('button.primary, button.danger').last().click(); }
    await p.waitForTimeout(1500);
  }
  ok((await b.innerText()) !== want, `${want}: ${login}`);
  await p.locator('dialog[open]').getByRole('button', { name: 'إغلاق', exact: true }).last().click();
};
/** «إضافة مستخدم»: the person, the role by its name, the unit from the tree */
const appoint = async (p, who, role, unit) => {
  await go(p, 'home', 800); await nav(p, 'مركز الصلاحيات'); await T(p, 'add-user-top').click(); await p.waitForTimeout(1500);
  await T(p, 'add-user-search').fill(who); await p.locator('.au-search button').click(); await p.waitForTimeout(1500);
  await T(p, 'add-user-hit').first().click(); await p.waitForTimeout(800);
  const card = p.locator('.au-roles').getByText(role, { exact: true });
  if (await card.count()) await card.first().click();
  else { const s = T(p, 'add-user-other'); await s.selectOption({ label: (await s.locator('option').allInnerTexts()).find((x) => x.startsWith(role)) }); }
  await p.waitForTimeout(600);
  if (await T(p, 'add-user-unit-change').getAttribute('aria-expanded') !== 'true') await T(p, 'add-user-unit-change').click();
  await T(p, 'add-user-tree').locator('input').first().fill(unit); await p.waitForTimeout(1500);
  await T(p, 'add-user-tree').locator('[data-found=match]').filter({ hasText: unit }).first().click(); await p.waitForTimeout(700);
  const why = p.locator('dialog[open]').getByLabel('السبب'); if (await why.count()) await why.first().fill('معتمد جديد للجهة');
  await pic(p, 'appoint'); await p.locator('dialog[open]').getByRole('button', { name: 'إضافة', exact: true }).click(); await p.waitForTimeout(2500);
  const bad = p.locator('dialog[open] [role=alert]'); ok(!(await bad.count()), `أُضيف ${who} «${role}» في ${unit}`, (await bad.allInnerTexts()).join());
};
const manage = async (p, number) => { await go(p, 'home', 800); await nav(p, 'إدارة الطلبات'); const r = p.locator(`[data-testid=rh-row][data-number="${number}"]`); await r.first().waitFor(); return r.first(); };
const openRow = async (p, number) => { const r = await manage(p, number); const text = flat(await r.innerText()); await T(r, 'rq-open').click(); await T(p, 'open-step').waitFor(); await p.waitForTimeout(500); return text; };
const choose = async (p, unit) => { const t = T(p, 'direct-tree'); await t.locator('input').first().fill(unit); await p.waitForTimeout(1500); await t.locator('[data-found=match]').filter({ hasText: unit }).first().click(); await p.waitForTimeout(1500); };
const waiting = async (p, number) => { await nav(p, 'الاعتمادات'); return T(p, 'approval-item').filter({ hasText: number }); };
const approve = async (p, number) => { const i = await waiting(p, number); if (!ok(await i.count(), `${p.who}: وصله ${number}`)) return pic(p, 'missing'); await i.first().click(); await p.waitForTimeout(3000); await pic(p, 'decide'); await p.locator('.rs-actions').getByRole('button', { name: 'اعتماد الطلب', exact: true }).click(); await p.waitForTimeout(3000); await reload(p); ok(!(await p.locator('.rs-actions').getByRole('button', { name: 'اعتماد الطلب', exact: true }).count()), `${p.who}: اعتمد`); };

await scene('المعتمدون غائبون', async () => {
  const p = await open('p14.admin'); await account(p, 'p06.h1', false);
  await account(p, 'p07.h2', false); clean(p);
});
await scene('طلب بلا معتمد', async () => {
  const p = await open('p01.new'); const km = 1 / 101; const day = (k) => new Date(Date.now() + k * 864e5 + 4 * 36e5).toISOString().slice(0, 10);
  const from = Number(process.env.FROM ?? 40); const [cx, cy] = [56 - 3 * km, 24.73]; const next = async () => { await T(p, 'areas-next').click(); await p.waitForTimeout(1300); };
  const place = async (w, a, b, near) => { await frame(p, [near, [a, b]]); await T(p, w).click(); await click(p, await at(p, a, b), 1300); };
  await p.locator('[data-nav=RESTATIONING]').first().click(); await p.waitForTimeout(3500); await p.locator('[data-camp-pick]').first().click(); await p.waitForTimeout(800);
  await T(p, 'kind-temporary').click(); await p.waitForTimeout(500); const d = T(p, 'temporary-dates').locator('input[type=date]'); await d.nth(0).fill(day(from)); await d.nth(1).fill(day(from + 6)); await next();
  await place('place-site', cx, cy, [56, 24.7]); await next(); await place('place-primary', cx + 6.4 * km, cy, [cx, cy]); await next(); await place('copy-alternative', cx + 6.4 * km, cy + 4 / 111, [cx + 6.4 * km, cy]); await next();
  await p.locator('.sw-steps button').last().click(); await p.waitForTimeout(1200); await p.getByLabel('سبب الطلب').fill('صيانة مؤقتة للموقع'); await pic(p, 'before-send');
  await T(p, 'send-areas').click(); await p.waitForTimeout(3500); const s = T(p, 'areas-sent'); ok(await s.count(), 'أُرسل الطلب دون معتمد', flat(await main(p))); num = (await s.innerText()).match(/ت-\d+\/\d+/)?.[0]; console.log('NUM', num); clean(p);
});
await scene('عالق ثم توجيه', async () => {
  const p = await open('p14.admin'); const row = await openRow(p, num); ok(/عالق/.test(row), 'الطلب عالق في القائمة', row); await pic(p, 'stuck');
  ok(await p.locator('dialog[open] .note.red').count(), 'السبب بالعربية', flat(await T(p, 'rh-diagnosis').innerText()));
  await T(p, 'direct-open').click(); await p.waitForTimeout(1500); await pic(p, 'tree');
  ok((await T(p, 'direct-tree').innerText()).length > 20, 'الشجرة من أعلاها', flat(await T(p, 'direct-tree').innerText()));
  await choose(p, B); await pic(p, 'nobody'); ok(await T(p, 'direct-nobody').count(), 'جهة بلا معتمد مرفوضة مع السبب', await T(p, 'direct-nobody').innerText().catch(() => ''));
  await T(p, 'direct-reason').fill('لا معتمد في الوحدة حالياً'); ok(await T(p, 'direct-save').isDisabled(), 'الزر معطل');
  await p.keyboard.press('Escape'); await p.waitForTimeout(400); if (await p.locator('dialog[open]').count()) await p.locator('dialog[open]').getByRole('button', { name: 'إغلاق' }).first().click(); await appoint(p, 'p16.branch', 'معتمد السلسلة الهرمية', B);
  await openRow(p, num); await T(p, 'direct-open').click(); await p.waitForTimeout(1200); await choose(p, B); ok(/الجهة الأعلى/.test(await T(p, 'direct-people').innerText()), 'يظهر من يقرر', await T(p, 'direct-people').innerText());
  await T(p, 'direct-reason').fill('لا معتمد في الوحدة حالياً'); await pic(p, 'ready'); await T(p, 'direct-save').click(); await p.waitForTimeout(3000); await pic(p, 'directed');
  ok(!(await p.locator('dialog[open] .note.red').count()), 'لم يعد عالقاً', flat(await T(p, 'rh-diagnosis').innerText())); clean(p);
  const r = await open('p01.new'); await nav(r, 'متابعة الطلبات'); await r.locator('[data-tab=running]').click(); await r.waitForTimeout(800); const line = r.locator('.rb-row', { hasText: num }); ok(await line.count(), 'صاحبه يرى أين هو', flat(await line.first().innerText())); await pic(r, 'requester'); clean(r);
});
await scene('الجهة تقرر', async () => { const p = await open('p16.branch'); await approve(p, num); clean(p); });
await scene('معتمد يضاف لاحقاً', async () => {
  const p = await open('p14.admin'); const row = await openRow(p, num); console.log(row); await pic(p, 'second-level'); ok(/عالق/.test(row), 'المرحلة التالية بلا معتمد', row); await p.keyboard.press('Escape');
  await appoint(p, 'p12.view', 'معتمد السلسلة الهرمية', A1); clean(p);
  const l = await open('p12.view'); await approve(l, num); clean(l);
});
await scene('عودة المعتمدين', async () => { const p = await open('p14.admin'); await account(p, 'p06.h1', true); await account(p, 'p07.h2', true); clean(p); });
await scene('طلب صلاحية', async () => {
  const p = await open(process.env.ASKER ?? 'p05.req'); await go(p, 'requestAccess'); if (await T(p, 'access-withdraw').count()) { access = (await T(p, 'access-mine').locator('li').first().innerText()).match(/ص-\d+\/\d+/)?.[0]; } else {
    if (!(await p.locator('[data-role][aria-pressed=true], [data-role][aria-checked=true], [data-role] input:checked').count())) await p.locator('[data-role]:not([aria-disabled=true]):not(:disabled)').first().click();
    await p.getByLabel('سبب الطلب').fill('أحتاجها لمتابعة العمل'); await p.getByRole('button', { name: /إرسال طلب الصلاحية/ }).click(); await p.waitForTimeout(3000); access = (await T(p, 'access-mine').locator('li').first().innerText()).match(/ص-\d+\/\d+/)?.[0]; }
  ok(access, 'رقم طلب الصلاحية', access); const a = await open('p14.admin'); await appoint(a, 'p13.other', 'مدير صلاحيات الوحدة', B); console.log(await openRow(a, access)); await T(a, 'direct-open').click(); await a.waitForTimeout(1200); await choose(a, B); await pic(a, 'access-direct');
  ok(await T(a, 'direct-people').count(), 'مدير صلاحيات الجهة الأخرى يظهر', flat(await T(a, 'rh-diagnosis').innerText())); await T(a, 'direct-reason').fill('مدير صلاحيات الوحدة في إجازة'); await T(a, 'direct-save').click(); await a.waitForTimeout(3000); await pic(a, 'access-directed'); clean(a);
  const m = await open('p13.other'); await go(m, 'accessInbox'); ok(await m.locator(`[data-request="${access}"]`).count(), 'وصل إلى مدير صلاحيات الجهة التي وُجّه إليها'); await pic(m, 'access-there'); clean(m);
  await openRow(a, access); await a.getByRole('button', { name: 'إرجاع إلى الجهة الأصلية' }).click(); await a.waitForTimeout(500); await a.locator('.rq-direct-form textarea').fill('عاد مدير الصلاحيات'); await a.locator('.rq-direct-form button.primary').click(); await a.waitForTimeout(3000); await pic(a, 'access-back');
  const o = await open('p02.access'); await go(o, 'accessInbox'); ok(await o.locator(`[data-request="${access}"]`).count(), 'عاد إلى مدير صلاحيات الوحدة'); clean(o); clean(a);
});
await scene('حجز مرفق', async () => {
  const p = await open('p14.admin'); const which = process.env.FACILITY ?? 'م-2026/0001'; if (!process.env.FACILITY) await appoint(p, 'p15.fyi', 'مراجع المرافق', 'القيادة الرئيسية ج'); console.log(await openRow(p, which));
  await T(p, 'direct-open').click(); await p.waitForTimeout(1200); await choose(p, 'القيادة الرئيسية ج'); ok(await T(p, 'direct-people').count(), 'مراجع الجهة يظهر', flat(await T(p, 'direct-step').innerText()));
  await T(p, 'direct-reason').fill('مراجع المرافق غير موجود حالياً'); await T(p, 'direct-save').click(); await p.waitForTimeout(3000); await pic(p, 'facility-directed'); clean(p);
  const r = await open('p15.fyi'); await nav(r, 'الاعتمادات'); const b = r.locator('main button', { hasText: which }); ok(await b.count(), 'وصل حجز المرفق إلى الجهة'); await b.first().click(); await r.waitForTimeout(1500); await pic(r, 'facility-there'); ok(!/عرض طلب في إدارة الطلبات/.test(await main(r)) && /توجيه|وُجّه/.test(await main(r)), 'السجل فيه التوجيه لا فتح المدير للطلب');
  await r.getByRole('button', { name: /إحالة للدراسة/ }).click(); await r.waitForTimeout(1000); const d = r.locator('dialog[open]'); for (const x of await d.locator('textarea').all()) await x.fill('لا مانع'); await d.locator('button.primary').last().click(); await r.waitForTimeout(3000); await reload(r); await nav(r, 'الاعتمادات'); ok(!(await r.locator('main button', { hasText: which }).filter({ hasText: 'بانتظار قرارك' }).count()), 'قررت الجهة خطوتها'); clean(r);
});
await scene('مظهر', async () => {
  for (const [k, o] of [['dark', { colorScheme: 'dark' }], ['phone', { viewport: { width: 390, height: 844 }, hasTouch: true }]]) {
    const p = await open('p14.admin', o); if (k === 'dark') await p.evaluate(() => { document.documentElement.dataset.theme = 'dark'; });
    await go(p, 'requestHealth', 3000); await pic(p, k); await T(p, 'rq-open').first().click(); await p.waitForTimeout(1500); if (await T(p, 'direct-open').count()) { await T(p, 'direct-open').first().click(); await p.waitForTimeout(1500); await T(p, 'direct-step').scrollIntoViewIfNeeded(); } await pic(p, k + '-direct');
    ok(await p.evaluate(() => document.documentElement.scrollWidth - innerWidth) <= 2, k + ': لا فيض أفقي'); clean(p);
  }
});
await done();
