import fs from 'node:fs';
// «قراءة المواقع من ملف» (ADR-147), pressed through on the fictional environment (:8096) with a real model server: a file of every kind is
// read, the rows are compared with what the files say, the conversation changes them, and the ones chosen are saved.
if (process.env.MOVER_URL !== 'http://localhost:8096') throw new Error('fictional environment only');
const { BASE, launch, newContext, signInManual } = await import('../lib/browser.mjs');
const OUT = 'docs/evidence/files-20261229/', F = 'tests/acceptance/scenario/files/';
const b = await launch();
let failed = 0, n = 0;
const errors = [];
const only = process.env.ONLY ? new RegExp(process.env.ONLY) : null;
const ok = (c, what, got = '') => (console.log((c ? '  ok    ' : '  FAIL  ') + what + (c ? '' : ' — ' + got)), c || failed++);
const p = await (await newContext(b, { viewport: { width: 1440, height: 1000 } })).newPage();
p.setDefaultTimeout(12000); p.on('pageerror', (e) => errors.push(e.message));
await signInManual(p, process.env.WHO ?? 'p04.sites'); await p.waitForTimeout(1000);
const T = (i) => p.getByTestId(i);
const shot = (w) => p.screenshot({ path: `${OUT}${String(++n).padStart(2, '0')}-${w}.png` });
const step = async (name, f) => { if (only && !only.test(name)) return; console.log(name); try { await f(); } catch (e) { ok(false, name, e.message.split('\n')[0]); await shot('x'); } };
const now = () => p.evaluate(() => fetch('/api/v1/file-readings/' + location.hash.split('/').pop()).then((r) => r.json()));
const show = (r) => { for (const x of r.rows) console.log('       ', x.ref, x.state, x.type, '|', x.name, '| up:', x.parentRef ?? x.parentName ?? x.parentText ?? '-', '|', x.units.map((u) => (u.id ? '' : '?') + (u.name ?? u.text)).join('+'), '|', x.points.map((q) => (q.problem ? q.problem + ' ' : '') + (q.lat?.toFixed(4) ?? q.raw) + ',' + (q.lng?.toFixed(4) ?? '')).join(' ; '), '|', [...x.problems, ...x.doubts].join(' / ')); for (const m of r.problem ? [r.problem] : []) console.log('        problem:', m); };
const read = async (...files) => {
  await p.goto(BASE + '/#siteSetup/files'); await T('fr-start').waitFor();
  await T('fr-drop').locator('input').setInputFiles(files.map((f) => F + f)); const t = Date.now(); await T('fr-page').waitFor({ timeout: 60000 }); await p.locator('[data-testid=fr-page][data-state=READY]').waitFor({ timeout: 900000 });
  console.log(`        read in ${Math.round((Date.now() - t) / 1000)} s`); const r = await now(); show(r); return r;
};
const near = (r, name, lat, lng) => { const x = r.rows.find((y) => y.name.includes(name)); const q = x?.points[0]; ok(!!q && Math.abs(q.lat - lat) < 0.0006 && Math.abs(q.lng - lng) < 0.0006, `${name} where the file says`, q ? `${q.lat},${q.lng}` : x ? 'no point' : 'no row'); return x; };
const say = async (t) => { const k = await p.locator('.fr-msg.assistant:not([role=status])').count(); await T('fr-say').fill(t); await T('fr-send').click(); await p.waitForFunction((k) => document.querySelectorAll('.fr-msg.assistant:not([role=status])').length > k, k, { timeout: 300000 }); const r = await now(); const m = r.messages[r.messages.length - 1]; console.log('        «' + m.body + '»', m.changes); show(r); return r; };

await step('start', async () => { await p.goto(BASE + '/#siteSetup'); await T('from-file').click(); await T('fr-start').waitFor(); await p.waitForTimeout(500); ok((await T('fr-server').innerText()).length > 20, 'the page names where the content goes'); await shot('start'); });
await step('word', async () => {
  const r = await read('memo.docx'); await p.waitForTimeout(1500); await shot('word');
  const main = near(r, 'الواحة', 23.7528, 54.3417); near(r, 'السدر', 23.7917, 54.4042); near(r, 'الغاف', 23.6867, 54.315); near(r, 'الأثل', 23.721, 54.415);
  ok(r.rows.length === 4, 'four places, nothing from the date, the count or the cost', String(r.rows.length)); ok(main?.type === 'MAIN', 'the main one is the main one');
  ok(r.rows.filter((x) => x.parentRef === main?.ref).length === 3, 'the three follow it');
  ok(r.rows.find((x) => x.name.includes('الغاف'))?.units.every((u) => !u.id), 'a unit not in the structure is not invented');
});
await step('excel', async () => {
  const r = await read('table.xlsx'); await p.waitForTimeout(1200); await shot('excel');
  near(r, 'الرمال 1', 23.3051, 54.9012); near(r, 'الرمال 2', 23.3322, 54.9533);
  const s = r.rows.find((x) => x.name.includes('الرمال 3')); ok(s?.points[0]?.problem === 'SWAPPED' || (Math.abs(s?.points[0]?.lat - 23.3601) < 0.001 && s?.points[0]?.by === 'PERSON'), 'the exchanged pair stops its row', JSON.stringify(s?.points[0]));
  ok(r.rows.some((x) => x.points.length === 4), 'the four corners are one place');
});
await step('slides', async () => { const r = await read('slides.pptx'); await p.waitForTimeout(1200); await shot('slides'); ok(r.rows.some((x) => x.type === 'DEPLOY_PRIMARY') && r.rows.some((x) => x.type === 'DEPLOY_ALTERNATIVE'), 'the main and the other deployment area', r.rows.map((x) => x.type).join()); });
await step('random', async () => { const r = await read('random.txt'); near(r, 'البئر القديم', 23.2556, 55.1681); near(r, 'الطلح', 23.265, 55.201); ok(r.rows.length === 2, 'two places, not the telephone', String(r.rows.length)); });
await step('pdf', async () => { const r = await read('report.pdf'); await p.waitForTimeout(1200); await shot('pdf'); near(r, 'معسكر الهلال', 24.0125, 55.304); near(r, 'مخزن', 24.031, 55.3205); near(r, 'ورشة', 23.9987, 55.2891); });
await step('digits', async () => {
  // ADR-151: pictures are read on the server itself, without a model that sees
  const t = await read('digits.png'); await p.waitForTimeout(1200); await shot('digits');
  for (const [k, la, ln] of [['مخيم الريم', 23.175, 54.27], ['الشروق', 23.2469, 54.3313], ['الواحة', 23.3907, 54.4539], ['الغاف', 23.4626, 54.5152], ['السدر', 23.6064, 54.6378]]) near(t, k, la, ln);
  ok(t.rows.length === 8, 'eight places in the table of ٠–٩', String(t.rows.length));
});
await step('photo', async () => {
  const f = await read('photo.jpg'); near(f, 'الريم', 23.175, 54.27); near(f, 'السدر', 23.6064, 54.6378); ok(f.rows.length === 8, 'eight places on the page photographed from the side', String(f.rows.length));
});
await step('scan', async () => {
  // digits like handwriting: right, or stopped, or said to be unclear; never wrong in silence
  const r = await read('scan.jpg'), right = [[23.512, 54.734], [23.5485, 54.7902], [23.5777, 54.8216]];
  ok(r.rows.length === 3 && r.rows.every((x) => x.points.every((q) => q.problem || right.some(([a, o]) => Math.abs(q.lat - a) < 0.0003 && Math.abs(q.lng - o) < 0.0003) || x.doubts.some((d) => d.includes('غير واضح')))), 'three rows, no wrong number without a word');
  ok(r.rows.every((x) => x.problems.length), 'no row from a picture is ready before the person compared it'); await p.locator('.fr-open').first().click(); await shot('scan');
  const m = await say('الأول هو الموقع الرئيسي والباقي توابع له'); ok(m.rows.filter((x) => x.type === 'SUB' && x.parentRef === 'R1').length === 2, 'told in words which is the main one, the rest follow it');
  await T('fr-checked').click(); await p.waitForFunction(() => document.querySelector('[data-testid=fr-checked]')?.checked); await p.waitForTimeout(500); await shot('scan-checked');
});
await step('talk', async () => {
  await read('report.pdf'); let r = await say('معسكر الهلال هو الموقع الرئيسي والباقي توابع له'); const main = r.rows.find((x) => x.name.includes('معسكر')); ok(r.rows.filter((x) => x.parentRef === main?.ref).length === 2, 'the rest follow the main one');
  r = await say('غيّر اسم الورشة إلى ورشة الصيانة واستبعد المخزن'); ok(r.rows.some((x) => x.name === 'ورشة الصيانة'), 'renamed'); ok(r.rows.find((x) => x.name.includes('مخزن'))?.state === 'EXCLUDED', 'excluded'); await shot('talk');
  await T('fr-undo').click(); await p.waitForTimeout(900); r = await now(); ok(!r.rows.some((x) => x.name === 'ورشة الصيانة') && r.rows.find((x) => x.name.includes('مخزن'))?.state === 'OPEN', 'taken back');
  r = await say('أين أفضل مكان لموقع جديد؟'); ok(!r.messages[r.messages.length - 1].changes.length && r.rows.length === 3, 'it proposes no place');
});
await step('sketch', async () => {
  const r = await read('sketch.png'); ok(r.rows.every((x) => !x.points.length), 'no coordinate is invented for a drawn map', JSON.stringify(r.rows.map((x) => x.points)));
  await p.locator('.fr-file').getByRole('button', { name: 'الصورة' }).first().click(); await T('fr-picture').waitFor(); await T('fr-place').click();
  const at = async (x, y) => { const box = await T('fr-picture').boundingBox(); await p.mouse.click(box.x + box.width * x, box.y + box.height * y); };
  await at(0.1, 0.1); await p.getByLabel('إحداثي النقطة المعروفة 1').fill('23.60, 54.10'); await at(0.9, 0.9); await p.getByLabel('إحداثي النقطة المعروفة 2').fill('23.50, 54.2635'); await at(0.5, 0.5); await p.waitForTimeout(300); await shot('sketch');
  ok((await T('fr-place-at').innerText()).startsWith('23.55'), 'the middle of the picture is the middle of the two', await T('fr-place-at').innerText());
});
await step('save', async () => {
  const s = String(Date.now()).slice(-5); await p.goto(BASE + '/#siteSetup/files'); await T('fr-start').waitFor();
  await T('fr-drop').locator('input').setInputFiles({ name: `list-${s}.txt`, mimeType: 'text/plain', buffer: Buffer.from(`مخيم التجربة ${s} عند 22.9012, 54.9012\nنقطة التجربة ${s} عند 22.9212, 54.9312\n`) }); await T('fr-page').waitFor();
  await p.locator('[data-testid=fr-page][data-state=READY]').waitFor({ timeout: 300000 }); show(await now()); await p.waitForTimeout(600); ok((await T('fr-save').innerText()).includes('2') && await T('fr-save').isEnabled(), 'the two are chosen and the reason is written: one press saves them'); await shot('before-save'); await T('fr-save').click(); await p.waitForTimeout(3500);
  const r = await now(); show(r); console.log('        ', await p.getByTestId('fr-refused').allInnerTexts()); ok(r.rows.every((x) => x.state === 'SAVED' && x.siteCode), 'both saved, each with its code'); await shot('saved');
  const f = await p.evaluate((id) => fetch(`/api/v1/sites/${id}/source-files`).then((x) => x.json()), r.rows[0].siteId); ok(f.length === 1, 'the file is kept beside the site', JSON.stringify(f));
});
// every camp at once: a folder of files, one of them damaged
await step('many', async () => {
  const slot = 1 + (Math.floor(Date.now() / 1000) % 18), s = String(Date.now()).slice(-5), dir = `tests/acceptance/scenario/files/.generated/many-${s}`; fs.mkdirSync(dir, { recursive: true });
  for (let i = 1; i <= 9; i++) fs.writeFileSync(`${dir}/camp-${i}.csv`, 'الاسم,خط العرض,خط الطول\n' + [0, 1, 2, 3, 4, 5, 6, 7].map((k) => `${k ? `موقع ${i}${k}` : `معسكر ${i}0`} ${s},${(23 + i * 0.05).toFixed(4)},${(52.3 + k * 0.05 + slot * 0.0025).toFixed(4)}`).join('\n') + '\n');
  fs.writeFileSync(`${dir}/damaged.docx`, 'PK not a document'); fs.writeFileSync(`${dir}/clip.mp4`, 'x');
  await p.goto(BASE + '/#siteSetup/files'); await T('fr-start').waitFor(); await T('fr-folder').setInputFiles(dir);
  await T('fr-page').waitFor({ timeout: 60000 }); await T('fr-progress').waitFor(); await p.waitForFunction(() => document.querySelector('[data-testid=fr-left]'), null, { timeout: 300000 }); await shot('many-reading');
  ok((await T('fr-upload-errors').innerText()).includes('damaged.docx'), 'the damaged file says so and stops no other');
  const first = await p.locator('.fr-row').count(); ok(first > 0, 'the rows of the files already read are there while the rest is read', String(first));
  await p.locator('.fr-open').first().click(); await p.waitForTimeout(400);
  await p.locator('[data-testid=fr-page][data-state=READY]').waitFor({ timeout: 900000 }); let r = await now(); ok(r.files.length === 9 && r.files.every((f) => f.state === 'READ'), 'nine files read', r.files.map((f) => f.state + ' ' + (f.error ?? '')).join());
  ok(r.rows.length === 72, 'seventy-two places', String(r.rows.length)); await p.waitForTimeout(800); ok((await p.locator('.fr-row').count()) === 60, 'sixty at first'); await T('fr-more').click(); ok((await p.locator('.fr-row').count()) === 72, 'then all'); await shot('many-read');
  await T('fr-pointshape').getByRole('button', { name: '100 م' }).click(); await p.waitForTimeout(1500); r = await now(); ok(r.rows.every((x) => x.shape === 'CIRCLE' && x.radius === 100), 'one press makes every point a circle of 100 m');
  await T('fr-search').fill('معسكر'); await p.waitForTimeout(300); ok((await p.locator('.fr-row').count()) === 9, 'the search narrows to nine', String(await p.locator('.fr-row').count()));
  await T('fr-search').fill('موقع 1'); await p.waitForTimeout(300); await T('fr-pick-all').click(); const top = r.rows.find((x) => x.name.startsWith('معسكر 10')); await T('fr-many-parent').selectOption(top.ref); await p.waitForTimeout(1500); r = await now();
  ok(r.rows.filter((x) => x.parentRef === top.ref).length === 7, 'the seven are put under their camp in one change', String(r.rows.filter((x) => x.parentRef === top.ref).length)); await shot('many-changed');
  await T('fr-search').fill(''); await T('fr-pick-ready').click(); await T('fr-reason').fill('تجربة ملفات كثيرة'); await T('fr-save').click(); await p.waitForFunction(() => !document.querySelector('[data-testid=fr-save]'), null, { timeout: 300000 }).catch(() => undefined); r = await now();
  ok(r.rows.every((x) => x.state === 'SAVED'), 'all saved in lots', r.rows.filter((x) => x.state !== 'SAVED').length + ' left: ' + (await T('fr-refused').allInnerTexts()).slice(0, 2).join(' / ')); await shot('many-saved');
  const told = await p.evaluate(() => fetch('/api/v1/notifications').then((x) => x.json())); ok(JSON.stringify(told).includes('قراءة الملفات'), 'a notice tells that the reading ended');
});
await step('phone', async () => { await p.setViewportSize({ width: 390, height: 844 }); await p.waitForTimeout(500); ok(await p.evaluate(() => document.documentElement.scrollWidth <= innerWidth + 1), 'nothing runs off the side on a phone'); await shot('phone'); });
ok(!errors.length, 'no error on the pages', errors.join(' | '));
console.log(failed ? `${failed} failed` : 'all passed'); await b.close(); process.exit(failed ? 1 : 0);
