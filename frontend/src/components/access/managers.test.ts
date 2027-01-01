import { describe, expect, it } from 'vitest';
import type { GrantView } from '../../api/types';
import { endOf, givesSent, managerMissing, responsibility, sameScope, singleUnit } from './managers';

const grant = (over: Partial<GrantView>): GrantView => ({
  id: 'g', person: { id: 'p', displayName: 'ن', employeeNo: '1' }, role: { code: 'UNIT_ACCESS_MANAGER', name: 'م' }, organization: { id: 'u', name: 'وحدة' },
  positionTitle: null, scopeMode: 'CUSTOM', all: false, combine: 'AND', targets: [{ kind: 'ORGANIZATION', id: 'u', name: 'وحدة', includeDescendants: true, levels: [] }],
  scopeText: 'نص', validFrom: '', validTo: null, active: true, grantedBy: null, endedReason: null, ...over,
}) as GrantView;
const offer = { roleCode: 'R', roleName: 'م', rights: [], gives: [{ code: 'A', name: 'أ' }, { code: 'B', name: 'ب' }], until: null };

describe('access managers (ADR-167)', () => {
  it('counts the chosen last day whole and never passes the appointing manager\'s own end', () => {
    expect(endOf('2026-12-31', null)).toBe('2026-12-31T19:59:59.000Z');
    expect(endOf('', null)).toBeNull();
    expect(endOf('', '2026-12-31T10:00:00Z')).toBe('2026-12-31T10:00:00Z');
    expect(endOf('2027-01-05', '2026-12-31T10:00:00Z')).toBe('2026-12-31T10:00:00Z');
    expect(endOf('2026-12-30', '2026-12-31T10:00:00Z')).toBe('2026-12-30T19:59:59.000Z');
  });
  it('reads one unit as a unit, and leaves several units or levels as they are', () => {
    expect(singleUnit(grant({}))).toEqual({ id: 'u', name: 'وحدة', below: true });
    const levels = grant({ targets: [{ kind: 'ORGANIZATION', id: 'u', name: 'وحدة', includeDescendants: true, levels: [2] }] as GrantView['targets'] });
    expect(singleUnit(levels)).toBeNull();
    expect(responsibility(levels)).toEqual({ unit: 'نص', scope: null });
    expect(sameScope(levels).targets?.[0].levels).toEqual([2]);
    expect(sameScope(grant({ scopeMode: 'ROLE', targets: [] }))).toEqual({ mode: 'ROLE' });
  });
  it('says what is missing, in the order of the steps', () => {
    expect(managerMissing({ who: false, place: null, rights: [], gives: [] })).toContain('المستخدم');
    expect(managerMissing({ who: true, place: null, rights: [], gives: [] })).toContain('الوحدة');
    expect(managerMissing({ who: true, place: 'u', rights: [], gives: ['A'] })).toContain('إدارية');
    expect(managerMissing({ who: true, place: 'u', rights: ['GRANT'], gives: [] })).toContain('إعطاءها');
    expect(managerMissing({ who: true, place: 'u', rights: ['LOOKUP'], gives: [] })).toBeNull();
  });
  it('sends a list only when it narrows', () => {
    expect(givesSent(offer, ['GRANT'], ['A', 'B'])).toBeNull();
    expect(givesSent(offer, ['LOOKUP'], ['A'])).toBeNull();
    expect(givesSent(offer, ['GRANT'], ['A'])).toEqual(['A']);
  });
});
