import { describe, expect, it } from 'vitest';
import { attachmentText, endsSoon } from './UnitAttachments';

const a = { includeDescendants: true, subUnits: 3, endsOn: null, daysLeft: null };

describe('«إلحاق الوحدة» in words (ADR-146)', () => {
  it('says what is attached and until when', () => {
    expect(attachmentText(a)).toBe('مع وحداتها الفرعية (3) · بلا تاريخ انتهاء');
    expect(attachmentText({ ...a, includeDescendants: false, endsOn: '2026-12-30', daysLeft: 1 })).toBe('الوحدة فقط · ينتهي غداً');
    expect(attachmentText({ ...a, endsOn: '2026-12-29', daysLeft: 0 })).toContain('ينتهي اليوم');
    expect(attachmentText({ ...a, endsOn: '2027-02-01', daysLeft: 34 })).toContain('حتى');
  });
  it('marks the last seven days', () => {
    expect([endsSoon({ daysLeft: null }), endsSoon({ daysLeft: 8 }), endsSoon({ daysLeft: 7 }), endsSoon({ daysLeft: 0 })]).toEqual([false, false, true, true]);
  });
});
