import { describe, expect, it } from 'vitest';
import { batches, errorText, extentOf, mapOf, narrowed, ordered, parentLabel, readingId, spotChoices, timeLeft, type FileRow, type FileSpot } from './fileReadings';

const spot = (o: Partial<FileSpot> = {}): FileSpot => ({ raw: '24.4, 54.3', lat: 24.4, lng: 54.3, problem: null, by: 'FILE', ...o });
const row = (ref: string, o: Partial<FileRow> = {}): FileRow =>
  ({ ref, state: 'OPEN', type: 'MAIN', name: 'م' + ref, siteKind: '', parentText: null, parentRef: null, parentSiteId: null, parentName: null, units: [], points: [spot()], shape: 'POINT', width: null, length: null, radius: null, notes: null, file: null, fileId: null, also: [], page: null, evidence: null, fromPicture: false, checked: false, doubts: [], siteId: null, siteCode: null, problems: [], sameName: false, outline: null, ...o });

describe('fileReadings', () => {
  it('lists a site before the ones that follow it, whatever the file’s order, and loses none in a ring', () => {
    const rows = [row('R1', { parentRef: 'R2' }), row('R2'), row('R3', { state: 'EXCLUDED' }), row('R4', { parentRef: 'R5' }), row('R5', { parentRef: 'R4' })];
    const o = ordered(rows);
    expect(o.map((x) => x.row.ref)).toEqual(['R2', 'R1', 'R4', 'R5', 'R3']);
    expect(o[1].depth).toBe(1);
    expect(parentLabel(rows[0], rows)).toBe('مR2');
  });
  it('offers the exchanged pair and the two zones, and nothing for a sound position', () => {
    expect(spotChoices(spot({ lat: 54.3, lng: 24.4, altLat: 24.4, altLng: 54.3, problem: 'SWAPPED' }))[0].text).toBe('24.400000, 54.300000');
    expect(spotChoices(spot({ altLat: 24.4, altLng: 48.3, problem: 'NO_ZONE' }))).toHaveLength(2);
    expect(spotChoices(spot())).toEqual([]);
  });
  it('draws only positions that are sound', () => {
    const fc = mapOf([row('R1'), row('R2', { points: [spot({ problem: 'OUTSIDE' })] }), row('R3', { state: 'EXCLUDED' })], 'R1');
    expect(fc.features).toHaveLength(1);
    expect(fc.features[0].properties.chosen).toBe(true);
    expect(extentOf(fc)).toEqual([[54.3, 24.4], [54.3, 24.4]]);
    expect(extentOf(mapOf([], null))).toBeNull();
  });
  it('says what is left only when it can tell', () => {
    expect(timeLeft({ done: 1, total: 40, elapsed: 30 })).toBeNull();
    expect(timeLeft({ done: 10, total: 40, elapsed: 100 })).toBe('نحو 5 دقائق');
    expect(timeLeft({ done: 38, total: 40, elapsed: 380 })).toBe('أقل من دقيقة');
    expect(timeLeft({ done: 10, total: 100, elapsed: 1200 })).toBe('نحو 3 ساعات');
  });
  it('finds rows among many by words, by need and by file', () => {
    const list = ordered([row('R1', { name: 'معسكر الواحة', fileId: 'a' }), row('R2', { name: 'بوابة', problems: ['x'], fileId: 'b', also: ['a'] }), row('R3', { state: 'SAVED' })]);
    const refs = (o: Partial<Parameters<typeof narrowed>[1]>) => narrowed(list, { q: '', show: 'ALL', file: '', ...o }).map((x) => x.row.ref);
    expect(refs({ q: 'الواحه' })).toEqual(['R1']);
    expect(refs({ show: 'NEEDS' })).toEqual(['R2']);
    expect(refs({ show: 'READY' })).toEqual(['R1']);
    expect(refs({ file: 'a' })).toEqual(['R1', 'R2']);
  });
  it('saves in small lots: the upper site first, a unit’s areas with its site, nothing that is not ready', () => {
    const unit = (id: string) => [{ text: null, id, name: id, options: [] }];
    const rows = [row('R1', { type: 'SUB', parentRef: 'R2' }), row('R2', { units: unit('u') }), row('R3', { type: 'DEPLOY_PRIMARY', units: unit('u') }), row('R4', { problems: ['x'] }), row('R5')];
    expect(batches(rows, ['R1', 'R2', 'R3', 'R4', 'R5'], 2)).toEqual([['R2', 'R3'], ['R1', 'R5']]);
  });
  it('writes the errors to send, a line for each file', () => {
    expect(errorText('مواقع', [{ name: 'a.pdf', error: 'محمي\nتالف' }], null, 'اليوم')).toBe('أخطاء قراءة الملفات: مواقع\nالوقت: اليوم\n1. a.pdf: محمي؛ تالف');
  });
  it('knows its own address', () => {
    expect(readingId('#siteSetup/files/0b0e7f3a-0000-4000-8000-000000000000')).toBe('0b0e7f3a-0000-4000-8000-000000000000');
    expect(readingId('#siteSetup/files')).toBeNull();
  });
});
