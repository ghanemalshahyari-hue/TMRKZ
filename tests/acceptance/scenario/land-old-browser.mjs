// «المباني والطرق» (ADR-157) in the VM's browser age (Chromium 105), fictional environment: drawing by hand, the answer, its place.
// usage: BROWSER_PATH=<chrome.exe 105> MOVER_URL=http://localhost:8096 node tests/acceptance/scenario/land-old-browser.mjs
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, PASSWORD, launch, newContext } = await import('../lib/browser.mjs');
const b = await launch(); console.log('browser', b.version()); const p = await (await newContext(b)).newPage(); let bad = 0;
p.on('pageerror', (e) => { bad++; console.log('FAIL page error', e.message); });
await p.goto(BASE + '/');
const s = await p.evaluate(async (password) => (await fetch('/api/v1/auth/directory/login', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ username: 'p05.req', password }) })).status, PASSWORD);
console.log('sign-in', s); await p.goto(BASE + '/#restationing/new?purpose=DEPLOYMENT_AREAS'); await p.reload();
const at = (sel) => p.evaluate((q) => { const r = document.querySelector(q)?.getBoundingClientRect(); return r && { x: r.x, y: r.y, w: r.width, h: r.height }; }, sel);
await p.waitForSelector('[data-testid=land-button]', { timeout: 30000 }); await p.waitForTimeout(2500);
const z = await p.evaluate(() => (CSS.supports('zoom', '1') ? parseFloat(getComputedStyle(document.documentElement).zoom) || 1 : 1));
// in this old browser getBoundingClientRect is in the zoomed page's own pixels: the mouse needs the real ones
const real = async (sel) => { const r = await at(sel); return { x: r.x * z, y: r.y * z, w: r.w * z, h: r.h * z }; };
const click = async (sel) => { const r = await real(sel); await p.mouse.click(r.x + r.w / 2, r.y + r.h / 2); };
// the map itself is drawn at its true size
const m = await at('.maplibregl-canvas'); for (let i = 0; i < 11; i++) { await p.mouse.move(m.x + m.w * 0.72, m.y + m.h * 0.36); await p.mouse.wheel(0, -400); await p.waitForTimeout(250); } await p.waitForTimeout(2000);
await click('[data-testid=land-button]'); await p.waitForSelector('[data-testid=land-sheet]', { timeout: 5000 });
const c = await real('[data-testid=land-sheet]'); const pt = (i) => [c.x + c.w * (0.5 + 0.2 * Math.cos(i / 6)), c.y + c.h * (0.4 + 0.2 * Math.sin(i / 6))];
await p.mouse.move(...pt(0)); await p.mouse.down(); for (let i = 1; i < 37; i++) await p.mouse.move(...pt(i)); await p.mouse.up();
await p.waitForSelector('[data-testid=land-answer]', { timeout: 25000 }); await p.waitForTimeout(1800);
console.log((await p.locator('[data-testid=land-answer]').innerText()).replace(/\n+/g, ' | ').slice(0, 200));
await p.screenshot({ path: 'docs/evidence/land-20261230/70-chromium105.png' }); await b.close(); process.exit(bad ? 1 : 0);
