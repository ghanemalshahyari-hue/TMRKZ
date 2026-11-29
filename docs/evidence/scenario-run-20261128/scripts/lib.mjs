// Scenario helpers: real sign-ins (directory people and the platform admin) and API calls with that session.
import { readFileSync } from 'node:fs';
import { fileURLToPath } from 'node:url';

export const ROOT = 'C:/Users/EngCoder/Desktop/TMRKZ/TMRKZ';
export const BASE = 'http://localhost:8088';
export const API = BASE + '/api/v1';
export const ENV = Object.fromEntries(readFileSync(`${ROOT}/.env`, 'utf8').split(/\r?\n/).filter((l) => /^[A-Z0-9_]+=/.test(l))
  .map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1)]));
export const DIR_PW = readFileSync(`${ROOT}/ops/local/.generated/directory-test-password`, 'utf8').trim();

export class Session {
  constructor(user, cookie, me) { this.user = user; this.cookie = cookie; this.me = me; }
  async call(method, path, body) {
    const headers = { cookie: this.cookie };
    if (method !== 'GET') headers['X-Requested-With'] = 'mover';
    if (body !== undefined) headers['Content-Type'] = 'application/json';
    const r = await fetch(API + path, { method, headers, body: body === undefined ? undefined : JSON.stringify(body) });
    const text = await r.text();
    let json = null; try { json = text ? JSON.parse(text) : null; } catch { json = text; }
    return { status: r.status, body: json };
  }
  get(p) { return this.call('GET', p); }
  post(p, b = {}) { return this.call('POST', p, b); }
  put(p, b = {}) { return this.call('PUT', p, b); }
  async ok(method, path, body) {
    const r = await this.call(method, path, body);
    if (r.status >= 300) throw new Error(`${this.user} ${method} ${path} → ${r.status} ${JSON.stringify(r.body).slice(0, 400)}`);
    return r.body;
  }
  async signOut() { await this.post('/auth/logout').catch(() => {}); }
}

export async function signIn(user, password = user === 'admin' ? ENV.TMRKZ_PLATFORM_ADMIN_PASSWORD : DIR_PW) {
  const r = await fetch(API + '/auth/directory/login', {
    method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ username: user, password }),
  });
  const body = await r.json().catch(() => ({}));
  if (r.status !== 200) return { status: r.status, body };
  const cookie = (r.headers.getSetCookie?.() ?? []).map((c) => c.split(';')[0]).join('; ');
  return new Session(user, cookie, body);
}

// a simple square polygon around a point (metres), in GeoJSON
export function square(lat, lng, halfM) {
  const dLat = halfM / 110_900, dLng = halfM / (111_320 * Math.cos((lat * Math.PI) / 180));
  return { type: 'Polygon', coordinates: [[[lng - dLng, lat - dLat], [lng + dLng, lat - dLat], [lng + dLng, lat + dLat], [lng - dLng, lat + dLat], [lng - dLng, lat - dLat]]] };
}
export function offset(lat, lng, northM, eastM) {
  return { lat: lat + northM / 110_900, lng: lng + eastM / (111_320 * Math.cos((lat * Math.PI) / 180)) };
}

// ---- results for the report: one line per check, kept across phases ----------------------------------------------------
import { existsSync, writeFileSync } from 'node:fs';
// kept beside the report since 29 Nov 2026 (the run itself used a session scratchpad folder)
export const SCN = fileURLToPath(new URL('.', import.meta.url)).replace(/\\/g, '/').replace(/\/$/, '');
const RES = SCN + '/results.json';
export function loadResults() { return existsSync(RES) ? JSON.parse(readFileSync(RES, 'utf8')) : []; }
export function check(phase, id, title, pass, detail = {}, shot = null) {
  const all = loadResults().filter((r) => r.id !== id);
  all.push({ phase, id, title, pass: !!pass, detail, shot, at: new Date().toISOString() });
  writeFileSync(RES, JSON.stringify(all, null, 1));
  console.log(`${pass ? 'PASS' : 'FAIL'} ${id} ${title}${pass ? '' : ' — ' + JSON.stringify(detail).slice(0, 600)}`);
  return !!pass;
}
export const personas = () => JSON.parse(readFileSync(SCN + '/personas.json', 'utf8'));
export const STATE = SCN + '/state.json';
export function state() { return existsSync(STATE) ? JSON.parse(readFileSync(STATE, 'utf8')) : {}; }
export function saveState(patch) { const s = { ...state(), ...patch }; writeFileSync(STATE, JSON.stringify(s, null, 1)); return s; }
// the TMRKZ unit of an Oracle unit ID
export async function orgOf(admin, externalId) {
  const r = await admin.get('/organizations/search?q=' + encodeURIComponent('HR-' + externalId));
  const hit = (r.body ?? []).find((o) => o.code === 'HR-' + externalId);
  if (!hit) throw new Error('unit HR-' + externalId + ' not found: ' + JSON.stringify(r.body).slice(0, 200));
  return hit;
}
