// «متابعة الطلبات» (ADR-139) in Edge: the tabs, the precise search, the open request beside its list, the partial approval,
// a rejected request sent again, a facility request in the same list, and who is offered the screen.
// Fictional acceptance data only (needs p05.req with one returned, one refused RS-…-0006 and one draft request, and RS-…-0003 waiting for p06.h1):
//   MOVER_URL=http://localhost:8096 [SHOTS=<folder>/] node tests/acceptance/requests-board.mjs
import { launch, newContext, signInManual, apiSession, BASE } from './lib/browser.mjs';

let failed = 0;
const ok = (c, what, extra = '') => (console.log(`${c ? 'PASS' : 'FAIL'}  ${what}${extra ? '  — ' + extra : ''}`), c || failed++);
const browser = await launch();
const shots = process.env.SHOTS;
const as = async (user, f, opts = {}) => {
  const ctx = await newContext(browser, { viewport: { width: 1440, height: 860 }, ...opts });
  const p = await ctx.newPage();
  p.setDefaultTimeout(12000);
  const errors = [];
  p.on('pageerror', (e) => errors.push(e.message));
  p.on('response', (r) => r.status() >= 500 && errors.push(r.status() + ' ' + r.url()));
  try {
    await signInManual(p, user);
    await p.waitForTimeout(800);
    await f(p, (n) => shots && p.screenshot({ path: shots + 'board-' + n + '.png' }));
  } catch (e) {
    ok(false, user + ' stopped', e.message.split('\n').slice(0, 4).join(' | '));
    if (shots) await p.screenshot({ path: shots + 'board-fail-' + user + '.png' }).catch(() => 0);
  }
  ok(!errors.length, user + ': no page error', errors.join(' | '));
  await ctx.close();
};
const board = async (p) => { await p.goto(BASE + '/#restationing'); await p.waitForSelector('[data-testid=requests-board] .rb-list[aria-busy=false]'); await p.waitForTimeout(1000); };
const tab = (p) => p.locator('.rb-tab.on').getAttribute('data-tab');
const rows = (p) => p.locator('.rb-row').count();
const screens = (p) => p.evaluate(() => [...document.querySelectorAll('header a[href^="#"], nav a[href^="#"]')].map((a) => a.getAttribute('href')));

// a facility request waiting for its first review
const req = await apiSession('t.requester');
const site = (await req.get('/sites')).body.find((s) => s.code === '02');
const type = (await req.get('/request-types')).body.find((t) => t.code === 'TEMP_OCCUPANCY');
const at = (d) => new Date(Date.UTC(2031 + Math.floor(Math.random() * 40), 2, d)).toISOString();
const start = at(3);
const made = await req.post('/requests', { typeCode: type.code, origin: 'MAP', resourceIds: [site.resources.find((r) => r.parentResourceId === null).id], subject: 'إشغال مؤقت للتدريب',
  period: { start, end: start.replace('-03T', '-06T') }, values: { reason: 'استقبال الموظفين الجدد خلال البرنامج الإداري', headcount: 30 } });
const sent = await req.post(`/requests/${made.body.id}/submit`, { expectedVersion: made.body.version, __key: crypto.randomUUID() });
ok(sent.body?.status === 'SUBMITTED', 'a facility request is sent (set-up)', JSON.stringify(sent.body).slice(0, 120));

await Promise.all([
  as('p05.req', async (p, s) => {
    await board(p);
    ok((await tab(p)) === 'needs', 'opens on «تحتاج إجراءً منك» when something waits');
    ok((await p.getByText('طلب جديد').count()) === 0, 'no «طلب جديد» here');
    // the search: writing alone changes nothing; «بحث» applies it
    const before = await rows(p);
    await p.getByTestId('board-q').fill('0006');
    await p.waitForTimeout(400);
    ok((await rows(p)) === before && (await p.locator('.rb-pending').count()) === 1, 'writing alone does not filter');
    await p.getByTestId('board-search').click();
    ok((await rows(p)) === 0 && (await p.locator('.rb-empty .rb-link').count()) === 1, '«بحث» filters, and says where the match is');
    await p.locator('.rb-empty .rb-link').click();
    ok((await tab(p)) === 'done' && (await rows(p)) === 1, 'one click goes to the tab of the match');
    // the unit list: only the units with requests
    await p.getByTestId('board-clear').click();
    if (!(await p.getByTestId('board-units').count())) await p.getByTestId('board-more').click();
    await p.getByTestId('board-units').click();
    ok((await p.locator('.rb-units-panel .ut-tag').count()) > 0, 'the unit list names only units with requests', `${await p.locator('.rb-units-panel [role=treeitem]').count()} units`);
    await p.keyboard.press('Escape');
    // open one, the list stays, the browser's back returns
    await p.locator('[data-tab=done]').click();
    const row = p.locator('.rb-row', { hasText: '0006' });
    await row.locator('.rb-act').click();
    await p.waitForSelector('[data-testid=request-rejected]');
    ok((await p.locator('.rb-row').count()) > 0, 'the list stays beside the open request');
    await p.goBack();
    await p.waitForTimeout(800);
    ok(/#restationing$/.test(p.url()) && (await p.locator('[data-testid=requests-board]').isVisible()), 'back returns to the requests', p.url());
    await p.locator('[data-tab=done]').click();
    await p.locator('.rb-row', { hasText: '0006' }).locator('.rb-act').click();
    // rejected: edit and send again
    await p.getByTestId('resend-request').click();
    await p.waitForTimeout(3500);
    await s('resend');
    const list = (await (await p.request.get(BASE + '/api/v1/restationing-requests')).json());
    const copies = (list.items ?? list).filter((r) => r.state === 'DRAFT');
    ok(copies.length === 2, 'the rejected request opens as a new draft with its content', copies.map((c) => c.number).join());
    ok((await p.locator('[data-testid=open-failed]').count()) === 0 && (await p.locator('[data-testid=requests-board]').count()) === 0, 'its editor is open');
  }),
  as('p06.h1', async (p, s) => {
    await board(p);
    await p.locator('[data-act=decide]').first().click();
    await p.getByTestId('part-open').click();
    await p.getByTestId('part-changes-PRIMARY').click();
    ok(await p.getByTestId('part-decide').isDisabled(), 'a part to be changed needs its note');
    await p.locator('.pr-row .sw-input').fill('قرّب المنطقة من الطريق');
    ok(await p.getByTestId('part-decide').isEnabled(), 'one mark and one note are enough');
    await p.getByTestId('part-decide').click();
    await p.waitForSelector('.toast');
    const seen = await p.locator('.toast').first().evaluate((e) => { const c = getComputedStyle(e); return [c.color, c.backgroundColor]; });
    ok(seen[0] !== seen[1], 'the message is readable', seen.join(' on '));
    await s('toast');
    await p.waitForTimeout(1500);
    const list = (await (await p.request.get(BASE + '/api/v1/restationing-requests')).json());
    ok((list.items ?? list).find((r) => r.number.endsWith('0003'))?.state === 'RETURNED_FOR_CHANGES', 'the partial decision returned the request');
  }),
  as('t.facilities', async (p, s) => {
    await board(p);
    const row = p.locator('.rb-row[data-source=facility]').first();
    ok((await row.count()) === 1 && (await tab(p)) === 'needs', 'the facility request waits in the same list');
    await row.locator('.rb-row-main').click();
    await p.waitForSelector('[data-testid=facility-details]');
    await p.waitForTimeout(2500);
    await s('facility');
    await row.locator('.rb-act').click();
    await p.waitForTimeout(2500);
    await s('facility-open');
    console.log('      opens at', p.url());
  }),
  as('p03.final', async (p, s) => {
    ok(!(await screens(p)).includes('#restationing'), '«معتمد طلبات الصلاحية» is not offered the screen', (await screens(p)).join());
    await s('access-approver');
  }),
  as('p02.access', async (p) => {
    const more = p.locator('.tz-more > button');
    if (await more.count()) await more.click();
    const text = await p.locator('header').first().innerText();
    ok(text.includes('طلبات الصلاحيات'), 'the unit access manager keeps «طلبات الصلاحيات»', (await screens(p)).join());
  }),
  as('p09.fin', async (p, s) => { await board(p); await s('tablet'); const o = await p.evaluate(() => document.documentElement.scrollWidth - innerWidth); ok(o <= 1, 'a tablet needs no sideways scrolling', String(o)); }, { viewport: { width: 900, height: 1100 } }),
]);
await browser.close();
console.log(failed ? `${failed} FAILED` : 'ALL PASSED');
process.exitCode = failed ? 1 : 0;
