/** Who a person is, from the source in force (ADR-152): what every screen shows beside the name. */
export type PersonFacts = { employeeNo?: string | null; rank?: string | null; position?: string | null; mainUnit?: string | null; unit?: string | null };

/** The rank before the name. */
export const ranked = (p: { name: string; rank?: string | null }): string => [p.rank, p.name].filter(Boolean).join(' ');

/** Number, position and where the person serves, in one line; a main unit that is also the person's unit is named once. */
export const personFacts = (p: PersonFacts): string =>
  [p.employeeNo, p.position, p.mainUnit !== p.unit ? p.mainUnit : null, p.unit].filter(Boolean).join(' · ');
