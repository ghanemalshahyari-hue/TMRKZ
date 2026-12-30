import { useEffect, useSyncExternalStore } from 'react';
import type { GeoJSONSource, Map as MlMap } from 'maplibre-gl';
import { api, type LandInside } from '../../../api/client';

/**
 * «المباني والطرق» (owner, 30 Dec 2026; ADR-157): what the open map data records inside an area. Whoever asks (a page for the shape
 * being drawn, the button on the map) puts the answer here under its own key, and every map on the page draws what is here.
 */
export type LandShapes = NonNullable<LandInside['shapes']>;
const EMPTY: LandShapes = { type: 'FeatureCollection', features: [] };
const SOURCE = 'land-inside';
const listeners = new Set<() => void>();
const held = new Map<string, LandShapes>();
let shapes: LandShapes = EMPTY;
let ready = false;
let asked = 0;

const tell = () => listeners.forEach((l) => l());
const subscribe = (l: () => void) => (listeners.add(l), () => void listeners.delete(l));

export function showLand(key: string, s: LandShapes | null): void {
  if (s ? held.get(key) === s : !held.has(key)) return;
  if (s) held.set(key, s);
  else held.delete(key);
  shapes = held.size ? { type: 'FeatureCollection', features: [...held.values()].flatMap((x) => x.features) } : EMPTY;
  tell();
}

export const useLandShapes = (): LandShapes => useSyncExternalStore(subscribe, () => shapes, () => shapes);

export function refreshLand(): Promise<void> {
  asked = Date.now();
  return api.landAbout().then((a) => {
    ready = a.available;
    tell();
  }).catch(() => {
    asked = 0;
  });
}

/** Whether the data is on the server; asked again every five minutes at most. */
export function useLandReady(): boolean {
  const r = useSyncExternalStore(subscribe, () => ready, () => ready);
  useEffect(() => {
    if (Date.now() - asked > 5 * 60_000) void refreshLand();
  }, []);
  return r;
}

const answers = new Map<string, Promise<LandInside>>();
/** One question for one shape, however many places show its answer. */
export function landInside(geometry: unknown): Promise<LandInside> {
  const key = JSON.stringify(geometry);
  let a = answers.get(key);
  if (!a) {
    a = api.landInside(geometry);
    answers.set(key, a);
    a.catch(() => answers.delete(key));
    if (answers.size > 20) answers.delete(answers.keys().next().value!);
  }
  return a;
}

const kind = (...k: string[]) => ['in', ['get', 'kind'], ['literal', k]] as never;

/** The buildings and roads found, over everything else on the map: nothing here takes a click from the page. */
export function drawLand(map: MlMap, s: LandShapes): void {
  const src = map.getSource(SOURCE) as GeoJSONSource | undefined;
  if (src) return void src.setData(s);
  if (!s.features.length) return;
  map.addSource(SOURCE, { type: 'geojson', data: s, tolerance: 0.2 });
  const line = { 'line-join': 'round', 'line-cap': 'round' } as const;
  const width = (a: number, b: number) => ['interpolate', ['linear'], ['zoom'], 10, a, 17, b] as never;
  map.addLayer({ id: 'land-road-edge', type: 'line', source: SOURCE, filter: kind('M', 'L', 'S'), layout: line, paint: { 'line-color': '#ffffff', 'line-width': width(2.4, 8), 'line-opacity': 0.85 } });
  map.addLayer({ id: 'land-road', type: 'line', source: SOURCE, filter: kind('M', 'L', 'S'), layout: line,
    paint: { 'line-color': ['match', ['get', 'kind'], 'M', '#0b5c8a', '#2f86b8'], 'line-width': ['interpolate', ['linear'], ['zoom'], 10, 1.2, 17, ['match', ['get', 'kind'], 'M', 5.5, 'L', 4, 2.6]] } });
  map.addLayer({ id: 'land-track', type: 'line', source: SOURCE, filter: kind('T'), layout: { 'line-join': 'round' }, paint: { 'line-color': '#2f86b8', 'line-width': width(1, 2.6), 'line-dasharray': [2.5, 1.8] } });
  map.addLayer({ id: 'land-building', type: 'fill', source: SOURCE, filter: kind('B'), paint: { 'fill-color': '#d9480f', 'fill-opacity': 0.72 } });
  map.addLayer({ id: 'land-building-edge', type: 'line', source: SOURCE, filter: kind('B'), paint: { 'line-color': '#7a2606', 'line-width': width(0.3, 1.4) } });
}
