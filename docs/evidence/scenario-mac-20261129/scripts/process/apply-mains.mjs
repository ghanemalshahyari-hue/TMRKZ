// Used during the 29 Nov 2026 session (record of how it was done). Paths are relative to the repository; the developer
// password comes from TMRKZ_DEV_PW, working files from SCN_WORK.
// Same calls as «إضافة مستخدم» (user ID only) and «تعيين», as the developer, for each main unit: an access manager with the five
// rights given on «لواء السلامة», and a unit operations approver, both over the main unit and every unit under it. Resumable.
import { readFileSync, writeFileSync, existsSync, appendFileSync } from 'node:fs';
import { session } from './lib-api.mjs';
const S = process.env.SCN_WORK ?? '.';
const limit = Number(process.argv[2] ?? 1e9);
const { plan } = JSON.parse(readFileSync(S + '/mains-plan.json', 'utf8'));
const DONE = S + '/mains-done.txt', LOG = S + '/mains-log.txt';
const done = new Set(existsSync(DONE) ? readFileSync(DONE, 'utf8').split('\n').filter(Boolean) : []);
let s = await session('developer', process.env.TMRKZ_DEV_PW);
const today = new Date(Date.now() - 60_000).toISOString();
const scope = (id) => ({ mode: 'CUSTOM', all: false, combine: 'OR', targets: [{ kind: 'ORGANIZATION', id, includeDescendants: true }] });
let n = 0, ok = 0, bad = 0;
for (const u of plan) {
  if (done.has(u.ext)) continue;
  if (n++ >= limit) break;
  const errs = [];
  const call = async (m, p, b) => {
    let r = await s.call(m, p, b);
    if (r.status === 401) { s = await session('developer', process.env.TMRKZ_DEV_PW); r = await s.call(m, p, b); }
    return r;
  };
  const add = async (uid) => {
    const r = await call('POST', '/access/unit-members', { organizationId: u.orgId, userId: uid });
    if (r.status >= 300) errs.push('add ' + uid + ' ' + r.status + ' ' + JSON.stringify(r.body).slice(0, 160));
    return r.body?.personId;
  };
  const a = await add(u.uam), b = await add(u.ops);
  if (a) {
    const r = await call('POST', '/memberships', { personId: a, organizationId: u.orgId, roleCode: 'UNIT_ACCESS_MANAGER', validFrom: today, scope: scope(u.orgId), rights: ['LOOKUP', 'REVIEW', 'GRANT', 'DUTY', 'ROUTING'] });
    if (r.status >= 300) errs.push('UAM ' + r.status + ' ' + JSON.stringify(r.body).slice(0, 160));
  }
  if (b) {
    const r = await call('POST', '/memberships', { personId: b, organizationId: u.orgId, roleCode: 'UNIT_OPERATIONS_APPROVER', validFrom: today, scope: scope(u.orgId) });
    if (r.status >= 300) errs.push('OPS ' + r.status + ' ' + JSON.stringify(r.body).slice(0, 160));
  }
  if (errs.length) { bad++; appendFileSync(LOG, u.ext + ' ' + u.name + ': ' + errs.join(' | ') + '\n'); }
  else { ok++; appendFileSync(DONE, u.ext + '\n'); }
  if ((ok + bad) % 100 === 0) console.log('progress', ok + bad, 'ok', ok, 'failed', bad);
}
console.log('finished this run: ok', ok, 'failed', bad, '| done in total', (existsSync(DONE) ? readFileSync(DONE, 'utf8').split('\n').filter(Boolean).length : 0), 'of', plan.length);
