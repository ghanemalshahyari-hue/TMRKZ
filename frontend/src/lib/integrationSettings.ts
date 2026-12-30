/**
 * «إعدادات التكامل» (owner, 20 Nov 2026; ADR-092): the enterprise directory and the automatic sign-in's Keycloak, described
 * on the screen as MOVER describes them. These helpers derive what the server will make of the form (the directory address,
 * how a person binds, the realm's issuer), fill the Active Directory preset, and name the first problem before a save.
 */

export type SecurityMode = 'ldaps' | 'starttls';

export type DirectoryForm = {
  enabled: boolean;
  server: string;
  port: number;
  securityMode: SecurityMode;
  domain: string;
  baseDn: string;
  bindDn: string;
  bindPassword: string;
  usernameAttribute: string;
  uuidAttribute: string;
  employeeNumberAttribute: string;
  userObjectClass: string;
  rankAttribute: string;
  positionAttribute: string;
  unitIdAttribute: string;
  unitNameAttribute: string;
  mainUnitIdAttribute: string;
  mainUnitNameAttribute: string;
  /** the attribute the person's name is read from; empty = displayName, then cn */
  displayNameAttribute: string;
  caCertificatesPem: string;
  timeoutSeconds: number;
};

export type OidcForm = {
  enabled: boolean;
  serverUrl: string;
  realm: string;
  clientId: string;
  clientSecret: string;
  internalUrl: string;
  issuer: string;
  redirectUri: string;
  caCertificatesPem: string;
  /** the words on the sign-in button; empty = «الدخول الآلي برقم الــــ U» */
  label: string;
  usernameClaim: string;
  scope: string;
  timeoutSeconds: number;
  allowHttp: boolean;
};

export const EMPTY_DIRECTORY: DirectoryForm = {
  enabled: true,
  server: '',
  port: 636,
  securityMode: 'ldaps',
  domain: '',
  baseDn: '',
  bindDn: '',
  bindPassword: '',
  usernameAttribute: 'employeeID',
  uuidAttribute: 'objectGUID',
  employeeNumberAttribute: 'MilNumber',
  userObjectClass: 'user',
  rankAttribute: 'MilRankName',
  positionAttribute: 'MilOccupation',
  unitIdAttribute: '',
  unitNameAttribute: 'MilOriginalUnitName',
  mainUnitIdAttribute: 'MilMainUnit',
  mainUnitNameAttribute: 'MilCurrentUnitName',
  displayNameAttribute: 'sn',
  caCertificatesPem: '',
  timeoutSeconds: 10,
};

export const EMPTY_OIDC: OidcForm = {
  enabled: true,
  serverUrl: '',
  realm: '',
  clientId: '',
  clientSecret: '',
  internalUrl: '',
  issuer: '',
  redirectUri: '',
  caCertificatesPem: '',
  label: '',
  usernameClaim: 'preferred_username',
  scope: 'openid profile',
  timeoutSeconds: 8,
  allowHttp: false,
};

/** Active Directory as MOVER reads it: the login name, the stable identifier, the object class and MOVER's own attributes. */
export const AD_PRESET: Partial<DirectoryForm> = {
  usernameAttribute: 'employeeID',
  uuidAttribute: 'objectGUID',
  userObjectClass: 'user',
  employeeNumberAttribute: 'MilNumber',
  displayNameAttribute: 'sn',
  rankAttribute: 'MilRankName',
  positionAttribute: 'MilOccupation',
  mainUnitIdAttribute: 'MilMainUnit',
  mainUnitNameAttribute: 'MilCurrentUnitName',
  unitNameAttribute: 'MilOriginalUnitName',
};

/** A standard (inetOrgPerson) directory. */
export const STANDARD_PRESET: Partial<DirectoryForm> = {
  usernameAttribute: 'uid',
  uuidAttribute: 'entryUUID',
  userObjectClass: 'inetOrgPerson',
  employeeNumberAttribute: 'employeeNumber',
  displayNameAttribute: '',
  rankAttribute: '',
  mainUnitIdAttribute: '',
  mainUnitNameAttribute: '',
  unitNameAttribute: '',
  positionAttribute: '',
};

/** The port that goes with the mode, when the port still is the other mode's default. */
export function portFor(mode: SecurityMode, current: number): number {
  if (mode === 'ldaps' && (current === 389 || !current)) return 636;
  if (mode === 'starttls' && (current === 636 || !current)) return 389;
  return current;
}

/** The address the server will dial. */
export function directoryUrl(f: Pick<DirectoryForm, 'server' | 'port' | 'securityMode'>): string {
  const host = f.server.trim().toLowerCase();
  if (!host) return '';
  return (f.securityMode === 'ldaps' ? 'ldaps://' : 'ldap://') + host + ':' + (f.port || (f.securityMode === 'ldaps' ? 636 : 389));
}

/** The DC= parts of a DN as a DNS domain (OU=x,DC=corp,DC=example → corp.example), as the server derives it (ADR-100). */
export function domainOfBaseDn(dn: string): string {
  const parts = dn
    .split(',')
    .map((p) => p.trim())
    .filter((p) => /^dc\s*=/i.test(p))
    .map((p) => p.replace(/^dc\s*=\s*/i, '').trim())
    .filter(Boolean);
  return parts.join('.');
}

/**
 * How a person's password is checked (ADR-100): their own bind as user@domain — the domain typed, or else the DC= parts of the
 * search base — unless a service account is given, which then finds the entry first. No service account is ever required.
 */
export function bindDescription(f: Pick<DirectoryForm, 'domain' | 'bindDn' | 'baseDn'>): string {
  const domain = f.domain.trim();
  if (domain) return 'كل شخص يدخل بحسابه: {username}@' + domain;
  if (f.bindDn.trim()) return 'حساب الخدمة يجد السجل أولاً، ثم يُتحقق من كلمة مرور الشخص بربطه';
  const derived = domainOfBaseDn(f.baseDn);
  if (derived) return 'كل شخص يدخل بحسابه: {username}@' + derived + ' (من قاعدة البحث)';
  return 'اكتب نطاق الدخول (مثل corp.example)';
}

const HOST = /^[A-Za-z0-9](?:[A-Za-z0-9.-]{0,252}[A-Za-z0-9])?$/;
const IP = /^\d{1,3}(\.\d{1,3}){3}$/;
const ATTR = /^[A-Za-z][A-Za-z0-9-]{0,63}$/;

/** The first reason the directory cannot be saved (the same rules as the server), or empty. */
export function directoryProblem(f: DirectoryForm, passwordStored: boolean): string {
  if (!f.server.trim()) return 'اكتب اسم خادم الدليل.';
  if (!HOST.test(f.server.trim())) return 'اسم الخادم ليس اسم مضيف صالحاً.';
  if (!f.port || f.port < 1 || f.port > 65535) return 'المنفذ بين 1 و65535.';
  if (!f.baseDn.trim()) return 'اكتب قاعدة البحث (Base DN).';
  // ADR-100: a service account is optional; without a domain each person binds as {username}@<DC= parts of the base DN>
  if (!f.domain.trim() && f.bindDn.trim() && !(f.bindPassword || passwordStored)) return 'اكتب كلمة مرور حساب الخدمة، أو امسح اسمه ليدخل كل شخص بحسابه.';
  if (!f.domain.trim() && !f.bindDn.trim() && !domainOfBaseDn(f.baseDn)) return 'اكتب نطاق الدخول (مثل corp.example): قاعدة البحث لا تحوي DC=… يُستنتج منها.';
  for (const [k, v] of Object.entries({
    'سمة اسم الدخول': f.usernameAttribute,
    'سمة المعرّف الثابت': f.uuidAttribute,
    'سمة الرقم الوظيفي': f.employeeNumberAttribute,
    'صنف الكائن': f.userObjectClass,
  })) {
    if (!v.trim() || !ATTR.test(v.trim())) return k + ': اسم سمة غير صالح.';
  }
  for (const [k, v] of Object.entries({
    'سمة الرتبة': f.rankAttribute,
    'سمة المنصب': f.positionAttribute,
    'سمة رقم الوحدة الفرعية': f.unitIdAttribute,
    'سمة اسم الوحدة الفرعية': f.unitNameAttribute,
    'سمة رقم الوحدة الرئيسية': f.mainUnitIdAttribute,
    'سمة اسم الوحدة الرئيسية': f.mainUnitNameAttribute,
    'سمة الاسم': f.displayNameAttribute,
  })) {
    if (v.trim() && !ATTR.test(v.trim())) return k + ': اسم سمة غير صالح.';
  }
  if (f.caCertificatesPem.includes('PRIVATE KEY')) return 'لُصق مفتاح خاص؛ المطلوب شهادة الجهة المصدرة فقط.';
  if (f.caCertificatesPem.trim() && !f.caCertificatesPem.includes('BEGIN CERTIFICATE')) return 'الشهادة ليست بصيغة PEM.';
  if (!f.timeoutSeconds || f.timeoutSeconds < 1 || f.timeoutSeconds > 120) return 'المهلة بين 1 و120 ثانية.';
  return '';
}

/** A variable the directory returned for the test user (ADR-152). */
export type DirectoryVariable = { name: string; values: string[]; binary: boolean };
export type MappedField = { key: keyof DirectoryForm; label: string; required?: boolean };

/** The fields of the app that come from the directory, in the order they are shown. */
export const MAPPED_FIELDS: MappedField[] = [
  { key: 'usernameAttribute', label: 'اسم الدخول', required: true },
  { key: 'employeeNumberAttribute', label: 'الرقم الوظيفي / العسكري', required: true },
  { key: 'displayNameAttribute', label: 'اسم الشخص' },
  { key: 'rankAttribute', label: 'الرتبة' },
  { key: 'positionAttribute', label: 'المنصب' },
  { key: 'unitNameAttribute', label: 'اسم الوحدة الفرعية' },
  { key: 'unitIdAttribute', label: 'رقم الوحدة الفرعية' },
  { key: 'mainUnitIdAttribute', label: 'رقم الوحدة الرئيسية' },
  { key: 'mainUnitNameAttribute', label: 'اسم الوحدة الرئيسية' },
  { key: 'uuidAttribute', label: 'المعرّف الثابت للحساب', required: true },
  { key: 'userObjectClass', label: 'صنف الكائن', required: true },
];

const same = (a: string, b: string) => a.trim().toLowerCase() === b.trim().toLowerCase();

/** What the app would read for a field now: the first value of its variable; null when the entry has no such variable. */
export function mappedValue(vars: DirectoryVariable[], field: keyof DirectoryForm, name: string): string | null {
  if (!name.trim()) return null;
  if (field === 'userObjectClass') {
    return vars.find((v) => same(v.name, 'objectClass'))?.values.find((c) => same(c, name)) ?? null;
  }
  const v = vars.find((x) => same(x.name, name));
  if (!v || !v.values.length || (v.binary && field !== 'uuidAttribute')) return null;
  return v.values[0];
}

/** The variables that may be chosen for a field, each with its value; a binary one only for the stable identifier. */
export function choicesFor(vars: DirectoryVariable[], field: keyof DirectoryForm): { name: string; value: string }[] {
  if (field === 'userObjectClass') {
    return (vars.find((v) => same(v.name, 'objectClass'))?.values ?? []).filter((c) => ATTR.test(c)).map((c) => ({ name: c, value: '' }));
  }
  return vars
    .filter((v) => ATTR.test(v.name) && v.values.length > 0 && (field === 'uuidAttribute' || !v.binary))
    .map((v) => ({ name: v.name, value: v.values[0] }));
}

/** The variables whose name or value holds the words. */
export function findVariables(vars: DirectoryVariable[], words: string): DirectoryVariable[] {
  const q = words.trim().toLowerCase();
  return q ? vars.filter((v) => v.name.toLowerCase().includes(q) || v.values.some((x) => x.toLowerCase().includes(q))) : vars;
}

/** Whether the server is written as a bare IP address: the certificate must then name that address. */
export function isIpAddress(server: string): boolean {
  return IP.test(server.trim());
}

/** The realm's issuer the server will expect in every token: as MOVER, <server>/realms/<realm>, unless written out. */
export function oidcIssuer(f: Pick<OidcForm, 'serverUrl' | 'realm' | 'issuer'>): string {
  if (f.issuer.trim()) return f.issuer.trim().replace(/\/+$/, '');
  const server = bareServer(f.serverUrl, f.realm);
  if (!server || !f.realm.trim()) return '';
  return server + '/realms/' + f.realm.trim();
}

/** The server's own address, when the realm's address or its discovery link was pasted instead (the server reduces it the same way). */
export function bareServer(url: string, realm: string): string {
  let u = url.trim().replace(/\/+$/, '');
  for (const end of ['/.well-known/openid-configuration', realm.trim() && '/realms/' + realm.trim()]) {
    if (end && u.endsWith(end)) u = u.slice(0, -end.length).replace(/\/+$/, '');
  }
  return u;
}

const REALM = /^[A-Za-z0-9][A-Za-z0-9._-]{0,99}$/;

/** The first reason the Keycloak cannot be saved, or empty. */
export function oidcProblem(f: OidcForm): string {
  const server = f.serverUrl.trim();
  if (!server) return 'اكتب عنوان خادم Keycloak.';
  if (!/^https?:\/\/[^\s/]+/.test(server)) return 'عنوان الخادم يبدأ بـ https://.';
  if (!f.allowHttp && [server, f.internalUrl.trim()].some((u) => /^http:\/\//i.test(u))) return 'العنوان يبدأ بـ http:// وهو غير محمي: اكتب عنوان https://، أو فعّل «السماح بـ http (تطوير فقط)».';
  if (!f.realm.trim() || !REALM.test(f.realm.trim())) return 'اكتب اسم المجال (Realm).';
  if (!f.clientId.trim()) return 'اكتب معرّف العميل (Client ID).';
  if (f.internalUrl.trim() && !/^https?:\/\/[^\s/]+/.test(f.internalUrl.trim())) return 'العنوان الداخلي يبدأ بـ http:// أو https://.';
  if (f.redirectUri.trim() && !/^https?:\/\/[^\s/]+/.test(f.redirectUri.trim())) return 'عنوان العودة يبدأ بـ http:// أو https://.';
  if (f.usernameClaim.trim() && !/^[A-Za-z][A-Za-z0-9_.-]{0,63}$/.test(f.usernameClaim.trim())) return 'حقل رقم الـــــU: يُكتب اسم الحقل وحده (مثال: preferred_username).';
  if (f.label.trim().length > 60) return 'نص زر الدخول لا يتجاوز 60 حرفاً.';
  if (!f.timeoutSeconds || f.timeoutSeconds < 1 || f.timeoutSeconds > 30) return 'مهلة Keycloak بين 1 و30 ثانية.';
  if (f.caCertificatesPem.includes('PRIVATE KEY')) return 'لُصق مفتاح خاص؛ المطلوب شهادة الجهة المصدرة فقط.';
  if (f.caCertificatesPem.trim() && !f.caCertificatesPem.includes('BEGIN CERTIFICATE')) return 'الشهادة ليست بصيغة PEM.';
  return '';
}

/** The settings as the server returned them (no secret), into the form; absent values keep the defaults. */
export function directoryFromSaved(saved: Partial<Record<keyof DirectoryForm, unknown>> | null | undefined): DirectoryForm {
  if (!saved) return { ...EMPTY_DIRECTORY };
  const out: DirectoryForm = { ...EMPTY_DIRECTORY };
  for (const key of Object.keys(EMPTY_DIRECTORY) as (keyof DirectoryForm)[]) {
    const v = saved[key];
    if (v == null) continue;
    if (key === 'enabled') out.enabled = !!v;
    else if (key === 'port' || key === 'timeoutSeconds') out[key] = Number(v);
    else if (key === 'securityMode') out.securityMode = v === 'starttls' ? 'starttls' : 'ldaps';
    else out[key] = String(v);
  }
  out.bindPassword = '';
  // what the server says it reads, never this form's own defaults
  for (const k of ['displayNameAttribute', 'rankAttribute', 'mainUnitIdAttribute', 'mainUnitNameAttribute', 'unitNameAttribute', 'positionAttribute'] as const) {
    if (!saved[k]) out[k] = '';
  }
  return out;
}

export function oidcFromSaved(saved: Partial<Record<keyof OidcForm, unknown>> | null | undefined): OidcForm {
  if (!saved) return { ...EMPTY_OIDC };
  const out: OidcForm = { ...EMPTY_OIDC };
  for (const key of Object.keys(EMPTY_OIDC) as (keyof OidcForm)[]) {
    const v = saved[key];
    if (v == null) continue;
    if (key === 'enabled' || key === 'allowHttp') out[key] = !!v;
    else if (key === 'timeoutSeconds') out.timeoutSeconds = Number(v);
    else out[key] = String(v);
  }
  // saved before the switch existed, with an http address in use: the screen shows it as allowed, which it is
  if (saved.allowHttp == null) out.allowHttp = [out.serverUrl, out.internalUrl].some((u) => /^http:\/\//i.test(u));
  out.clientSecret = '';
  return out;
}

export const SOURCE_LABEL: Record<string, string> = {
  SAVED: 'محفوظة في تمركز وسارية',
  ENV: 'من ملف البيئة (.env) على الخادم',
  NONE: 'غير مهيأة',
};
