import { film, BASE } from './film.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film('a9'); const T = (p, i) => p.getByTestId(i);
await Promise.all([
 scene('misc', async () => { const p = await open('p05.req'); console.log(await p.locator('header button').evaluateAll((l) => l.map((e) => (e.getAttribute('aria-label') || e.title || e.textContent).trim())));
  const hb = p.locator('header button:has(svg)'); await tap(p, 'h1-search', p.locator('header [aria-label*="بحث"], header [aria-label*="ابحث"], header [title*="بحث"], header [title*="ابحث"]'), 900).catch((e) => console.log('nosearch')); await shot(p, 'h2-searchopen'); await p.keyboard.press('Escape'); await p.waitForTimeout(400);
  await p.locator('header button', { hasText: 'سالم' }).first().click(); await p.waitForTimeout(800); await shot(p, 'h3-profile'); await p.keyboard.press('Escape'); await tap(p, 'h4-attention', T(p, 'attention-row'), 3500); await shot(p, 'h5-goes');
  await go(p, 'restationing?filter=all', 3000); const n = p.locator('main').getByText('طلب جديد'); await tap(p, 'q1-new', n, 900); await shot(p, 'q2-newopen'); }),
 scene('support', async () => { const p = await open('p01.new'); await tap(p, 'g0-nav', nav(p, 'متابعة الطلبات'), 3000); await shot(p, 'g1-mylist'); await tap(p, 'g2-card', p.locator('main').getByText('RS-2026-0007').first(), 3500); await shot(p, 'g3-open'); await go(p, 'support', 2500); await tap(p, 'g4-report', T(p, 'support-report-door'), 1200); await shot(p, 'g5-form', T(p, 'support-form')); await p.context().close(); }),
 scene('posture', async () => { const p = await open('p12.view'); await nav(p, 'الموقف').click(); await p.waitForTimeout(4500); await p.getByRole('button', { name: 'الشوارع' }).first().click(); await p.waitForTimeout(1500); await shot(p, 'p1-posture'); await tap(p, 'p2-site', p.locator('main').getByText('موقع الرمال').first(), 3000); await shot(p, 'p3-site'); const u = p.locator('main').getByText('شعبة أ1').first(); if (await u.count()) { await tap(p, 'p4-unit', u, 2500); await shot(p, 'p5-unit'); } await shot(p, 'p6-layers', T(p, 'posture-layers')); await p.context().close(); }),
]);
await done();
