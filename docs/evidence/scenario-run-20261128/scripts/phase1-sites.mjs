// Phase 1 — the platform administrator registers three sites with their unit's initial stationing («موقع جديد»: check, then
// save; no deployment areas, ADR-081), as the wizard sends them.
import { signIn, check, saveState, orgOf, square } from './lib.mjs';

const PH = '1 تهيئة المواقع';
const admin = await signIn('admin');
const access = await admin.ok('GET', '/site-setup/access');
check(PH, 'P1-00', 'المدير يملك تهيئة المواقع', access.admin === true && access.may === true, access);

const SITES = [
  { key: 'S1', unit: '100058', name: 'معسكر بري التجريبي', at: { lat: 24.6, lng: 55.0 } },
  { key: 'S2', unit: '100059', name: 'معسكر بحر التجريبي', at: { lat: 24.6, lng: 55.089 } },
  { key: 'S3', unit: '100042', name: 'قاعدة العمليات الجوية التجريبية', at: { lat: 24.7, lng: 55.06 } },
];
const made = {};
for (const s of SITES) {
  const org = await orgOf(admin, s.unit);
  const reason = 'سيناريو اختبار شامل — تمركز مبدئي';
  const geometry = square(s.at.lat, s.at.lng, 200);
  const body = {
    site: { code: '', name: s.name, kind: 'معسكر', parentId: null, responsibleOrgId: org.id, capacity: null, location: s.at, notes: null, reason, symbol: null },
    boundary: { geometry, crs: 'EPSG:4326', expectedVersion: 0, reason, method: 'DRAWN' },
    units: [{ organizationId: org.id, primary: null, alternative: null }],
    reason,
  };
  const c = await admin.post('/site-setup/check', body);
  check(PH, `P1-${s.key}-check`, `فحص الخادم لموقع «${s.name}» للوحدة ${org.name}`, c.status === 200 && c.body?.ok === true, { status: c.status, problems: c.body?.problems, units: c.body?.units });
  if (c.status !== 200 || !c.body?.ok) continue;
  const r = await admin.post('/site-setup', body);
  const ok = r.status === 200 || r.status === 201;
  check(PH, `P1-${s.key}-save`, `حفظ «${s.name}» والتمركز المبدئي لـ${org.name}`, ok && r.body?.site?.id, { status: r.status, body: ok ? { site: r.body.site?.code, units: r.body.units } : r.body });
  if (ok) made[s.key] = { siteId: r.body.site.id, code: r.body.site.code, name: s.name, unitId: org.id, unitName: org.name, unit: s.unit, at: s.at };
}
saveState({ sites: made });
// the request hub now offers deployment areas for these units (to someone allowed to ask)
const hub = await admin.ok('GET', '/request-hub');
for (const s of Object.values(made)) {
  const u = hub.units.find((x) => x.id === s.unitId);
  check(PH, `P1-${s.unit}-stationed`, `${s.unitName} متمركزة الآن في «${s.name}»`, u && u.state !== 'NO_STATIONING' && u.site?.id === s.siteId, { state: u?.state, site: u?.site?.name, actions: u?.actions });
}
await admin.signOut();
