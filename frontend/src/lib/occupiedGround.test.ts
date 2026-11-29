import { describe, expect, it } from 'vitest';
import { fromServer, occupiedFeatures } from './occupied';

// ADR-113 (owner, 29 Nov 2026): occupied ground is named by its number only and keeps its registered shape
describe('occupied ground from the server', () => {
  const circle = { type: 'Polygon' as const, coordinates: [Array.from({ length: 33 }, (_, i) => [55 + 0.01 * Math.cos((i * Math.PI) / 16), 25 + 0.01 * Math.sin((i * Math.PI) / 16)])] };
  it('keeps the shape and labels it by number, without a unit', () => {
    const o = fromServer({ siteId: 's1', number: '17', geometry: circle });
    expect(o.name).toBe('منطقة التمركز رقم 17');
    expect(o.units).toEqual([]);
    const f = occupiedFeatures([o]).features[0];
    expect(f.geometry).toEqual(circle);
    expect(f.properties).toEqual({ role: 'OCC_SITE', name: 'منطقة التمركز رقم 17' });
  });
  it('draws a site with only a marker as a red point', () => {
    const o = fromServer({ siteId: 's2', number: '4', geometry: { type: 'Point' as const, coordinates: [55.1, 25.2] } });
    expect(occupiedFeatures([o]).features[0].properties?.role).toBe('OCC_MARKER');
    expect([o.lng, o.lat]).toEqual([55.1, 25.2]);
  });
});
