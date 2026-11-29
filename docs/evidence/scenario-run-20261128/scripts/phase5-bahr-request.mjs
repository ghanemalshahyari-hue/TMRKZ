// Phase 5 — «طلب مناطق انتشار» for بحر by its requester, through every approval; afterwards its two areas are occupied ground.
import { signIn, check, state, saveState, square, offset } from './lib.mjs';
import { driveApprovals } from './flow.mjs';

const PH = '5 طلب مناطق انتشار — بحر';
const st = state();
const ppl = st.people;
const S2 = st.sites.S2;
const r0 = await signIn(ppl.FYI_L8_bahr.uid);
const p = offset(S2.at.lat, S2.at.lng, -6000, 0); // 6 km south of the site
const a = offset(p.lat, p.lng, 0, -4000); // 4 km west of the main area
const content = { kind: 'PERMANENT', start: null, end: null, scope: [S2.unitId], site: null, primary: square(p.lat, p.lng, 150), alternative: square(a.lat, a.lng, 150),
  reason: 'مناطق الانتشار لوحدة بحر — سيناريو الاختبار', exceptions: {}, occupants: {} };
const c = await r0.post('/restationing-requests', { requestingUnitId: S2.unitId, content, purpose: 'DEPLOYMENT_AREAS' });
check(PH, 'P5-create', `${ppl.FYI_L8_bahr.name} ينشئ طلب مناطق انتشار لوحدته بحر`, c.status < 300 && c.body?.id, { status: c.status, number: c.body?.number, body: c.status >= 300 ? c.body : undefined });
const id = c.body.id, number = c.body.number;
const chk = await r0.ok('GET', `/restationing-requests/${id}/checks`);
check(PH, 'P5-checks', `فحص الخادم قبل الإرسال: بلا مشكلات، المسافات ضمن السياسة (الرئيسية ${Math.round(chk.legs?.[0]?.distanceM ?? 0)} م، الفرعية ${Math.round(chk.legs?.[1]?.distanceM ?? 0)} م)`,
  (chk.problems ?? []).length === 0 && chk.legs?.every((l) => l.status === 'OK'), { problems: chk.problems, legs: chk.legs?.map((l) => [l.leg, l.status, Math.round(l.distanceM)]), route: chk.route?.map((x) => x.label) });
const sub = await r0.post(`/restationing-requests/${id}/submit`, { reason: 'إرسال للاعتماد' });
check(PH, 'P5-submit', `إرسال ${number} للاعتماد — مسار الاعتماد من الوحدة الطالبة`, sub.status < 300, { status: sub.status, state: sub.body?.stateLabel ?? sub.body?.state, route: (sub.body?.route ?? chk.route ?? []).map((x) => `${x.label ?? x.key}${x.unit ? ' — ' + x.unit : ''}`), body: sub.status >= 300 ? sub.body : undefined });
await r0.signOut();
// people outside the chain cannot open it
for (const k of ['R2_requester_L8_air_ops', 'A8_commander_L8_air_ops', 'R1_requester_L8_bari']) {
  const s = await signIn(ppl[k].uid);
  const v = await s.get(`/restationing-requests/${id}`);
  check(PH, `P5-hidden-${k}`, `${ppl[k].name} (خارج السلسلة) لا يستطيع فتح ${number}`, v.status === 403 || v.status === 404, { status: v.status });
  await s.signOut();
}
const trail = await driveApprovals(PH, 'P5-approve', number, id,
  ['C8_commander_L8_bahr', 'OPS_L6_mudiriya', 'A7_commander_L7_shuba2', 'A8_commander_L8_bari', 'V5_viewer_L5', 'N1_newcomer_L7_shuba1'],
  { fyiUnits: [st.units['100056'].id] });
const admin = await signIn('admin');
const fin = (await admin.get(`/restationing-requests/${id}`)).body;
const cur = await admin.get(`/stationing/current?orgId=${S2.unitId}`);
await admin.signOut();
check(PH, 'P5-final', `${number} بعد الاعتماد النهائي: ${fin?.stateLabel ?? fin?.state}`, /ACTIVATED|APPROVED|ACTIVE/.test(fin?.state ?? ''), { state: fin?.state, stateLabel: fin?.stateLabel, trail });
saveState({ bahr: { id, number, primary: content.primary, alternative: content.alternative, trail } });
console.log(JSON.stringify(trail, null, 1).slice(0, 3000));
console.log('current', JSON.stringify(cur.body).slice(0, 600));
