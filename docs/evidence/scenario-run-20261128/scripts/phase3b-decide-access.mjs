// Phase 3b — the administrator appoints the access final approver (the top commander, all units); he decides the asks:
// the seats are granted, the newcomer's unsuitable ask is rejected. The newcomer then asks for «للعلم», which goes first to the
// branch access manager for advice (he exists now), then to the final approver. Every grant is checked on the person.
import { signIn, check, state, saveState } from './lib.mjs';

const PH = '3 الصلاحيات';
const st = state();
const ppl = st.people;
const admin = await signIn('admin');
const HQ = 'zayed.suwaidi1';
const hq0 = await signIn(HQ);
const root = await admin.ok('GET', '/organizations/search?q=' + encodeURIComponent('HR-100000'));
const rootId = root.find((o) => o.code === 'HR-100000').id;
ppl.HQ_access_final = { personId: hq0.me.id, uid: HQ, name: hq0.me.displayName, unitId: rootId, unit: '100000' };
await hq0.signOut();
const already = (hq0.me.grants ?? []).some((g) => g.roleCode === 'ACCESS_FINAL_APPROVER');
const g = already ? { status: 200, body: 'already held' } : await admin.post('/memberships', { personId: ppl.HQ_access_final.personId, organizationId: rootId, roleCode: 'ACCESS_FINAL_APPROVER',
  validFrom: new Date(Date.now() - 60_000).toISOString(), scope: { mode: 'CUSTOM', all: false, combine: 'OR', targets: [{ kind: 'ORGANIZATION', id: rootId, includeDescendants: true }] } });
check(PH, 'P3-grant-HQ', `المدير يعيّن ${ppl.HQ_access_final.name} (قائد المستوى 1) «معتمد طلبات الصلاحية» على كل الوحدات`, g.status < 300, g.body);
// the tasks made while nobody held the final access approval wait for an access manager («مهام بانتظار الإسناد»), who assigns
// each to an authorised person — now the new approver
const pending = await admin.ok('GET', '/task-reassignments');
const want0 = Object.values(st.asks).map((a) => a.number);
const mineP = pending.filter((t) => want0.includes(t.requestNumber));
check(PH, 'P3-routed', 'طلبات الصلاحية المرسلة قبل تعيين المعتمد تنتظر الإسناد عند مسؤولي الصلاحيات («مهام بانتظار الإسناد»)', mineP.length === want0.length,
  { pending: mineP.map((t) => [t.requestNumber, t.taskName, t.organization, t.reason]) });
for (const t of mineP) {
  const c = await admin.ok('GET', `/task-reassignments/${t.id}/candidates`);
  const people = c.items ?? [];
  const who = people.find((x) => (x.id ?? x.personId) === ppl.HQ_access_final.personId);
  const r = who ? await admin.post(`/task-reassignments/${t.id}/assign`, { personId: ppl.HQ_access_final.personId, reason: 'إسناد إلى معتمد طلبات الصلاحية المعيّن حديثاً' }) : { status: 0, body: c };
  check(PH, `P3-assign-${t.requestNumber}`, `إسناد ${t.requestNumber} إلى ${ppl.HQ_access_final.name} من قائمة المخوّلين`, r.status >= 200 && r.status < 300, { candidates: people.length, status: r.status, body: r.body });
}
saveState({ people: ppl });

const hq = await signIn(HQ);
const inbox = await hq.ok('GET', '/access-requests/inbox');
const want = Object.values(st.asks).map((a) => a.number);
check(PH, 'P3-hq-inbox', `معتمد طلبات الصلاحية يرى الطلبات السبعة في صندوقه`, want.every((n) => inbox.some((i) => i.number === n)),
  { inbox: inbox.map((i) => ({ n: i.number, person: i.person, unit: i.unit, final: i.final, skipped: i.reviewSkipped })) });
const skipped = inbox.filter((i) => want.includes(i.number) && i.reviewSkipped);
check(PH, 'P3-skip-recorded', 'الطلبات المرسلة قبل وجود مسؤول صلاحيات للفرع مسجّل عليها «تم التجاوز»', skipped.length === want.length, { skipped: skipped.map((i) => [i.number, i.reviewSkipped]) });
for (const [key, a] of Object.entries(st.asks)) {
  const item = inbox.find((i) => i.number === a.number);
  if (!item) continue;
  const reject = key.startsWith('N1');
  const r = await hq.post(`/access-requests/${item.requestId}/decision`, reject
    ? { taskId: item.taskId, decision: 'REJECT', roles: [], note: 'الاعتماد ليس من مهام منصبك (فني)؛ اطلب «للعلم» إن احتجت الاطلاع' }
    : { taskId: item.taskId, decision: 'APPROVE', roles: [a.role] });
  check(PH, `P3-decide-${key}`, `${reject ? 'رفض' : 'اعتماد'} طلب ${ppl[key].name} (${a.number})`, r.status < 300, { status: r.status, body: r.status < 300 ? r.body?.status ?? 'ok' : r.body });
}
await hq.signOut();
// each person now holds the seat (their own session says so)
const ROLE_PERM = { CHAIN_APPROVER: 'APPROVE_HIERARCHY', UNIT_OPERATIONS_APPROVER: 'DECIDE_UNIT_OPERATIONS' };
for (const [key, a] of Object.entries(st.asks)) {
  const s = await signIn(ppl[key].uid);
  const mine = await s.ok('GET', '/access-requests/mine');
  const perms = s.me.permissions ?? [];
  if (key.startsWith('N1')) {
    check(PH, `P3-held-${key}`, `${ppl[key].name}: الطلب مرفوض والسبب ظاهر له، ولا صلاحية`, mine.overall?.code === 'REJECTED' && perms.length === 0 && mine.requests.some((q) => q.note), { overall: mine.overall, perms, note: mine.requests.map((q) => q.note) });
  } else {
    check(PH, `P3-held-${key}`, `${ppl[key].name}: يحمل «${a.role}» بعد الاعتماد`, perms.includes(ROLE_PERM[a.role]) && (mine.held ?? []).length > 0, { overall: mine.overall, held: mine.held, perms });
  }
  await s.signOut();
}
// the newcomer asks for «للعلم»: the branch access manager advises first, then the final approver decides
const n1 = await signIn(ppl.N1_newcomer_L7_shuba1.uid);
const ask = await n1.post('/access-requests', { roles: ['FYI_RECEIVER'], reason: 'الاطلاع على قرارات التمركز في الشعبة', scope: { mode: 'UNIT', ids: [st.units['100056'].id] } });
check(PH, 'P3-ask-N1-fyi', `${ppl.N1_newcomer_L7_shuba1.name} يطلب «للعلم»`, ask.status < 300, ask.body);
await n1.signOut();
const uam = await signIn(ppl.UAM_L6_mudiriya.uid);
const ui = await uam.ok('GET', '/access-requests/inbox');
const it = ui.find((i) => i.number === ask.body?.number);
check(PH, 'P3-uam-sees', `مسؤول صلاحيات المديرية يرى طلب ${ppl.N1_newcomer_L7_shuba1.name} للمراجعة (ليس نهائياً)`, it && it.final === false, { inbox: ui.map((i) => ({ n: i.number, final: i.final, person: i.person })) });
if (it) {
  const r = await uam.post(`/access-requests/${it.requestId}/decision`, { taskId: it.taskId, decision: 'APPROVE', roles: ['FYI_RECEIVER'], note: 'أوصي بالموافقة' });
  check(PH, 'P3-uam-advises', 'مسؤول الصلاحيات يوصي بالموافقة ويُحال الطلب إلى الاعتماد النهائي', r.status < 300, r.body);
}
await uam.signOut();
const hq2 = await signIn(HQ);
const fi = (await hq2.ok('GET', '/access-requests/inbox')).find((i) => i.number === ask.body?.number);
check(PH, 'P3-hq-final-fyi', 'الطلب يصل إلى معتمد طلبات الصلاحية بعد التوصية', fi && fi.final === true, fi);
if (fi) {
  const r = await hq2.post(`/access-requests/${fi.requestId}/decision`, { taskId: fi.taskId, decision: 'APPROVE', roles: ['FYI_RECEIVER'] });
  check(PH, 'P3-hq-approves-fyi', `اعتماد «للعلم» لـ${ppl.N1_newcomer_L7_shuba1.name}`, r.status < 300, r.body);
}
await hq2.signOut();
const n1b = await signIn(ppl.N1_newcomer_L7_shuba1.uid);
check(PH, 'P3-N1-holds-fyi', `${ppl.N1_newcomer_L7_shuba1.name} يحمل «للعلم» الآن`, (n1b.me.permissions ?? []).includes('VIEW_SUMMARY'), { perms: n1b.me.permissions });
await n1b.signOut();
await admin.signOut();
