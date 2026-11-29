import { describe, expect, it } from 'vitest';
import { fromServer, occupiedFeatures, occupiedFor, overlapsOccupied, pointOnOccupied } from './occupied';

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
  // ADR-125 (owner, 29 Nov 2026): another unit's deployment area is occupied for a deployment area, in its own colour
  it('names another unit’s deployment area by kind and camp, and binds only areas', () => {
    const camp = fromServer({ siteId: 's1', number: '17', geometry: circle });
    const area = fromServer({ siteId: 's1', number: '17', geometry: circle, kind: 'AREA', role: 'ALTERNATIVE' });
    expect(area.name).toBe('منطقة الانتشار الفرعية لمنطقة التمركز رقم 17');
    expect(occupiedFeatures([area]).features[0].properties?.role).toBe('OCC_AREA');
    expect(occupiedFor([camp, area], 'site')).toEqual([camp]);
    expect(occupiedFor([camp, area], 'area')).toEqual([camp, area]);
    const square = { type: 'Polygon' as const, coordinates: [[[54.995, 24.995], [55.005, 24.995], [55.005, 25.005], [54.995, 25.005], [54.995, 24.995]]] };
    expect(overlapsOccupied(square as never, occupiedFor([area], 'site'))).toEqual([]);
    expect(overlapsOccupied(square as never, occupiedFor([area], 'area'))).toEqual([area]);
  });
  it('finds the occupied ground a clicked point falls on', () => {
    const camp = fromServer({ siteId: 's1', number: '17', geometry: circle });
    expect(pointOnOccupied({ lat: 25, lng: 55 }, [camp])).toEqual([camp]);
    expect(pointOnOccupied({ lat: 25.5, lng: 55.5 }, [camp])).toEqual([]);
  });
});
