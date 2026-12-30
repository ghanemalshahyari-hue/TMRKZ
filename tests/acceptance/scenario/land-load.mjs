// «المباني والطرق» (ADR-157): the whole data file sent and loaded from «إدارة الخرائط» on the fictional environment (:8096).
// usage: MOVER_URL=http://localhost:8096 node tests/acceptance/scenario/land-load.mjs <file.landdata>
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/land-20261230/'; const b = await launch(); const p = await (await newContext(b, { viewport: { width: 1440, height: 900 } })).newPage();
p.on('pageerror', (e) => console.log('FAIL page error', e.message)); await signInManual(p, 'p14.admin');
await p.goto(BASE + '/#settings'); await p.getByTestId('settings-nav-maps').click(); const card = p.getByTestId('land-card'); await card.waitFor(); await p.waitForTimeout(800); await p.screenshot({ path: OUT + '01-none.png' });
const t = Date.now(); await p.getByTestId('map-file').setInputFiles(process.argv[2]); await card.and(p.locator('[data-state=WORKING]')).waitFor({ timeout: 120000 }); console.log('sent in', ((Date.now() - t) / 1000).toFixed(1), 's');
await p.waitForTimeout(6000); await p.screenshot({ path: OUT + '02-loading.png' });
await card.and(p.locator('[data-state=READY],[data-state=FAILED]')).waitFor({ timeout: 540000 }); console.log('ended after', ((Date.now() - t) / 1000).toFixed(1), 's'); console.log((await card.innerText()).replace(/\n+/g, ' | ')); await p.screenshot({ path: OUT + '03-ready.png' }); await b.close();
