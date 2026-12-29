import { film, BASE, PASSWORD } from './film.mjs';
const { open, shot, tap, type, go, nav, scene, done } = await film('a1');
await scene('signin', async () => {
  const p = await open(); await p.goto(BASE + '/'); await p.waitForTimeout(2200);
  await shot(p, '01-page'); await shot(p, '02-auto', p.getByText('الدخول الآلي برقم الــــ U'));
  await tap(p, '03-manual', p.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا'));
  await shot(p, '04-form'); await type(p, '05-user', p.locator('#tm-username'), 'p01.new');
  await p.locator('#tm-password').fill('wrong-1'); await p.getByRole('button', { name: 'تسجيل الدخول' }).click(); await p.waitForTimeout(1500); await shot(p, '08-wrong', p.locator('[role=alert]'));
});
await scene('signin2', async () => {
  const p = await open(); await p.goto(BASE + '/'); await p.waitForTimeout(1800); await p.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click();
  await p.locator('#tm-username').fill('p01.new'); await type(p, '06-pass', p.locator('#tm-password'), PASSWORD);
  await tap(p, '07-enter', p.getByRole('button', { name: 'تسجيل الدخول' }), 4500); await shot(p, '09-first');
  await go(p, 'requestAccess'); await shot(p, '10-ask');
  await tap(p, '11-role', p.locator('label:has([data-role=STATIONING_REQUESTER]), [data-role=STATIONING_REQUESTER]')); await shot(p, '12-role-on', p.locator('label:has([data-role=STATIONING_REQUESTER])'));
  await shot(p, '13-scope', p.getByTestId('access-scope'));
  await type(p, '14-why', p.getByLabel('سبب الطلب'), 'أقدّم طلبات شعبتي');
  await tap(p, '15-send', p.getByRole('button', { name: 'إرسال طلب الصلاحية' }), 2200); await p.waitForTimeout(3500); await p.evaluate(() => scrollTo(0, 0)); await shot(p, '16-sent'); await shot(p, '17-status', p.getByTestId('access-status')); await shot(p, '18-withdraw', p.getByTestId('access-withdraw'));
});
await scene('review', async () => {
  const p = await open('p02.access'); await shot(p, '20-home'); await tap(p, '21-nav', nav(p, 'الاعتمادات'), 2000); await tap(p, '22-item', p.getByTestId('approval-item'), 2200);
  await shot(p, '23-inbox'); await shot(p, '24-person', p.getByTestId('access-person-card')); await shot(p, '25-advice', p.getByTestId('access-advice-choice')); await tap(p, '26-send', p.getByRole('button', { name: 'إرسال التوصية' }), 2500); await shot(p, '27-after');
});
await scene('final', async () => {
  const p = await open('p03.final'); await tap(p, '30-nav', nav(p, 'الاعتمادات'), 2000); await tap(p, '31-item', p.getByTestId('approval-item'), 2200);
  await shot(p, '32-inbox'); await shot(p, '33-advice', p.getByTestId('access-advice')); await shot(p, '34-grants', p.getByTestId('access-grants')); await tap(p, '35-approve', p.getByTestId('access-approve'), 2500); await shot(p, '36-after');
});
await scene('granted', async () => {
  const p = await open('p01.new'); await shot(p, '40-home'); await shot(p, '41-bar', p.locator('header:has(a.tz-nav-item)')); await tap(p, '42-bell', p.getByRole('button', { name: /الإشعارات/ }), 900); await shot(p, '43-bell-open');
});
await done();
