/**
 * Places a map picture that carries no written coordinates (ADR-147): the person points at two spots of it whose coordinates
 * they know, and every other click on the picture then has a position. The program never guesses where a picture lies.
 */
export type Spot = { x: number; y: number };
export type LatLng = { lat: number; lng: number };
export type Anchor = Spot & LatLng;
export type Fit = { at: (p: Spot) => LatLng; spot: (p: LatLng) => Spot };

const M_LAT = 111_132;
const mLng = (lat: number) => 111_320 * Math.cos((lat * Math.PI) / 180);

/** Turned, scaled and moved, never stretched: right for a map printed at one scale. Null while the two spots are too near. */
export function fitOf(a: Anchor, b: Anchor): Fit | null {
  const kx = mLng((a.lat + b.lat) / 2);
  // metres east and north of the first spot; the picture's y grows downwards
  const ex = (b.lng - a.lng) * kx;
  const ny = (b.lat - a.lat) * M_LAT;
  const px = b.x - a.x;
  const py = -(b.y - a.y);
  const p2 = px * px + py * py;
  const m2 = ex * ex + ny * ny;
  if (p2 < 400 || m2 < 100) return null;
  const re = (ex * px + ny * py) / p2;
  const im = (ny * px - ex * py) / p2;
  const k2 = re * re + im * im;
  return {
    at: (p) => {
      const dx = p.x - a.x;
      const dy = -(p.y - a.y);
      return { lng: a.lng + (re * dx - im * dy) / kx, lat: a.lat + (im * dx + re * dy) / M_LAT };
    },
    spot: (q) => {
      const e = (q.lng - a.lng) * kx;
      const n = (q.lat - a.lat) * M_LAT;
      return { x: a.x + (re * e + im * n) / k2, y: a.y - (re * n - im * e) / k2 };
    },
  };
}

/** How far the picture is turned from north, clockwise, in degrees: a large one is a sign the two spots were exchanged. */
export function turnOf(a: Anchor, b: Anchor): number {
  const ground = Math.atan2((b.lng - a.lng) * mLng((a.lat + b.lat) / 2), (b.lat - a.lat) * M_LAT);
  const paper = Math.atan2(b.x - a.x, -(b.y - a.y));
  const d = ((ground - paper) * 180) / Math.PI;
  return Math.abs(((d + 540) % 360) - 180);
}
