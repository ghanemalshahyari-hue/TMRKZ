// A request from beginning to end by the people full-access.mjs gave permissions to (fictional environment): sent on the map by the one who holds
// «مقدم الطلب», approved in order by the chain, the operations and the final approver; nobody is asked before their turn, nor outside their reach.
import { readFileSync } from 'node:fs';
import { BASE, film, at, frame, click } from './ui.mjs';
const { S } = JSON.parse(readFileSync('docs/evidence/full-ui-20270101/people.json', 'utf8')); const D = 'docs/evidence/full-ui-20270101/';
const F = await film('request'); const { ok, open, nav, done } = F; const T = (p, i) => p.getByTestId(i); const flat = (s) => (s ?? '').replace(/\s+/g, ' ').trim(); const uid = (k) => 'x' + k + S;
let n = 0; const pic = (p, w) => p.screenshot({ path: `${D}request-${String(++n).padStart(2, '0')}-${w}.png` });
const pages = {}; const as = async (k) => (pages[k] ??= await open(/^[pt]\d*\./.test(k) ? k : uid(k)));
const CAMP = process.env.CAMP ?? 'موقع السدر'; let num = process.env.NUM;
const waits = async (k) => { const p = await as(k); await nav(p, 'الاعتمادات'); await p.reload(); await p.waitForTimeout(2500); return T(p, 'approval-item').filter({ hasText: num }); };
try {
  if (!num) {
    const p = await as('reqall'); await p.locator('[data-nav=RESTATIONING]').first().click(); await p.waitForTimeout(3000);
    await p.locator('[data-camp-pick]').filter({ hasText: CAMP }).first().click(); await p.waitForTimeout(1500); await pic(p, 'camp');
    const centre = await p.evaluate(() => { const m = Array.from(document.querySelectorAll('div')).find((d) => d.tmrkzMap).tmrkzMap; const c = m.getCenter(); return [c.lng, c.lat]; }); console.log('CENTRE', centre);
    const next = async () => { await T(p, 'areas-next').click(); await p.waitForTimeout(1300); }; const km = 1 / 101;
    const dx = Number(process.env.DX ?? 3), dy = Number(process.env.DY ?? 3); const [cx, cy] = [centre[0] + dx * km, centre[1] + dy / 111];
    const place = async (w, a, b, near) => { await frame(p, [near, [a, b]]); await T(p, w).click(); await click(p, await at(p, a, b), 1300); };
    await next(); await place('place-site', cx, cy, centre); await pic(p, 'site'); await next(); await place('place-primary', cx + 6.4 * km, cy, [cx, cy]); await next(); await place('copy-alternative', cx + 6.4 * km, cy + 4 / 111, [cx + 6.4 * km, cy]); await pic(p, 'areas'); await next();
    await p.locator('.sw-steps button').last().click(); await p.waitForTimeout(1200); await p.getByLabel('سبب الطلب').fill('نقل الشعبة قرب الخدمات'); await pic(p, 'before-send');
    if (!(await T(p, 'send-areas').isEnabled())) { ok(false, 'زر الإرسال متاح', flat(await p.locator('main').innerText()).slice(0, 900)); throw new Error('not sent'); }
    await T(p, 'send-areas').click(); await p.waitForTimeout(3500); const s = T(p, 'areas-sent'); ok(await s.count(), 'أُرسل الطلب', flat((await s.count()) ? await s.innerText() : await p.locator('main').innerText())); num = flat(await s.innerText()).match(/\d{5,}-\d{3,}/)?.[0]; ok(num, 'له رقم', num); await pic(p, 'sent');
  }
  if (process.env.MODE === 'refuse') {
    const B = (q, name) => q.locator('.rs-actions, .rs-lifecycle').getByRole('button', { name, exact: true });
    const decide = async (k, name, why) => { const i = await waits(k); const q = await as(k); if (!ok(await i.count(), `${k}: وصله ${num}`)) throw new Error('missing at ' + k); await i.first().click(); await q.waitForTimeout(3000); if (why) { await B(q, name).click(); await q.waitForTimeout(900); ok(await B(q, name).count(), `${k}: «${name}» بلا سبب لا يُقبل`); q.trouble.length = 0; await q.locator('.rs-actions .rs-reason').fill(why); } await B(q, name).click(); await q.waitForTimeout(2500); await pic(q, 'after-' + k); ok(!(await B(q, name).count()), `${k}: «${name}» محفوظ`); };
    const mine = async () => { const q = await as('reqall'); await q.evaluate(() => { location.hash = 'home'; }); await q.reload(); await q.waitForTimeout(1200); await nav(q, 'متابعة الطلبات'); await q.waitForTimeout(1200); await T(q, 'board-q').fill(num); await T(q, 'board-search').click(); await q.waitForTimeout(1500); const r = q.locator('.rb-row').filter({ hasText: num }).first(); return { q, r, text: flat(await r.innerText()) }; };
    await decide('chain', 'إرجاع للتعديل', 'وضّح سبب النقل'); let m = await mine(); ok(/للتعديل/.test(m.text), 'عاد إلى صاحبه «للتعديل»', m.text); await m.r.locator('.rb-act, button, a').first().click(); await m.q.waitForTimeout(3000); ok(flat(await m.q.locator('main').innerText()).includes('وضّح سبب النقل'), 'ويرى سبب الإرجاع'); await pic(m.q, 'returned');
    const e = T(m.q, 'edit-request'); if (await e.count()) { await e.first().click(); await m.q.waitForTimeout(3000); } await m.q.locator('.sw-steps button').last().click(); await m.q.waitForTimeout(1300); const c = m.q.locator('textarea[data-testid=change-note], [data-testid=change-note] textarea'); if (await c.count()) await c.first().fill('أوضحت السبب'); await m.q.getByLabel('سبب الطلب').fill('نقل الشعبة قرب الخدمات لقصر المسافة'); await T(m.q, 'send-areas').click(); await m.q.waitForTimeout(3500); ok(flat(await T(m.q, 'areas-sent').innerText()).includes(num), 'أُعيد إرساله بالرقم نفسه');
    await decide('chain', 'اعتماد الطلب'); await decide('p07.h2', 'رفض', 'المكان غير مناسب'); m = await mine(); ok(/مرفوض/.test(m.text) && /غير مناسب/.test(m.text), 'مرفوض ومعه السبب عند صاحبه', m.text); await pic(m.q, 'refused');
    throw new Error('END');
  }
  const order = [['chain', 'معتمد السلسلة'], ['p07.h2', 'المستوى الأعلى'], ['ops', 'عمليات الوحدة'], ['fin', 'المعتمد النهائي']];
  for (let i = Number(process.env.FROM ?? 0); i < order.length; i++) {
    const [k, who] = order[i]; if (i + 1 < order.length) ok(!(await (await waits(order[i + 1][0])).count()), `${order[i + 1][1]}: لا يصله قبل دوره`);
    const item = await waits(k); const p = await as(k); if (!ok(await item.count(), `${who}: وصله الطلب في دوره`)) { await pic(p, 'missing-' + k); break; }
    await item.first().click(); await p.waitForTimeout(3000); const t = flat(await p.locator('main').innerText()); ok(t.includes('خالد التجريبي الثاني'), `${who}: يرى اسم مقدم الطلب`, t.slice(0, 200)); await pic(p, 'decide-' + k);
    await p.locator('.rs-actions').getByRole('button', { name: 'اعتماد الطلب', exact: true }).click(); await p.waitForTimeout(3000); await p.reload(); await p.waitForTimeout(2500); ok(!(await p.locator('.rs-actions').getByRole('button', { name: 'اعتماد الطلب', exact: true }).count()), `${who}: اعتُمد`);
  }
  const p = await as('reqall'); await p.reload(); await p.waitForTimeout(1500); await nav(p, 'متابعة الطلبات'); await p.waitForTimeout(1500); const find = async (q) => { await T(q, 'board-q').fill(num); await T(q, 'board-search').click(); await q.waitForTimeout(1500); return q.locator('.rb-scroll').first().locator('.rb-row').filter({ hasText: num }); }; const r = await find(p); ok((await r.count()) && /مفعّل|نافذ/.test(await r.first().innerText()), 'الطلب مفعّل عند صاحبه', (await r.count()) ? flat(await r.first().innerText()) : flat(await p.locator('main').innerText()).slice(0, 400)); await pic(p, 'active');
  const o = await as('reqone'); await nav(o, 'متابعة الطلبات'); await o.waitForTimeout(1500); const seen = await (await find(o)).count(); ok(!seen, 'من صلاحيته «هذه الوحدة فقط» لا يرى طلب وحدة أخرى');
} catch (e) { if (e.message !== 'END') { ok(false, 'توقف', e.message.split('\n').slice(0, 3).join(' | ')); for (const [k, p] of Object.entries(pages)) await pic(p, 'fail-' + k).catch(() => 0); } }
for (const [k, p] of Object.entries(pages)) ok(!p.trouble.length, k + ': دون أخطاء خفية', p.trouble.join(' || '));
console.log('NUM', num); await done();
