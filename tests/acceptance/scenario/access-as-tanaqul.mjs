// ADR-153: giving and asking for permissions as «تنقل», pressed through on the fictional environment (:8096). Whoever signs in is listed in
// their own unit to its access manager only; they tick and may give a reason; «موافق», then the final approver sets level and unit.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { mkdirSync } from 'node:fs';
const { BASE, launch, newContext, signInManual, apiSession } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/access-20261230/'; mkdirSync(OUT, { recursive: true });
const b = await launch(); let failed = 0, n = 0; const errors = [];
const ok = (c, what, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + what + (c ? '' : ' — ' + String(got).slice(0, 300))), c || failed++);
const open = async (user) => { const p = await (await newContext(b)).newPage(); p.setDefaultTimeout(9000); p.on('pageerror', (e) => errors.push(e.message)); await signInManual(p, user); await p.waitForTimeout(1500); return p; };
const go = async (p, hash) => { await p.goto(BASE + '/#' + hash); await p.reload(); await p.waitForSelector('main#main'); await p.waitForTimeout(1300); };
const shot = (p, w) => p.screenshot({ path: `${OUT}${String(++n).padStart(2, '0')}-${w}.png`, fullPage: true });
const unit = async (p, name) => { await p.locator('.aw-find input').fill(name); await p.waitForTimeout(1200); await p.locator('.aw-hits [role=option]').first().click(); await p.getByTestId('aw-matrix').waitFor(); await p.waitForTimeout(1500); };
const step = async (name, f) => { try { await f(); } catch (e) { ok(false, name, e.message.split('\n')[0]); } };
const WHO = 'p06.h1', UNIT = 'قسم الحركة أ', why = 'أقدّم طلبات القسم';
const me = await apiSession(WHO); const id = (await me.get('/me')).body; const name = id?.person?.displayName ?? id?.displayName;
let number = ''; const again = process.env.NUMBER;
if (again) number = again; else await step('seen', async () => {
  const p = await open('p02.access'); await go(p, 'permissions'); await unit(p, UNIT);
  const row = p.getByTestId('aw-matrix').locator('tr').filter({ has: p.getByTestId('aw-signed-in') });
  ok(await row.count(), 'signed in without permissions: listed in the unit for its manager', await p.getByTestId('aw-matrix').innerText()); await shot(p, 'manager-list');
  const o = await apiSession('p13.other'); const m = await o.get('/access/workspace/without-unit'); ok(m.status === 403, '«دخلوا بلا وحدة» is refused to a unit manager', m.status);
});
if (!again) await step('ask', async () => {
  const p = await open(WHO); await go(p, 'requestAccess');
  ok((await p.locator('.au-step').count()) === 2, 'the form asks two things only', await p.locator('.au-step').count());
  ok(!(await p.locator('[data-scope]').count()), 'no question about level or unit unless opened');
  await p.locator('[data-role=STATIONING_REQUESTER]').check(); await p.getByLabel('سبب الطلب').fill(why); await shot(p, 'request-form');
  await p.getByRole('button', { name: 'إرسال طلب الصلاحية' }).click(); await p.getByTestId('access-status').first().waitFor(); await p.waitForTimeout(1500);
  number = (await p.locator('main').innerText()).match(/ص-\d{4}\/\d{4}/)?.[0]; ok(number, 'sent, with a number'); await shot(p, 'request-sent');
});
await step('asking', async () => {
  const p = await open('p02.access'); await go(p, 'permissions'); await unit(p, UNIT);
  ok(number && (await p.getByTestId('aw-asking').allInnerTexts()).some((t) => t.includes(number)), 'the open request is marked beside the person', number);
  const o = await open('p13.other'); await go(o, 'accessInbox'); ok(await o.getByTestId('access-inbox').count(), 'the other manager has the page'); ok(!(await o.locator('main').innerText()).includes(number), 'another branch does not see it');
  const f = await open('p03.final'); await go(f, 'accessInbox?tab=following'); ok(await f.locator(`[data-testid=access-followed][data-request="${number}"]`).count(), 'the final approver follows it while it is with the unit'); await shot(f, 'final-following'); await go(f, 'accessInbox'); ok(await f.getByTestId('access-inbox').count(), 'the page of waiting requests opens');
  ok(!(await f.locator(`[data-testid=access-item][data-request="${number}"]`).count()), 'the final approver does not decide before the unit');
});
await step('recommend', async () => {
  const p = await open('p02.access'); await go(p, 'accessInbox'); const i = p.locator(`[data-testid=access-item][data-request="${number}"]`); await i.waitFor();
  ok(/بصفتك: .+ — /.test(await i.getByTestId('access-seat').innerText()), 'it says in which capacity they review', await i.getByTestId('access-seat').innerText());
  ok((await i.innerText()).includes(why), 'the reason is shown'); ok((await i.getByTestId('access-approve').innerText()) === 'موافق', 'one button: «موافق»');
  await shot(p, 'manager-review'); await i.getByTestId('access-approve').click(); await i.waitFor({ state: 'detached' }); ok(true, 'the manager agreed');
  ok((await me.get('/me')).body?.grants?.length === 0, 'nothing is granted by the recommendation');
});
await step('final', async () => {
  const p = await open('p03.final'); await go(p, 'accessInbox'); const i = p.locator(`[data-testid=access-item][data-request="${number}"]`); await i.waitFor();
  ok(await i.getByTestId('access-grants').count(), 'level and unit are chosen here for each permission'); ok((await i.getByTestId('access-approve').innerText()) === 'اعتماد وتفعيل', '«اعتماد وتفعيل»');
  await shot(p, 'final-decision'); await i.getByTestId('access-approve').click(); await i.waitFor({ state: 'detached' }); ok(true, 'approved');
});
await step('granted', async () => {
  const p = await open(WHO); await p.waitForTimeout(1000); ok(await p.locator('[data-nav=DEPLOYMENT_AREAS]').count(), 'the applicant has the page'); await shot(p, 'granted');
  const m = await open('p02.access'); await go(m, 'permissions'); await unit(m, UNIT); ok(!(await m.getByTestId('aw-asking').allInnerTexts()).some((t) => t.includes(number)), 'the mark is gone after the decision'); await shot(m, 'manager-after');
});
await step('without-unit', async () => {
  const s = await (await newContext(b)).newPage(); await signInManual(s, 't.unlinked').catch(() => {}); await s.waitForTimeout(1500); await shot(s, 'no-unit-person');
  const p = await open('p14.admin'); await go(p, 'permissions'); const w = p.getByTestId('aw-without-unit'); ok(await w.count(), '«دخلوا بلا وحدة» is shown to the general manager');
  if (await w.count()) { await w.locator('summary').click(); await shot(p, 'without-unit');
    await unit(p, UNIT); const row = w.locator('li', { hasText: 't.unlinked' }); await row.locator('button').click(); await row.waitFor({ state: 'detached' });
    const put = p.getByTestId('aw-matrix').locator('tr', { hasText: 't.unlinked' }); await put.waitFor().catch(() => {}); ok(await put.count(), 'one press puts the person in the chosen unit'); await shot(p, 'without-unit-added');
    // put the fictional people back as they were
    const a = await apiSession('p14.admin'), org = id.primaryOrg?.id ?? (await me.get('/me')).body.primaryOrg.id;
    const who = (await (await apiSession('t.unlinked')).get('/me')).body.id;
    const e = await a.post(`/access/unit-members/${who}/end`, { organizationId: org, reason: 'نهاية التجربة' }); ok(e.status === 204, 'the trial person is removed again', JSON.stringify(e));
  }
});
await b.close();
ok(!errors.length, 'no page errors', errors.join(' | '));
console.log(failed ? `${failed} failed` : 'all passed', name ?? ''); process.exit(failed ? 1 : 0);
