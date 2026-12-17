import { describe, expect, it } from 'vitest';
import type { PersonRole, StartFreshUnit } from '../../api/types';
import { hrHolds, unitsToChoose } from '../../lib/startFresh';
import { changeBody, changed, type Change } from './permissions';

const grant: PersonRole = {
  id: 'g', roleCode: 'A', roleName: 'أ', organization: { id: 'u', name: 'وحدة' }, scopeText: 'الجهة «وحدة»', wholeSystem: false, positionTitle: 'ضابط',
  validFrom: '2026-01-01T00:00:00Z', validTo: '2027-01-01T08:30:00Z', active: true, lock: null,
};
const same: Change = { id: 'g', roleCode: 'A', unit: null, below: true, title: 'ضابط', until: '2027-01-01', reason: ' سبب ' };
const day = (v: string) => v.slice(0, 10);
const iso = (d: string) => d + 'T00:00:00+04:00';

describe('changing a permission (ADR-136)', () => {
  it('knows when nothing was changed', () => {
    expect(changed(grant, same, day)).toBe(false);
    for (const c of [{ roleCode: 'B' }, { unit: { id: 'x', name: 'س' } }, { title: '' }, { until: '' }, { until: '2027-02-01' }]) expect(changed(grant, { ...same, ...c }, day)).toBe(true);
  });
  it('keeps the exact end when the day was not touched, and clears it when emptied', () => {
    expect(changeBody(grant, { ...same, roleCode: 'B' }, day, iso)).toMatchObject({ roleCode: 'B', organizationId: null, validTo: '2027-01-01T08:30:00Z', reason: 'سبب' });
    expect(changeBody(grant, { ...same, until: '' }, day, iso).validTo).toBeNull();
    expect(changeBody(grant, { ...same, until: '2028-05-01' }, day, iso).validTo).toBe('2028-05-01T00:00:00+04:00');
  });
});

describe('deleting units HR still has (ADR-136)', () => {
  const unit = (id: string, parentId: string | null, own: boolean, withHr: boolean): StartFreshUnit => ({
    id, code: id, name: id, parentId, source: 'HR', status: 'ACTIVE', deletable: own, refusal: own ? null : 'في الموارد البشرية', branchDeletable: own, branchDeletableWithHr: withHr,
  });
  const units = [unit('under', 'top', false, true), unit('root', null, false, false), unit('top', null, false, true)];
  it('asks about HR only when it stands in the way, and offers the top units first', () => {
    expect(hrHolds(units)).toBe(true);
    expect(hrHolds([unit('a', null, true, true)])).toBe(false);
    expect(unitsToChoose(units, false).some((u) => u.branchDeletable)).toBe(false);
    const open = unitsToChoose(units, true);
    expect(open.map((u) => u.id)).toEqual(['root', 'top', 'under']);
    expect(open.filter((u) => u.branchDeletable).map((u) => u.id)).toEqual(['top', 'under']);
    expect(units[0].branchDeletable).toBe(false);
  });
});
