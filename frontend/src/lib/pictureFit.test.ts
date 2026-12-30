import { describe, expect, it } from 'vitest';
import { fitOf, turnOf } from './pictureFit';

const a = { x: 100, y: 500, lat: 24.4, lng: 54.3 };
const b = { x: 500, y: 100, lat: 24.4 + 4000 / 111132, lng: 54.3 + 4000 / (111320 * Math.cos((24.418 * Math.PI) / 180)) };

describe('pictureFit', () => {
  it('returns the two known spots, and the middle between them', () => {
    const f = fitOf(a, b)!;
    expect(f.at(a).lat).toBeCloseTo(a.lat, 8);
    expect(f.at(b).lat).toBeCloseTo(b.lat, 6);
    expect(f.at(b).lng).toBeCloseTo(b.lng, 5);
    expect(f.at({ x: 300, y: 300 }).lat).toBeCloseTo((a.lat + b.lat) / 2, 5);
    // straight up on the paper is north on the ground
    expect(f.at({ x: 100, y: 100 }).lng).toBeCloseTo(a.lng, 4);
    expect(f.at({ x: 100, y: 100 }).lat).toBeGreaterThan(a.lat);
  });
  it('goes back from a position to its spot', () => {
    const f = fitOf(a, b)!;
    const s = f.spot(f.at({ x: 222, y: 333 }));
    expect(s.x).toBeCloseTo(222, 4);
    expect(s.y).toBeCloseTo(333, 4);
  });
  it('refuses two spots on top of each other, and tells a turned picture', () => {
    expect(fitOf(a, { ...b, x: 105, y: 498 })).toBeNull();
    expect(turnOf(a, b)).toBeLessThan(1);
    expect(turnOf(a, { ...a, x: 500, y: 100, lat: 24.3, lng: 54.2 })).toBeGreaterThan(170);
  });
});
