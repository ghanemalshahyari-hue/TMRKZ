import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { GeoJsonGeometry, SiteGeometry, StationingRecord } from '../api/types';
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
export const occupiedLabel = (number: string) => 'منطقة التمركز رقم ' + number;
/** Another unit's deployment area, by its kind and the number of its camp (as the server names it). */
export const occupiedAreaLabel = (number: string, role?: string | null) =>
  (role === 'ALTERNATIVE' ? 'منطقة الانتشار الفرعية' : 'منطقة الانتشار الرئيسية') + ' لمنطقة التمركز رقم ' + number;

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

export function fromServer(r: { siteId: string; number: string; geometry: GeoJsonGeometry | null; kind?: string | null; role?: string | null }): OccupiedSite {
  const pt = r.geometry?.type === 'Point' ? (r.geometry.coordinates as number[]) : null;
  const area = r.kind === 'AREA';
  return {
    siteId: r.siteId,
    kind: area ? 'AREA' : 'SITE',
    name: area ? occupiedAreaLabel(r.number, r.role) : occupiedLabel(r.number),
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
  return occupied.filter((o) =>
    o.geometry
      ? rings(o.geometry).some((r) => mine.some((m) => ringsIntersect(m, r)))
      : o.lat != null && o.lng != null && mine.some((m) => pointInRing({ lat: o.lat!, lng: o.lng! }, m)),
  );
}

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
        ? [{ type: 'Feature', geometry: o.geometry as GeoJSON.Polygon | GeoJSON.MultiPolygon, properties: { role: o.kind === 'AREA' ? 'OCC_AREA' : 'OCC_SITE', name: o.name } }]
        : o.lat != null && o.lng != null
          ? [{ type: 'Feature', geometry: { type: 'Point', coordinates: [o.lng, o.lat] }, properties: { role: 'OCC_MARKER', name: o.name } }]
          : [],
    ),
  };
}
