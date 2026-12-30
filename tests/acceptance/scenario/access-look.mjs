// Pictures of «إدارة الصلاحيات والوحدات» and its add window on the fictional environment (:8096): dark, phone, and the VM's
// browser version when BROWSER_PATH names it (clicks are sent by script there: its pointer misses under the page's zoom).
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, PASSWORD, launch, newContext } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/access-20261229/look-';
const old = !!process.env.BROWSER_PATH; const b = await launch(); let bad = 0;
const modes = old ? { old: {} } : { dark: { colorScheme: 'dark' }, phone: { viewport: { width: 390, height: 844 }, hasTouch: true } };
for (const [k, o] of Object.entries(modes)) {
  const p = await (await newContext(b, { viewport: { width: 1440, height: 900 }, ...o })).newPage(); p.setDefaultTimeout(9000);
  p.on('pageerror', (e) => { bad++; console.log(k, 'page error', e.message); });
  const click = (l) => l.evaluate((e) => e.click());
  await p.goto(BASE + '/'); await click(p.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا')); await p.locator('#tm-username').fill('p14.admin'); await p.locator('#tm-password').fill(PASSWORD);
  await click(p.getByRole('button', { name: 'تسجيل الدخول' })); await p.waitForSelector('main#main'); await p.waitForTimeout(1500); await p.goto(BASE + '/#permissions'); await p.reload(); await p.waitForTimeout(2500);
  if (k === 'dark') await p.evaluate(() => { document.documentElement.dataset.theme = 'dark'; });
  await p.locator('.aw-find input').fill('إدارة ب1'); await p.waitForTimeout(1200); await click(p.locator('.aw-hits [role=option]').first());
  await p.getByTestId('aw-matrix').waitFor(); await p.waitForTimeout(900); await p.screenshot({ path: OUT + k + '-unit.png', fullPage: k === 'phone' });
  const wide = await p.evaluate(() => document.documentElement.scrollWidth - innerWidth); console.log(wide <= 2 ? 'PASS' : (bad++, 'FAIL'), k, 'no sideways scroll', wide);
  await click(p.getByTestId('add-user')); await p.getByTestId('add-user-dialog').waitFor(); await p.waitForTimeout(500); await p.screenshot({ path: OUT + k + '-window.png' });
}
await b.close(); console.log(bad ? bad + ' FAILED' : 'ALL PASSED'); process.exit(bad ? 1 : 0);
