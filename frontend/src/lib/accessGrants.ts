import type { AccessScope } from '../api/client';

/**
 * The final approval of a permission request, permission by permission (owner, 17 Dec 2026, as the movement programme): each one
 * activated has its own «المستوى» and its own «الوحدة», starting from what was advised or asked. The server plans and checks
 * exactly what is sent here.
 */
export type Named = { id: string; name: string };
export type Reach = { mode: 'ONE' | 'BRANCH'; units: Named[]; sites: Named[] };

export type AccessGrantSpec = {
  role: string;
  scope: { mode: 'CUSTOM'; targets: { kind: 'ORGANIZATION' | 'SITE'; id: string; includeDescendants: boolean }[] };
};

/** A chain approver of a main unit covers what lies below it: the main unit is no level of its own (ADR-132). */
export const branchOnly = (role: string, reach: Pick<Reach, 'units'>, mainId: string | null): boolean =>
  role === 'CHAIN_APPROVER' && reach.units.some((u) => u.id === mainId);

/** Where a permission starts: the scope advised (or asked), at the person's unit when none was named. */
export function startReach(role: string, scope: AccessScope | null | undefined, home: Named, units: Named[], sites: Named[], mainId: string | null): Reach {
  const named = (list: Named[], ids: string[]) => ids.map((id) => ({ id, name: list.find((x) => x.id === id)?.name ?? id }));
  const at: Reach =
    scope?.mode === 'UNITS' && scope.ids.length ? { mode: 'ONE', units: named(units, scope.ids), sites: [] }
      : scope?.mode === 'SITES' && scope.ids.length && role !== 'CHAIN_APPROVER' ? { mode: 'ONE', units: [], sites: named(sites, scope.ids) }
        // nothing asked: the person's own unit, and a chain approver with the units below it (ADR-153, as «تنقل»)
        : { mode: scope?.mode === 'UNIT_TREE' || (!scope && role === 'CHAIN_APPROVER') ? 'BRANCH' : 'ONE', units: [home], sites: [] };
  return branchOnly(role, at, mainId) ? { ...at, mode: 'BRANCH' } : at;
}

export function grantSpec(role: string, reach: Reach): AccessGrantSpec {
  return {
    role,
    scope: {
      mode: 'CUSTOM',
      targets: [
        ...reach.units.map((u) => ({ kind: 'ORGANIZATION' as const, id: u.id, includeDescendants: reach.mode === 'BRANCH' })),
        ...reach.sites.map((s) => ({ kind: 'SITE' as const, id: s.id, includeDescendants: false })),
      ],
    },
  };
}

/** What still holds the approval, in words, or null. */
export function unready(chosen: { code: string; name: string; reach: Reach }[]): string | null {
  if (!chosen.length) return 'اختر صلاحية واحدة على الأقل، أو ارفض الطلب.';
  const empty = chosen.find((c) => !c.reach.units.length && !c.reach.sites.length);
  return empty ? 'اختر وحدة لـ«' + empty.name + '».' : null;
}
