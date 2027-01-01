/** Padding that keeps what is framed on a map out from under the panels floating over it (ADR-175). */
export interface Box { left: number; top: number; right: number; bottom: number }
const GAP = 48;

export function mapRoom(map: Box, panels: Box[]): Box {
  const w = map.right - map.left;
  const h = map.bottom - map.top;
  const pad: Box = { left: GAP, top: GAP, right: GAP, bottom: GAP };
  for (const p of panels) {
    const pw = Math.min(p.right, map.right) - Math.max(p.left, map.left);
    const ph = Math.min(p.bottom, map.bottom) - Math.max(p.top, map.top);
    if (pw <= 0 || ph <= 0) continue;
    if (pw > w * 0.6) {
      // across the map (a phone): it takes from the top or from the bottom
      if ((p.top + p.bottom) / 2 < (map.top + map.bottom) / 2) pad.top = Math.max(pad.top, p.bottom - map.top + GAP);
      else pad.bottom = Math.max(pad.bottom, map.bottom - p.top + GAP);
    } else if ((p.left + p.right) / 2 < (map.left + map.right) / 2) pad.left = Math.max(pad.left, p.right - map.left + GAP);
    else pad.right = Math.max(pad.right, map.right - p.left + GAP);
  }
  // never more than three quarters of the map, or nothing could be framed
  const fit = (a: number, b: number, size: number) => {
    const k = Math.min(1, (size * 0.75) / (a + b));
    return [Math.round(a * k), Math.round(b * k)];
  };
  [pad.left, pad.right] = fit(pad.left, pad.right, w);
  [pad.top, pad.bottom] = fit(pad.top, pad.bottom, h);
  return pad;
}
