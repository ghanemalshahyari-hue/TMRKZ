import { signIn, check, state, saveState } from './lib.mjs';
import { driveApprovals } from './flow.mjs';
const PH = '6 طلب مناطق انتشار — بري (من الواجهة)';
const st = state();
const ppl = st.people;
const admin = await signIn('admin');
const list = await admin.ok('GET', '/restationing-requests');
const req = list.find((r) => r.number === st.bari.number);
const id = req.id;
await admin.signOut();
// who sees it before the decisions
for (const [k, expect] of [['R1_requester_L8_bari', true], ['RB_branch_requester_L7', true], ['R2_requester_L8_air_ops', false], ['C8_commander_L8_bahr', false]]) {
  const s = await signIn(ppl[k].uid);
  const v = await s.get(`/restationing-requests/${id}`);
  check(PH, `P6d-sees-${k}`, `${ppl[k].name} ${expect ? 'يرى' : 'لا يرى'} ${st.bari.number}`, expect ? v.status === 200 : (v.status === 403 || v.status === 404), { status: v.status });
  await s.signOut();
}
const trail = await driveApprovals(PH, 'P6d-approve', st.bari.number, id,
  ['A8_commander_L8_bari', 'A7_commander_L7_shuba2', 'OPS_L6_mudiriya', 'F6_final_mudiriya', 'C8_commander_L8_bahr', 'V5_viewer_L5']);
const a2 = await signIn('admin');
const fin = (await a2.get(`/restationing-requests/${id}`)).body;
await a2.signOut();
check(PH, 'P6d-final', `${st.bari.number} بعد آخر اعتماد: ${fin?.stateLabel ?? fin?.state}`, /ACTIVATED/.test(fin?.state ?? ''), { state: fin?.state, trail });
const v5 = await signIn(ppl.V5_viewer_L5.uid);
const pu = (await v5.get(`/operational-posture/units/${st.sites.S1.unitId}`)).body ?? {};
check(PH, 'P6d-areas', 'منطقتا انتشار بري نافذتان ويراهما متابع الموقف (المستوى 5)', !!pu.primary && !!pu.alternative, { state: pu.state });
await v5.signOut();
saveState({ bari: { ...st.bari, id, trail, primary: pu.primary, alternative: pu.alternative } });
