// Used during the 29 Nov 2026 session (record of how it was done). Paths are relative to the repository; the developer
// password comes from TMRKZ_DEV_PW, working files from SCN_WORK.
import { readFileSync } from 'node:fs';
const root = new URL('../../../../../', import.meta.url).pathname.replace(/\/$/, '');
export const env = (f) => Object.fromEntries(readFileSync(f, 'utf8').split(/\r?\n/).filter((l) => /^[A-Z0-9_]+=/.test(l)).map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1).replace(/^['"]|['"]$/g, '')]));
export const E = env(root + '/.env');
const API = 'http://127.0.0.1:8088/api/v1';
export async function session(username = 'admin', password = E.TMRKZ_PLATFORM_ADMIN_PASSWORD) {
  const r = await fetch(API + '/auth/directory/login', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ username, password }) });
  const me = await r.json().catch(() => null);
  const cookie = r.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ');
  const call = async (m, p, b) => { const x = await fetch(API + p, { method: m, headers: { cookie, 'X-Requested-With': 'mover', 'Content-Type': 'application/json' }, body: b ? JSON.stringify(b) : undefined }); const t = await x.text(); let j; try { j = JSON.parse(t); } catch { j = t; } return { status: x.status, body: j }; };
  return { status: r.status, me, call };
}
