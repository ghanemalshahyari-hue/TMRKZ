// «إدارة الخرائط» (ADR-155) from the screens of the fictional environment (:8096), with invented maps (files/make-maps.py): a folder of two
// scales, a ready archive, lines from KML, a sheet in an unnamed system, a picture placed by its corners; publish, see, choose, hide, delete.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/map-library-20261230/', F = OUT + 'files/'; const b = await launch(); let bad = 0;
const check = (ok, what, more = '') => { if (!ok) bad++; console.log((ok ? 'PASS ' : 'FAIL ') + what + (ok ? '' : ' — ' + more)); };
const open = async (user, view) => { const p = await (await newContext(b, { viewport: view ?? { width: 1440, height: 900 } })).newPage(); p.on('pageerror', (e) => check(false, 'page error', e.message)); p.on('console', (m) => m.type() === 'error' && console.log('  console:', m.text().slice(0, 160))); await signInManual(p, user); return p; };
const api = (p, path, method = 'GET') => p.evaluate(async ([u, m]) => { const r = await fetch('/api/v1' + u, { method: m, headers: { 'X-Requested-With': 'mover' } }); const t = await r.text(); return { status: r.status, body: t ? JSON.parse(t) : null }; }, [path, method]);
const [p, u] = await Promise.all([open('p14.admin'), open('p05.req')]);
for (const m of (await api(p, '/map/library')).body.items) await api(p, '/map/library/' + m.id, 'DELETE');
await p.goto(BASE + '/#settings'); await p.getByTestId('settings-nav-maps').click(); await p.getByTestId('map-choose-file').waitFor(); await p.screenshot({ path: OUT + '01-empty.png' });
const item = (name) => p.getByTestId('map-item').filter({ hasText: name });
const send = async (path, name, state, folder) => { const t = Date.now(); await p.getByTestId(folder ? 'map-folder' : 'map-file').setInputFiles(path); await item(name).and(p.locator(`[data-state=${state}]`)).waitFor({ timeout: 90000 }).then(() => check(true, `${name}: ${state} (${((Date.now() - t) / 1000).toFixed(1)} s)`), (e) => check(false, name + ' ' + state, e.message.slice(0, 120))); };
await p.getByTestId('map-file').setInputFiles(F + 'notes.docx'); check(await p.getByRole('alert').textContent().then((t) => t.includes('ليس ملف خريطة')), 'a file that is no map is refused before it is sent');
await send(F + 'لوحات تجريبية', 'لوحات تجريبية', 'READY', true);
await send(F + 'ready.mbtiles', 'ready', 'READY'); await send(F + 'lines.kml', 'lines', 'READY');
await send(F + 'old-datum.tif', 'old-datum', 'NEEDS_PLACE'); await send(F + 'photo.jpg', 'photo', 'NEEDS_PLACE');
await p.waitForTimeout(2500); await p.screenshot({ path: OUT + '02-list.png', fullPage: true });
await item('old-datum').getByTestId('map-srs').selectOption('EPSG:27040'); await item('old-datum').getByRole('button', { name: 'تحويل', exact: true }).click();
await item('old-datum').and(p.locator('[data-state=READY]')).waitFor({ timeout: 60000 }); check(true, 'the system chosen by the person is used');
const c = item('photo').getByTestId('map-corners').locator('input'); for (const [i, v] of ['24.6, 53.2', '24.6, 53.8', '24.2, 53.8', '24.2, 53.2'].entries()) await c.nth(i).fill(v);
await item('photo').getByRole('button', { name: 'تحويل', exact: true }).click(); await item('photo').and(p.locator('[data-state=READY]')).waitFor({ timeout: 60000 }); check(true, 'a picture placed by its corners');
const publish = async (name, shot) => { await item(name).getByTestId('map-view').click(); await p.getByTestId('map-preview').locator('canvas').waitFor(); await p.waitForTimeout(2500); if (shot) await p.screenshot({ path: OUT + shot }); await p.getByTestId('map-publish').click(); await item(name).and(p.locator('[data-state=PUBLISHED]')).waitFor(); };
check((await api(u, '/map/library/published')).body.length === 0 && (await api(u, '/map/library')).status === 403, 'nothing reaches people before «نشر», and managing is refused to them');
await publish('لوحات تجريبية', '03-preview-folder.png'); await publish('ready', '04-preview-ready.png'); await publish('lines', '05-preview-lines.png'); await publish('photo', '06-preview-photo.png');
await item('ready').getByTestId('map-more').click(); await p.screenshot({ path: OUT + '07-more.png' }); await item('ready').getByRole('button', { name: 'الإعدادات' }).click(); await p.getByTestId('map-settings').waitFor(); await p.screenshot({ path: OUT + '08-settings.png' }); await p.getByTestId('map-settings-save').click();
await item('لوحات').getByTestId('map-more').click(); await item('لوحات').getByRole('button', { name: 'جعلها الافتراضية' }).click(); await item('لوحات').getByText('الافتراضية', { exact: true }).waitFor(); check(true, 'the default is marked');
const seen = (await api(u, '/map/library/published')).body; check(seen.length === 4 && seen.find((m) => m.isDefault)?.name === 'لوحات تجريبية', 'the four published maps reach an ordinary person', JSON.stringify(seen.map((m) => m.name)));
const tiles = []; u.on('response', (r) => r.url().includes('/map/library/') && r.url().includes('/files/') && tiles.push(r.status()));
await u.goto(BASE + '/#home'); await u.reload(); await u.getByTestId('map-library-button').waitFor({ timeout: 30000 }); await u.waitForTimeout(3500); await u.screenshot({ path: OUT + '09-home-default.png' });
check(tiles.length > 0 && tiles.every((s) => s === 206 || s === 304), 'the map is read in pieces only', [...new Set(tiles)].join());
await u.getByTestId('map-library-button').click(); const panel = u.getByTestId('map-library-panel'); await panel.getByText('lines').click(); await panel.locator('.ml-library-row', { hasText: 'لوحات' }).locator('button').click(); await u.waitForTimeout(3000); await u.screenshot({ path: OUT + '10-home-panel.png' });
await panel.getByText('الخلفية المعتادة').click(); await u.waitForTimeout(1200); await u.screenshot({ path: OUT + '11-home-usual.png' });
await panel.getByText('ready').click(); await u.keyboard.press('Escape');
for (const h of ['posture', 'restationing', 'siteSetup']) { await u.goto(BASE + '/#' + h); await u.waitForTimeout(3500); await u.screenshot({ path: OUT + '12-' + h + '.png' }); }
await item('ready').getByRole('button', { name: 'إخفاء' }).click(); await item('ready').and(p.locator('[data-state=HIDDEN]')).waitFor(); check((await api(u, '/map/library/published')).body.length === 3, 'a hidden map leaves the maps at once');
const m = await open('p14.admin', { width: 390, height: 844 }); await m.goto(BASE + '/#settings'); await m.getByTestId('settings-nav-maps').click(); await m.waitForTimeout(1500); await m.getByTestId('map-library').scrollIntoViewIfNeeded(); await m.screenshot({ path: OUT + '13-phone.png', fullPage: true }); check(await m.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), 'no sideways scrolling on a phone');
await b.close(); console.log(bad ? bad + ' failed' : 'all passed'); process.exit(bad ? 1 : 0);
