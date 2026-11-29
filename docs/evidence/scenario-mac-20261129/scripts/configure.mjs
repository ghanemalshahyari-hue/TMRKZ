// After the database restore (continue.sh step 5): the connection settings with THIS machine's passwords, the 11 directory
// people linked to their new accounts, and a sign-in check. Through the server's own API as the platform administrator,
// except the links, which are rows the restore brought back with the Mac's account identifiers. Secrets are read from .env and
// ops/local/.generated / ops/hr-demo/.generated on this machine and never printed.
import { readFileSync } from 'node:fs';
import { execFileSync } from 'node:child_process';
import { fileURLToPath } from 'node:url';

const ROOT = fileURLToPath(new URL('../../../../', import.meta.url));
const HERE = ROOT + 'docs/evidence/scenario-mac-20261129/';
const env = (f) => Object.fromEntries(readFileSync(ROOT + f, 'utf8').split(/\r?\n/).filter((l) => /^[A-Z0-9_]+=/.test(l))
  .map((l) => [l.slice(0, l.indexOf('=')), l.slice(l.indexOf('=') + 1).replace(/^['"]|['"]$/g, '')]));
const E = env('.env');
const O = env('ops/hr-demo/.generated/oracle_hr.env');
const G = ROOT + 'ops/local/.generated/';
const BASE = (E.TMRKZ_PUBLIC_URL || 'http://127.0.0.1:8088').replace(/\/$/, '');
const API = BASE + '/api/v1';

async function session(username, password) {
  const r = await fetch(API + '/auth/directory/login', { method: 'POST', headers: { 'Content-Type': 'application/json', 'X-Requested-With': 'mover' }, body: JSON.stringify({ username, password }) });
  const me = await r.json().catch(() => null);
  const cookie = r.headers.getSetCookie().map((c) => c.split(';')[0]).join('; ');
  const call = async (m, p, b) => {
    const x = await fetch(API + p, { method: m, headers: { cookie, 'X-Requested-With': 'mover', 'Content-Type': 'application/json' }, body: b ? JSON.stringify(b) : undefined });
    const t = await x.text();
    let j; try { j = JSON.parse(t); } catch { j = t; }
    return { status: x.status, body: j };
  };
  return { status: r.status, me, call };
}
const sh = (args, input) => execFileSync('docker', args, { cwd: ROOT, input, encoding: 'utf8' });

const admin = await session('admin', E.TMRKZ_PLATFORM_ADMIN_PASSWORD);
if (admin.status !== 200) throw new Error('admin sign-in ' + admin.status + ' — run ops/platform-accounts.sh first');

// 1. the Oracle source: saved, switched OFF (the Mac run continued from the directory only); the published column mapping
//    (version 2: parent from UNIT_PATH, main unit from MAIN_UNIT_ID) came back with the database
const src = await admin.call('PUT', '/hr/source', {
  name: 'Oracle HR (تجريبي)', enabled: false, hostOrUrl: 'tmrkz-hr-demo-oracle', port: 1521, serverName: O.ORACLE_HR_SERVICE || 'FREEPDB1',
  nameType: 'service_name', username: O.ORACLE_MOVER_USER, password: O.ORACLE_MOVER_PASSWORD,
  unitView: 'HR_AI.HR_ENV_UNITS_AI', personView: 'HR_AI.HR_PRS_EMPLOYEES_ALL', connectTimeoutS: 10, callTimeoutMs: 30000,
  dropPercent: 10, dropMinimum: 50, maxAgeHours: 26, autoSync: false, syncIntervalHours: 1, peopleSync: false, directorySignInSuffices: true, personRefreshHours: 24,
});
console.log('   Oracle source (off):', src.status);

// 2. the directory: StartTLS to the local openldap, standard attributes, no domain (a domain switches to Active Directory lookup)
const form = {
  enabled: true, server: 'openldap', port: 389, securityMode: 'starttls', domain: '', baseDn: 'ou=people,dc=tmrkz,dc=local',
  bindDn: 'cn=admin,dc=tmrkz,dc=local', bindPassword: readFileSync(G + 'ldap-admin-password', 'utf8').trim(),
  usernameAttribute: 'uid', uuidAttribute: 'entryUUID', employeeNumberAttribute: 'employeeNumber', userObjectClass: 'inetOrgPerson',
  rankAttribute: 'employeeType', positionAttribute: 'title', unitIdAttribute: 'departmentNumber', unitNameAttribute: 'ou', mainUnitIdAttribute: '',
  caCertificatesPem: readFileSync(G + 'certs/ca.crt', 'utf8'), timeoutSeconds: 10,
};
const dirPw = readFileSync(G + 'directory-test-password', 'utf8').trim();
const t = await admin.call('POST', '/settings/integration/directory/test', { settings: form, testLogin: 'ali.shehhi68310', testPassword: dirPw });
console.log('   directory test:', t.status, t.body?.ok === true ? 'ok' : JSON.stringify(t.body).slice(0, 200));
console.log('   directory saved:', (await admin.call('PUT', '/settings/integration/directory', form)).status);

// 3. the 11 directory people: their link follows their account's new identifier in this directory
const links = JSON.parse(readFileSync(HERE + 'directory-links.json', 'utf8'));
const ldapPw = readFileSync(G + 'ldap-admin-password', 'utf8').trim();
let relinked = 0;
for (const l of links) {
  const out = sh(['compose', 'exec', '-T', '-e', 'PW=' + ldapPw, '-e', 'UID_=' + l.uid, 'openldap', 'sh', '-c',
    'ldapsearch -x -LLL -H ldap://localhost -D "cn=admin,dc=tmrkz,dc=local" -w "$PW" -b "ou=people,dc=tmrkz,dc=local" "(uid=$UID_)" entryUUID'], '');
  const uuid = (out.match(/^entryUUID: (.+)$/m) || [])[1]?.trim();
  if (!uuid) { console.log('   not in this directory:', l.uid); continue; }
  sh(['compose', 'exec', '-T', 'db', 'sh', '-c', 'psql -U "${POSTGRES_USER:-tmrkz}" -d "${POSTGRES_DB:-tmrkz}" -q -v ON_ERROR_STOP=1'],
    `update identity_link set subject = '${uuid}' where person_id = '${l.personId}' and issuer = 'urn:tmrkz:directory';\n`);
  relinked++;
}
console.log('   directory people re-linked:', relinked, 'of', links.length);

// 4. the people of the scenario sign in as on the Mac
for (const u of ['ali.shehhi68310', 'hamdan.ghafli58710', 'ahmed.shamsi81362', 'eisa.shamsi40024']) {
  const s = await session(u, dirPw);
  console.log('  ', u, s.status, s.me?.displayName ?? '', '·', (s.me?.grants ?? []).map((g) => g.role?.name ?? g.roleCode).join('، ') || 'بلا صلاحيات');
}
const d = await session('developer', E.TMRKZ_PLATFORM_DEVELOPER_PASSWORD);
console.log('   developer', d.status);
