import { film, hdr } from './film.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film('a10'); const T = (p, i) => p.getByTestId(i);
const B = (p, n) => p.locator('.rs-actions').getByRole('button', { name: n, exact: true });
await Promise.all([
 scene('toast', async () => { const p = await open('p06.h1'); await go(p, 'restationing/' + process.env.REJ + '', 3500); await type(p, 'j1-reason', p.locator('.rs-actions .rs-reason'), 'المنطقة قريبة من طريق عام'); await tap(p, 'j2-reject', B(p, 'رفض'), 4500); await shot(p, 'j3-rejected'); }),
 scene('assist', async () => { const p = await open('p01.new'); await tap(p, 'g1-logoutmenu', await hdr(p, 0), 700); await tap(p, 'g2-logout', p.getByText('خروج', { exact: true }), 2500); await shot(p, 'g3-out'); }),
]);
await done();
