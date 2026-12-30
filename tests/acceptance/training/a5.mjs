import { film } from './film.mjs'; import { jump, at, spot, click, ROUTE } from './map.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film('a5'); const T = (p, i) => p.getByTestId(i); const RID = process.env.RID;
const B = (p, n) => p.locator('.rs-actions').getByRole('button', { name: n, exact: true });
const toItem = async (p, k) => {
  await shot(p, k + '1-home'); await tap(p, k + '2-nav', p.locator('.tz-nav-item', { hasText: 'الاعتمادات' }), 2500);
  await shot(p, k + '3-inbox'); const it = p.locator('[data-testid=approval-item]', { hasText: 'شعبة أ1' }); const l = (await it.count()) ? it : T(p, 'approval-item'); await tap(p, k + '4-item', l, 3500); await shot(p, k + '5-request');
};
const approve = (u, k) => scene(u, async () => { const p = await open(u); await toItem(p, k); await shot(p, k + '6-stage', T(p, 'decide-stage')); await tap(p, k + '7-approve', B(p, 'اعتماد الطلب'), 1200); await shot(p, k + '8-toast'); await p.waitForTimeout(3500); await shot(p, k + '9-after', ROUTE); await p.context().close(); });
await approve('p06.h1', 'c'); await approve('p07.h2', 'd'); await approve('p08.ops', 'e'); await approve('p09.fin', 'f');
await scene('ended', async () => { const p = await open('p01.new'); await shot(p, 'g1-home'); await go(p, 'restationing/' + RID, 3500); await shot(p, 'g2-active'); await nav(p, 'متابعة الطلبات').click(); await p.waitForTimeout(2500); await tap(p, 'g3-tab', p.locator('[data-tab=done]'), 1500); await shot(p, 'g4-list', p.locator('.rb-row')); });
await scene('fyi', async () => { const p = await open('p15.fyi'); await shot(p, 'h1-home'); await p.getByRole('button', { name: /الإشعارات/ }).first().click(); await p.waitForTimeout(900); await shot(p, 'h2-bell'); });
await done();
