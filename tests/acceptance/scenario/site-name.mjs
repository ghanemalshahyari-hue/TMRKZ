// A site named as a registered one: a warning that never blocks (owner, 28 Dec 2026), on the fictional environment.
import { film } from './ui.mjs';
const F = await film('site-name'); const { ok, open, scene, done } = F; const T = (p, i) => p.getByTestId(i);
await scene('تعديل موقع', async () => {
  const p = await open('p14.admin'); await p.evaluate(() => { location.hash = 'siteSetup'; }); await p.waitForTimeout(4000);
  const q = p.getByLabel('بحث في المواقع'); await q.fill('موقع'); await p.waitForTimeout(1000); await p.screenshot({ path: 'docs/evidence/direct-20261228/site-setup.png' });
  const rows = p.locator('[data-site], [data-testid^=site-row]'); console.log('rows', await rows.count(), (await rows.allInnerTexts()).slice(0, 6).join(' | ').replace(/\s+/g, ' ').slice(0, 400));
  await rows.first().click(); await p.waitForTimeout(2000); await T(p, 'edit-site').click(); await p.waitForTimeout(1500);
  const n = T(p, 'site-edit').getByLabel('اسم الموقع'); const own = await n.inputValue(); await p.waitForTimeout(800); ok(!(await T(p, 'site-name-taken').count()), 'اسم الموقع نفسه بلا تنبيه', own);
  const other = process.env.OTHER ?? 'موقع الواحة'; await n.fill(other); await p.waitForTimeout(1500); ok(await T(p, 'site-name-taken').count(), 'تنبيه عند اسم موقع آخر', other); await p.screenshot({ path: 'docs/evidence/direct-20261228/site-name.png' });
  await n.fill(other + ' الجديد'); await p.waitForTimeout(1200); ok(!(await T(p, 'site-name-taken').count()), 'يختفي عند تمييز الاسم'); ok(!p.trouble.length, 'دون أخطاء', p.trouble.join(' ; '));
});
await scene('موقع جديد', async () => {
  const p = await open('p14.admin'); await p.evaluate(() => { location.hash = 'siteSetup'; }); await p.waitForTimeout(4000); if (await T(p, 'add-site').isEnabled()) await T(p, 'add-site').click();
  const f = T(p, 'add-site-form'); const n = f.getByLabel('اسم الموقع', { exact: true }); await p.waitForTimeout(800);
  if (!(await n.count())) { await f.locator('.ut-name').first().click(); await p.waitForTimeout(800); if (!(await n.count())) await T(p, 'wizard-next').click(); await p.waitForTimeout(1000); }
  await n.fill('موقع  الواحه'); await p.waitForTimeout(1500); ok(await T(p, 'site-name-taken').count(), 'تنبيه في الموقع الجديد مع اختلاف الكتابة'); await p.screenshot({ path: 'docs/evidence/direct-20261228/site-name-new.png' }); ok(!p.trouble.length, 'دون أخطاء', p.trouble.join(' ; '));
});
await done();
