// Phase 5b — the administrator appoints the final stationing approvers (a role nobody may ask for): the commander of مديرية over
// his branch, the commander of الجوية over the air force. Each signs in first (first directory sign-in).
import { signIn, check, state, saveState, orgOf } from './lib.mjs';
const PH = '5 طلب مناطق انتشار — بحر';
const st = state();
const admin = await signIn('admin');
const ppl = st.people;
for (const [key, uid, unit] of [['F6_final_mudiriya', process.argv[2], '100054'], ['F6_final_air', process.argv[3], '100038']]) {
  const s = await signIn(uid);
  const org = await orgOf(admin, unit);
  ppl[key] = { personId: s.me.id, uid, name: s.me.displayName, unitId: org.id, unit };
  await s.signOut();
  const g = await admin.post('/memberships', { personId: s.me.id, organizationId: org.id, roleCode: 'FINAL_APPROVER', validFrom: new Date(Date.now() - 60_000).toISOString(),
    scope: { mode: 'CUSTOM', all: false, combine: 'OR', targets: [{ kind: 'ORGANIZATION', id: org.id, includeDescendants: true }] } });
  check(PH, `P5-grant-${key}`, `المدير يعيّن ${s.me.displayName} (قائد ${org.name}، المستوى 6) «المعتمد النهائي» على ${org.name} وما تحتها`, g.status < 300, g.body);
}
saveState({ people: ppl });
await admin.signOut();
