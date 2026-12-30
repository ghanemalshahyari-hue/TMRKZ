import type { GeoJsonGeometry } from '../api/types';
import type { Ring } from './footprint';
import { destination, distanceM, type LatLng } from './geo';

export type PartShape = 'SQUARE' | 'RECT' | 'CIRCLE';
export const PART_SHAPES: [PartShape, string][] = [['SQUARE', 'مربع'], ['RECT', 'مستطيل'], ['CIRCLE', 'دائرة']];
export type UnitRef = { id: string; name: string };
export type LandPart = {
  id: string;
  parentId: string | null;
  siteId: string;
  areaId: string | null;
  site: string;
  siteCode: string;
  role: 'PRIMARY' | 'ALTERNATIVE' | null;
  unit: UnitRef;
  owner: UnitRef;
  geometry: GeoJsonGeometry;
  areaM2: number;
  shape: PartShape | 'POLYGON';
  note: string | null;
  since: string;
  /** The attachment it rested on ended; it waits for the owner's decision. */
  loose: boolean;
  stationed: boolean;
  partCode: string | null;
  request: { id: string; number: string; state: string } | null;
  canEnd: boolean;
  canDivide: boolean;
  canRequest: boolean;
};
export type Ground = { siteId?: string; areaId?: string; partId?: string };
export type LandView = {
  label: string;
  siteId: string;
  areaId: string | null;
  partId: string | null;
  owner: UnitRef;
  geometry: GeoJsonGeometry | null;
  gap: number | null;
  mayGap: boolean;
  parts: LandPart[];
  units: { id: string; name: string; parent: string | null; attached: boolean; stationed: boolean }[];
};
export type UnitLand = { received: LandPart[]; given: LandPart[]; grounds: ({ label: string } & Ground)[] };

/** One piece of the cut land, not saved yet: its place, its size, and the unit it is for (none: it stays with the owner). */
export type CutPiece = { geometry: GeoJsonGeometry; areaM2: number; at: [number, number]; unit: string | null; shape: PartShape | 'POLYGON' };
export type CutResult = { pieces: { from: number; geometry: GeoJsonGeometry; areaM2: number; at: [number, number] }[] };
export type CutInput = { ground: Ground; pieces?: GeoJsonGeometry[]; line?: [number, number][]; equal?: number; target?: number; shape?: GeoJsonGeometry };

/** The pieces after a cut: one that was not touched keeps its unit; of one that was cut, the largest keeps it. */
export function afterCut(before: CutPiece[], r: CutResult, shape: PartShape | null): CutPiece[] {
  const largest = new Map<number, number>();
  r.pieces.forEach((p, i) => {
    const l = largest.get(p.from);
    if (l === undefined || p.areaM2 > r.pieces[l].areaM2) largest.set(p.from, i);
  });
  const seen = new Set<number>();
  return r.pieces.map((p, i) => {
    const old = before[p.from];
    const cut = r.pieces.filter((x) => x.from === p.from).length > 1;
    const first = !seen.has(p.from);
    seen.add(p.from);
    return { geometry: p.geometry, areaM2: p.areaM2, at: p.at, unit: old && largest.get(p.from) === i ? old.unit : null, shape: cut ? (shape && first ? shape : 'POLYGON') : (old?.shape ?? 'POLYGON') };
  });
}

/** A unit takes one piece at a time: given another, it leaves the first. */
export const giveTo = (pieces: CutPiece[], at: number, unit: string | null): CutPiece[] =>
  pieces.map((p, i) => (i === at ? { ...p, unit } : unit && p.unit === unit ? { ...p, unit: null } : p));

/** The piece to give next: the first one after this that has no unit. */
export function nextFree(pieces: CutPiece[], after: number): number | null {
  for (let k = 1; k <= pieces.length; k++) {
    const i = (after + k) % pieces.length;
    if (!pieces[i].unit) return i;
  }
  return null;
}

/** Colours of the pieces: far apart on the light and the dark map, and never the red of a refusal. */
export const PIECE_COLOURS = ['#0f7b6c', '#b8651b', '#5b4bb5', '#2f6db0', '#8a6d1a', '#a03e6f', '#3f7d3a', '#6b4a35'];

/** A rectangle from one corner to the other, along north; or a circle from its middle to its edge. */
export function dragged(shape: PartShape, a: LatLng, b: LatLng): Ring | null {
  if (shape === 'CIRCLE') return circleRing(a, distanceM(a, b));
  let [lat, lng] = [b.lat, b.lng];
  if (shape === 'SQUARE') {
    const cos = Math.cos((a.lat * Math.PI) / 180);
    const side = Math.max(Math.abs(b.lat - a.lat), Math.abs(b.lng - a.lng) * cos);
    lat = a.lat + side * (b.lat < a.lat ? -1 : 1);
    lng = a.lng + (side / cos) * (b.lng < a.lng ? -1 : 1);
  }
  if (Math.abs(lat - a.lat) < 1e-9 || Math.abs(lng - a.lng) < 1e-9) return null;
  return [a, { lat: a.lat, lng }, { lat, lng }, { lat, lng: a.lng }];
}

/** The same shapes at a typed size, their middle where the person pressed. */
export function sized(shape: PartShape, at: LatLng, width: number, length: number): Ring | null {
  if (!(width > 0 && (shape !== 'RECT' || length > 0))) return null;
  if (shape === 'CIRCLE') return circleRing(at, width / 2);
  const w = width / 2;
  const l = (shape === 'SQUARE' ? width : length) / 2;
  return [[-w, l], [w, l], [w, -l], [-w, -l]].map(([x, y]) => destination(at, (Math.atan2(x, y) * 180) / Math.PI, Math.hypot(x, y)));
}

const circleRing = (at: LatLng, r: number): Ring | null => (r > 0 ? Array.from({ length: 48 }, (_, i) => destination(at, (i * 360) / 48, r)) : null);

/** The sides worth writing a length on: straight ones, not the many short ones of a circle. */
export function sides(ring: Ring): { at: LatLng; metres: number }[] {
  if (ring.length > 12) return [];
  const around = ring.reduce((t, p, i) => t + distanceM(p, ring[(i + 1) % ring.length]), 0);
  return ring.flatMap((p, i) => {
    const q = ring[(i + 1) % ring.length];
    const metres = distanceM(p, q);
    return metres > around / 24 ? [{ at: { lat: (p.lat + q.lat) / 2, lng: (p.lng + q.lng) / 2 }, metres }] : [];
  });
}

/** A first size that fits the land: a third of its smaller side, in round metres. It has no place until the person clicks. */
export function firstSize(land: Ring): number {
  const lat = land.map((p) => p.lat);
  const lng = land.map((p) => p.lng);
  const high = (Math.max(...lat) - Math.min(...lat)) * 111_132;
  const wide = (Math.max(...lng) - Math.min(...lng)) * 111_320 * Math.cos((lat[0] * Math.PI) / 180);
  const third = Math.min(high, wide) / 3;
  return Math.max(10, third >= 100 ? Math.round(third / 50) * 50 : Math.round(third / 5) * 5);
}

/** What became of the piece, in one line. */
export const GIVEN_TEXT: Record<string, string> = {
  STATIONED: 'حُفظ الجزء، وصار التمركز الرسمي للوحدة.',
  AREA: 'حُفظ الجزء، وصار منطقة انتشار للوحدة.',
  REQUEST_NEEDED: 'حُفظ الجزء. للوحدة تمركز حالي، فتنتقل إليه بطلب إعادة تمركز يبدأ من بطاقتها.',
  RECORDED: 'حُفظ الجزء، وأُبلغت الوحدة.',
};
