import { film } from './film.mjs'; import { jump, at, spot, click, ROUTE } from './map.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film(process.env.ACT ?? 'a4'); const T = (p, i) => p.getByTestId(i); const RID = process.env.RID;
const B = (p, n) => p.locator('.rs-actions').getByRole('button', { name: n, exact: true });
const toItem = async (p, k) => {
  await shot(p, k + '1-home'); await tap(p, k + '2-nav', p.locator('.tz-nav-item', { hasText: 'الاعتمادات' }), 2500);
  await shot(p, k + '3-inbox'); const it = p.locator('[data-testid=approval-item]', { hasText: 'شعبة أ1' }); const l = (await it.count()) ? it : T(p, 'approval-item'); await tap(p, k + '4-item', l, 3500); await shot(p, k + '5-request');
};
const approve = (u, k) => scene(u, async () => { const p = await open(u); await toItem(p, k); await shot(p, k + '6-stage', T(p, 'decide-stage')); await tap(p, k + '7-approve', B(p, 'اعتماد الطلب'), 1200); await shot(p, k + '8-toast'); await p.waitForTimeout(3500); await shot(p, k + '9-after', ROUTE); await p.context().close(); });
await scene('return', async () => {
  const p = await open('p06.h1'); await toItem(p, 'a');
  await tap(p, 'a6-returnempty', B(p, 'إرجاع للتعديل'), 900); await shot(p, 'a7-needreason');
  await type(p, 'a8-reason', p.locator('.rs-actions .rs-reason'), 'يرجى تقريب المنطقة الفرعية قليلاً'); await tap(p, 'a9-return', B(p, 'إرجاع للتعديل'), 1200); await shot(p, 'a10-toast'); await p.context().close();
});
await scene('fix', async () => {
  const p = await open('p01.new'); await shot(p, 'b1-home', T(p, 'attention-panel')); await tap(p, 'b2-bell', p.getByRole('button', { name: /الإشعارات/ }), 1000); await shot(p, 'b3-list'); await p.keyboard.press('Escape');
  await tap(p, 'b4-nav', nav(p, 'متابعة الطلبات'), 3500); await shot(p, 'b5-followup'); await tap(p, 'b5-row', p.locator('.rb-row').first().locator('.rb-act'), 3500); await shot(p, 'b6-page'); const eb = T(p, 'edit-request'); if (!(await eb.count())) await go(p, 'restationing/' + RID, 3500); await shot(p, 'b6-returned', p.locator('.rs-banner').or(T(p, 'request-now'))); await tap(p, 'b7-edit', T(p, 'edit-request'), 4000); await shot(p, 'b8-editor', T(p, 'returned-note')); await shot(p, 'b9-steps', p.locator('.sw-steps'));
  await p.locator('.sw-steps button').nth(2).click(); await p.waitForTimeout(1200); await p.getByRole('button', { name: 'الشوارع' }).click(); await jump(p, 56.045, 24.69, 11.9); await shot(p, 'b10-sub');
  await tap(p, 'b11-remove', p.locator('[data-tool=delete]'), 900); await shot(p, 'b12-removed'); await tap(p, 'b13-copy', T(p, 'copy-alternative'), 500); const s = await at(p, 56.065, 24.669); await shot(p, 'b14-place', spot(s, 34)); await click(p, await at(p, 56.065, 24.669), 900); await shot(p, 'b15-placed', T(p, 'chips-alternative'));
  await tap(p, 'b16-next', T(p, 'areas-next'), 1500); await type(p, 'b17-note', T(p, 'change-note').locator('textarea, input').or(p.locator('textarea[data-testid=change-note]')), 'قرّبت المنطقة الفرعية كما طُلب');
  await tap(p, 'b18-send', T(p, 'send-areas'), 3500); await shot(p, 'b19-sent', T(p, 'areas-sent')); await p.context().close();
});
await done();
