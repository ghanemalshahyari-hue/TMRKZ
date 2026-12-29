import { describe, expect, it } from 'vitest';
import type { RestationingListItem, StationingRecord } from '../api/types';
import { stationingReport, toCsv } from './stationingReport';

const now = Date.parse('2026-12-28T08:00:00Z');
const rec = (orgId: string, kind: string, plannedEnd: string | null = null) => ({ orgId, siteId: 's' + orgId, kind, plannedEnd }) as StationingRecord;

describe('stationing reports', () => {
  it('counts units, and lists what ends within thirty days, the nearest first', () => {
    const r = stationingReport([rec('a', 'PERMANENT'), rec('b', 'TEMPORARY', '2027-01-20T00:00:00Z'), rec('c', 'TEMPORARY', '2027-01-02T00:00:00Z'), rec('d', 'TEMPORARY', '2027-06-01T00:00:00Z')],
      [{ state: 'UNDER_REVIEW', updatedAt: '2026-12-20' }, { state: 'DRAFT', updatedAt: '2026-12-01' }] as RestationingListItem[], now);
    expect([r.units, r.permanent, r.temporary]).toEqual([4, 1, 3]);
    expect(r.soon.map((x) => x.orgId)).toEqual(['c', 'b']);
    expect(r.open).toHaveLength(1);
  });
  it('a name is never read as a formula by a spreadsheet', () => {
    expect(toCsv(['أ'], [['=1+1'], ['قال "نعم"']])).toBe('\ufeff"أ"\r\n"\'=1+1"\r\n"قال ""نعم"""');
  });
});
