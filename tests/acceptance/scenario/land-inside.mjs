// «المباني والطرق» (ADR-157) as a person uses it on the fictional environment (:8096): the program's numbers against numbers worked out
// apart from it (truth.json: buildings, built m², road m of seven public places), then the button on the map, the drawing, and the site page.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
import { readFileSync } from 'node:fs';
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/land-20261230/'; const b = await launch(); let bad = 0;
const check = (ok, what, more = '') => { if (!ok) bad++; console.log((ok ? 'PASS ' : 'FAIL ') + what + (ok ? '' : ' — ' + more)); };
const open = async (user, view = { width: 1440, height: 900 }) => { const p = await (await newContext(b, { viewport: view })).newPage(); p.on('pageerror', (e) => check(false, 'page error', e.message)); await signInManual(p, user); return p; };
const [u, a] = await Promise.all([open('p05.req'), open('p14.admin')]);
const truth = JSON.parse(readFileSync(process.argv[2], 'utf8'));
for (const [k, t] of Object.entries(truth)) {
  const r = await u.evaluate(async (g) => { const s = performance.now(); const r = await fetch('/api/v1/map/land/inside', { method: 'POST', headers: { 'X-Requested-With': 'mover', 'Content-Type': 'application/json' }, body: JSON.stringify({ geometry: g }) }); const x = await r.text(); return { ms: Math.round(performance.now() - s), kb: Math.round(x.length / 1024), ...JSON.parse(x) }; }, { type: 'Polygon', coordinates: [t.ring] });
  const road = (r.roads ?? []).reduce((n, x) => n + x.metres, 0); const near = (x, y) => Math.abs(x - y) <= Math.max(2, y * 0.005);
  check(Math.abs(r.buildings - t.buildings) <= Math.max(1, t.buildings * 0.0005) && near(r.builtM2, t.built) && near(road, t.road), `${k}: ${r.buildings} buildings, ${Math.round(r.builtM2)} m², ${Math.round(road)} m of road, ${r.ms} ms, ${r.kb} KB`, JSON.stringify({ t: [t.buildings, t.built, t.road], got: [r.buildings, r.builtM2, road], m: r.message }));
}
// the button on the home map: draw round a place with the hand
const answer = (p) => p.getByTestId('land-panel').getByTestId('land-answer');
const lasso = async (p, r = 0.28) => { const s = await p.getByTestId('land-sheet').boundingBox(); const at = (i) => [s.x + s.width * (0.42 + (r * 0.7) * Math.cos(i / 6)), s.y + s.height * (0.48 + r * Math.sin(i / 6) * (1 + 0.1 * Math.sin(i)))]; await p.mouse.move(...at(0)); await p.mouse.down(); for (let i = 1; i < 37; i++) await p.mouse.move(...at(i)); await p.mouse.up(); };
await u.goto(BASE + '/#home'); await u.reload(); await u.getByTestId('land-button').waitFor({ timeout: 30000 }); await u.waitForTimeout(1500); await u.screenshot({ path: OUT + '10-home.png' });
await u.getByTestId('land-button').click(); await lasso(u, 0.12); await answer(u).or(u.getByTestId('land-panel').getByRole('alert')).waitFor({ timeout: 25000 }); console.log('  whole-country view:', (await u.getByTestId('land-panel').innerText()).replace(/\n+/g, ' | ').slice(0, 220)); await u.keyboard.press('Escape');
check(await u.getByTestId('land-panel').count() === 0, 'Escape closes it');
const zoom = async (p, n) => { const c = await p.locator('.maplibregl-canvas').first().boundingBox(); for (let i = 0; i < n; i++) { await p.mouse.move(c.x + c.width * 0.5, c.y + c.height * 0.45); await p.mouse.wheel(0, -500); await p.waitForTimeout(260); } await p.waitForTimeout(2500); };
await a.goto(BASE + '/#siteSetup'); await a.reload(); await a.getByTestId('land-button').waitFor({ timeout: 30000 });
for (const h of ['posture', 'restationing', 'siteSetup']) { await a.goto(BASE + '/#' + h); await a.waitForTimeout(3500); if (await a.getByTestId('land-button').count()) { const over = await a.getByTestId('land-button').evaluate((e) => { const r = e.getBoundingClientRect(); const z = document.elementFromPoint(r.x + r.width / 2, r.y + r.height / 2); return e.contains(z); }); check(over, h + ': the button is in sight and not covered'); } else console.log('  ' + h + ': no map open'); await a.screenshot({ path: OUT + '20-' + h + '.png' }); }
await b.close(); console.log(bad ? bad + ' failed' : 'all passed'); process.exit(bad ? 1 : 0);
