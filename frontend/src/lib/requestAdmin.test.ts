import { describe, expect, it } from 'vitest';
import { peopleLine, waitingLine } from './requestAdmin';

describe('«إدارة الطلبات»', () => {
  it('names the unit a step waits at, and where it came from when directed', () => {
    const a = { id: 'a', name: 'القسم' };
    const b = { id: 'b', name: 'الإدارة' };
    expect(waitingLine({ unit: a, home: a, directed: false })).toBe('القسم');
    expect(waitingLine({ unit: b, home: a, directed: true })).toBe('الإدارة (وُجّه إليها من «القسم»)');
    expect(waitingLine({ unit: null, home: a, directed: false })).toContain('أقرب جهة تشمل «القسم»');
    expect(waitingLine({ unit: null, home: null, directed: false })).toBe('أي جهة يشمل نطاقها الطلب');
  });
  it('keeps a long list of approvers short', () => {
    expect(peopleLine(['أ', 'ب'])).toBe('أ، ب');
    expect(peopleLine(['أ', 'ب', 'ج', 'د', 'هـ', 'و'])).toMatch(/^أ، ب، ج، د و.+ غيرهم$/);
  });
});
