// Scenario data on the home PC :8088 (owner, 29 Nov 2026): eight camps across the country for units at levels 5–12 under
// different main units, with their initial stationing; half also get their main and sub deployment areas at setup. Then each
// unit's requester (added by user ID, «مقدم الطلب») sends a request: a unit without areas «طلب مناطق انتشار», a unit with areas
// «طلب إعادة تمركز» to a new camp about 25 km away with its own main and sub areas. Everything through the application's API,
// as its screens send it. Fictional people and units only.
import { readFileSync, writeFileSync } from 'node:fs';
const ROOT = 'C:/Users/EngCoder/Desktop/TMRKZ/TMRKZ';
const S = process.env.SCN_WORK ?? '.'; // the working folder: picks.json, state.json and the exports
const ENV = Object.fromEntries(readFileSync(ROOT + '/.env', 'utf8').split(/\r?\n/).filter((l) => /^[A-Z0-9_]+=/.test(l)).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1).replace(/^['"]|['"]$/g, '')]));
const DIR_PW = readFileSync(ROOT + '/ops/local/.generated/directory-test-password', 'utf8').trim();
const API = 'http://127.0.0.1:8088/api/v1';

async function signIn(user, password) {
  const r = await fetch(API + '/auth/directory/login', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ username: user, password }) });
  const me = await r.json().catch(() => null);
  if (r.status !== 200) throw new Error(`sign-in ${user} ${r.status} ${JSON.stringify(me).slice(0, 200)}`);
  const cookie = r.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ');
  const call = async (m, p, b) => {
    const x = await fetch(API + p, { method: m, headers: { cookie, 'X-Requested-With': 'mover', 'Content-Type': 'application/json' }, body: b === undefined ? undefined : JSON.stringify(b) });
    const t = await x.text(); let j; try { j = t ? JSON.parse(t) : null; } catch { j = t; }
    return { status: x.status, body: j };
  };
  return { me, call };
}

// ---- shapes, in metres on a local plane --------------------------------------------------------------------------------
const M_LAT = 110_540, mLng = (lat) => 111_320 * Math.cos((lat * Math.PI) / 180);
const at = (c, n, e) => ({ lat: c.lat + n / M_LAT, lng: c.lng + e / mLng(c.lat) });
const ring = (c, pts) => { const r = pts.map(([e, n]) => { const p = at(c, n, e); return [p.lng, p.lat]; }); return { type: 'Polygon', coordinates: [[...r, r[0]]] }; };
const ellipse = (c, rx, ry, k = 32) => ring(c, Array.from({ length: k }, (_, i) => [rx * Math.cos((2 * Math.PI * i) / k), ry * Math.sin((2 * Math.PI * i) / k)]));
const rect = (c, w, h) => ring(c, [[-w / 2, h / 2], [w / 2, h / 2], [w / 2, -h / 2], [-w / 2, -h / 2]]);
const camp = (c) => ring(c, [[-330, 120], [-60, 340], [310, 200], [280, -260], [-240, -300]]); // a drawn pentagon, ~0.33 km²
const SHAPES = [
  (c) => ellipse(c, 700, 450), (c) => rect(c, 1000, 1000), (c) => ellipse(c, 560, 560), (c) => rect(c, 1400, 700),
];

// eight places on land, apart from each other and from S-0001 / S-0002
const PLACES = [[24.45, 55.20], [24.05, 55.45], [23.85, 54.85], [24.25, 54.75], [23.60, 54.25], [24.62, 55.05], [23.30, 53.95], [24.72, 55.32]]
  .map(([lat, lng]) => ({ lat, lng }));
const picks = JSON.parse(readFileSync(S + '/picks.json', 'utf8'));
const out = { units: [], requests: [], problems: [] };
const note = (m) => { console.log(m); };

const dev = await signIn('developer', ENV.TMRKZ_PLATFORM_DEVELOPER_PASSWORD);
const admin = await signIn('admin', ENV.TMRKZ_PLATFORM_ADMIN_PASSWORD);
const today = new Date(Date.now() - 60_000).toISOString();

for (let i = 0; i < picks.length; i++) {
  const p = picks[i];
  const centre = PLACES[i];
  const withAreas = i % 2 === 0; // levels 5, 7, 9, 11 get their areas at setup and then ask to move
  const u = { ...p, centre, withAreas };
  // 1. the requester: added to his unit by user ID, «مقدم الطلب» over the unit and every unit under it
  const add = await dev.call('POST', '/access/unit-members', { organizationId: p.unitId, userId: p.requester.uid });
  u.requesterId = add.body?.personId;
  const g = add.body?.already ? { status: 'kept' } : await dev.call('POST', '/memberships', { personId: u.requesterId, organizationId: p.unitId, roleCode: 'STATIONING_REQUESTER', validFrom: today,
    scope: { mode: 'CUSTOM', all: false, combine: 'OR', targets: [{ kind: 'ORGANIZATION', id: p.unitId, includeDescendants: true }] } });
  note(`L${p.level} ${p.unit}: requester ${p.requester.uid} add ${add.status} grant ${g.status}${g.status >= 300 ? ' ' + JSON.stringify(g.body).slice(0, 160) : ''}`);
  // 2. the camp with the unit's initial stationing («تهيئة المواقع»), its areas too for half of them
  const main = at(centre, -6500, 0), sub = at(main, 0, -4000);
  const reason = 'سيناريو المالك — تمركز مبدئي (29 نوفمبر 2026)';
  const site = { code: '', name: 'معسكر ' + p.unit, kind: 'معسكر', parentId: null, responsibleOrgId: p.unitId, capacity: null, location: centre, notes: null, reason, symbol: null };
  const body = {
    site, boundary: { geometry: camp(centre), crs: 'EPSG:4326', expectedVersion: 0, reason, method: 'DRAWN' },
    units: [{ organizationId: p.unitId, primary: withAreas ? SHAPES[i % 4](main) : null, alternative: withAreas ? SHAPES[(i + 1) % 4](sub) : null }], reason,
  };
  const chk = await admin.call('POST', '/site-setup/check', body);
  if (chk.status !== 200 || chk.body?.ok !== true) {
    out.problems.push({ unit: p.unit, step: 'site-check', status: chk.status, problems: chk.body?.problems ?? chk.body });
    note(`   camp check FAILED ${chk.status} ${JSON.stringify(chk.body?.problems ?? chk.body).slice(0, 300)}`);
    out.units.push(u);
    continue;
  }
  const saved = await admin.call('POST', '/site-setup', body);
  u.site = saved.body?.site ? { id: saved.body.site.id, code: saved.body.site.code, name: site.name } : null;
  note(`   camp ${saved.status} ${u.site?.code ?? JSON.stringify(saved.body).slice(0, 200)} ${withAreas ? '(with its main and sub areas)' : ''}`);
  out.units.push(u);
}
await admin.call('POST', '/auth/logout').catch(() => {});

// 3. each requester sends his request
for (let i = 0; i < out.units.length; i++) {
  const u = out.units[i];
  if (!u.site) continue;
  const r = await signIn(u.requester.uid, DIR_PW);
  let content, purpose;
  if (!u.withAreas) {
    purpose = 'DEPLOYMENT_AREAS';
    const main = at(u.centre, 0, 6800), sub = at(main, 3600, 0); // east, then north
    content = { kind: 'PERMANENT', start: null, end: null, scope: [u.unitId], site: null, primary: SHAPES[(i + 2) % 4](main), alternative: SHAPES[(i + 3) % 4](sub),
      reason: 'مناطق انتشار ' + u.unit + ' — سيناريو المالك', exceptions: {}, occupants: {} };
  } else {
    purpose = 'RESTATIONING';
    const to = at(u.centre, -3000, 25_000); // about 25 km east
    const main = at(to, 6200, 0), sub = at(main, 0, 4200); // north, then east
    content = { kind: 'PERMANENT', start: null, end: null, scope: [u.unitId], site: { geometry: camp(to), copiedFrom: null, shape: 'DRAWN' },
      primary: SHAPES[(i + 1) % 4](main), alternative: SHAPES[(i + 2) % 4](sub), reason: 'إعادة تمركز ' + u.unit + ' — سيناريو المالك', exceptions: {}, occupants: {} };
  }
  const c = await r.call('POST', '/restationing-requests', { requestingUnitId: u.unitId, content, purpose });
  if (c.status >= 300) { out.problems.push({ unit: u.unit, step: 'create', status: c.status, body: c.body }); note(`L${u.level} create FAILED ${c.status} ${JSON.stringify(c.body).slice(0, 300)}`); continue; }
  const id = c.body.id;
  const ck = await r.call('GET', `/restationing-requests/${id}/checks`);
  const sent = await r.call('POST', `/restationing-requests/${id}/submit`, { reason: 'إرسال للاعتماد' });
  const v = sent.status < 300 ? sent.body : (await r.call('GET', `/restationing-requests/${id}`)).body;
  const cur = (v.route ?? []).find((s) => s.current);
  const req = { level: u.level, unit: u.unit, requester: u.requester.uid, purpose, id, number: c.body.number, state: v.state,
    stage: cur ? `${cur.label} — ${(cur.places ?? []).map((x) => x.name).join(' / ')}` : null,
    legs: (ck.body?.legs ?? []).map((l) => `${l.leg} ${Math.round(l.distanceM)} م ${l.status}`), problems: ck.body?.problems ?? [] };
  if (sent.status >= 300) req.sendError = sent.body?.message ?? sent.body;
  out.requests.push(req);
  note(`L${u.level} ${u.unit}: ${req.number} ${purpose} → ${sent.status} ${req.state} @ ${req.stage ?? '—'} | ${req.legs.join(', ')}${req.sendError ? ' | ' + req.sendError : ''}`);
  await r.call('POST', '/auth/logout').catch(() => {});
}
writeFileSync(S + '/state.json', JSON.stringify(out, null, 1));
note(`problems: ${out.problems.length}`);
