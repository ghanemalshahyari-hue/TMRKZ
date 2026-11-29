import { signIn, check, state, saveState, square, offset } from './lib.mjs';
import { driveApprovals } from './flow.mjs';
const PH = '8 الفرع الجوي — طلب مناطق انتشار';
const st = state();
const ppl = st.people;
const S3 = st.sites.S3, S1 = st.sites.S1;
const r2 = await signIn(ppl.R2_requester_L8_air_ops.uid);
const mk = (p, a) => ({ kind: 'PERMANENT', start: null, end: null, scope: [S3.unitId], site: null, primary: square(p.lat, p.lng, 150), alternative: square(a.lat, a.lng, 150), reason: 'مناطق انتشار العمليات الجوية', exceptions: {}, occupants: {} });
// main area on بري's camp, which this requester cannot see: the server still refuses it
const onS1 = mk(S1.at, offset(S1.at.lat, S1.at.lng, 4000, 0));
const c = await r2.post('/restationing-requests', { requestingUnitId: S3.unitId, content: onS1, purpose: 'DEPLOYMENT_AREAS' });
const id = c.body.id, number = c.body.number;
const chk = await r2.ok('GET', `/restationing-requests/${id}/checks`);
check(PH, 'P7-server-blocks-unseen', `${ppl.R2_requester_L8_air_ops.name} لا يرى معسكر بري، والخادم يمنع منطقته فوقه رغم ذلك`, (chk.problems ?? []).some((x) => /أرض مشغولة/.test(x)), { problems: chk.problems });
const sites = await r2.ok('GET', '/sites');
check(PH, 'P7-not-visible', `${ppl.R2_requester_L8_air_ops.name} لا يرى مواقع فرع آخر`, !sites.some((x) => x.name === S1.name), { sites: sites.map((x) => x.name) });
// free ground: 6 km east of his base, the sub-area 4 km north of it
const p = offset(S3.at.lat, S3.at.lng, 0, 6000), a = offset(p.lat, p.lng, 4000, 0);
await r2.ok('PUT', `/restationing-requests/${id}/content`, mk(p, a));
const chk2 = await r2.ok('GET', `/restationing-requests/${id}/checks`);
check(PH, 'P7-free-ok', 'على أرض خالية: لا مشكلات', (chk2.problems ?? []).length === 0, { problems: chk2.problems, legs: chk2.legs?.map((l) => [l.leg, l.status, Math.round(l.distanceM)]) });
const sub = await r2.post(`/restationing-requests/${id}/submit`, { reason: 'إرسال' });
check(PH, 'P7-submit', `إرسال ${number}`, sub.status < 300, sub.status < 300 ? { state: sub.body?.state } : sub.body);
await r2.signOut();
// the directorate's people do not see it
for (const k of ['A7_commander_L7_shuba2', 'OPS_L6_mudiriya', 'F6_final_mudiriya']) {
  const s = await signIn(ppl[k].uid);
  const v = await s.get(`/restationing-requests/${id}`);
  check(PH, `P7-hidden-${k}`, `${ppl[k].name} (فرع المديرية) لا يرى طلب الفرع الجوي`, v.status === 403 || v.status === 404, { status: v.status });
  await s.signOut();
}
const trail = await driveApprovals(PH, 'P7-approve', number, id, ['A8_commander_L8_air_ops', 'A7_commander_L7_air_wing', 'F6_final_air', 'OPS_L6_mudiriya']);
const admin = await signIn('admin');
const now = (await admin.get(`/restationing-requests/${id}`)).body;
const stages = (await admin.get('/task-reassignments')).body?.filter((t) => t.requestNumber === number) ?? [];
await admin.signOut();
saveState({ air: { id, number, trail } });
console.log('state', now?.state, now?.stateLabel, 'waiting', JSON.stringify(stages));
