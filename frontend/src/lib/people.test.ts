import { describe, expect, it } from 'vitest';
import { personFacts, ranked } from './people';

describe('who a person is, on every screen (ADR-152)', () => {
  it('puts the rank before the name and leaves out what is not known', () => {
    expect(ranked({ name: 'سالم', rank: 'نقيب' })).toBe('نقيب سالم');
    expect(ranked({ name: 'سالم', rank: null })).toBe('سالم');
  });
  it('names a main unit that is also the unit once', () => {
    expect(personFacts({ employeeNo: '12', position: 'ضابط', mainUnit: 'أ', unit: 'ب' })).toBe('12 · ضابط · أ · ب');
    expect(personFacts({ mainUnit: 'أ', unit: 'أ' })).toBe('أ');
    expect(personFacts({})).toBe('');
  });
});
