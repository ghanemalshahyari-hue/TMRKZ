// Phase 3a — the administrator's direct grants (roles nobody may ask for: «مقدم الطلب», the access manager, the posture
// viewer), then each person asks for the role of their seat on «طلب صلاحية».
import { signIn, check, state, saveState, orgOf } from './lib.mjs';

const PH = '3 الصلاحيات';
const st = state();
const ppl = st.people;
const admin = await signIn('admin');
const today = new Date(Date.now() - 60_000).toISOString();
const units = {};
for (const u of ['100053', '100054', '100056', '100057', '100058', '100059', '100041', '100042']) units[u] = await orgOf(admin, u);

async function grant(key, roleCode, unit, descendants, rights) {
  const p = ppl[key];
  const body = { personId: p.personId, organizationId: units[p.unit].id, roleCode, validFrom: today,
    scope: { mode: 'CUSTOM', all: false, combine: 'OR', targets: [{ kind: 'ORGANIZATION', id: units[unit].id, includeDescendants: descendants }] } };
  if (rights) body.rights = rights;
  const r = await admin.post('/memberships', body);
  check(PH, `P3-grant-${key}-${roleCode}`, `المدير يمنح ${p.name} «${roleCode}» على ${units[unit].name}${descendants ? ' وما تحتها' : ''}`, r.status === 200 || r.status === 201, { status: r.status, body: r.body });
  return r.body;
}
const grants = {};
grants.UAM = await grant('UAM_L6_mudiriya', 'UNIT_ACCESS_MANAGER', '100054', true, ['LOOKUP', 'REVIEW', 'GRANT']);
grants.R1 = await grant('R1_requester_L8_bari', 'STATIONING_REQUESTER', '100058', false);
grants.R0 = await grant('FYI_L8_bahr', 'STATIONING_REQUESTER', '100059', false);
grants.R2 = await grant('R2_requester_L8_air_ops', 'STATIONING_REQUESTER', '100042', false);
grants.V5 = await grant('V5_viewer_L5', 'POSTURE_VIEWER', '100053', true);

// the asks: each person, signed in for real, on «طلب صلاحية»
const ASKS = [
  ['A8_commander_L8_bari', 'CHAIN_APPROVER', 'UNIT', '100058', 'قائد الوحدة: اعتماد طلبات بري على مستوى المركز'],
  ['C8_commander_L8_bahr', 'CHAIN_APPROVER', 'UNIT', '100059', 'قائد الوحدة: اعتماد طلبات بحر على مستوى المركز'],
  ['A7_commander_L7_shuba2', 'CHAIN_APPROVER', 'UNIT', '100057', 'قائد الشعبة: الاعتماد على مستوى الإدارة'],
  ['OPS_L6_mudiriya', 'UNIT_OPERATIONS_APPROVER', 'UNIT_TREE', '100054', 'ضابط العمليات: اعتماد عمليات وحدات المديرية'],
  ['N1_newcomer_L7_shuba1', 'CHAIN_APPROVER', 'UNIT', '100056', 'أطلب الاعتماد (طلب غير مناسب لمنصبي — يُتوقع رفضه)'],
  ['A8_commander_L8_air_ops', 'CHAIN_APPROVER', 'UNIT', '100042', 'قائد الوحدة: اعتماد طلبات العمليات'],
  ['A7_commander_L7_air_wing', 'CHAIN_APPROVER', 'UNIT', '100041', 'قائد الجناح: الاعتماد على مستوى الجناح'],
];
const asks = state().asks ?? {};
for (const [key, role, mode, unit, reason] of process.argv.includes('--grants-only') ? [] : ASKS) {
  const s = await signIn(ppl[key].uid);
  const mine = await s.ok('GET', '/access-requests/mine');
  const offered = (mine.requestable ?? []).map((r) => r.code);
  check(PH, `P3-offer-${key}`, `${ppl[key].name} يرى «${role}» ضمن الصلاحيات المتاحة للطلب`, offered.includes(role), { requestable: offered });
  const r = await s.post('/access-requests', { roles: [role], reason, scope: { mode, ids: [units[unit].id] } });
  check(PH, `P3-ask-${key}`, `${ppl[key].name} يطلب «${role}» (${mode === 'UNIT_TREE' ? 'الوحدة وما تحتها' : 'الوحدة'}: ${units[unit].name})`, r.status === 200 || r.status === 201, r.body);
  const after = await s.ok('GET', '/access-requests/mine');
  asks[key] = { id: r.body?.id, number: r.body?.number, role, overall: after.overall };
  check(PH, `P3-pending-${key}`, `${ppl[key].name}: الطلب ${r.body?.number} يظهر له قيد الانتظار`, after.overall && after.overall.code !== 'NONE', after.overall);
  await s.signOut();
}
saveState({ grants, asks, units: Object.fromEntries(Object.entries(units).map(([k, v]) => [k, { id: v.id, name: v.name }])) });
await admin.signOut();
