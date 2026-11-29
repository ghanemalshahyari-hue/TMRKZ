// Phase 2 — first directory sign-in of every persona: matched to Oracle, the unit and its level as Oracle has them, zero access
// enforced by the server; the retired account is refused; the Oracle-only person is added by number and still cannot sign in.
import { signIn, check, personas, saveState, orgOf } from './lib.mjs';

const PH = '2 الدخول الأول عبر الدليل';
const P = personas();
const admin = await signIn('admin');
const LEVEL = { 100053: 5, 100054: 6, 100056: 7, 100057: 7, 100058: 8, 100059: 8, 100042: 8, 100041: 7 };
const people = {};
for (const [key, p] of Object.entries(P)) {
  if (!p.uid) continue;
  const s = await signIn(p.uid);
  if (key.startsWith('X1')) {
    check(PH, `P2-${key}`, `حساب متقاعد في Oracle (${p.full}) يُرفض دخوله`, s.status === 403 && /غير نشط/.test(s.body?.message ?? ''), { status: s.status, body: s.body });
    continue;
  }
  if (!(s instanceof Object) || s.status) { check(PH, `P2-${key}-signin`, `دخول ${p.full}`, false, { status: s.status, body: s.body }); continue; }
  const mine = await s.ok('GET', '/access-requests/mine');
  const id = mine.identity ?? {};
  const org = id.unitId ? await admin.ok('GET', `/access/workspace/units/${id.unitId}`) : null;
  people[key] = { personId: s.me.id, uid: p.uid, name: p.full, unitId: id.unitId, unit: p.unit };
  check(PH, `P2-${key}-identity`, `${p.full}: مطابق لـOracle — ${p.unit_name} (المستوى ${LEVEL[p.unit] ?? '?'})، ${p.rank}، ${p.pos}`,
    s.me.hrMatch === 'MATCHED' && s.me.employeeNo === p.empno && id.unit === p.unit_name && id.rank === p.rank && id.position === p.pos
      && (org?.level ?? null) === (LEVEL[p.unit] ?? null),
    { hrMatch: s.me.hrMatch, employeeNo: s.me.employeeNo, unit: id.unit, rank: id.rank, position: id.position, source: id.source, level: org?.level, path: org?.path });
  // zero access: nothing but the request page and support
  const perms = s.me.permissions ?? [];
  const hub = await s.get('/request-hub');
  const sites = await s.get('/sites');
  check(PH, `P2-${key}-zero`, `${p.full}: بلا صلاحيات — لا طلبات ولا مواقع قبل الاعتماد`,
    perms.length === 0 && (hub.status === 403 || (hub.body?.units ?? []).length === 0) && (sites.status === 403 || (sites.body ?? []).length === 0),
    { permissions: perms, hub: hub.status, hubUnits: hub.body?.units?.length, sites: sites.status, sitesCount: Array.isArray(sites.body) ? sites.body.length : null });
  await s.signOut();
}
// the Oracle-only person: added to the unit by number (looked up live in Oracle), and has no directory account to sign in with
const x2 = P.X2_oracle_only_bari;
const bari = await orgOf(admin, '100058');
const card = await admin.get(`/access/unit-members/lookup?organizationId=${bari.id}&key=${encodeURIComponent(x2.empno)}`);
check(PH, 'P2-X2-lookup', `${x2.full}: يُعثر عليه في Oracle بالرقم ${x2.empno} — بلا حساب في الدليل`,
  card.status === 200 && card.body?.displayName === x2.full && !card.body?.userId && card.body?.importOnSave === true, card.body);
const add = await admin.post('/access/unit-members', { organizationId: bari.id, employeeNo: x2.empno });
check(PH, 'P2-X2-add', `إضافة ${x2.full} إلى وحدة بري برقمه`, add.status === 200 && add.body?.personId, add.body);
const tryX2 = await signIn(x2.empno);
check(PH, 'P2-X2-nosignin', `${x2.full} لا يستطيع الدخول (لا حساب له في الدليل)`, tryX2.status === 401 || tryX2.status === 403, { status: tryX2.status, body: tryX2.body });
people.X2_oracle_only_bari = { personId: add.body?.personId, name: x2.full, unit: '100058' };
saveState({ people });
await admin.signOut();
