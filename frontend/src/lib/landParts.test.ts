import { describe, expect, it } from 'vitest';
import { areaM2, toPolygon } from './footprint';
import { distanceM } from './geo';
import { afterCut, dragged, firstSize, giveTo, nextFree, sides, sized, type CutPiece } from './landParts';

const at = { lat: 23.5, lng: 54.2 };
const g = toPolygon(sized('SQUARE', at, 100, 0)!);
const piece = (unit: string | null): CutPiece => ({ geometry: g, areaM2: 100, at: [0, 0], unit, shape: 'POLYGON' });
const made = (from: number, areaM2: number) => ({ from, geometry: g, areaM2, at: [0, 0] as [number, number] });

describe('cutting a land into pieces', () => {
  it('keeps the unit of an untouched piece, and of a cut one on its largest part', () => {
    const r = afterCut([piece('a'), piece('b')], { pieces: [made(0, 30), made(0, 70), made(1, 100)] }, null);
    expect(r.map((p) => p.unit)).toEqual([null, 'a', 'b']);
  });
  it('names the shape that was drawn, not the land left around it', () => {
    expect(afterCut([piece(null)], { pieces: [made(0, 20), made(0, 80)] }, 'CIRCLE').map((p) => p.shape)).toEqual(['CIRCLE', 'POLYGON']);
  });
  it('gives a unit one piece, and goes on to the next one without a unit', () => {
    const p = giveTo([piece('a'), piece(null), piece(null)], 1, 'a');
    expect(p.map((x) => x.unit)).toEqual([null, 'a', null]);
    expect(nextFree(p, 1)).toBe(2);
    expect(nextFree(p, 2)).toBe(0);
    expect(nextFree([piece('a')], 0)).toBeNull();
  });
});

describe('a shape on the land', () => {
  it('has the size that was typed', () => {
    expect(areaM2(sized('SQUARE', at, 100, 0)!)).toBeCloseTo(10_000, -2);
    expect(areaM2(sized('RECT', at, 100, 60)!)).toBeCloseTo(6_000, -2);
    expect(areaM2(sized('CIRCLE', at, 100, 0)!)).toBeCloseTo(7_854, -2);
    expect(sized('RECT', at, 100, 0)).toBeNull();
  });
  it('follows the hand: a square stays square, a circle opens from its middle', () => {
    const s = dragged('SQUARE', at, { lat: at.lat + 0.001, lng: at.lng - 0.0002 })!;
    expect(distanceM(s[0], s[1])).toBeCloseTo(distanceM(s[1], s[2]), 0);
    expect(dragged('CIRCLE', at, at)).toBeNull();
    expect(dragged('RECT', at, { lat: at.lat, lng: 54.3 })).toBeNull();
  });
  it('writes a length on straight sides only', () => {
    expect(sides(sized('RECT', at, 100, 60)!).map((x) => Math.round(x.metres))).toEqual([100, 60, 100, 60]);
    expect(sides(sized('CIRCLE', at, 100, 0)!)).toEqual([]);
  });
  it('starts at a size that fits the land', () => {
    expect(firstSize(sized('SQUARE', at, 900, 0)!)).toBe(300);
  });
});
