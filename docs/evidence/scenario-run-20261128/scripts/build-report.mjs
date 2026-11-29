// Builds the scenario report (Arabic, RTL, self-contained apart from its screenshots) into the repository's evidence folder.
import { readFileSync, writeFileSync, mkdirSync, copyFileSync, existsSync } from 'node:fs';
import { ROOT, SCN } from './lib.mjs';

const OUT = `${ROOT}/docs/evidence/scenario-run-20261128`;
mkdirSync(`${OUT}/shots`, { recursive: true });
const results = JSON.parse(readFileSync(`${SCN}/results.json`, 'utf8'));
const st = JSON.parse(readFileSync(`${SCN}/state.json`, 'utf8'));
const esc = (s) => String(s ?? '').replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');
const shot = (name) => {
  const f = name.replace(/^shots\//, '');
  if (existsSync(`${SCN}/shots/${f}`)) copyFileSync(`${SCN}/shots/${f}`, `${OUT}/shots/${f}`);
  return `shots/${f}`;
};
const fig = (name, cap) => `<figure><a href="${shot(name)}" target="_blank"><img src="${shot(name)}" alt="${esc(cap)}" loading="lazy"></a><figcaption>${esc(cap)}</figcaption></figure>`;

// the three failed lines are the first drag attempt of the test script (the press landed on a handle); redone in 6c
const SUPERSEDED = { 'P6b-refused': 'P6c-drag', 'P6b-beyond-warning': 'P6c-drop', 'P6b-drag-refused': 'P6c-drag' };
const total = results.length, passed = results.filter((r) => r.pass).length, failed = results.filter((r) => !r.pass);

const LEVEL = { 100000: 1, 100053: 5, 100054: 6, 100038: 6, 100056: 7, 100057: 7, 100041: 7, 100058: 8, 100059: 8, 100042: 8 };
const UNIT = { 100000: 'Level 1 (تجريبي)', 100053: 'Level 5-7-1-1-1', 100054: 'مديرية', 100038: 'الجوية', 100056: 'شعبة واحد', 100057: 'شعبة اثنين', 100041: 'جناح إطفاء', 100058: 'بري', 100059: 'بحر', 100042: 'العمليات' };
const ROLE = {
  R1_requester_L8_bari: ['مقدم الطلب لوحدة بري', 'منحه المدير مباشرة (دور لا يُطلب)'],
  FYI_L8_bahr: ['مقدم الطلب لوحدة بحر', 'منحه المدير مباشرة'],
  RB_branch_requester_L7: ['مقدم الطلب على شعبة اثنين وما تحتها (بري وبحر)', 'منحه المدير مباشرة'],
  R2_requester_L8_air_ops: ['مقدم الطلب لوحدة العمليات (الجوية)', 'منحه المدير مباشرة'],
  A8_commander_L8_bari: ['معتمد السلسلة الهرمية — اعتماد المركز (بري)', 'طلبه بنفسه عبر «طلب صلاحية» واعتُمد'],
  C8_commander_L8_bahr: ['معتمد السلسلة الهرمية — اعتماد المركز (بحر)', 'طلبه واعتُمد'],
  A7_commander_L7_shuba2: ['معتمد السلسلة الهرمية — اعتماد الإدارة (شعبة اثنين)', 'طلبه واعتُمد'],
  A8_commander_L8_air_ops: ['معتمد السلسلة الهرمية — اعتماد المركز (العمليات الجوية)', 'طلبه واعتُمد'],
  A7_commander_L7_air_wing: ['معتمد السلسلة الهرمية — اعتماد الإدارة (جناح إطفاء)', 'طلبه واعتُمد'],
  OPS_L6_mudiriya: ['معتمد عمليات الوحدة على المديرية وما تحتها', 'طلبه واعتُمد'],
  OPS_air: ['معتمد عمليات الوحدة على الجوية وما تحتها', 'عيّنه المدير حين توقف الطلب الجوي'],
  UAM_L6_mudiriya: ['مدير صلاحيات الوحدة على المديرية وما تحتها (يوصي في طلبات الصلاحية)', 'منحه المدير مباشرة'],
  V5_viewer_L5: ['متابعة الموقف العملياتي على المستوى 5 وما تحته', 'منحه المدير مباشرة'],
  N1_newcomer_L7_shuba1: ['للعلم (بعد رفض طلبه «معتمد السلسلة»)', 'طلبه، أوصى به مسؤول الصلاحيات، واعتُمد'],
  HQ_access_final: ['معتمد طلبات الصلاحية على كل الوحدات', 'عيّنه المدير'],
  F6_final_mudiriya: ['المعتمد النهائي على المديرية وما تحتها', 'عيّنه المدير (دور لا يُطلب)'],
  F6_final_air: ['المعتمد النهائي على الجوية وما تحتها', 'عيّنه المدير'],
  X2_oracle_only_bari: ['بلا حساب في الدليل', 'أضافه المدير برقمه من Oracle؛ لا يستطيع الدخول'],
};
const people = Object.entries(st.people).map(([k, p]) => `<tr><td>${esc(p.name)}</td><td dir="ltr">${esc(p.uid ?? '—')}</td><td>${esc(UNIT[p.unit] ?? p.unit)}</td><td>${LEVEL[p.unit] ?? '—'}</td><td>${esc(ROLE[k]?.[0] ?? '')}</td><td>${esc(ROLE[k]?.[1] ?? '')}</td></tr>`).join('');

const trail = (t) => (t ?? []).filter((x) => x.who).map((x, i) => `<li><b>${i + 1}. ${esc(x.stage)}</b> — ${esc(x.who)} <span class="ok">✓</span></li>`).join('');
const journeys = [
  ['بحر', st.bahr, 'أرسله مقدم الطلب لبحر عبر الخادم؛ صار أرضاً «نافذة» لبحر'],
  ['بري (من الواجهة)', st.bari, 'أكمله وأرسله مقدم الطلب على مستوى الشعبة من الشاشة بعد اختبار الأرض المشغولة'],
  ['العمليات الجوية', st.air, 'توقف عند «اعتماد عمليات الوحدة» لعدم وجود معتمد للفرع الجوي، ثم أكمل بعد تعيينه'],
].map(([n, j, note]) => `<div class="card"><h3>${esc(j?.number ?? '')} — ${esc(n)}</h3><p class="muted">${esc(note)}</p><ol class="trail">${trail(j?.trail)}</ol><p><span class="badge good">مفعّل — دائم</span></p></div>`).join('');

const view = (k, v) => {
  if (!v) return '';
  const hub = Array.isArray(v.hubUnits) ? (v.hubUnits.filter((u) => u.can.length).map((u) => `${u.name}: ${u.can.map((c) => ({ DEPLOYMENT_AREAS: 'مناطق انتشار', RESTATIONING: 'إعادة تمركز', SITE_REGISTRATION: 'تسجيل موقع' })[c] ?? c).join('، ')}`).join(' · ') || '—') : '—';
  const sites = Array.isArray(v.sites) ? v.sites.join('، ') || '—' : 'لا صلاحية';
  const reqs = Array.isArray(v.requests) ? v.requests.filter((r) => r.startsWith('RS-')).map((r) => r.split(' ')[0]).join('، ') || '—' : '—';
  const post = Array.isArray(v.posture) ? `${v.posture.length} وحدات` : 'لا صلاحية';
  return `<tr><td>${esc(v.name)}</td><td>${LEVEL[st.people[k]?.unit] ?? '—'}</td><td>${esc(hub)}</td><td>${esc(sites)}</td><td>${esc(reqs)}</td><td>${esc(post)}</td></tr>`;
};
const visRows = Object.entries(st.view_after ?? {}).map(([k, v]) => view(k, v)).join('');

const PHASES = ['1 تهيئة المواقع', '2 الدخول الأول عبر الدليل', '3 الصلاحيات', '4 ما يراه كل شخص — قبل الطلبات', '5 طلب مناطق انتشار — بحر',
  '6 الأرض المشغولة — فحص الخادم', '6 الأرض المشغولة — على الخريطة', '6 طلب مناطق انتشار — بري (من الواجهة)', '8 الفرع الجوي — طلب مناطق انتشار',
  '7 ما يراه كل شخص — بعد الطلبات', '9 التنظيف'];
const phaseBlocks = PHASES.map((ph) => {
  const rows = results.filter((r) => r.phase === ph);
  if (!rows.length) return '';
  const p = rows.filter((r) => r.pass).length;
  const body = rows.map((r) => {
    const sup = SUPERSEDED[r.id];
    const mark = r.pass ? '<span class="ok">✓</span>' : sup ? '<span class="warn">↻</span>' : '<span class="bad">✗</span>';
    const extra = !r.pass && sup ? `<div class="note">محاولة السحب الأولى في سكربت الاختبار ضغطت على مقبض الشكل بدل جسمه فلم يتحرك؛ أُعيد الاختبار بأداة «تحريك» في ${esc(sup)} ونجح.</div>` : '';
    const s = r.shot ? ` <a href="${shot(r.shot)}" target="_blank">صورة</a>` : '';
    const d = r.detail && Object.keys(r.detail).length ? `<details><summary>التفاصيل</summary><pre>${esc(JSON.stringify(r.detail, null, 1)).slice(0, 2500)}</pre></details>` : '';
    return `<tr><td class="m">${mark}</td><td><span class="id">${esc(r.id)}</span> ${esc(r.title)}${s}${extra}${d}</td></tr>`;
  }).join('');
  return `<details class="phase"${ph.startsWith('6 الأرض') ? ' open' : ''}><summary><b>${esc(ph)}</b> <span class="badge ${p === rows.length ? 'good' : 'mixed'}">${p}/${rows.length}</span></summary><table class="checks">${body}</table></details>`;
}).join('');

const html = `<!doctype html>
<html lang="ar" dir="rtl"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width, initial-scale=1">
<title>تقرير سيناريو الاختبار الشامل — تمركز — 28 نوفمبر 2026</title>
<style>
:root{--ink:#1f2a33;--muted:#5b6670;--line:#e3ddd2;--paper:#fffdf8;--bg:#f6f2ea;--good:#2f7d4f;--bad:#b23a2e;--warn:#b7791f;--accent:#7a4e1d}
*{box-sizing:border-box}body{margin:0;background:var(--bg);color:var(--ink);font:15px/1.75 "Segoe UI",Tahoma,Arial,sans-serif}
main{max-width:1180px;margin:0 auto;padding:28px 20px 60px}h1{font-size:26px;margin:0 0 4px}h2{font-size:20px;margin:34px 0 12px;padding-bottom:6px;border-bottom:2px solid var(--line)}h3{font-size:16px;margin:0 0 6px}
.muted{color:var(--muted)}.card{background:var(--paper);border:1px solid var(--line);border-radius:12px;padding:16px 18px;margin:10px 0}
.kpis{display:grid;grid-template-columns:repeat(4,minmax(0,1fr));gap:10px;margin:16px 0}.kpi{background:var(--paper);border:1px solid var(--line);border-radius:12px;padding:12px 14px}.kpi b{display:block;font-size:26px}.kpi span{color:var(--muted);font-size:13px}
table{width:100%;border-collapse:collapse;background:var(--paper);border:1px solid var(--line);border-radius:10px;overflow:hidden}th,td{text-align:right;padding:8px 10px;border-bottom:1px solid var(--line);vertical-align:top;font-size:14px}th{background:#efe8dc;font-weight:600}
.ok{color:var(--good);font-weight:700}.bad{color:var(--bad);font-weight:700}.warn{color:var(--warn);font-weight:700}
.badge{display:inline-block;border-radius:999px;padding:1px 10px;font-size:12.5px;border:1px solid var(--line)}.badge.good{background:#e7f3ea;color:var(--good);border-color:#c5e2cf}.badge.mixed{background:#fdf3e1;color:var(--warn);border-color:#f0d9ad}
.id{font:12px Consolas,monospace;color:var(--muted);margin-inline-end:6px}td.m{width:34px;text-align:center;font-size:17px}
details.phase{background:var(--paper);border:1px solid var(--line);border-radius:12px;margin:10px 0;padding:6px 12px}details.phase>summary{cursor:pointer;padding:6px 0}details.phase table{border:0;margin:6px 0 10px}
details details summary{cursor:pointer;color:var(--muted);font-size:12.5px}pre{white-space:pre-wrap;direction:ltr;text-align:left;font:12px Consolas,monospace;background:#f7f4ee;border-radius:8px;padding:8px;max-height:260px;overflow:auto}
.note{background:#fdf3e1;border-inline-start:3px solid var(--warn);padding:6px 10px;border-radius:6px;margin:6px 0;font-size:13.5px}
.grid2{display:grid;grid-template-columns:1fr 1fr;gap:14px}figure{margin:0;background:var(--paper);border:1px solid var(--line);border-radius:10px;padding:8px}figure img{width:100%;border-radius:6px;display:block}figcaption{font-size:13px;color:var(--muted);padding-top:6px}
ol.trail{margin:6px 0;padding-inline-start:20px}.fix{border-inline-start:4px solid var(--good)}.q{border-inline-start:4px solid var(--warn)}
@media (max-width:820px){.kpis{grid-template-columns:1fr 1fr}.grid2{grid-template-columns:1fr}}
</style></head><body><main>
<h1>تقرير سيناريو الاختبار الشامل</h1>
<p class="muted">تمركز على http://localhost:8088 — 28 نوفمبر 2026 · أشخاص الدليل الحقيقيون (الدليل المحلي) مع بيانات Oracle (HR_AI، 300,000 شخص اصطناعي) · بيانات اختبارية خيالية فقط، أُزيلت بعد التشغيل</p>

<div class="kpis">
<div class="kpi"><b>${total}</b><span>فحصاً آلياً</span></div>
<div class="kpi"><b class="ok">${passed}</b><span>نجح</span></div>
<div class="kpi"><b class="warn">${failed.length}</b><span>أُعيد في سكربت الاختبار (نجح في الإعادة)</span></div>
<div class="kpi"><b>3</b><span>أعطال في التطبيق أُصلحت</span></div>
</div>

<div class="card"><h3>الخلاصة</h3>
<ul>
<li><b>الدخول الأول عبر الدليل يعمل لكل المستويات</b> (1، 5، 6، 7، 8): يُطابَق الشخص مع Oracle، وتظهر وحدته ومستواه ورتبته ومنصبه، ويبدأ بلا أي صلاحية حتى يُعتمد له شيء. المتقاعد يُرفض، ومن ليس له حساب في الدليل يُضاف برقمه ولا يستطيع الدخول.</li>
<li><b>طلب الصلاحية واعتماده يعمل</b>: يطلب الشخص دوره، يوصي مسؤول صلاحيات الفرع، ويعتمد «معتمد طلبات الصلاحية»؛ والرفض يصل بسببه.</li>
<li><b>كل مستوى يرى ما يخصه فقط</b>: مقدم الطلب يرى وحدته، معتمد الفرع يرى فرعه، والفرع الجوي لا يرى المديرية والعكس.</li>
<li><b>ثلاثة طلبات مناطق انتشار مرّت بكل مراحلها</b> (المركز ← الإدارة ← عمليات الوحدة ← الاعتماد النهائي)، وكل مرحلة لا تظهر إلا لصاحبها.</li>
<li><b>الأرض المشغولة</b>: كانت لا تظهر على شاشة الطلب الجديدة — <b>أُصلح</b>: معسكر وحدة أخرى يظهر أحمر، ووضع المنطقة أو سحبها فوقه يُرفض بعبارة «يجب نقلها إلى أرض خالية» ولا يتقدم «التالي».</li>
<li>أُصلح أيضاً: «صحة الطلبات» لم تكشف طلباً متوقفاً بلا معتمد، وصفحة «الموقف العملياتي» كانت تعرض صفر وحدات.</li>
<li><b>أُعيدت البيانات</b> إلى الوحدات الـ75 والإعدادات وسجل التدقيق والمدير فقط.</li>
</ul></div>

<h2>الأشخاص المختبَرون</h2>
<table><tr><th>الاسم (من Oracle)</th><th>اسم المستخدم</th><th>الوحدة</th><th>المستوى</th><th>دوره في السيناريو</th><th>كيف حصل عليه</th></tr>${people}
<tr><td>ماجد مبارك هزاع الغفلي</td><td dir="ltr">majid.ghafli1319</td><td>بري</td><td>8</td><td>متقاعد في Oracle وحسابه في الدليل يعمل</td><td>رُفض دخوله: «سجلك غير نشط»</td></tr></table>

<h2>ما يراه كل شخص بعد اكتمال الطلبات</h2>
<table><tr><th>الشخص</th><th>المستوى</th><th>ما يستطيع طلبه</th><th>المواقع التي يراها</th><th>طلبات التمركز التي يراها</th><th>الموقف العملياتي</th></tr>${visRows}</table>

<h2>رحلة كل طلب ومن اعتمد كل مرحلة</h2>
<div class="grid2">${journeys}</div>

<h2>الأعطال التي وُجدت وأُصلحت (دون تغيير التصميم)</h2>
<div class="card fix"><h3>1. الأرض المشغولة لا تظهر ولا تُمنع على شاشة الطلب (منذ شاشات «الخريطة أولاً»)</h3>
<p>نموذج التمركز يقول: «الأرض المشغولة تظهر بالأحمر أثناء التحرير» و«منع بعبارة يجب نقلها إلى أرض خالية» (O-08). المحرر القديم كان يفعل ذلك، والشاشة الجديدة لطلب مناطق الانتشار وإعادة التمركز لم تكن تمرر الأرض المشغولة للخريطة؛ كان المستخدم يعرف فقط عند الإرسال. الآن: معسكرات الوحدات الأخرى المتمركزة تظهر حمراء، ووضع الموقع الجديد أو أي منطقة فوقها أو سحبها إليها يُظهر «✗ تتداخل مع أرض مشغولة» ويوقف «التالي»، وإعادتها لأرض خالية تعيد التقدم. الخادم ما زال يفحص كل حفظ.</p>
<div class="grid2">${fig('shots/6b-02-occupied-red.png', 'معسكر بحر يظهر «أرض مشغولة» على خريطة طلب بري')}${fig('shots/6c-01-site-dropped-on-occupied.png', 'شكل يوضع فوق معسكر بحر: يُرفض')}${fig('shots/6c-03-site-dragged-onto-occupied.png', 'سحب الموقع فوق معسكر بحر: يُرفض و«التالي» متوقف')}${fig('shots/6c-02-site-dragged-to-free.png', 'إعادته إلى أرض خالية: يُقبل')}${fig('shots/6c-04-main-area-on-occupied.png', 'منطقة الانتشار الرئيسية فوق المعسكر: تُرفض')}${fig('shots/6b-01-open-request-blocks-new.png', 'وحدة لها طلب جارٍ لا يُفتح لها طلب ثانٍ')}</div></div>
<div class="card fix"><h3>2. «صحة الطلبات» لا تكشف طلباً متوقفاً بلا معتمد</h3>
<p>توقف طلب الفرع الجوي عند «اعتماد عمليات الوحدة» لأن أحداً لا يحمل هذا الدور للفرع الجوي، لكن «صحة الطلبات» قالت «سليم — ينتظر قرار». السبب: مرحلتا عمليات الوحدة والاعتماد النهائي بلا وحدة خاصة، وكانت الخدمة تعتبرهما محمولتين دائماً. الآن تعدّ أصحاب أقرب نطاق يغطي الوحدة الطالبة (كما يفعل محرك الاعتماد ومحاكي المسار) فتظهر «متوقف — لا يوجد حامل صالح للمقعد» مع رابط «مركز الصلاحيات». اختبار جديد: RequestHealthIT.</p></div>
<div class="card fix"><h3>3. «الموقف العملياتي» يعرض «الوحدات (0)» وإجماليات صفرية</h3>
<p>متابع الموقف على المستوى 5 يرى 7 وحدات من الخادم، لكن الصفحة كانت تعدّ القائمة التي تُملأ فقط عند فتح موقع أو وحدة. الآن الإجماليات من ملخص الخادم نفسه.</p>
<div class="grid2">${fig('shots/12-posture-level5.png', 'قبل الإصلاح: الوحدات (0) وكل الإجماليات 0')}${fig('shots/12b-posture-level5-later.png', 'بعد الإصلاح: الوحدات (7) والإجماليات الصحيحة')}</div></div>

<h2>ملاحظات وأسئلة لم أغيّرها (قرارك)</h2>
<div class="card q"><ol>
<li><b>منطقة انتشار وحدة أخرى ليست «أرضاً مشغولة»</b>: القاعدة الحالية (O-08) تعدّ المواقع المشغولة فقط؛ فيمكن أن تتداخل منطقة انتشار مع منطقة وحدة أخرى. هل تريد منع تداخل مناطق الانتشار أيضاً؟</li>
<li><b>مقدم الطلب على مستوى وحدته لا يرى معسكرات الوحدات الأخرى</b> (حسب نطاق رؤيته)، فلا تظهر له حمراء — لكن الخادم يمنع التداخل عند الحفظ. هل تريد إظهار كل الأرض المشغولة لكل مقدم طلب دون أسماء؟</li>
<li><b>المسودة لا يمكن سحبها أو حذفها</b>، وتمنع طلباً جديداً للوحدة حتى تُرسل («للوحدة طلب جارٍ»).</li>
<li><b>المهام التي أُنشئت قبل وجود صاحب الدور</b> (مثل طلبات الصلاحية قبل تعيين «معتمد طلبات الصلاحية») تنتظر في «مهام بانتظار الإسناد» حتى يسندها مسؤول الصلاحيات؛ تعيين صاحب الدور لاحقاً لا يحررها تلقائياً.</li>
<li><b>المدير (admin) لا يعتمد طلبات الصلاحية</b> — هذا لـ«معتمد طلبات الصلاحية»؛ بعد تصفير البيانات يجب تعيينه أولاً، وكذلك «المعتمد النهائي» و«معتمد عمليات الوحدة» لكل فرع.</li>
</ol></div>

<h2>صور من الشاشات</h2>
<div class="grid2">${fig('shots/10-first-signin-zero-access.png', 'شخص جديد يدخل أول مرة: «طلب صلاحية» وبطاقته من Oracle')}${fig('shots/11-bari-request-route.png', 'صفحة طلب بري: مسار الاعتماد مكتملاً')}${fig('shots/13-admin-home.png', 'الصفحة الرئيسية للمدير أثناء السيناريو')}${fig('shots/6b-08-sent.png', 'إرسال طلب بري من الواجهة')}</div>

<h2>كل الفحوص حسب المرحلة</h2>
<p class="muted">✓ نجح · ↻ محاولة في سكربت الاختبار أُعيدت ونجحت · كل سطر يفتح تفاصيله</p>
${phaseBlocks}

<h2>طريقة الاختبار</h2>
<div class="card"><ul>
<li>كل شخص دخل فعلاً بحسابه في الدليل (نفس مسار «إدخال رقم الـــــ U وكلمة المرور يدويا»)، وكل قرار اتخذه صاحبه وحده؛ تحقق السكربت قبل كل مرحلة أن الطلب في «بانتظار اعتمادي» لصاحبها فقط.</li>
<li>الخريطة اختُبرت في Microsoft Edge على الصفحة الحقيقية: الإسقاط على الإحداثيات من خريطة الصفحة نفسها، والسحب بأداة «تحريك».</li>
<li>أخطاء في سكربت الاختبار نفسه (لا في التطبيق) صُححت أثناء العمل: صيغة وقت المنح، قراءة المستوى من المصدر الصحيح، قراءة قائمة المرشحين، وضغطة السحب الأولى.</li>
<li>بعد التشغيل: حُذفت كل بيانات السيناريو (المواقع، التمركز، المناطق، الطلبات، الأشخاص والصلاحيات) وبقيت الوحدات الـ75 والإعدادات وسجل التدقيق والمدير. بيانات Oracle والدليل بقيت كما هي للاختبار القادم.</li>
</ul></div>
</main></body></html>`;
writeFileSync(`${OUT}/report.html`, html);
console.log('report', `${OUT}/report.html`, 'checks', total, 'passed', passed);
