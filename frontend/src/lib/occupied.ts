import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { GeoJsonGeometry, Separation, SiteGeometry, StationingRecord } from '../api/types';
import { pointInRing, ringsIntersect, type Ring } from './footprint';
import { partsOf } from './siteGeometry';
import type { RefSite } from './sitesLayer';

/**
 * OCCUPIED GROUND while the new site is placed (owner correction of 5 Nov 2026, item 4): the sites where units OTHER than
 * the moving ones are stationed now (the register this person may read). A site where only moving units are stationed
 * is not occupied for this request. Immediate feedback only, on a drop — the server's occupancy check still decides.
 */
export type OccupiedSite = {
  siteId: string; name: string; units: string[]; geometry: GeoJsonGeometry | null; lat: number | null; lng: number | null;
  /** AREA: another unit's deployment area in force — occupied for a deployment area, not for a camp (owner, 29 Nov 2026; ADR-125). */
  kind?: 'SITE' | 'AREA';
  /** Where on it the moving units may be: the parts given to them (ADR-148). */
  free?: GeoJsonGeometry[];
  /** The land of the unit they are attached to: allowed, with that unit's approval. */
  host?: boolean;
  /** Held by another unit's sent request (ADR-149): PENDING before its decision, APPROVED until it takes effect. */
  pending?: 'PENDING' | 'APPROVED' | null;
  /** In the same camp as these units, or their host's land: no separation distance is kept from it. */
  same?: boolean;
};

/** What the step being drawn may not overlap: a camp only other camps; a deployment area camps and other units' areas. */
export const occupiedFor = (occupied: OccupiedSite[], drawing: 'site' | 'area'): OccupiedSite[] =>
  drawing === 'area' ? occupied : occupied.filter((o) => o.kind !== 'AREA');

export function occupiedSites(current: StationingRecord[], sites: RefSite[], moving: string[]): OccupiedSite[] {
  const stay = new Set(moving);
  const bySite = new Map<string, StationingRecord[]>();
  for (const c of current) bySite.set(c.siteId, [...(bySite.get(c.siteId) ?? []), c]);
  const out: OccupiedSite[] = [];
  for (const [siteId, recs] of bySite) {
    const others = recs.filter((r) => !stay.has(r.orgId));
    if (others.length === 0) continue;
    const ref = sites.find((s) => s.siteId === siteId);
    const g = recs.find((r) => r.siteGeometry)?.siteGeometry ?? ref?.geometry ?? null;
    const pt = g?.type === 'Point' ? (g.coordinates as number[]) : null;
    out.push({
      siteId,
      name: ref?.name ?? recs[0].siteName,
      units: [...new Set(others.map((r) => r.orgName))],
      geometry: g && g.type !== 'Point' ? g : null,
      lat: pt ? pt[1] : (ref?.lat ?? null),
      lng: pt ? pt[0] : (ref?.lng ?? null),
    });
  }
  return out;
}

/** How occupied ground is named on the map and in the warnings: its number only, never a unit (owner, 29 Nov 2026). */
/** An older code with Latin letters is shown by its digits only: no English on the screens (ADR-169). */
const campNamed = (word: string, number: string) => {
  const n = /[A-Za-z]/.test(number) ? number.replace(/\D+/g, ' ').trim().replace(/ /g, '-') : number;
  return n ? word + ' رقم ' + n : word;
};
export const occupiedLabel = (number: string) => campNamed('منطقة التمركز', number);
/** Another unit's deployment area, by its kind and the number of its camp (as the server names it). */
export const occupiedAreaLabel = (number: string, role?: string | null) =>
  (role === 'ALTERNATIVE' ? 'منطقة الانتشار الفرعية' : 'منطقة الانتشار الرئيسية') + campNamed(' لمنطقة التمركز', number);

/** Ground held by a sent request: what it is and the request's number, never the unit (as the server names it). */
export const reservedLabel = (number: string, role?: string | null, pending?: string | null) =>
  (role === 'ALTERNATIVE' ? 'منطقة الانتشار الفرعية' : role === 'PRIMARY' ? 'منطقة الانتشار الرئيسية' : 'الموقع') + ' في الطلب ' + number + (pending === 'APPROVED' ? ' (محجوزة)' : ' (قيد الاعتماد)');

/**
 * OCCUPIED GROUND FROM THE SERVER (owner, 29 Nov 2026; ADR-113): every unit's approved camp, also those outside what this
 * person may read — a unit-level requester sees them in red in their registered shape (a circle stays a circle), named by
 * number only. {@code moving} are the requesting units (their own camp is free for them). Empty while {@code enabled} is false.
 */
export function useOccupiedGround(moving: string[], enabled = true): OccupiedSite[] {
  const [list, setList] = useState<OccupiedSite[]>([]);
  const key = [...moving].sort().join(',');
  useEffect(() => {
    if (!enabled) {
      setList([]);
      return;
    }
    let live = true;
    api
      .occupiedGround(key ? key.split(',') : [])
      .then((rows) => live && setList(rows.map(fromServer)))
      .catch(() => live && setList([]));
    return () => {
      live = false;
    };
  }, [key, enabled]);
  return list;
}

export function fromServer(r: { siteId: string; number: string; geometry: GeoJsonGeometry | null; kind?: string | null; role?: string | null; free?: GeoJsonGeometry[]; host?: boolean; pending?: OccupiedSite['pending']; same?: boolean }): OccupiedSite {
  const pt = r.geometry?.type === 'Point' ? (r.geometry.coordinates as number[]) : null;
  const area = r.kind === 'AREA';
  return {
    siteId: r.siteId,
    kind: area ? 'AREA' : 'SITE',
    free: r.free ?? [],
    host: !!r.host,
    pending: r.pending ?? null,
    same: !!r.same,
    name: r.pending ? reservedLabel(r.number, r.role, r.pending) : area ? occupiedAreaLabel(r.number, r.role) : occupiedLabel(r.number),
    units: [],
    geometry: r.geometry && r.geometry.type !== 'Point' ? r.geometry : null,
    lat: pt ? pt[1] : null,
    lng: pt ? pt[0] : null,
  };
}

const rings = (g: GeoJsonGeometry | SiteGeometry): Ring[] =>
  g.type === 'Polygon' || g.type === 'MultiPolygon' ? partsOf(g as SiteGeometry).map((p) => p[0]) : [];

/** The occupied sites the proposed geometry overlaps: a boundary sharing area, or a marker inside the proposed site. */
export function overlapsOccupied(proposed: SiteGeometry | null, occupied: OccupiedSite[]): OccupiedSite[] {
  if (!proposed) return [];
  const mine = rings(proposed);
  // wholly inside a part given to these units: every corner in it and no side crossing out of it
  const inside = (g: GeoJsonGeometry) => rings(g).some((r) => mine.every((m) => m.every((p) => pointInRing(p, r) || r.some((q) => Math.abs(q.lat - p.lat) < 2e-7 && Math.abs(q.lng - p.lng) < 2e-7))));
  return occupied.filter((o) => !o.host && !o.free?.some(inside)).filter((o) =>
    o.geometry
      ? rings(o.geometry).some((r) => mine.some((m) => ringsIntersect(m, r)))
      : o.lat != null && o.lng != null && mine.some((m) => pointInRing({ lat: o.lat!, lng: o.lng! }, m)),
  );
}

type LL = { lat: number; lng: number };
export type NearGround = { name: string; distanceM: number; level: 'OK' | 'WARN' | 'BLOCK'; from: LL; to: LL };

/**
 * «أقرب منطقة»: from the edge of the shape being placed to the edge of the nearest other ground (ADR-149), on a drop. A flat
 * plane around the shape is exact to well under one per cent at these distances; the server measures again on the ellipsoid.
 * Null when there is none, or the shape lies on one (that is shown as occupied ground).
 */
export function nearestGround(proposed: SiteGeometry | null, occupied: OccupiedSite[], limits?: Separation | null): NearGround | null {
  if (!proposed) return null;
  const mine = rings(proposed);
  const at = mine[0]?.[0];
  if (!at || overlapsOccupied(proposed, occupied).length) return null;
  const kx = 111_320 * Math.cos((at.lat * Math.PI) / 180), ky = 110_900;
  const xy = (p: LL): [number, number] => [(p.lng - at.lng) * kx, (p.lat - at.lat) * ky];
  const ll = ([x, y]: [number, number]): LL => ({ lat: at.lat + y / ky, lng: at.lng + x / kx });
  // the nearest point of a segment to a point
  const foot = (p: [number, number], a: [number, number], b: [number, number]): [number, number] => {
    const dx = b[0] - a[0], dy = b[1] - a[1], l2 = dx * dx + dy * dy;
    const t = l2 === 0 ? 0 : Math.max(0, Math.min(1, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / l2));
    return [a[0] + t * dx, a[1] + t * dy];
  };
  const m = mine.map((r) => r.map(xy));
  let best: { d: number; o: OccupiedSite; a: [number, number]; b: [number, number] } | null = null;
  const look = (d: number, o: OccupiedSite, a: [number, number], b: [number, number]) => {
    if (!best || d < best.d) best = { d, o, a, b };
  };
  for (const o of occupied) {
    if (o.same || o.host || o.free?.length) continue;
    const theirs = o.geometry ? rings(o.geometry).map((r) => r.map(xy)) : o.lat != null && o.lng != null ? [[xy({ lat: o.lat, lng: o.lng })]] : [];
    // two shapes apart are nearest at a corner of one of them
    for (const r of m) for (const s of theirs) {
      r.forEach((p, i) => s.forEach((q, j) => {
        const onS = foot(p, q, s[(j + 1) % s.length]);
        look(Math.hypot(p[0] - onS[0], p[1] - onS[1]), o, p, onS);
        const onR = foot(q, p, r[(i + 1) % r.length]);
        look(Math.hypot(q[0] - onR[0], q[1] - onR[1]), o, onR, q);
      }));
    }
  }
  if (!best) return null;
  const b = best as { d: number; o: OccupiedSite; a: [number, number]; b: [number, number] };
  const level = limits?.blockM != null && b.d < limits.blockM ? 'BLOCK' : limits?.warnM != null && b.d < limits.warnM ? 'WARN' : 'OK';
  return { name: b.o.name, distanceM: b.d, level, from: ll(b.a), to: ll(b.b) };
}

/** A distance as people read it. */
export const metres = (m: number) => (m < 1000 ? Math.round(m).toLocaleString('ar-AE') + ' م' : (m / 1000).toLocaleString('ar-AE', { maximumFractionDigits: 2 }) + ' كم');

export const nearText = (n: NearGround) =>
  (n.level === 'BLOCK' ? '✗ أقرب من مسافة الأمان — ' : n.level === 'WARN' ? '! ضمن مسافة التنبيه، يقررها المعتمد النهائي — ' : '') + 'أقرب منطقة: ' + n.name + '، تبعد ' + metres(n.distanceM);

/** The line to the nearest ground, with its length. */
export const nearFeatures = (n: NearGround | null): GeoJSON.Feature[] => (n
  ? [
      { type: 'Feature', geometry: { type: 'LineString', coordinates: [[n.from.lng, n.from.lat], [n.to.lng, n.to.lat]] }, properties: { role: 'OCC_NEAR', level: n.level, name: metres(n.distanceM) } },
      ...[n.from, n.to].map((p): GeoJSON.Feature => ({ type: 'Feature', geometry: { type: 'Point', coordinates: [p.lng, p.lat] }, properties: { role: 'OCC_NEAR_END', level: n.level } })),
    ]
  : []);

/** The land of the units' host that the shape is on: allowed there, with the host's approval added to the route (ADR-148). */
export function onHostLand(proposed: SiteGeometry | null, occupied: OccupiedSite[]): boolean {
  if (!proposed) return false;
  const hosts = occupied.filter((o) => o.host).map((o) => ({ ...o, host: false }));
  return hosts.length > 0 && overlapsOccupied(proposed, hosts).length > 0;
}
export const HOST_NOTE = 'على أرض الوحدة الملحق بها: تُضاف موافقتها إلى مسار الطلب';

/** The occupied ground a single point falls on: inside a boundary, or on a marker's own spot (a few metres). */
export function pointOnOccupied(p: { lat: number; lng: number }, occupied: OccupiedSite[]): OccupiedSite[] {
  return occupied.filter((o) =>
    o.geometry
      ? rings(o.geometry).some((r) => pointInRing(p, r))
      : o.lat != null && o.lng != null && Math.abs(o.lat - p.lat) < 5e-5 && Math.abs(o.lng - p.lng) < 5e-5,
  );
}

/** The occupied sites as map features: a boundary (red hatch and outline) or a red marker, each with its label; another unit's
 *  deployment area in a colour of its own (OCC_AREA). */
export function occupiedFeatures(occupied: OccupiedSite[]): GeoJSON.FeatureCollection {
  return {
    type: 'FeatureCollection',
    features: occupied.flatMap((o): GeoJSON.Feature[] =>
      o.geometry
        ? [
            { type: 'Feature', geometry: o.geometry as GeoJSON.Polygon | GeoJSON.MultiPolygon, properties: { role: o.host ? 'OCC_HOST' : o.pending ? 'OCC_PENDING' : o.kind === 'AREA' ? 'OCC_AREA' : 'OCC_SITE', name: o.host ? o.name + ' — أرض الوحدة الملحق بها' : o.name } },
            ...(o.free ?? []).map((g): GeoJSON.Feature => ({ type: 'Feature', geometry: g as GeoJSON.Polygon, properties: { role: 'OCC_FREE', name: 'الجزء المخصص للوحدة' } })),
          ]
        : o.lat != null && o.lng != null
          ? [{ type: 'Feature', geometry: { type: 'Point', coordinates: [o.lng, o.lat] }, properties: { role: 'OCC_MARKER', name: o.name } }]
          : [],
    ),
  };
}
