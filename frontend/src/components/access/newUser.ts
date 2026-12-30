import type { NewUserAdded, NewUserBody, NewUserHr, NewUserLogin, NewUserPerson, NewUserRole } from '../../api/client';

/** Who was chosen in «إضافة مستخدم»: someone in TMRKZ, an HR employee not in it yet, or a User ID added now (ADR-133). */
export type Who =
  | { kind: 'PERSON'; person: NewUserPerson }
  | { kind: 'HR'; person: NewUserHr }
  | { kind: 'LOGIN'; login: NewUserLogin; name: string };

/** The login as the server stores it (UnitMemberService.normalLogin): no DOMAIN\ prefix or @domain, lower case. */
export function normalLogin(raw: string): string | null {
  let s = raw.trim().toLowerCase();
  const slash = s.lastIndexOf('\\');
  if (slash >= 0) s = s.slice(slash + 1);
  const at = s.indexOf('@');
  if (at > 0) s = s.slice(0, at);
  return /^[a-z0-9][a-z0-9._-]{1,63}$/.test(s) ? s : null;
}

export const whoName = (w: Who): string =>
  w.kind === 'LOGIN' ? w.name.trim() || w.login.displayName || w.login.userId : w.person.displayName;

export const whoLogin = (w: Who): string | null => (w.kind === 'LOGIN' ? w.login.userId : w.person.userId);

/** Who it is, as the server takes it: someone in TMRKZ, an HR employee imported on saving, or a User ID. */
export const whoBody = (w: Who): Pick<NewUserBody, 'personId' | 'employeeNo' | 'userId' | 'displayName'> => ({
  personId: w.kind === 'LOGIN' ? null : w.person.personId,
  employeeNo: w.kind === 'HR' && !w.person.personId ? w.person.employeeNo : null,
  userId: w.kind === 'LOGIN' ? w.login.userId : null,
  displayName: w.kind === 'LOGIN' ? w.name.trim() || null : null,
});

/** The short line under a person's name: number, login, unit, and what they already hold. */
export function personLine(p: NewUserPerson): string {
  return [p.rank, p.employeeNo, p.userId, p.position, p.unitName ?? (p.userOf ? 'مستخدم في: ' + p.userOf : null)].filter(Boolean).join(' · ');
}

/** The search finds nobody but the text can be a User ID: what the directory said about it, in one sentence. */
export function loginNote(l: NewUserLogin): { text: string; warn: boolean } {
  if (l.directory === 'FOUND') return { text: ['وُجد في الدليل المؤسسي', l.rank, l.employeeNo, l.position, l.mainUnit !== l.unitName ? l.mainUnit : null, l.unitName].filter(Boolean).join(' · '), warn: false };
  if (l.directory === 'NOT_FOUND') return { text: 'لا يوجد في الدليل المؤسسي حساب بهذا الرقم. تأكد من كتابته قبل الإضافة.', warn: true };
  return { text: 'لا يوجد في تمركز بعد. يظهر اسمه ورقمه عندما يسجّل دخوله أول مرة بهذا الحساب.', warn: false };
}

/** What still has to be answered before saving, as a sentence for the person; null when everything is ready. */
export function missing(f: { who: Who | null; role: NewUserRole | null; chosen: boolean; unit: unknown; reason: string; sure: boolean }): string | null {
  if (!f.who) return 'ابحث عن الشخص واختره.';
  if (!f.chosen) return 'اختر ما سيعمله.';
  if (f.role?.lock) return f.role.lock;
  if ((!f.role || f.role.needsUnit) && !f.unit) return 'اختر الوحدة.';
  if (f.role?.needsReason) {
    if (f.reason.trim().length < 3) return 'اكتب سبب المنح.';
    if (needsSure(f.who, f.role) && !f.sure) return 'أكّد رقم المستخدم.';
  }
  return null;
}

/** Nobody could be asked whose User ID this is: an administrator is given it only after its spelling is confirmed. */
export const needsSure = (who: Who | null, role: NewUserRole | null): boolean =>
  !!role?.needsReason && who?.kind === 'LOGIN' && who.login.directory === 'UNKNOWN';

/** What saving does, in one sentence. */
export function sentence(who: Who, role: NewUserRole | null, unit: { name: string } | null, below: boolean): string {
  const name = whoName(who);
  if (!role) return `يُضاف «${name}» إلى «${unit?.name ?? ''}» بلا صلاحية.`;
  if (!role.needsUnit) return `يُضاف «${name}» بصلاحية «${role.name}» في النظام كله.`;
  return `يُضاف «${name}» بصلاحية «${role.name}» في «${unit?.name ?? ''}»${below ? ' وجميع الوحدات التابعة لها' : ' وحدها'}.`;
}

/** The message after saving. */
export function addedText(a: NewUserAdded): string {
  if (!a.roleCode) return a.already ? 'المستخدم ضمن هذه الوحدة بالفعل' : 'تمت إضافة المستخدم ✓ حدد صلاحياته في صفه';
  return `تمت إضافة «${a.displayName}» بصلاحية «${a.roleName}» ✓`;
}

/**
 * The name shown for someone added by User ID who has not signed in yet: the one a manager typed; a name that is only the login
 * again stays empty (owner, 29 Nov 2026).
 */
export const shownName = (p: { withoutHr?: boolean; displayName: string; username?: string | null }): string =>
  p.withoutHr && p.displayName.trim().toLowerCase() === (p.username ?? '').toLowerCase() ? '' : p.displayName;
