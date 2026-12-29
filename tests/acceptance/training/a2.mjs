import { film } from './film.mjs'; import { jump, at, spot, click } from './map.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film('a2'); const T = (p, i) => p.getByTestId(i);
await scene('blocked', async () => { const p = await open('p01.new'); await p.locator('[data-nav=DEPLOYMENT_AREAS]').click(); await p.waitForTimeout(3000); await shot(p, '01-blocked'); const d = T(p, 'area-unstationed'); if (await d.count()) { await d.locator('summary').click(); await p.waitForTimeout(500); await shot(p, '02-blocked-why', d); } });
await scene('setup', async () => {
  const p = await open('p08.ops'); await shot(p, '10-home');
  await tap(p, '11-nav', p.locator('[data-nav=SITE_SETUP]'), 3500); await shot(p, '12-start');
  if (!(await T(p, 'initial-step-1').count())) await tap(p, '13-new', T(p, 'add-site'), 1500); else await shot(p, '13-new', T(p, 'add-site'));
  const s = p.getByLabel('البحث في الجهات'); await type(p, '14-search', s, 'شعبة أ1'); await p.waitForTimeout(1500);
  await tap(p, '15-hit', T(p, 'tree-search-results').locator('[data-found=match]'), 1200); await shot(p, '16-picked', T(p, 'unit-picked'));
  await shot(p, '17-units', T(p, 'stationed-units'));
  await type(p, '18-name', p.getByLabel('اسم الموقع'), 'موقع الرمال'); await shot(p, '19-kind', p.getByLabel('نوع الموقع'));
  await tap(p, '20-symbol', T(p, 'symbol-choose'), 1500); await shot(p, '21-symbols', T(p, 'symbol-dialog')); await tap(p, '22-pick', p.locator('[data-symbol-pick=base]'), 900);
  await tap(p, '23-next', T(p, 'wizard-next'), 1500); await tap(p, '24-streets', p.getByRole('button',{name:'الشوارع'}), 1500); await jump(p, 56.0, 24.70, 14.6); await shot(p, '24-step2');
  await tap(p, '25-draw', T(p, 'draw-site'), 700);
  const c = [[55.9980, 24.7017], [56.0020, 24.7017], [56.0020, 24.6983], [55.9980, 24.6983]];
  for (let i = 0; i < 4; i++) { const q = await at(p, ...c[i]); await shot(p, '26-corner' + (i + 1), spot(q)); if (i < 3) await click(p, q, 400); else { await p.mouse.dblclick(q.x, q.y); await p.waitForTimeout(1200); } }
  await shot(p, '27-drawn', T(p, 'shape-done')); await tap(p, '28-next', T(p, 'wizard-next'), 1200);
  await shot(p, '29-review', T(p, 'site-summary')); await type(p, '30-reason', p.getByLabel('سبب تسجيل الموقع'), 'تسجيل الموقع الحالي للشعبة');
  await tap(p, '31-save', T(p, 'save-initial'), 3000); if (!(await T(p,'site-made').count())) console.log('ERR', await p.locator('[role=alert]').allTextContents()); await shot(p, '32-done', T(p, 'site-made'));  
});
await done();
