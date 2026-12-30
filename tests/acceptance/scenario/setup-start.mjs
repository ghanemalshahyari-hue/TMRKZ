// «تحديد مواقع التمركز المبدئية» opens on its first screen, never inside the new-site form (owner, 30 Dec 2026). Fictional environment.
import { BASE, film } from './ui.mjs';
const F = await film('setup-start'); const { ok, open, scene, done } = F; const T = (p, i) => p.getByTestId(i); const OUT = 'docs/evidence/setup-20261230/';
for (const colorScheme of ['dark', 'light']) await scene(colorScheme, async () => {
  const p = await open('p08.ops', { viewport: { width: colorScheme === 'dark' ? 1100 : 1440, height: 860 } }); await p.evaluate((t) => localStorage.setItem('tmrkz-theme', t), colorScheme); await p.reload(); await p.waitForTimeout(2000); const tab = p.locator('[data-nav=SITE_SETUP]');
  await tab.click(); await T(p, 'setup-start').waitFor(); await p.waitForTimeout(5000);
  ok(!(await T(p, 'add-site-form').count()), 'تفتح على الشاشة الأولى وتبقى'); ok(await T(p, 'add-site').count() === 1, 'زر واحد لموقع جديد'); await p.screenshot({ path: OUT + colorScheme + '-1.png' });
  const typing = () => p.waitForFunction(() => document.activeElement?.matches('.tz-site-list input[type=search]'), null, { timeout: 3000 }).then(() => true, () => false);
  await T(p, 'find-site').click(); ok(await typing(), 'موقع مسجل: ينتقل إلى البحث في القائمة'); await p.locator('[data-panel=context] [data-act=min]').click(); await T(p, 'find-site').click(); ok(await typing(), 'والقائمة مطوية: تُفتح ثم البحث');
  await T(p, 'add-site').click(); await T(p, 'initial-step-1').waitFor(); ok(!(await T(p, 'add-site').count()), 'لا زر زائد داخل النموذج'); await p.screenshot({ path: OUT + colorScheme + '-2.png' });
  await p.locator('.sw-back').click(); ok(await T(p, 'setup-start').isVisible(), 'رجوع يعيد إلى الشاشة الأولى');
  await p.locator('[data-site]').first().click(); await T(p, 'site-card').waitFor(); ok(await T(p, 'add-site').evaluate((e) => parseFloat(getComputedStyle(e).fontSize) > 9 && e.scrollWidth <= e.clientWidth + 1), 'بطاقة موقع: زر موقع جديد فوقها بكلماته كاملة'); await p.screenshot({ path: OUT + colorScheme + '-3.png' });
  await p.goto(BASE + '/#home'); await p.waitForTimeout(2500); await tab.click(); await T(p, 'setup-start').waitFor(); await p.waitForTimeout(3000); ok(!(await T(p, 'add-site-form').count()), 'العودة من تبويب آخر: الشاشة الأولى');
  await T(p, 'from-file').click(); await T(p, 'fr-start').waitFor(); await p.locator('a.sw-link[href="#siteSetup"]').click(); await T(p, 'setup-start').waitFor(); await p.waitForTimeout(3000); ok(!(await T(p, 'add-site-form').count()), 'العودة من الملف: الشاشة الأولى');
  ok(!p.trouble.length, 'دون أخطاء', p.trouble.join(' ; '));
});
await done();
