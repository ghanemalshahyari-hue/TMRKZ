import { film, BASE, hdr } from './film.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film('a9'); const T = (p, i) => p.getByTestId(i);
await Promise.all([
 scene('home', async () => { const p = await open('p05.req'); await tap(p, 'h4-attention', T(p, 'attention-row'), 3500); await shot(p, 'h5-goes'); }),
 scene('support', async () => { const p = await open('p01.new'); await tap(p, 'g0-nav', nav(p, 'متابعة الطلبات'), 3000); await shot(p, 'g1-mylist'); await tap(p, 'g1-done', p.locator('[data-tab=done]'), 1500); await tap(p, 'g2-card', p.locator('.rb-row .rb-act'), 3500); await shot(p, 'g3-open'); await shot(p, 'g3-back', p.getByText('رجوع إلى الطلبات')); await go(p, 'support', 2500); await tap(p, 'g4-report', T(p, 'support-report-door'), 1200); await shot(p, 'g5-form', T(p, 'support-form')); await p.context().close(); }),
 scene('posture', async () => { const p = await open('p12.view'); await nav(p, 'الموقف').click(); await p.waitForTimeout(4500); await p.getByRole('button', { name: 'الشوارع' }).first().click(); await p.waitForTimeout(1500); await shot(p, 'p1-posture'); await tap(p, 'p2-site', p.locator('main').getByText('موقع الرمال').first(), 3000); await shot(p, 'p3-site'); const u = p.locator('main').getByText('شعبة أ1').first(); if (await u.count()) { await tap(p, 'p4-unit', u, 2500); await shot(p, 'p5-unit'); } await shot(p, 'p6-layers', T(p, 'posture-layers')); await p.context().close(); }),
]);
await done();
