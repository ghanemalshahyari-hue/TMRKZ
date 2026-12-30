import { describe, expect, it } from 'vitest';
import type { SiteGeometry } from '../api/types';
import { fromServer, nearestGround, nearFeatures, occupiedFeatures, onHostLand } from './occupied';

const KX = 111_320 * Math.cos((24 * Math.PI) / 180), KY = 110_900;
/** A square of a side in metres, its centre so many metres east and north of 24 N, 54 E. */
const square = (x: number, y: number, side: number) => {
  const p = (dx: number, dy: number) => [54 + (x + dx * side / 2) / KX, 24 + (y + dy * side / 2) / KY];
  return { type: 'Polygon', coordinates: [[p(-1, -1), p(1, -1), p(1, 1), p(-1, 1), p(-1, -1)]] } as unknown as SiteGeometry;
};
const row = (number: string, geometry: SiteGeometry, more = {}) => fromServer({ siteId: number, number, geometry: geometry as never, kind: 'SITE', ...more });

describe('nearest ground, edge to edge (ADR-149)', () => {
  const mine = square(0, 0, 200);
  it('measures from edge to edge, not centre to centre, and names the nearest', () => {
    const n = nearestGround(mine, [row('9', square(5000, 0, 200)), row('4', square(1200, 0, 200))])!;
    expect(n.distanceM).toBeGreaterThan(990);
    expect(n.distanceM).toBeLessThan(1010);
    expect(n.name).toBe('منطقة التمركز رقم 4');
    expect(n.level).toBe('OK');
  });
  it('measures to a side when no corner is nearest', () => {
    // a wide wall north of the shape: the nearest point is in the middle of its side
    // side against side: nothing between them
    expect(nearestGround(square(0, 0, 200), [row('1', square(300, 2100, 4000))])!.distanceM).toBeLessThan(0.01);
    const far = nearestGround(square(0, 0, 100), [row('1', square(300, 2100, 4000))])!;
    expect(far.distanceM).toBeGreaterThan(48);
    expect(far.distanceM).toBeLessThan(52);
  });
  it('gives the policy verdict: refused, warned, or fine', () => {
    const occ = [row('4', square(1200, 0, 200))];
    expect(nearestGround(mine, occ, { blockM: 1500, warnM: 2000 })!.level).toBe('BLOCK');
    expect(nearestGround(mine, occ, { blockM: 500, warnM: 2000 })!.level).toBe('WARN');
    expect(nearestGround(mine, occ, { blockM: null, warnM: null })!.level).toBe('OK');
  });
  it('leaves out the same camp and the host land, and names a reserved place by its request', () => {
    const n = nearestGround(mine, [row('1', square(400, 0, 100), { same: true }), row('2', square(-400, 0, 100), { host: true }), row('2026-7', square(0, 2000, 200), { pending: 'PENDING' })])!;
    expect(n.name).toBe('الموقع في الطلب 2026-7 (قيد الاعتماد)');
    expect(nearFeatures(n).map((f) => f.geometry.type)).toEqual(['LineString', 'Point', 'Point']);
    expect(nearFeatures(null)).toEqual([]);
  });
  it('says when the shape is on the host land and draws each kind in its own role', () => {
    const host = row('2', square(0, 0, 3000), { host: true, free: [square(500, 500, 400)] });
    expect(onHostLand(mine, [host])).toBe(true);
    expect(onHostLand(mine, [{ ...host, host: false }])).toBe(false);
    expect(occupiedFeatures([host, row('3', square(9000, 0, 100), { pending: 'PENDING' })]).features.map((f) => f.properties!.role)).toEqual(['OCC_HOST', 'OCC_FREE', 'OCC_PENDING']);
  });
});
