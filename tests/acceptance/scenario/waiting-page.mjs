// ADR-161: «جارٍ تحديث تمركز». On the fictional environment (:8096) the backend is built and started again while one person is
// typing, another opens the address and an administrator is on another screen; then the sign-in service alone is stopped.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { mkdirSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/waiting-20261231/'; mkdirSync(OUT, { recursive: true });
let failed = 0; const ok = (c, w, got = '') => (console.log((c ? 'PASS  ' : 'FAIL  ') + w + (c ? '' : ' — ' + String(got).slice(0, 300))), c || failed++);
const docker = (...a) => execFileSync('docker', a, { encoding: 'utf8' });
const B = 'tmrkz-film-backend-1', K = 'tmrkz-film-keycloak-1';
const up = async (path) => { for (let i = 0; i < 100; i++) { if ((await fetch(BASE + path).catch(() => ({}))).ok) return; await new Promise((r) => setTimeout(r, 2000)); } throw new Error(path + ' did not come back'); };
const b = await launch();
const open = async (user, opts) => { const p = await (await newContext(b, { viewport: { width: 1440, height: 900 }, ...opts })).newPage(); p.setDefaultTimeout(20000); if (user) { await signInManual(p, user); await p.waitForSelector('main#main'); } return p; };
const writer = await open('p14.admin'), idle = await open('p14.admin');
await writer.goto(BASE + '/#permissions'); const box = writer.locator('.aw-find input'); await box.fill('نص لم يُحفظ');
let reloads = 0; writer.on('load', () => reloads++);
try {
  // a new build: what the container keeps of the last one is removed, so it builds as it does after an update
  docker('exec', B, 'rm', '-f', '/tmp/tmrkz-backend.built'); docker('restart', B);
  const t0 = Date.now();
  const r = await fetch(BASE + '/api/v1/system/health'); const text = await r.text();
  ok(r.status === 503 && text.includes('/updating/page.js') && r.headers.get('retry-after') === '15', 'an address of the backend answers 503 with the page', r.status + text.slice(0, 80));
  const csp = r.headers.get('content-security-policy') ?? ''; ok(csp.includes("script-src") === false && csp.includes("frame-ancestors 'self'"), 'the page keeps a strict policy', csp);
  await writer.evaluate(() => fetch('/api/v1/system/health')); // the application's own calls discover it; nothing is forced here
  const cover = writer.getByTestId('waiting-page'); await cover.waitFor({ timeout: 90000 }); console.log('      the open screen was covered after', Math.round((Date.now() - t0) / 1000), 's');
  const inside = writer.frameLocator('[data-testid=waiting-page] iframe');
  await inside.getByText('جارٍ تحديث تمركز').waitFor(); const p1 = parseInt(await inside.locator('#percent').innerText(), 10);
  ok(p1 >= 5 && p1 < 99, 'the open screen shows the update and its progress: ' + p1 + '٪', p1); ok(/^بدأ/.test(await inside.locator('#since').innerText()), 'and since when');
  ok(await writer.locator('#root').evaluate((e) => e.hasAttribute('inert')), 'the screen under it cannot be used'); await writer.screenshot({ path: OUT + '01-open-screen.png' });
  const visitor = await open(null, { viewport: { width: 390, height: 800 } }); await visitor.addInitScript(() => localStorage.setItem('tmrkz-theme', 'dark'));
  await visitor.goto(BASE + '/'); await visitor.getByTestId('waiting-page').waitFor(); await visitor.frameLocator('iframe').getByText('جارٍ تحديث تمركز').waitFor(); await visitor.screenshot({ path: OUT + '02-new-visitor-phone-dark.png' }); ok(true, 'someone who opens the address now sees it too');
  const direct = await open(null); await direct.goto(BASE + '/api/v1/auth/oidc/start'); ok(await direct.getByText('جارٍ تحديث تمركز').isVisible(), 'a sign-in address shows it instead of an error'); await direct.screenshot({ path: OUT + '03-direct.png' });
  await up('/api/v1/system/health'); console.log('      the backend was away for', Math.round((Date.now() - t0) / 1000), 's');
  await cover.waitFor({ state: 'detached' }); ok(true, 'the page goes by itself');
  ok((await box.inputValue()) === 'نص لم يُحفظ' && reloads === 0, 'what was typed is still there', reloads);
  ok(!(await writer.locator('#root').evaluate((e) => e.hasAttribute('inert'))), 'and the screen can be used again');
  await visitor.getByTestId('waiting-page').waitFor({ state: 'detached' }); await visitor.locator('.tm-submit-label').first().waitFor(); ok(true, 'the visitor arrives at the sign-in page');
  await direct.waitForURL(BASE + '/'); ok(true, 'the direct address returns to the program');
  await writer.waitForTimeout(6000); ok((await fetch(BASE + '/updating/live.json')).status === 404, 'nothing says «updating» afterwards');

  // a new version of the pages: whoever typed is asked, whoever did not goes on by themselves
  const newer = (p) => p.route('**/index.html', (x) => x.fulfill({ contentType: 'text/html', body: '<script type="module" crossorigin src="/assets/index-newer.js"></script>' }));
  await newer(writer); await newer(idle); await idle.goto(BASE + '/#home'); await box.fill('نص لم يُحفظ'); let idleLoads = 0; idle.on('load', () => idleLoads++);
  // the sign-in service and the backend stopped without an update: only «paused»
  docker('stop', '-t', '3', B, K);
  for (const p of [writer, idle]) await p.evaluate(() => { location.hash = location.hash === '#home' ? '#org' : location.hash; });
  const signIn = await open(null); await signIn.goto(BASE + '/auth/realms/tmrkz/account'); ok(await signIn.getByText('تمركز متوقف لحظات').isVisible(), 'the sign-in service away without an update: «متوقف لحظات»'); await signIn.screenshot({ path: OUT + '04-paused.png' });
  await idle.getByTestId('waiting-page').waitFor({ timeout: 90000 }); await cover.waitFor({ timeout: 90000 });
  docker('start', K, B); await up('/api/v1/system/health');
  await writer.getByTestId('new-version').waitFor({ timeout: 30000 }); await writer.screenshot({ path: OUT + '05-new-version.png' });
  ok((await box.inputValue()) === 'نص لم يُحفظ' && reloads === 0, 'a new version does not take what was typed: the person is asked');
  await idle.waitForTimeout(4000); ok(idleLoads === 1, 'where nothing was typed the page goes to the new version by itself, once', idleLoads);
  await up('/auth/realms/tmrkz/.well-known/openid-configuration'); await signIn.waitForURL(BASE + '/'); ok(true, 'the interrupted sign-in returns to the program');
} finally { docker('start', B, K); await b.close(); }
console.log(failed ? failed + ' FAILED' : 'ALL PASSED'); process.exit(failed ? 1 : 0);
