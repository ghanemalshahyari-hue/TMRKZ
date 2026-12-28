import { describe, expect, it } from 'vitest';
import { since } from './ago';

const now = Date.parse('2026-12-16T12:00:00Z');
const before = (min: number) => since(new Date(now - min * 60_000).toISOString(), now);

describe('since', () => {
  it('gives the noun the form its number asks for', () => {
    expect(before(0)).toBe('منذ قليل');
    expect(before(2)).toBe('منذ دقيقتين');
    expect(before(5)).toBe('منذ 5 دقائق');
    expect(before(40)).toBe('منذ 40 دقيقة');
    expect(before(60)).toBe('منذ ساعة');
    expect(before(60 * 11)).toBe('منذ 11 ساعة');
    expect(before(60 * 24 * 2)).toBe('منذ يومين');
    expect(before(60 * 24 * 7)).toBe('منذ 7 أيام');
    expect(before(60 * 24 * 16)).toBe('منذ 16 يوماً');
    expect(before(60 * 24 * 105)).toBe('منذ 105 أيام');
  });
});
