import { film } from './film.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film('a10'); const T = (p, i) => p.getByTestId(i);
const B = (p, n) => p.locator('.rs-actions').getByRole('button', { name: n, exact: true });
await Promise.all([
 scene('toast', async () => { const p = await open('p06.h1'); await go(p, 'restationing/42c45ca8-0aac-4687-8fc9-e6b99291eb1d', 3500); await B(p, 'رفض').click(); for (const t of [500, 700, 800, 900]) { await p.waitForTimeout(t); await shot(p, 't' + t); } console.log(await p.locator('[class*=toast]').evaluateAll((l) => l.map((e) => e.className + '|' + e.textContent + '|' + JSON.stringify(e.getBoundingClientRect()))));
   await p.waitForTimeout(4000); await type(p, 'j1-reason', p.locator('.rs-actions .rs-reason'), 'المنطقة قريبة من طريق عام'); await tap(p, 'j2-reject', B(p, 'رفض'), 4500); await shot(p, 'j3-rejected'); }),
 scene('home', async () => { const p = await open('p05.req'); await tap(p, 'h1-attention', T(p, 'attention-panel').getByText('طلب أعيد إليك للتعديل'), 3500); await shot(p, 'h2-goes'); await go(p, 'restationing?filter=all', 3000); await tap(p, 'q1-new', p.locator('main').getByText('طلب جديد').last(), 1500); await shot(p, 'q2-newopen'); }),
 scene('assist', async () => { const p = await open('p01.new'); await tap(p, 'g1-logoutmenu', p.locator('header button', { hasText: 'خالد' }), 700); await tap(p, 'g2-logout', p.getByText('خروج', { exact: true }), 2500); await shot(p, 'g3-out'); }),
]);
await done();
