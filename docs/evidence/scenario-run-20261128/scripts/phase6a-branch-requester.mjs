import { signIn, check, state, saveState } from './lib.mjs';
const PH = '6 الأرض المشغولة — فحص الخادم';
const st = state();
const ppl = st.people;
const admin = await signIn('admin');
const s = await signIn('sultan.dhahmani1023');
ppl.RB_branch_requester_L7 = { personId: s.me.id, uid: 'sultan.dhahmani1023', name: s.me.displayName, unitId: st.units['100057'].id, unit: '100057' };
await s.signOut();
const g = await admin.post('/memberships', { personId: s.me.id, organizationId: st.units['100057'].id, roleCode: 'STATIONING_REQUESTER', validFrom: new Date(Date.now() - 60_000).toISOString(),
  scope: { mode: 'CUSTOM', all: false, combine: 'OR', targets: [{ kind: 'ORGANIZATION', id: st.units['100057'].id, includeDescendants: true }] } });
check(PH, 'P6-grant-RB', `المدير يمنح ${s.me.displayName} (شعبة اثنين، المستوى 7) «مقدم الطلب» على الشعبة وما تحتها (بري وبحر)`, g.status < 300, g.body);
saveState({ people: ppl });
const s2 = await signIn('sultan.dhahmani1023');
const hub = await s2.ok('GET', '/request-hub');
check(PH, 'P6-RB-hub', `${s.me.displayName} يرى بري وبحر في مركز الطلبات (يطلب لأي منهما)`, ['بري', 'بحر'].every((n) => hub.units.some((u) => u.name === n)), hub.units.map((u) => u.name + ':' + u.state));
await s2.signOut(); await admin.signOut();
