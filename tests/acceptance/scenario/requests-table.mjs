// «متابعة الطلبات» as a table, cancelling at once, own approval, a manager's own rights, and the camp chosen on the map
// (ADR-170…172). Fictional environment; what is added is taken away again.
import { film, giveRole } from './ui.mjs';
import { apiSession } from '../lib/browser.mjs';
const S = 'docs/evidence/requests-20261231/';
const { b, ok, open, nav, scene, done } = await film('requests-table');
const shot = (p, n) => p.screenshot({ path: S + n + '.png' });
const dark = (p, on) => p.evaluate((d) => { document.documentElement.dataset.theme = d ? 'dark' : 'light'; }, on);
const wide = (p) => p.evaluate(() => document.documentElement.scrollWidth - innerWidth);
const map = `Array.from(document.querySelectorAll('div')).find((d) => d.tmrkzMap).tmrkzMap`;

await scene('table', async () => {
  const req = await apiSession('p05.req');
  const list = await req.get('/restationing-requests');
  const old = list.body.find((x) => x.state === 'REJECTED' && x.resend);
  const made = old && await req.post(`/restationing-requests/${old.id}/resend`, {});
  const sent = made && (made.body.state === 'UNDER_REVIEW' ? made : await req.post(`/restationing-requests/${made.body.id}/submit`, {}));
  ok(sent?.status === 200, 'طلب مرسل للتجربة', sent?.status + ' ' + (sent?.body?.message ?? ''));
  const p = await open('p05.req'); await p.goto(p.url().split('#')[0] + '#restationing'); await p.locator('.rb-table').first().waitFor();
  ok(await p.locator('.rb-table').first().locator('th').count() === 10, 'جدول بعشرة أعمدة'); ok(!(await p.locator('.maplibregl-canvas').count()), 'لا خريطة قبل الفتح');
  await shot(p, '01-table'); await dark(p, true); await p.waitForTimeout(300); await shot(p, '02-table-dark'); await dark(p, false);
  await p.setViewportSize({ width: 1280, height: 720 }); await p.waitForTimeout(400); await shot(p, '03-table-1280');
  ok(await p.evaluate(() => { const s = document.querySelector('.rb-scroll'); return s.scrollWidth <= s.clientWidth + 1; }), 'الجدول كله على شاشة 1280');
  await p.setViewportSize({ width: 390, height: 844 }); await p.waitForTimeout(400); await shot(p, '04-phone'); ok(await wide(p) <= 1, 'الهاتف بلا تمرير جانبي'); await p.setViewportSize({ width: 1440, height: 860 });
  const number = sent?.body?.number;
  const row = p.locator('.rb-row', { hasText: number });
  await p.getByTestId('board-q').fill(number); await p.getByTestId('board-search').click(); await p.waitForTimeout(900); ok(await p.locator('.rb-scroll').first().locator('.rb-row').count() === 1, 'البحث برقم الطلب'); await p.getByTestId('board-clear').click(); await row.waitFor();
  const [, year, unitNo, seq] = /^TMRKZ-(\d{4})-(\d{7})-(\d{3})$/.exec(number) ?? []; ok(!!seq, 'رقم الطلب: السنة ثم رقم الوحدة ثم التسلسل', number);
  await p.getByTestId('board-no-unitNo').fill(String(+unitNo)); await p.getByTestId('board-no-seq').fill(String(+seq)); await p.getByTestId('board-no-year').fill(year); await p.getByTestId('board-no-seq').press('Enter'); await p.waitForTimeout(900);
  ok(await p.locator('.rb-scroll').first().locator('.rb-row').count() === 1 && await row.count() === 1, 'البحث بالخانات بلا أصفار'); await shot(p, '12-boxes'); await p.getByTestId('board-clear').click(); await row.waitFor();
  await p.getByTestId('board-more').click(); await p.waitForTimeout(700); ok(await p.getByTestId('board-state').locator('option').count() > 2, 'خيارات الحالة'); await shot(p, '13-more'); await p.getByTestId('board-more').click();
  await p.locator('.tz-search input').fill(String(+unitNo) + '-' + String(+seq)); await p.waitForTimeout(1300); ok((await p.locator('.tz-search').innerText()).includes(number), 'البحث العام يجد الطلب برقم وحدته وتسلسله'); await p.locator('.tz-search input').fill('');
  await p.locator('[data-chip=rejected]').click(); await p.waitForTimeout(800); ok(await p.locator('.rb-scroll').first().locator('.rb-row').count() > 0, 'زر «مرفوضة» يصفّي الجدول'); await p.locator('[data-chip=all]').click();
  const who = await open('p07.h2'); await who.goto(who.url().split('#')[0] + '#restationing'); await who.locator('.rb-table').first().waitFor();
  ok(await who.evaluate((n) => { const r = [...document.querySelectorAll('.rb-row')]; const k = r.filter((x) => x.classList.contains('needs')).length; return k > 0 && r.slice(0, k).every((x) => x.classList.contains('needs')) && r.slice(0, k).some((x) => x.innerText.includes(n)); }, number), 'ما ينتظر المعتمد أول الجدول'); ok(await who.locator('.rb-row.needs [data-act=decide]').count(), 'زر «اتخذ القرار»');
  await shot(who, '05-approver');
  await row.locator('[data-act=open]').click(); await p.getByTestId('request-open').waitFor(); await p.locator('.maplibregl-canvas').waitFor(); await p.waitForTimeout(3500);
  ok(!(await p.getByTestId('requests-board').count()), 'الطلب مفتوح كاملاً بلا القائمة'); await shot(p, '06-open'); await dark(p, true); await p.waitForTimeout(500); await shot(p, '07-open-dark'); await dark(p, false);
  await p.setViewportSize({ width: 390, height: 844 }); await p.waitForTimeout(900); await shot(p, '08-open-phone'); ok(await wide(p) <= 1, 'الطلب المفتوح على الهاتف بلا تمرير جانبي'); await p.setViewportSize({ width: 1440, height: 860 });
  await p.goBack(); await row.waitFor(); await row.locator('[data-act=cancel]').click(); await p.getByRole('dialog').waitFor(); await p.getByRole('dialog').locator('input,textarea').first().fill('انتهت الحاجة'); await shot(p, '09-cancel');
  await p.getByRole('dialog').getByRole('button', { name: 'إلغاء الطلب' }).click(); await p.getByTestId('board-cancelled').waitFor(); await p.waitForTimeout(900); await p.getByTestId('board-cancelled').locator('summary').click(); await p.waitForTimeout(900);
  ok((await p.getByTestId('board-cancelled').textContent()).includes(number), 'أُلغي فوراً وانتقل إلى «الطلبات الملغاة»');
  await who.waitForTimeout(500); await who.reload(); await who.locator('main#main').waitFor(); await who.waitForTimeout(1500); ok(!(await who.locator('.rb-row.needs', { hasText: number }).count()), 'لم يعد ينتظر المعتمد');
});

await scene('camp', async () => {
  const p = await open('p05.req'); await p.goto(p.url().split('#')[0] + '#newRequest'); await p.waitForTimeout(2500); const words = await p.locator('main#main').innerText();
  ok(words.includes('شعبة أ4') && !words.includes('شعبة أ3'), 'الوحدات المتمركزة فقط'); await shot(p, '10-new');
  await p.goto(p.url().split('#')[0] + '#restationing/new?purpose=DEPLOYMENT_AREAS'); await p.waitForTimeout(3500);
  for (const site of ['موقع الغاف', 'موقع النخيل', 'موقع السدر']) {
    const choice = p.getByText(site, { exact: true }).first(); if (!(await choice.count())) { ok(false, 'الموقع في القائمة: ' + site); continue; }
    await choice.click(); await p.waitForTimeout(2500);
    const seen = await p.evaluate(`(async()=>{const m=${map};const c=m.getCenter();const r=await (await fetch('/api/v1/request-hub',{headers:{'X-Requested-With':'mover'}})).json();const s=r.units.map(u=>u.site).find(x=>x&&x.name===${JSON.stringify(site)});if(!s)return null;const q=m.project([s.lng,s.lat]);const b=m.getContainer().getBoundingClientRect();return {x:q.x/b.width,y:q.y/b.height,z:m.getZoom()}})()`);
    ok(seen && seen.x > .1 && seen.x < .9 && seen.y > .1 && seen.y < .9 && seen.z > 12, 'الخريطة على المعسكر المختار: ' + site, JSON.stringify(seen)); await shot(p, '11-camp-' + ['موقع الغاف', 'موقع النخيل', 'موقع السدر'].indexOf(site));
  }
});

await scene('own', async () => {
  const p = await open('p14.admin'); await p.goto(p.url().split('#')[0] + '#stationingPolicy'); const card = p.getByTestId('self-approval'); await card.waitFor(); await card.scrollIntoViewIfNeeded(); await p.waitForTimeout(800);
  await shot(p, '20-self-empty'); await p.getByTestId('self-add').click(); await p.getByTestId('self-tree').locator('input').first().fill('قسم الحركة'); await p.waitForTimeout(1500);
  await p.getByTestId('self-tree').getByText('قسم الحركة أ', { exact: true }).first().click(); await p.getByTestId('self-people').waitFor(); await p.waitForTimeout(800); await shot(p, '21-self-window');
  ok((await p.getByTestId('self-unit').innerText()).includes('قسم الحركة أ'), 'الوحدة مختارة من الشجرة'); await p.getByTestId('self-save').click(); await card.locator('tbody tr').waitFor(); await p.waitForTimeout(400); await shot(p, '22-self-row'); ok(await p.getByTestId('self-remove').evaluate((e) => { const r = e.getBoundingClientRect(), s = e.closest('.sa-scroll').getBoundingClientRect(); return r.left >= s.left - 1; }), 'أزرار السطر ظاهرة');
  await dark(p, true); await p.waitForTimeout(300); await shot(p, '23-self-dark'); await dark(p, false);
  await p.getByTestId('self-remove').click(); await p.getByRole('dialog').getByRole('button', { name: 'إيقاف' }).click(); await p.getByTestId('self-none').waitFor(); ok(true, 'أُضيفت الوحدة ثم أُزيلت');
});

await scene('manager', async () => {
  const p = await open('p02.access'); await p.goto(p.url().split('#')[0] + '#permissions'); await p.locator('.aw-find input').waitFor(); await giveRole(p, 'p02.access', 'القيادة الرئيسية أ');
  ok(true, 'مدير الصلاحيات يفتح نافذة إعطاء نفسه صلاحية'); await shot(p, '30-self-give');
});
await done(); process.exit(process.exitCode);
