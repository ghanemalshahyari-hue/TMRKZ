import { describe, expect, it } from 'vitest';
import { areaFeatures, openOnClick } from './postureAreas';

const square = (x: number): GeoJSON.Polygon => ({ type: 'Polygon', coordinates: [[[x, 24], [x + 0.01, 24], [x + 0.01, 24.01], [x, 24]]] });

describe('deployment areas on «الموقف العملياتي» (owner, 18 Dec 2026)', () => {
  it('draws every unit\'s main and secondary area at a camp, each with its unit\'s name', () => {
    const f = areaFeatures([
      { id: 'a', code: 'U1', name: 'وحدة أ', primary: square(54), alternative: square(54.1) },
      { id: 'b', code: 'U2', name: '', primary: square(54.2), alternative: { type: 'Point', coordinates: [54, 24] } },
      { id: 'c', code: 'U3', name: 'وحدة ج' },
    ]);
    expect(f.map((x) => [x.properties?.unitId, x.properties?.role])).toEqual([['a', 'PRIMARY'], ['a', 'SUB'], ['b', 'PRIMARY']]);
    expect(f[0].properties?.label).toBe('وحدة أ\nمنطقة الانتشار الرئيسية');
    expect(f[2].properties?.label).toBe('U2\nمنطقة الانتشار الرئيسية');
  });
  it('opens the unit of a camp with one unit, and the camp when it has several or none', () => {
    expect(openOnClick(['a'])).toBe('unit');
    expect(openOnClick(['a', 'b'])).toBe('site');
    expect(openOnClick([])).toBe('site');
    expect(openOnClick(null)).toBe('wait');
  });
});
