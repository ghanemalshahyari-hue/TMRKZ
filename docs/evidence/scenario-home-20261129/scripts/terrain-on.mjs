// «طبيعة الأرض» on in the stationing policy (owner, 29 Nov 2026: «ايوه شغل طبيعة الأرض»), once the slope dataset is loaded:
// a new version with the same values and terrain applied to both deployment legs, published as «سياسة التمركز» does.
// Run from the TMRKZ folder: node docs/evidence/scenario-home-20261129/scripts/terrain-on.mjs
import { readFileSync } from 'node:fs';
const ENV = Object.fromEntries(readFileSync('.env', 'utf8').split(/\r?\n/).filter((l) => /^[A-Z0-9_]+=/.test(l)).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1).replace(/^['"]|['"]$/g, '')]));
const API = 'http://127.0.0.1:8088/api/v1';
const r0 = await fetch(API + '/auth/directory/login', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ username: 'developer', password: ENV.TMRKZ_PLATFORM_DEVELOPER_PASSWORD }) });
const cookie = r0.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ');
const call = async (m, p, b) => { const x = await fetch(API + p, { method: m, headers: { cookie, 'X-Requested-With': 'mover', 'Content-Type': 'application/json' }, body: b === undefined ? undefined : JSON.stringify(b) }); const t = await x.text(); let j; try { j = t ? JSON.parse(t) : null; } catch { j = t; } return { status: x.status, body: j }; };
const cur = await call('GET', '/stationing/policy');
const values = structuredClone(cur.body.inForce.values);
values.primary.terrainApplies = true;
values.alternative.terrainApplies = true;
// the slope classes name the terrain dataset loaded on this installation (its code and version)
values.terrainSlopeClassification = { ...values.terrainSlopeClassification, datasetCode: 'copernicus-glo30', datasetVersion: '2026.11' };
const v = await call('POST', '/stationing/policy/validate', values);
console.log('validate', v.status, JSON.stringify(v.body).slice(0, 300));
const p = await call('POST', '/stationing/policy/versions', { values, effectiveFrom: null, reason: 'تشغيل طبيعة الأرض بعد تحميل بيانات الانحدار (قرار المالك 29 نوفمبر 2026)', reference: 'ADR-115' });
console.log('publish', p.status, JSON.stringify(p.body).slice(0, 300));
const after = await call('GET', '/stationing/policy');
console.log('in force', after.body.inForce.version, after.body.inForce.values.primary.terrainApplies, after.body.inForce.values.alternative.terrainApplies);
