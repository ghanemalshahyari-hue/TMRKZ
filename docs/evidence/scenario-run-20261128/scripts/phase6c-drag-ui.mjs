// Phase 6c — dragging onto occupied ground in Edge, on «طلب إعادة تمركز» for بري (nothing is saved): the new site dragged with
// «تحريك» onto بحر's camp is refused («تتداخل مع أرض مشغولة … يجب نقلها إلى أرض خالية», «التالي» held), dragged back to free
// ground it is accepted, dragged onto the camp again refused again; a ready shape dropped straight on the camp refused; and the
// main area dropped on the camp refused the same way.
import { check, state, offset, SCN } from './lib.mjs';
import { openAs, closeBrowser } from './ui.mjs';

const PH = '6 الأرض المشغولة — على الخريطة';
const st = state();
const S1 = st.sites.S1, S2 = st.sites.S2;
const shot = async (page, name) => { await page.screenshot({ path: `${SCN}/shots/${name}.png` }); return `shots/${name}.png`; };
const { page } = await openAs(st.people.RB_branch_requester_L7.uid);
await page.goto('http://localhost:8088/#home');
await page.waitForSelector('main#main', { timeout: 30000 });
await page.locator('[data-nav=RESTATIONING]').click();
await page.getByTestId('restation-request').waitFor({ timeout: 30000 });
await page.waitForTimeout(2500);
await page.locator(`[data-camp="${S1.siteId}"] .rs-twisty`).first().click();
await page.waitForTimeout(600);
await page.locator('[data-unit="بري"]').first().click();
await page.waitForTimeout(800);
await page.getByTestId('areas-next').click();
await page.getByTestId('restation-step-site').waitFor({ timeout: 15000 });
await page.waitForTimeout(2000);
await page.evaluate(([a, b]) => { const m = window.__maps()[0]; m.fitBounds([[a.lng - 0.01, a.lat - 0.012], [b.lng + 0.012, a.lat + 0.03]], { duration: 0 }); }, [S1.at, S2.at]);
await page.waitForTimeout(2500);
const at = async (p) => page.evaluate(([lng, lat]) => window.__toScreen(lng, lat), [p.lng, p.lat]);
// a press inside the shape but off its centre (the centre carries the on-map label and handles)
const grip = (c) => offset(c.lat, c.lng, 120, 120);
const drag = async (fromCentre, toCentre) => {
  await page.locator('[data-tool=move]').first().click();
  await page.waitForTimeout(300);
  const a = await at(grip(fromCentre)), b = await at(grip(toCentre));
  await page.mouse.move(a.x, a.y); await page.mouse.down(); await page.mouse.move(a.x + 5, a.y + 5, { steps: 3 });
  await page.mouse.move(b.x, b.y, { steps: 30 }); await page.mouse.up(); await page.waitForTimeout(1500);
};
const verdict = async (t) => ({
  occ: await page.getByTestId('occupied-' + t).innerText().catch(() => ''),
  next: await page.getByTestId('areas-next').isDisabled(),
  why: await page.getByTestId('next-why').innerText().catch(() => ''),
});
// a ready square dropped straight on بحر's camp
const onS2 = await at(S2.at);
await page.getByTestId('place-site').click();
await page.mouse.click(onS2.x, onS2.y);
await page.waitForTimeout(1500);
let v = await verdict('site');
let p = await shot(page, '6c-01-site-dropped-on-occupied');
check(PH, 'P6c-drop', `شكل جاهز يُوضع مباشرة فوق معسكر بحر: «${v.occ}» و«التالي» لا يتقدم`, /أرض مشغولة/.test(v.occ) && v.next && /أرض مشغولة/.test(v.why), v, p);
// dragged to free ground between the camps, 3 km north
const free = offset(S1.at.lat, S1.at.lng, 3000, 4500);
await drag(S2.at, free);
v = await verdict('site');
const chips = await page.getByTestId('chips-site').innerText().catch(() => '');
p = await shot(page, '6c-02-site-dragged-to-free');
check(PH, 'P6c-free', 'سحب الموقع الجديد إلى أرض خالية: تختفي «أرض مشغولة» ويتقدم «التالي»', !v.occ && !v.next, { ...v, chips }, p);
// dragged onto the camp: refused
await drag(free, S2.at);
v = await verdict('site');
p = await shot(page, '6c-03-site-dragged-onto-occupied');
check(PH, 'P6c-drag', `سحب الموقع الجديد فوق معسكر بحر: «${v.occ}» و«التالي» لا يتقدم`, /أرض مشغولة/.test(v.occ) && v.next, v, p);
// back to free ground, on to the main area, dropped on the camp
await drag(S2.at, free);
v = await verdict('site');
check(PH, 'P6c-back', 'وإعادته إلى الأرض الخالية تعيد السماح بالتقدم', !v.occ && !v.next, v);
await page.getByTestId('areas-next').click();
await page.getByTestId('areas-step-2').waitFor({ timeout: 15000 }).catch(() => {});
await page.waitForTimeout(1500);
const onS2b = await at(S2.at);
await page.getByTestId('place-primary').click();
await page.mouse.click(onS2b.x, onS2b.y);
await page.waitForTimeout(1500);
v = await verdict('primary');
p = await shot(page, '6c-04-main-area-on-occupied');
check(PH, 'P6c-main-drop', `منطقة الانتشار الرئيسية فوق معسكر بحر: «${v.occ}» و«التالي» لا يتقدم`, /أرض مشغولة/.test(v.occ) && v.next, v, p);
// nothing saved: no new request for بري
await closeBrowser();
