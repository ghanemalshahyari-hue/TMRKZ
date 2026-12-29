// Pictures for the training deck, from the throw-away training environment only (fictional people and units).
import { writeFileSync } from 'node:fs';
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('training environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = new URL('../../../docs/evidence/training-20261228/shots/', import.meta.url).pathname.replace(/^\/([A-Z]:)/, '$1');
const b = await launch();
const menus = {};
const shot = async (p, n) => { await p.screenshot({ path: OUT + n + '.png' }); console.log('shot', n); };
const open = async (u) => { const p = await (await newContext(b, { viewport: { width: 1360, height: 850 }, deviceScaleFactor: 1.5 })).newPage(); if (u) await signInManual(p, u); return p; };
const go = async (p, h, wait = 2500) => { await p.goto(BASE + '/#' + h); await p.reload(); await p.waitForSelector('main#main'); await p.waitForTimeout(wait); };
const menu = async (p, u) => {
  const bar = await p.locator('a.tz-nav-item').evaluateAll((l) => l.map((e) => e.textContent.trim()));
  let more = [];
  const m = p.getByRole('button', { name: /المزيد/ }).first();
  if (await m.count()) { await m.click(); await p.waitForTimeout(300); more = await p.locator('.tz-menu-item').evaluateAll((l) => l.map((e) => e.textContent.trim())); await shot(p, u + '-more'); await p.keyboard.press('Escape'); }
  menus[u] = { bar, more };
};
const persona = async (u, pages) => { const p = await open(u); await p.waitForTimeout(2500); await shot(p, u + '-home'); await menu(p, u); for (const [n, h] of pages) { await go(p, h); await shot(p, u + '-' + n); } return p; };
const safe = (n, f) => f().catch((e) => console.log('FAILED', n, e.message.split('\n')[0]));
const ids = JSON.parse(process.env.IDS);
await Promise.all([
  safe('signin', async () => { const p = await open(); await p.goto(BASE + '/'); await p.waitForTimeout(2000); await shot(p, 'signin-1'); await p.getByText('إدخال رقم الـــــ U وكلمة المرور يدويا').click(); await p.waitForTimeout(500); await shot(p, 'signin-2'); }),
  safe('p05', async () => { const p = await persona('p05.req', [['requests', 'restationing?filter=all'], ['returned', 'restationing/' + ids.returned], ['approved', 'restationing/' + ids.approved], ['new', 'newRequest'], ['org', 'org']]);
    await go(p, 'home'); await p.locator('[data-nav=DEPLOYMENT_AREAS]').click(); await p.waitForTimeout(4000); await shot(p, 'p05.req-areas'); await p.locator('[data-nav=RESTATIONING]').click(); await p.waitForTimeout(4000); await shot(p, 'p05.req-move');
    await go(p, 'home'); await p.getByRole('button', { name: /الإشعارات/ }).first().click(); await p.waitForTimeout(800); await shot(p, 'p05.req-bell'); }),
  safe('p06', () => persona('p06.h1', [['approvals', 'review'], ['requests', 'restationing?filter=mine'], ['decide', 'restationing/' + ids.first]])),
  safe('p08', () => persona('p08.ops', [['setup', 'siteSetup'], ['requests', 'restationing?filter=all']])),
  safe('p09', () => persona('p09.fin', [['requests', 'restationing?filter=mine'], ['decide', 'restationing/' + ids.final]])),
]);
await Promise.all([
  safe('p12', () => persona('p12.view', [['posture', 'posture']])),
  safe('p15', () => persona('p15.fyi', [['requests', 'restationing?filter=all']])),
  safe('p16', () => persona('p16.branch', [])),
  safe('access', async () => {
    const w = await open('p01.new'); await go(w, 'requestAccess');
    const cancel = w.getByRole('button', { name: 'إلغاء الطلب' }).first();
    if (await cancel.count()) { await cancel.click(); await w.waitForTimeout(600); for (const n of ['تأكيد الإلغاء', 'نعم، إلغاء الطلب', 'تأكيد', 'إلغاء الطلب']) { const c = w.getByRole('dialog').getByRole('button', { name: n }).first(); if (await c.count()) { await c.click(); break; } } await w.waitForTimeout(1500); }
    const p = await persona('p01.new', [['request', 'requestAccess']]);
    await p.locator('[data-role]').first().waitFor({ timeout: 8000 });
    console.log('offers', await p.locator('[data-role]').evaluateAll((l) => l.map((e) => e.dataset.role)));
    await p.locator('[data-role=STATIONING_REQUESTER]').check(); await p.locator('[data-scope]').first().check().catch(() => {});
    await p.getByLabel('سبب الطلب').fill('أقدّم طلبات التمركز لشعبتي'); await p.waitForTimeout(400); await p.screenshot({ path: OUT + 'p01.new-filled.png', fullPage: true });
    await p.getByRole('button', { name: 'إرسال طلب الصلاحية' }).click(); await p.waitForTimeout(2500); await p.screenshot({ path: OUT + 'p01.new-sent.png', fullPage: true });
    await persona('p02.access', [['inbox', 'accessInbox'], ['permissions', 'permissions']]);
    await persona('p03.final', [['inbox', 'accessInbox']]);
  }),
]);
await b.close();
writeFileSync(OUT + '../menus.json', JSON.stringify(menus, null, 1));
for (const [u, m] of Object.entries(menus)) console.log(u, '| BAR', m.bar.join(' · '), '| MORE', m.more.join(' · '));
