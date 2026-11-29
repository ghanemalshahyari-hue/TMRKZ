// Phase 4 — what each person sees and may ask for, by level: the request hub (units and the requests each may start), the
// sites, the requests list, the operational posture. Run with a label: `node phase4-visibility.mjs before` / `after`.
import { signIn, check, state, saveState } from './lib.mjs';

const label = process.argv[2] ?? 'before';
const PH = label === 'before' ? '4 ما يراه كل شخص — قبل الطلبات' : '7 ما يراه كل شخص — بعد الطلبات';
const st = state();
const ppl = st.people;
const S = st.sites;
const view = {};
for (const [key, p] of Object.entries(ppl)) {
  if (!p.uid) continue;
  const s = await signIn(p.uid);
  if (s.status) { view[key] = { signIn: s.status }; continue; }
  const hub = await s.get('/request-hub');
  const sites = await s.get('/sites');
  const over = await s.get('/request-hub/overview?filter=ALL');
  const turn = await s.get('/request-hub/overview?filter=MY_TURN');
  const posture = await s.get('/operational-posture?view=UNITS');
  view[key] = {
    name: p.name, permissions: s.me.permissions,
    hubUnits: hub.status === 200 ? hub.body.units.map((u) => ({ name: u.name, can: u.actions.filter((a) => a.allowed).map((a) => a.action), why: u.actions.filter((a) => !a.allowed).map((a) => a.reason) })) : hub.status,
    sites: sites.status === 200 ? sites.body.map((x) => x.name) : sites.status,
    requests: over.status === 200 ? over.body.map((r) => `${r.number} ${r.requestingUnit?.name ?? ''} ${r.stateLabel ?? r.state}`) : over.status,
    myTurn: turn.status === 200 ? turn.body.map((r) => r.number) : turn.status,
    posture: posture.status === 200 ? posture.body.units.filter((u) => u.state !== 'NO_STATIONING' || true).map((u) => u.name) : posture.status,
  };
  await s.signOut();
}
saveState({ [`view_${label}`]: view });
const names = (k) => (Array.isArray(view[k]?.hubUnits) ? view[k].hubUnits.map((u) => u.name) : []);
const can = (k, unit, action) => (Array.isArray(view[k]?.hubUnits) ? view[k].hubUnits.find((u) => u.name === unit)?.can.includes(action) : false);
if (label === 'before') {
  // requesters: exactly their own unit, and they may ask for deployment areas and re-stationing there
  for (const [k, unit] of [['R1_requester_L8_bari', 'بري'], ['FYI_L8_bahr', 'بحر'], ['R2_requester_L8_air_ops', 'العمليات']]) {
    check(PH, `P4-${k}-hub`, `${ppl[k].name} (مقدم الطلب، المستوى 8) يرى وحدته «${unit}» فقط ويستطيع طلب مناطق انتشار وإعادة تمركز لها`,
      names(k).length === 1 && names(k)[0] === unit && can(k, unit, 'DEPLOYMENT_AREAS') && can(k, unit, 'RESTATIONING'), view[k].hubUnits);
    check(PH, `P4-${k}-sites`, `${ppl[k].name} يرى موقع وحدته`, Array.isArray(view[k].sites) && view[k].sites.includes(Object.values(S).find((x) => x.unitName === unit).name), { sites: view[k].sites });
  }
  // approvers cannot start a request
  for (const k of ['A8_commander_L8_bari', 'A7_commander_L7_shuba2', 'OPS_L6_mudiriya', 'C8_commander_L8_bahr']) {
    const startable = Array.isArray(view[k].hubUnits) ? view[k].hubUnits.filter((u) => u.can.length).map((u) => u.name) : [];
    check(PH, `P4-${k}-nocreate`, `${ppl[k].name} (معتمد) لا يستطيع بدء طلب تمركز`, startable.length === 0, { hub: view[k].hubUnits });
  }
  // the level-5 viewer sees the posture of his whole branch and nothing of the air force
  const v5 = view.V5_viewer_L5.posture;
  check(PH, 'P4-V5-branch', `${ppl.V5_viewer_L5.name} (المستوى 5، متابعة الموقف على وحدته وما تحتها) يرى وحدات فرعه كلها`,
    Array.isArray(v5) && ['مديرية', 'شعبة اثنين', 'بري', 'بحر', 'رئاسة', 'شعبة واحد'].every((n) => v5.includes(n)), { posture: v5 });
  check(PH, 'P4-V5-not-air', `${ppl.V5_viewer_L5.name} لا يرى وحدات فرع آخر (الجوية)`, Array.isArray(v5) && !v5.includes('العمليات') && !v5.includes('الجوية'), { posture: v5 });
  // the newcomer with «للعلم» only and the access approver see no stationing pages
  for (const k of ['N1_newcomer_L7_shuba1', 'HQ_access_final']) {
    const v = view[k];
    check(PH, `P4-${k}-nothing`, `${ppl[k].name} لا يرى طلبات تمركز ولا مواقع ولا يستطيع الطلب`,
      (!Array.isArray(v.hubUnits) || v.hubUnits.every((u) => u.can.length === 0)) && (!Array.isArray(v.posture) || v.posture.length === 0), v);
  }
}
if (label === 'after') {
  const has = (k, n) => Array.isArray(view[k]?.requests) && view[k].requests.some((x) => x.startsWith(n));
  const B = st.bahr.number, R = st.bari.number, A = st.air.number;
  check(PH, 'P9-R1', `${ppl.R1_requester_L8_bari.name} (بري) يرى طلب بري فقط من طلبات التمركز`, has('R1_requester_L8_bari', R) && !has('R1_requester_L8_bari', B) && !has('R1_requester_L8_bari', A), view.R1_requester_L8_bari.requests);
  check(PH, 'P9-RB', `${ppl.RB_branch_requester_L7.name} (الشعبة) يرى طلبي بري وبحر ولا يرى الجوي`, has('RB_branch_requester_L7', R) && has('RB_branch_requester_L7', B) && !has('RB_branch_requester_L7', A), view.RB_branch_requester_L7.requests);
  check(PH, 'P9-OPS', `${ppl.OPS_L6_mudiriya.name} (المديرية) يرى طلبي فرعه ولا يرى الجوي`, has('OPS_L6_mudiriya', R) && has('OPS_L6_mudiriya', B) && !has('OPS_L6_mudiriya', A), view.OPS_L6_mudiriya.requests);
  check(PH, 'P9-AIR', `${ppl.A8_commander_L8_air_ops.name} (العمليات الجوية) يرى طلب الجوي ولا يرى طلبات المديرية`, has('A8_commander_L8_air_ops', A) && !has('A8_commander_L8_air_ops', R) && !has('A8_commander_L8_air_ops', B), view.A8_commander_L8_air_ops.requests);
  check(PH, 'P9-turn-empty', 'لا أحد لديه شيء «بانتظار اعتمادي» بعد اكتمال الطلبات', Object.values(view).every((v) => !Array.isArray(v.myTurn) || v.myTurn.filter((n) => [B, R, A].includes(n)).length === 0), Object.fromEntries(Object.entries(view).map(([k, v]) => [k, v.myTurn])));
  const hubR1 = view.R1_requester_L8_bari.hubUnits;
  check(PH, 'P9-R1-hub', 'بعد التفعيل: بري لا تستطيع طلب مناطق انتشار جديدة (لها منطقتان نافذتان) وتستطيع إعادة التمركز', Array.isArray(hubR1) && !hubR1[0].can.includes('DEPLOYMENT_AREAS') && hubR1[0].can.includes('RESTATIONING'), hubR1);
}
for (const [k, v] of Object.entries(view)) console.log(k, JSON.stringify({ hub: Array.isArray(v.hubUnits) ? v.hubUnits.map((u) => u.name + ':' + u.can.join('+')) : v.hubUnits, sites: v.sites, req: v.requests, turn: v.myTurn, posture: Array.isArray(v.posture) ? v.posture.length : v.posture }).slice(0, 400));
