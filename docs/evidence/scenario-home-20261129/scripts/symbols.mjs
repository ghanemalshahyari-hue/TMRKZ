// Unit and camp symbols for the scenario units (owner, 29 Nov 2026: «they should show a symbol everywhere … add it in case it's
// not shown»), through the application's API as the system administrator, as its screens do: the organisation's symbol
// standard (when none is approved yet), a small catalog of friendly land units, one per scenario unit with the echelon of its
// level, and the camp mark on the scenario camps. Fictional units only. Run from the TMRKZ folder: node <this file>.
import { readFileSync } from 'node:fs';
const ROOT = process.cwd().replace(/\\/g, '/');
const HERE = new URL('..', import.meta.url).pathname.replace(/^\/([A-Za-z]:)/, '$1');
const ENV = Object.fromEntries(readFileSync(ROOT + '/.env', 'utf8').split(/\r?\n/).filter((l) => /^[A-Z0-9_]+=/.test(l)).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1).replace(/^['"]|['"]$/g, '')]));
const API = 'http://127.0.0.1:8088/api/v1';
const r0 = await fetch(API + '/auth/directory/login', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ username: 'developer', password: ENV.TMRKZ_PLATFORM_DEVELOPER_PASSWORD }) });
const cookie = r0.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ');
const call = async (m, p, b) => { const x = await fetch(API + p, { method: m, headers: { cookie, 'X-Requested-With': 'mover', 'Content-Type': 'application/json' }, body: b === undefined ? undefined : JSON.stringify(b) }); const t = await x.text(); let j; try { j = t ? JSON.parse(t) : null; } catch { j = t; } return { status: x.status, body: j }; };

// 1. the organisation's symbol standard
const cur = await call('GET', '/policies/current');
if (!cur.body?.settings?.unitSymbolStandard) {
  const d = await call('POST', '/policies/drafts', { settings: { ...cur.body.settings, unitSymbolStandard: 'APP6-D' } });
  const p = d.status < 300 ? await call('POST', `/policy-versions/${d.body.id}/publish`) : d;
  console.log('symbol standard APP6-D', d.status, p.status, p.status >= 300 ? JSON.stringify(p.body).slice(0, 200) : '');
} else console.log('symbol standard', cur.body.settings.unitSymbolStandard);

// 2. a catalog of friendly land units (numeric SIDC: version 10, reality, friend, land unit, echelon set per unit below)
const ENTITY = [['121100', 'مشاة'], ['120500', 'مدرعات'], ['130300', 'مدفعية ميدان'], ['140700', 'هندسة'], ['111000', 'إشارة'], ['121300', 'استطلاع'], ['163400', 'إمداد'], ['141200', 'شرطة عسكرية']];
const ECHELON = { 5: ['18', 'لواء'], 6: ['17', 'فوج'], 7: ['16', 'كتيبة'], 8: ['15', 'سرية'], 9: ['14', 'فصيل'], 10: ['13', 'جماعة'], 11: ['12', 'حضيرة'], 12: ['11', 'فريق'] };
const sidc = (echelon, entity) => '10031000' + echelon + entity + '0000'; // 20 digits
const state = JSON.parse(readFileSync(HERE + '/state.json', 'utf8'));
for (let i = 0; i < state.units.length; i++) {
  const u = state.units[i];
  const [ech, echName] = ECHELON[u.level] ?? ['00', ''];
  const [ent, entName] = ENTITY[i % ENTITY.length];
  const code = `LAND-${ent}-${ech}`;
  const add = await call('POST', '/unit-symbols/catalog', { code, sidc: sidc(ech, ent), name: `${entName} — ${echName}`, description: 'رمز معلوماتي لسيناريو الاختبار' });
  const set = await call('PUT', `/organizations/${u.unitId}/unit-symbol`, { catalogCode: code, expectedVersion: 0, reason: 'رمز الوحدة لسيناريو المالك' });
  const camp = u.site ? await call('PUT', `/sites/${u.site.id}/symbol`, { symbol: 'SFGPIB----H----', reason: 'رمز المعسكر لسيناريو المالك' }) : { status: '-' };
  console.log(`L${u.level} ${u.unit}: ${code} catalog ${add.status} unit ${set.status} camp ${camp.status}${set.status >= 300 ? ' ' + JSON.stringify(set.body).slice(0, 160) : ''}`);
}
