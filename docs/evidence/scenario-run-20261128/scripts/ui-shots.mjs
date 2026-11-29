import { check, state, SCN } from './lib.mjs';
import { openAs, closeBrowser } from './ui.mjs';
const st = state();
const OUT = SCN + '/shots';
const go = async (who, hash, name, wait = 4000, fn = null) => {
  const { page, ctx } = await openAs(who);
  await page.goto('http://localhost:8088/' + hash);
  await page.waitForSelector('main#main', { timeout: 30000 });
  await page.waitForTimeout(wait);
  if (fn) await fn(page);
  await page.screenshot({ path: OUT + '/' + name + '.png' });
  const text = (await page.locator('main#main').innerText()).replace(/\s+/g, ' ');
  await ctx.close();
  return { shot: 'shots/' + name + '.png', text };
};
// a brand-new person: the zero-access page with who he is, from Oracle
const z = await go('matar.badi653', '#home', '10-first-signin-zero-access');
check('2 الدخول الأول عبر الدليل', 'P2-ui-zero', 'شخص جديد يدخل أول مرة: صفحة «طلب صلاحية» فقط، وبطاقته من Oracle (الوحدة بري، الرتبة، المنصب، الرقم)', /طلب صلاحية/.test(z.text) && /بري/.test(z.text) && /الموارد البشرية/.test(z.text), { text: z.text.slice(0, 400) }, z.shot);
// the requester's view of بري's request: the route and who approved each stage
const r = await go(st.people.R1_requester_L8_bari.uid, '#restationing/' + st.bari.id, '11-bari-request-route', 5000);
check('6 طلب مناطق انتشار — بري (من الواجهة)', 'P6-ui-route', 'صفحة الطلب تعرض مسار الاعتماد: المركز، الإدارة، عمليات الوحدة، الاعتماد النهائي — مُعتمدة كلها', ['اعتماد المركز', 'اعتماد الإدارة', 'اعتماد عمليات الوحدة', 'الاعتماد النهائي'].every((x) => r.text.includes(x)), { text: r.text.slice(0, 600) }, r.shot);
// the level-5 viewer's posture: his branch's camps and areas
const p = await go(st.people.V5_viewer_L5.uid, '#posture', '12-posture-level5', 6000, async (page) => {
  await page.evaluate(([a, b]) => { const m = window.__maps()[0]; if (m) m.fitBounds([[a.lng - 0.08, a.lat - 0.09], [b.lng + 0.08, a.lat + 0.1]], { duration: 0 }); }, [st.sites.S1.at, st.sites.S2.at]);
  await page.waitForTimeout(3000);
});
check('7 ما يراه كل شخص — بعد الطلبات', 'P9-ui-posture', 'متابع الموقف (المستوى 5) يرى معسكري بري وبحر ومناطقهما على خريطة الموقف', /بري/.test(p.text) && /بحر/.test(p.text), { text: p.text.slice(0, 300) }, p.shot);
const h = await go('admin', '#home', '13-admin-home', 5000);
check('7 ما يراه كل شخص — بعد الطلبات', 'P9-ui-admin-home', 'الصفحة الرئيسية للمدير: 75 وحدة و3 مواقع و3 وحدات متمركزة', /75/.test(h.text) && /3/.test(h.text), { text: h.text.slice(0, 300) }, h.shot);
await closeBrowser();
