import { describe, expect, it } from 'vitest';
import type { StartFreshUnit } from '../api/types';
import { branchOf, byId, canConfirm, CONFIRM_WORDS, pathOf, searchUnits, selectionOf } from './startFresh';

const unit = (id: string, parentId: string | null, over: Partial<StartFreshUnit> = {}): StartFreshUnit => ({
  id, code: 'C-' + id, name: 'وحدة ' + id, parentId, source: 'LOCAL', status: 'ACTIVE', deletable: true, refusal: null, branchDeletable: true, branchDeletableWithHr: true, ...over,
});

// root ← a ← (a1, a2 ← a2x) ; root ← b (HR, still in HR)
const units: StartFreshUnit[] = [
  unit('root', null, { deletable: false, branchDeletable: false, refusal: 'الوحدة الجذرية' }),
  unit('a', 'root'),
  unit('a1', 'a'),
  unit('a2', 'a'),
  unit('a2x', 'a2'),
  unit('b', 'root', { source: 'HR', deletable: false, branchDeletable: false, refusal: 'ما زالت في مصدرها' }),
];

describe('«البدء من جديد» (ADR-126)', () => {
  it('needs the exact words and a reason of five characters', () => {
    expect(canConfirm(CONFIRM_WORDS, 'وحدات تجريبية')).toBe(true);
    expect(canConfirm('  ' + CONFIRM_WORDS + ' ', 'وحدات تجريبية')).toBe(true);
    expect(canConfirm('حذف', 'وحدات تجريبية')).toBe(false);
    expect(canConfirm(CONFIRM_WORDS, 'قص')).toBe(false);
  });

  it('a branch is the unit and everything under it', () => {
    expect(branchOf(units, 'a').sort()).toEqual(['a', 'a1', 'a2', 'a2x']);
    expect(branchOf(units, 'a1')).toEqual(['a1']);
  });

  it('a choice counts each unit once and names what may not go', () => {
    const s = selectionOf(units, ['a', 'a2']);
    expect(s.ids.size).toBe(4);
    expect(s.blocked).toEqual([]);
    const all = selectionOf(units, ['root']);
    expect(all.ids.size).toBe(6);
    expect(all.blocked.map((u) => u.id).sort()).toEqual(['b', 'root']);
  });

  it('search shows deletable branches only unless asked for every unit', () => {
    expect(searchUnits(units, '', true).map((u) => u.id)).toEqual(['a', 'a1', 'a2', 'a2x']);
    expect(searchUnits(units, 'b', false).map((u) => u.id)).toEqual(['b']);
    expect(searchUnits(units, 'C-A2', true).map((u) => u.id)).toEqual(['a2', 'a2x']);
  });

  it('the path names where a unit sits, root first', () => {
    expect(pathOf(units[4], byId(units))).toBe('وحدة root ← وحدة a ← وحدة a2 ← وحدة a2x');
  });
});
