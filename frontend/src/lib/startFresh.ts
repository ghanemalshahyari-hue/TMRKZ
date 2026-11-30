import type { StartFreshUnit } from '../api/types';

/** The words typed to confirm a deletion for good (the server checks them too; ADR-126). */
export const CONFIRM_WORDS = 'حذف نهائي';

/** A deletion may be sent once the reason has five characters and the confirming words are typed exactly. */
export function canConfirm(typed: string, reason: string, words = CONFIRM_WORDS): boolean {
  return typed.trim() === words && reason.trim().length >= 5;
}

export function byId(units: readonly StartFreshUnit[]): Map<string, StartFreshUnit> {
  return new Map(units.map((u) => [u.id, u]));
}

function childrenOf(units: readonly StartFreshUnit[]): Map<string, string[]> {
  const kids = new Map<string, string[]>();
  for (const u of units) {
    if (!u.parentId) continue;
    const list = kids.get(u.parentId) ?? [];
    list.push(u.id);
    kids.set(u.parentId, list);
  }
  return kids;
}

/** The unit and every unit under it. */
export function branchOf(units: readonly StartFreshUnit[], id: string): string[] {
  const kids = childrenOf(units);
  const out: string[] = [];
  const seen = new Set<string>();
  const todo = [id];
  while (todo.length) {
    const next = todo.pop()!;
    if (seen.has(next)) continue;
    seen.add(next);
    out.push(next);
    todo.push(...(kids.get(next) ?? []));
  }
  return out;
}

/** «الأم ← الوحدة»: where a unit sits, its root first (at most four levels shown). */
export function pathOf(unit: StartFreshUnit, all: Map<string, StartFreshUnit>): string {
  const names: string[] = [];
  let at: StartFreshUnit | undefined = unit;
  const seen = new Set<string>();
  while (at && !seen.has(at.id)) {
    seen.add(at.id);
    names.unshift(at.name);
    at = at.parentId ? all.get(at.parentId) : undefined;
  }
  return names.length > 4 ? '… ← ' + names.slice(-4).join(' ← ') : names.join(' ← ');
}

/** The units a search shows: by name or code; only those whose whole branch may go unless every unit is asked for. */
export function searchUnits(units: readonly StartFreshUnit[], query: string, onlyDeletable: boolean, limit = 80): StartFreshUnit[] {
  const q = query.trim().toLowerCase();
  return units
    .filter((u) => (!onlyDeletable || u.branchDeletable) && (!q || u.name.toLowerCase().includes(q) || u.code.toLowerCase().includes(q)))
    .slice(0, limit);
}

/** What a choice of units comes to: every unit counted once with its branch, and the units under it that may not go. */
export function selectionOf(units: readonly StartFreshUnit[], chosen: readonly string[]): { ids: Set<string>; blocked: StartFreshUnit[] } {
  const all = byId(units);
  const ids = new Set<string>();
  for (const id of chosen) for (const b of branchOf(units, id)) ids.add(b);
  const blocked = [...ids].map((id) => all.get(id)!).filter((u) => u && !u.deletable);
  return { ids, blocked };
}
