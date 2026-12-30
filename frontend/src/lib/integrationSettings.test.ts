import { describe, expect, it } from 'vitest';
import {
  AD_PRESET,
  EMPTY_DIRECTORY,
  EMPTY_OIDC,
  bindDescription,
  domainOfBaseDn,
  choicesFor,
  directoryFromSaved,
  findVariables,
  mappedValue,
  directoryProblem,
  directoryUrl,
  isIpAddress,
  oidcFromSaved,
  oidcIssuer,
  oidcProblem,
  portFor,
} from './integrationSettings';

const dir = (p: Partial<typeof EMPTY_DIRECTORY> = {}) => ({ ...EMPTY_DIRECTORY, server: 'dc1.example.local', baseDn: 'DC=example,DC=local', domain: 'example.local', ...p });
const kc = (p: Partial<typeof EMPTY_OIDC> = {}) => ({ ...EMPTY_OIDC, serverUrl: 'https://sso.example.local/auth', realm: 'corp', clientId: 'tmrkz', clientSecret: 's', ...p });

describe('integration settings (ADR-092)', () => {
  it('derives the directory address as MOVER does: server, port and mode', () => {
    expect(directoryUrl(dir())).toBe('ldaps://dc1.example.local:636');
    expect(directoryUrl(dir({ securityMode: 'starttls', port: 389 }))).toBe('ldap://dc1.example.local:389');
    expect(directoryUrl(dir({ server: ' DC1.Example.Local ' }))).toBe('ldaps://dc1.example.local:636');
    expect(directoryUrl(dir({ server: '' }))).toBe('');
    expect(portFor('starttls', 636)).toBe(389);
    expect(portFor('ldaps', 389)).toBe(636);
    expect(portFor('ldaps', 3269)).toBe(3269);
  });

  it('describes how a person binds: as user@domain (MOVER), or found by the service account', () => {
    expect(bindDescription(dir())).toContain('{username}@example.local');
    expect(bindDescription(dir({ domain: '', bindDn: 'CN=svc,DC=example,DC=local' }))).toContain('حساب الخدمة');
    // ADR-100: no domain and no service account — each person binds with the domain of the search base
    expect(bindDescription(dir({ domain: '', bindDn: '' }))).toContain('{username}@example.local');
    expect(bindDescription(dir({ domain: '', bindDn: '', baseDn: 'OU=Staff,DC=corp,DC=example,DC=com' }))).toContain('{username}@corp.example.com');
    expect(bindDescription(dir({ domain: '', bindDn: '', baseDn: 'ou=people,o=org' }))).toContain('اكتب');
    expect(domainOfBaseDn('OU=Staff, dc=Corp ,DC=example')).toBe('Corp.example');
    expect(domainOfBaseDn('ou=people,o=org')).toBe('');
  });

  it('names the first problem before a save, with the server rules', () => {
    expect(directoryProblem(dir(), false)).toBe('');
    expect(directoryProblem(dir({ server: '' }), false)).toContain('اسم خادم');
    expect(directoryProblem(dir({ server: 'bad host!' }), false)).toContain('مضيف');
    expect(directoryProblem(dir({ baseDn: '' }), false)).toContain('Base DN');
    // ADR-100: a service account is never required
    expect(directoryProblem(dir({ domain: '', bindDn: '' }), false)).toBe('');
    expect(directoryProblem(dir({ domain: '', bindDn: '', baseDn: 'ou=people,o=org' }), false)).toContain('نطاق الدخول');
    expect(directoryProblem(dir({ domain: '', bindDn: 'CN=svc', bindPassword: '' }), false)).toContain('كلمة مرور حساب الخدمة');
    expect(directoryProblem(dir({ domain: '', bindDn: 'CN=svc', bindPassword: '' }), true)).toBe('');
    expect(directoryProblem(dir({ usernameAttribute: '1bad' }), false)).toContain('سمة');
    expect(directoryProblem(dir({ caCertificatesPem: '-----BEGIN PRIVATE KEY-----' }), false)).toContain('مفتاح خاص');
    expect(directoryProblem(dir({ caCertificatesPem: 'hello' }), false)).toContain('PEM');
    expect(directoryProblem(dir({ port: 70000 }), false)).toContain('المنفذ');
    expect(isIpAddress('10.1.2.3')).toBe(true);
    expect(isIpAddress('dc1.example.local')).toBe(false);
  });

  it('fills the Active Directory preset with MOVER’s attribute names', () => {
    const f = { ...dir(), ...AD_PRESET };
    expect(f.usernameAttribute).toBe('employeeID');
    expect(f.uuidAttribute).toBe('objectGUID');
    expect(f.employeeNumberAttribute).toBe('MilNumber');
    expect(f.rankAttribute).toBe('MilRankName');
    expect(f.displayNameAttribute).toBe('sn');
    expect([f.mainUnitIdAttribute, f.mainUnitNameAttribute, f.unitNameAttribute, f.positionAttribute]).toEqual(['MilMainUnit', 'MilCurrentUnitName', 'MilOriginalUnitName', 'MilOccupation']);
    expect(directoryProblem(f, false)).toBe('');
  });

  it('derives the issuer as <server>/realms/<realm> unless written out, and checks the Keycloak form', () => {
    expect(oidcIssuer(kc())).toBe('https://sso.example.local/auth/realms/corp');
    expect(oidcIssuer(kc({ serverUrl: 'https://sso.example.local/auth/' }))).toBe('https://sso.example.local/auth/realms/corp');
    expect(oidcIssuer(kc({ issuer: 'https://other/realms/x/' }))).toBe('https://other/realms/x');
    expect(oidcIssuer(kc({ realm: '' }))).toBe('');
    expect(oidcProblem(kc())).toBe('');
    expect(oidcProblem(kc({ serverUrl: '' }))).toContain('عنوان');
    expect(oidcProblem(kc({ serverUrl: 'sso.example.local' }))).toContain('https://');
    expect(oidcProblem(kc({ realm: 'bad realm' }))).toContain('Realm');
    expect(oidcProblem(kc({ clientSecret: '' }))).toBe(''); // a public client has no secret, as in the movement programme
    expect(oidcProblem(kc({ serverUrl: 'http://sso.example.local' }))).toContain('السماح بـ http');
    expect(oidcProblem(kc({ serverUrl: 'http://sso.example.local', allowHttp: true }))).toBe('');
    expect(oidcProblem(kc({ usernameClaim: 'رقم' }))).toContain('حقل رقم');
    expect(oidcProblem(kc({ timeoutSeconds: 90 }))).toContain('مهلة');
    // the realm's address or its discovery link pasted as the server's
    expect(oidcIssuer(kc({ serverUrl: 'https://sso.example.local/realms/corp/' }))).toBe('https://sso.example.local/realms/corp');
    expect(oidcIssuer(kc({ serverUrl: 'https://sso.example.local/realms/corp/.well-known/openid-configuration' }))).toBe('https://sso.example.local/realms/corp');
    expect(oidcProblem(kc({ internalUrl: 'keycloak:8080' }))).toContain('الداخلي');
  });

  it('loads what the server returned into the form, never a secret', () => {
    const d = directoryFromSaved({ server: 'dc1', port: 389, securityMode: 'starttls', enabled: false, bindPasswordSet: true } as never);
    expect(d.server).toBe('dc1');
    expect(d.port).toBe(389);
    expect(d.securityMode).toBe('starttls');
    expect(d.enabled).toBe(false);
    expect(d.bindPassword).toBe('');
    expect(directoryFromSaved(null)).toEqual(EMPTY_DIRECTORY);
    const chosen = directoryFromSaved({ usernameAttribute: 'sAMAccountName', displayNameAttribute: 'sn', rankAttribute: null });
    expect([chosen.usernameAttribute, chosen.displayNameAttribute, chosen.rankAttribute]).toEqual(['sAMAccountName', 'sn', '']);
    expect([chosen.mainUnitIdAttribute, chosen.unitNameAttribute]).toEqual(['', '']);
    const o = oidcFromSaved({ serverUrl: 'https://sso', realm: 'r', clientId: 'c', clientSecretSet: true } as never);
    expect(o.realm).toBe('r');
    expect(o.clientSecret).toBe('');
    expect(oidcFromSaved(undefined)).toEqual(EMPTY_OIDC);
    // saved before the http switch existed: an address in use stays in use, and the screen says so
    expect(oidcFromSaved({ serverUrl: 'http://kc:8080', realm: 'r' } as never).allowHttp).toBe(true);
    expect(oidcFromSaved({ serverUrl: 'http://kc:8080', realm: 'r', allowHttp: false } as never).allowHttp).toBe(false);
  });
});

describe('the variables of the directory (ADR-152)', () => {
  const vars = [
    { name: 'objectClass', values: ['top', 'person', 'user'], binary: false },
    { name: 'sAMAccountName', values: ['jdoe'], binary: false },
    { name: 'MilNumber', values: ['12345', '999'], binary: false },
    { name: 'objectGUID', values: ['0f1e'], binary: true },
    { name: 'x;lang-ar', values: ['a'], binary: false },
  ];
  it('shows what would be read: the first value, whatever the case of the name, and nothing for a name the user lacks', () => {
    expect(mappedValue(vars, 'employeeNumberAttribute', 'milnumber')).toBe('12345');
    expect(mappedValue(vars, 'employeeNumberAttribute', 'employeeNumber')).toBeNull();
    expect(mappedValue(vars, 'userObjectClass', 'inetOrgPerson')).toBeNull();
    expect(mappedValue(vars, 'userObjectClass', 'User')).toBe('user');
    expect(mappedValue(vars, 'rankAttribute', 'objectGUID')).toBeNull();
  });
  it('offers a binary variable only for the stable identifier, and the classes for the object class', () => {
    expect(choicesFor(vars, 'rankAttribute').map((c) => c.name)).toEqual(['objectClass', 'sAMAccountName', 'MilNumber']);
    expect(choicesFor(vars, 'uuidAttribute').map((c) => c.name)).toContain('objectGUID');
    expect(choicesFor(vars, 'userObjectClass').map((c) => c.name)).toEqual(['top', 'person', 'user']);
  });
  it('finds a variable by its value as well as its name', () => {
    expect(findVariables(vars, '999').map((v) => v.name)).toEqual(['MilNumber']);
    expect(findVariables(vars, 'GUID').map((v) => v.name)).toEqual(['objectGUID']);
  });
});
