import { launch, newContext, signInManual, BASE, consoleErrors } from '../lib/browser.mjs';
const OUT = 'C:/Users/ADMIN/Desktop/TMRKZ/docs/evidence/requests-20261228/';
const only = process.argv[2]?.split(',');
const b = await launch();
const run = async (name, user, opts, f) => {
  if (only && !only.includes(name)) return;
  const c = await newContext(b, { viewport: { width: 1440, height: 860 }, ...opts }); const p = await c.newPage(); p.setDefaultTimeout(9000);
  const errs = []; p.on('pageerror', (e) => errs.push(e.message)); p.on('response', (r) => r.status() >= 400 && errs.push(r.status() + ' ' + r.url().replace(BASE, '')));
  try { await signInManual(p, user); await p.waitForTimeout(1200); await p.goto(BASE + '/#restationing'); await p.waitForSelector('[data-testid=requests-board]'); await p.waitForTimeout(3000); await f(p, (n) => p.screenshot({ path: OUT + name + '-' + n + '.png' })); console.log(name, 'ok', errs); }
  catch (e) { console.log(name, 'FAILED', e.message.split('\n').slice(0, 3).join('|'), errs); await p.screenshot({ path: OUT + name + '-fail.png' }).catch(() => 0); }
  await c.close();
};
await Promise.all([
  run('req', 'p05.req', {}, async (p, s) => {
    await s('1'); await p.click('[data-tab=done]'); await p.waitForTimeout(1500); await s('2-done');
    await p.click('[data-testid=board-more]'); await p.click('[data-testid=board-units]'); await p.waitForTimeout(500); await s('3-search');
  }),
  run('h1', 'p06.h1', {}, async (p, s) => {
    await s('1'); await p.click('[data-act=decide]'); await p.waitForTimeout(3000); await s('2-open');
    await p.click('[data-testid=part-open]'); await p.locator('[data-testid^=part-changes-]').first().click(); await p.waitForTimeout(400); await p.locator('[data-testid=part-review]').scrollIntoViewIfNeeded(); await s('3-parts');
  }),
  run('dark', 'p05.req', { colorScheme: 'dark' }, async (p, s) => { await p.evaluate(() => { document.documentElement.dataset.theme = 'dark'; }); await p.waitForTimeout(600); await s('1'); }),
  run('phone', 'p06.h1', { viewport: { width: 390, height: 800 } }, async (p, s) => { await s('1'); await p.click('[data-act=decide]'); await p.waitForTimeout(2500); await s('2-open'); await p.locator('.tz-sheet-tabs button').last().click(); await p.waitForTimeout(600); await s('3-sheet'); }),
]);
await b.close();
