// The screens added on 28 December: an area refused alone, a refused request sent again, the site-name warning. PART=request at the final approver
import { film } from './film.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film('a12'); const T = (p, i) => p.getByTestId(i); const { PART, REFUSED } = process.env;
await Promise.all([
  scene('part', async () => {
    const p = await open('p09.fin'); await go(p, 'restationing/' + PART, 3500); await tap(p, 'p1-open', T(p, 'part-open'), 800); await shot(p, 'p2-panel', p.locator('.pr-panel'));
    await tap(p, 'p3-ok', p.locator('[data-testid^=part-approve-]').first(), 400); await shot(p, 'p4-change', p.locator('[data-testid^=part-changes-]').last()); await tap(p, 'p5-refuse', p.locator('[data-testid^=part-reject-]').last(), 500);
    await type(p, 'p6-note', p.locator('.pr-panel input').last(), 'المنطقة قريبة من طريق عام'); await tap(p, 'p7-send', T(p, 'part-decide'), 4500); await shot(p, 'p8-done'); await p.context().close();
    const q = await open('p05.req'); await go(q, 'restationing/' + PART, 3500); await shot(q, 'p9-refused', T(q, 'parts-refused')); const l = T(q, 'parts-refused').getByRole('link'); if (await l.count()) { await tap(q, 'p10-again', l, 4000); await shot(q, 'p11-form'); } await q.context().close();
  }),
  scene('again', async () => { const p = await open('p05.req'); await go(p, 'restationing/' + REFUSED, 3500); await shot(p, 'n1-refused', T(p, 'request-rejected')); await tap(p, 'n2-again', T(p, 'resend-request'), 4000); await shot(p, 'n3-form'); await p.context().close(); }),
  scene('name', async () => { const p = await open('p08.ops'); await p.locator('[data-nav=SITE_SETUP]').click(); await p.waitForTimeout(3500); if (!(await T(p, 'initial-step-1').count())) await T(p, 'add-site').click(); await p.getByLabel('البحث في الجهات').fill('شعبة أ3'); await p.waitForTimeout(1500); await T(p, 'tree-search-results').locator('[data-found=match]').first().click(); await p.waitForTimeout(900); await p.getByLabel('اسم الموقع').fill('موقع الرمال'); await p.waitForTimeout(1500); await shot(p, 'w1-name', T(p, 'site-name-taken')); }),
]);
await done();
