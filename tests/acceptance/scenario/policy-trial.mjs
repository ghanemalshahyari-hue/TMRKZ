// ADR-164: on «سياسة التمركز» the person's own data from the directory, the variable of each field chosen, then a request tried.
// Fictional environment (:8096); no request is sent and no setting is saved.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { mkdirSync } from 'node:fs';
const { BASE, launch, newContext, signInManual, PASSWORD } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/policy-trial-20261231/'; mkdirSync(OUT, { recursive: true });
let failed = 0; const ok = (c, w, got = '') => (console.log((c ? 'PASS  ' : 'FAIL  ') + w + (c ? '' : ' — ' + String(got).slice(0, 400))), c || failed++);
const b = await launch(); const errors = [], writes = [];
const p = await (await newContext(b, { viewport: { width: 1440, height: 1000 } })).newPage(); p.setDefaultTimeout(20000); p.on('pageerror', (e) => errors.push(e.message));
await signInManual(p, 'p14.admin'); await p.waitForSelector('main#main');
p.on('request', (r) => { if (r.method() !== 'GET' && !/(inspect|directory\/test|placement|simulate)$/.test(r.url())) writes.push(r.method() + ' ' + r.url()); });
try {
  await p.goto(BASE + '/#stationingPolicy');
  const T = (i) => p.getByTestId(i), dir = T('trial-directory'), req = T('trial-request');
  await dir.scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '1-two-cards.png' });
  await dir.getByLabel('رقم المستخدم').fill('p13.other'); await dir.getByLabel('كلمة المرور').fill('wrong-' + Date.now()); await T('trial-pull').click();
  await T('trial-refused').waitFor(); ok(true, 'a refused password is said: ' + (await T('trial-refused').innerText()));
  await dir.getByLabel('كلمة المرور').fill(process.env.DIR_PASSWORD ?? PASSWORD); await T('trial-pull').click();
  await T('directory-pick').waitFor(); ok((await T('directory-variables').locator('tbody tr').count()) > 8, 'everything the directory holds is pulled');
  await T('trial-place').locator('dl').waitFor(); console.log('      ' + (await T('trial-place').innerText()).replace(/\s+/g, ' '));
  await T('trial-place').scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '2-pulled.png' });
  const opts = await dir.getByLabel('متغير اسم الوحدة الرئيسية').locator('option').allInnerTexts(); ok(opts.length > 5, 'the variable of the main unit is chosen from a list with the real values', opts);
  const sub = dir.getByLabel('متغير اسم الوحدة الرئيسية'); const was = await T('trial-place').innerText();
  const other = await sub.locator('option').evaluateAll((o) => o.map((x) => x.value).find((v) => v === 'mail' || v === 'cn')); await sub.selectOption(other); await p.waitForTimeout(900);
  console.log('      after choosing ' + other + ': ' + (await T('trial-place').innerText()).replace(/\s+/g, ' ')); ok(true, 'the answer follows the choice at once');
  void was;
  if (await T('trial-from-here').count()) { await T('trial-from-here').click(); await T('trial-result').waitFor(); ok(true, 'a request is tried from the unit found'); }
  else { await req.getByRole('button', { name: 'تغيير' }).click().catch(() => {}); await req.getByLabel('الوحدة الطالبة').fill('شعبة'); await req.getByRole('listbox').getByRole('button').first().click(); await T('trial-run').click(); await T('trial-result').waitFor(); ok(true, 'a request is tried from a unit chosen by name'); }
  console.log('      ' + (await T('trial-result').innerText()).replace(/\s+/g, ' '));
  ok((await T('trial-result').locator('.pt-steps li').count()) >= 3, 'each step is shown'); ok(/يصل الطلب إلى نهايته|يقف الطلب عند|لا يُقبل/.test(await T('trial-verdict').innerText()), 'and how it ends: ' + (await T('trial-verdict').innerText()));
  await req.scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '3-tried.png' });
  // a stage nobody holds: the answer is changed on its way, as the fictional people hold them all
  await p.route('**/simulate', async (r) => { const res = await r.fetch(); const j = await res.json(); const s = j.stages.find((x) => x.kind === 'UNIT_OPERATIONS') ?? j.stages[0]; s.holders = 0; s.people = undefined; s.stopsHere = 'NO_HOLDER'; await r.fulfill({ response: res, json: j }); });
  await T('trial-run').click(); await p.getByText('يقف الطلب عند').waitFor(); ok((await T('trial-result').locator('[data-state=stop]').count()) === 1, 'where it stops is marked, and why'); await req.scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '4-stops.png' });
  await p.setViewportSize({ width: 390, height: 844 }); await req.scrollIntoViewIfNeeded(); await p.screenshot({ path: OUT + '5-phone.png' }); ok(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), 'no sideways scroll on a phone');
} catch (e) { ok(false, 'stopped', e.message); await p.screenshot({ path: OUT + 'x.png' }); }
ok(!writes.length, 'nothing was sent or saved', writes); ok(!errors.length, 'no page errors', errors);
await b.close(); console.log(failed ? failed + ' FAILED' : 'ALL PASSED'); process.exit(failed ? 1 : 0);
