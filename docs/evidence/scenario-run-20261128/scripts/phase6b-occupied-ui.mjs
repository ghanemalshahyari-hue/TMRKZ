// Phase 6b — in Edge, the branch requester asks for بري's deployment areas: بحر's camp (another unit stationed) is drawn red;
// the main area dropped on it says «تتداخل مع أرض مشغولة … يجب نقلها إلى أرض خالية» and «التالي» does not move on; dragged to
// free ground it is accepted, dragged back it is refused again; then the sub-area, the review and «إرسال للاعتماد».
import { check, state, saveState, offset, SCN } from './lib.mjs';
import { openAs, closeBrowser } from './ui.mjs';
import { mkdirSync } from 'node:fs';

const PH = '6 الأرض المشغولة — على الخريطة';
const st = state();
const OUT = SCN + '/shots';
mkdirSync(OUT, { recursive: true });
const S1 = st.sites.S1, S2 = st.sites.S2;
const shot = async (page, name) => { await page.screenshot({ path: `${OUT}/${name}.png` }); return `shots/${name}.png`; };
const { page } = await openAs(st.people.RB_branch_requester_L7.uid);
const DRAFT = 'ed51dd2b-acbd-49f7-91ea-5dea2b90109c'; // بري's open draft (unit-owned; a draft cannot be withdrawn)
await page.goto('http://localhost:8088/#home');
await page.waitForSelector('main#main', { timeout: 30000 });
// a new request for بري is refused while the unit has one open — the page says so
await page.locator('[data-nav=DEPLOYMENT_AREAS]').click();
await page.getByTestId('areas-request').waitFor({ timeout: 30000 });
await page.waitForTimeout(2500);
await page.locator('[data-camp-pick]').filter({ hasText: S1.name }).first().click();
await page.waitForTimeout(1000);
const busyText = (await page.getByTestId('areas-request').innerText()).replace(/\s+/g, ' ');
const s1shot = await shot(page, '6b-01-open-request-blocks-new');
check(PH, 'P6b-one-open', 'طلب جديد لوحدة لها طلب مناطق انتشار جارٍ يُمنع، والسبب ظاهر («بري لها طلب مناطق انتشار جارٍ»)', /لها طلب مناطق انتشار جارٍ/.test(busyText) && (await page.getByTestId('areas-next').isDisabled()), { text: busyText.slice(0, 300) }, s1shot);
check(PH, 'P6b-camps', 'مقدم الطلب على مستوى الشعبة يرى معسكري بري وبحر في الخطوة 1', busyText.includes(S1.name) && busyText.includes(S2.name), {});
// the unit's draft, opened by another requester of the unit (rule A: the request belongs to the unit)
await page.goto('http://localhost:8088/#restationing/' + DRAFT);
await page.getByRole('button', { name: 'تعديل الطلب' }).first().click({ timeout: 30000 });
await page.getByTestId('areas-request').waitFor({ timeout: 30000 });
check(PH, 'P6b-edit-unit-draft', 'مقدم طلب آخر للوحدة يفتح مسودتها بـ«تعديل الطلب» (الطلب للوحدة لا لمنشئه)', true, {});
await page.waitForTimeout(2500);
await page.locator('.sw-steps li').nth(1).locator('button').click();
await page.getByTestId('areas-step-2').waitFor({ timeout: 15000 });
await page.waitForTimeout(2500);
const src = await page.evaluate(() => window.__sources());
await page.evaluate(([a, b]) => { const m = window.__maps()[0]; m.fitBounds([[Math.min(a.lng, b.lng) - 0.01, a.lat - 0.01], [Math.max(a.lng, b.lng) + 0.01, a.lat + 0.062]], { duration: 0 }); }, [S1.at, S2.at]);
await page.waitForTimeout(2500);
const red = await page.evaluate(() => window.__maps()[0].queryRenderedFeatures().filter((f) => /^occ-/.test(f.layer.id)).map((f) => f.layer.id + ':' + (f.properties?.name ?? '')));
const p0 = await shot(page, '6b-02-occupied-red');
check(PH, 'P6b-red', 'معسكر بحر (وحدة أخرى متمركزة) يظهر أحمر «أرض مشغولة» على خريطة طلب بري', src.occ >= 1 && red.some((x) => x.includes(S2.name)), { occFeatures: src.occ, rendered: red.slice(0, 6) }, p0);
const at = async (p) => page.evaluate(([lng, lat]) => window.__toScreen(lng, lat), [p.lng, p.lat]);
const free = offset(S1.at.lat, S1.at.lng, 6000, 0);
// «تحريك»: the whole shape follows the pointer (the select tool's handles would resize it)
const drag = async (a, b) => {
  await page.locator('[data-tool=move]').first().click();
  await page.waitForTimeout(300);
  const x = await at(a), y = await at(b);
  await page.mouse.move(x.x, x.y); await page.mouse.down(); await page.mouse.move(x.x + 6, x.y + 6, { steps: 3 });
  await page.mouse.move(y.x, y.y, { steps: 30 }); await page.mouse.up(); await page.waitForTimeout(1500);
};
// dragged onto بحر's camp: refused
await drag(free, S2.at);
const occChip = await page.getByTestId('occupied-primary').innerText().catch(() => '');
const nextDisabled = await page.getByTestId('areas-next').isDisabled();
const why = await page.getByTestId('next-why').innerText().catch(() => '');
const chipsOn = await page.getByTestId('chips-primary').innerText().catch(() => '');
const p1 = await shot(page, '6b-03-dragged-onto-occupied');
check(PH, 'P6b-refused', `سحب الرئيسية فوق معسكر بحر: «${occChip}» و«التالي» لا يتقدم`, /أرض مشغولة/.test(occChip) && /يجب نقلها إلى أرض خالية/.test(occChip) && nextDisabled && /أرض مشغولة/.test(why),
  { chip: occChip, nextDisabled, why }, p1);
check(PH, 'P6b-beyond-warning', 'وعلى بُعد 9 كم (أبعد من 8 كم) تظهر الرئيسية بتنبيه «أبعد من الحد الأقصى» ولا تُمنع للمسافة (ADR-111)', /أبعد من الحد الأقصى/.test(chipsOn), { chips: chipsOn });
// back to free ground: accepted
await drag(S2.at, free);
const goneChip = await page.getByTestId('occupied-primary').count();
const p2 = await shot(page, '6b-04-dragged-to-free');
check(PH, 'P6b-free', 'بعد سحبها إلى أرض خالية: تختفي «أرض مشغولة» ويتقدم «التالي»', goneChip === 0 && !(await page.getByTestId('areas-next').isDisabled()), { chips: await page.getByTestId('chips-primary').innerText() }, p2);
// onto the camp again: refused again; then back
await drag(free, S2.at);
const again = await page.getByTestId('occupied-primary').innerText().catch(() => '');
const p3 = await shot(page, '6b-05-dragged-back-onto-occupied');
check(PH, 'P6b-drag-refused', 'سحبها مرة أخرى فوق معسكر بحر: تعود عبارة المنع ولا يتقدم «التالي»', /أرض مشغولة/.test(again) && (await page.getByTestId('areas-next').isDisabled()), { chip: again }, p3);
await drag(S2.at, free);
await page.getByTestId('areas-next').click();
await page.getByTestId('areas-step-3').waitFor({ timeout: 15000 });
await page.waitForTimeout(1500);
// the sub-area 4 km east of the main area
await page.getByTestId('chips-alternative').waitFor({ timeout: 10000 });
await page.waitForTimeout(1200);
const subChips = await page.getByTestId('chips-alternative').innerText();
const p4 = await shot(page, '6b-06-sub-area');
check(PH, 'P6b-sub', 'الفرعية على 4 كم من الرئيسية ضمن 3–5 كم', /ضمن المسموح/.test(subChips), { chips: subChips }, p4);
await page.getByTestId('areas-next').click();
await page.getByTestId('areas-step-4').waitFor({ timeout: 15000 });
await page.waitForTimeout(1000);
const reasonBox = page.locator('[data-testid=areas-step-4] textarea').first();
if (await reasonBox.count()) await reasonBox.fill('مناطق انتشار بري — طلب مقدم الطلب على مستوى الشعبة');
const p5 = await shot(page, '6b-07-review');
await page.getByTestId('send-areas').click();
await page.waitForTimeout(4000);
const sent = await page.locator('[data-testid=areas-request]').innerText();
const p6 = await shot(page, '6b-08-sent');
const num = (sent.match(/RS-\d{4}-\d{4}/) ?? [])[0];
check(PH, 'P6b-sent', `أُرسل الطلب ${num ?? '?'} للاعتماد من الواجهة`, !!num && !/sw-err/.test(sent) && !(await page.getByTestId('send-error').count()), { text: sent.slice(0, 400) }, p6);
saveState({ bari: { number: num } });
await closeBrowser();
