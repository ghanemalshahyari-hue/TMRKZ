import type { AccessManager, GrantBody, ManagerOffer, ManagerPlace } from '../../api/client';
import type { GrantView } from '../../api/types';

/** The end chosen as a day counts to its last second in Dubai; nobody appointed by a manager goes past that manager's own end. */
export function endOf(day: string, limit: string | null): string | null {
  const end = day ? new Date(day + 'T23:59:59+04:00').toISOString() : null;
  if (!limit) return end;
  return !end || Date.parse(end) > Date.parse(limit) ? limit : end;
}

/** A grant over one unit is edited as that unit; one over several units, chosen levels or a role's own reach stays as it is. */
export function singleUnit(g: GrantView | null): { id: string; name: string; below: boolean } | null {
  if (!g || g.all || g.targets.length !== 1) return null;
  const t = g.targets[0];
  return t.kind === 'ORGANIZATION' && !t.levels?.length ? { id: t.id, name: t.name, below: t.includeDescendants } : null;
}

/** «مسؤول عن»: the unit and how far, in the words of the window. */
export function responsibility(g: GrantView): { unit: string; scope: string | null } {
  const one = singleUnit(g);
  return one ? { unit: one.name, scope: one.below ? 'هذه الوحدة والوحدات التابعة' : 'هذه الوحدة فقط' } : { unit: g.scopeText, scope: null };
}

/** What is still to be answered, or null when it can be saved. */
export function managerMissing(f: { who: boolean; place: string | null; rights: string[]; gives: string[] }): string | null {
  if (!f.who) return 'اختر المستخدم.';
  if (!f.place) return 'اختر الوحدة المسؤول عنها.';
  if (!f.rights.length) return 'اختر صلاحية إدارية واحدة على الأقل.';
  if (f.rights.includes('GRANT') && !f.gives.length) return 'اختر صلاحية واحدة على الأقل يستطيع إعطاءها.';
  return null;
}

/** The list sent with an appointment: nothing when every offered role is ticked, or when the manager gives none at all. */
export function givesSent(offer: ManagerOffer, rights: string[], gives: string[]): string[] | null {
  return !rights.includes('GRANT') || offer.gives.every((g) => gives.includes(g.code)) ? null : gives;
}

/** The scope of a grant exactly as it is now, for an edit that does not touch it. */
export function sameScope(g: GrantView): GrantBody['scope'] {
  if (g.scopeMode === 'ROLE') return { mode: 'ROLE' };
  return {
    mode: 'CUSTOM', all: g.all, combine: g.combine,
    targets: g.targets.map((t) => ({ kind: t.kind, id: t.id, includeDescendants: t.includeDescendants, levels: t.levels?.length ? t.levels : undefined })),
  };
}

export const PLACE_TAG: Record<ManagerPlace['kind'], string | null> = { ABOVE: 'أعلى', OWN: 'وحدته', OPEN: 'المفتوحة الآن', NOW: 'الحالية', BELOW: null };

/** The line under a manager's name. */
export const managerLine = (m: AccessManager): string => [m.employeeNo, m.username, m.position].filter(Boolean).join(' · ');
