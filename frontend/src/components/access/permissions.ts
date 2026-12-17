import type { GrantChange, PersonRole } from '../../api/types';

/** A permission being changed: `unit` null keeps the units it covers now; `until` is a day, empty for no end. */
export type Change = { id: string; roleCode: string; unit: { id: string; name: string } | null; below: boolean; title: string; until: string; reason: string };

type Day = (iso: string) => string;

/** Something differs from what the person holds now. */
export const changed = (g: PersonRole, c: Change, day: Day): boolean =>
  c.roleCode !== g.roleCode || c.unit !== null || c.title.trim() !== (g.positionTitle ?? '') || c.until !== (g.validTo ? day(g.validTo) : '');

/** What is sent: an end left as it was keeps its exact moment, a new one is the start of that day in Dubai. */
export const changeBody = (g: PersonRole, c: Change, day: Day, iso: (day: string) => string): GrantChange => ({
  roleCode: c.roleCode,
  organizationId: c.unit?.id ?? null,
  includeDescendants: c.below,
  positionTitle: c.title.trim() || null,
  validTo: !c.until ? null : g.validTo && c.until === day(g.validTo) ? g.validTo : iso(c.until),
  reason: c.reason.trim(),
});
