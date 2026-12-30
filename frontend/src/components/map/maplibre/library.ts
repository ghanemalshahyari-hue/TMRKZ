import { useEffect, useSyncExternalStore } from 'react';
import type { LayerSpecification, Map as MlMap, SourceSpecification } from 'maplibre-gl';
import { api } from '../../../api/client';
import { GROUP, LABEL_FONT, OVERLAY_ANCHOR, streetCopy } from './offlineStyle';

/**
 * The maps a system administrator published in «إدارة الخرائط» (ADR-155), on every map of the program: one of them may be the
 * background instead of the streets, others are drawn over it. What a person chooses is kept in their browser only.
 */
export interface LibraryPart {
  url: string;
  type: 'TILES' | 'VECTOR' | 'FEATURES';
  /** The map zoom from which a finer scale appears over the coarser one. */
  showFrom: number;
  scale: number | null;
  layers: string[];
  /** Vector tiles with the same layers as the street map: drawn in the same look. */
  streets: boolean;
}
export interface LibraryMap {
  id: string;
  name: string;
  kind: 'TILES' | 'VECTOR' | 'FEATURES';
  role: 'BASE' | 'OVERLAY';
  isDefault: boolean;
  shownFirst: boolean;
  labels: boolean;
  opacity: number;
  colour: string;
  minZoom: number | null;
  maxZoom: number | null;
  attribution: string | null;
  bounds: [number, number, number, number] | null;
  parts: LibraryPart[];
}

/** `base`: a map's id, null for the usual background, absent while the person never chose; `over`: the layers they turned on or off. */
export interface MapChoice {
  base?: string | null;
  over: Record<string, boolean>;
}

const KEY = 'tmrkz-maps';
const FRESH_MS = 5 * 60_000;
const listeners = new Set<() => void>();
let maps: LibraryMap[] = [];
let asked = 0;
let choice: MapChoice = read();

function read(): MapChoice {
  try {
    const c = JSON.parse(localStorage.getItem(KEY) ?? 'null') as MapChoice | null;
    return c && typeof c === 'object' ? { base: c.base, over: c.over ?? {} } : { over: {} };
  } catch {
    return { over: {} };
  }
}

const tell = () => listeners.forEach((l) => l());
const subscribe = (l: () => void) => (listeners.add(l), () => void listeners.delete(l));

export function setMapChoice(next: MapChoice): void {
  choice = next;
  try {
    localStorage.setItem(KEY, JSON.stringify(next));
  } catch {
    /* storage refused: the choice lasts for this visit */
  }
  tell();
}

/** Asks the server again (after a map was published or hidden here). */
export function refreshLibrary(): Promise<void> {
  asked = Date.now();
  return api.publishedMaps().then((m) => {
    maps = m;
    tell();
  }).catch(() => {
    // the usual background stays; the next map asks again
    asked = 0;
  });
}

export function useLibraryMaps(): LibraryMap[] {
  const m = useSyncExternalStore(subscribe, () => maps, () => maps);
  useEffect(() => {
    if (Date.now() - asked > FRESH_MS) void refreshLibrary();
  }, []);
  return m;
}
export const useMapChoice = (): MapChoice => useSyncExternalStore(subscribe, () => choice, () => choice);

/** What is drawn now: the chosen background (the administrator's default until the person chooses) and the layers over it. */
export function drawn(all: LibraryMap[], c: MapChoice): { base: LibraryMap | null; over: LibraryMap[] } {
  const bases = all.filter((m) => m.role === 'BASE');
  const chosen = c.base === null ? null : (bases.find((m) => m.id === c.base) ?? bases.find((m) => m.isDefault) ?? null);
  return { base: chosen, over: all.filter((m) => m.role === 'OVERLAY' && (c.over[m.id] ?? m.shownFirst)) };
}

/** MapLibre writes a source's credit as HTML: the administrator's text is shown as text. */
export const plain = (s: string) => s.replace(/&/g, '&amp;').replace(/</g, '&lt;').replace(/>/g, '&gt;').replace(/"/g, '&quot;');

export const LIB = 'lib:';
type Wanted = { sources: Record<string, SourceSpecification>; layers: LayerSpecification[] };

/** The sources and layers of the maps, coarse scale first, the background below the layers over it. */
export function libraryLayers(list: LibraryMap[], origin: string): Wanted {
  const out: Wanted = { sources: {}, layers: [] };
  for (const m of list) {
    m.parts.forEach((p, i) => {
      const id = `${LIB}${m.id}:${i}:${p.url.slice(-24)}`;
      const url = new URL(p.url, origin).href;
      const credit = m.attribution ? { attribution: plain(m.attribution) } : {};
      const minzoom = Math.min(24, Math.max(m.minZoom ?? 0, p.showFrom));
      const zooms = { minzoom, maxzoom: m.maxZoom ? Math.max(minzoom, m.maxZoom) : 24 };
      const add = (l: object) => out.layers.push({ ...zooms, ...l } as LayerSpecification);
      if (p.type === 'TILES') {
        out.sources[id] = { type: 'raster', url: 'pmtiles://' + url, tileSize: 256, ...credit };
        add({ id, type: 'raster', source: id, paint: { 'raster-opacity': m.opacity, 'raster-fade-duration': 0 } });
        return;
      }
      if (p.type === 'VECTOR' && p.streets) {
        out.sources[id] = { type: 'vector', url: 'pmtiles://' + url, ...credit };
        out.layers.push(...streetCopy(id));
        return;
      }
      const from = p.type === 'FEATURES' ? [undefined] : p.layers;
      out.sources[id] = p.type === 'FEATURES' ? { type: 'geojson', data: url, ...credit } : { type: 'vector', url: 'pmtiles://' + url, ...credit };
      const is = (g: string) => ['==', ['geometry-type'], g];
      for (const layer of from) {
        const at = { source: id, ...(layer ? { 'source-layer': layer } : {}) };
        const name = id + (layer ? ':' + layer : '');
        add({ id: name + ':area', type: 'fill', ...at, filter: is('Polygon'), paint: { 'fill-color': m.colour, 'fill-opacity': 0.18 * m.opacity } });
        add({ id: name + ':line', type: 'line', ...at, filter: ['!=', ['geometry-type'], 'Point'], layout: { 'line-join': 'round', 'line-cap': 'round' },
          paint: { 'line-color': m.colour, 'line-width': ['interpolate', ['linear'], ['zoom'], 6, 1, 14, 2.6], 'line-opacity': m.opacity } });
        add({ id: name + ':point', type: 'circle', ...at, filter: is('Point'),
          paint: { 'circle-color': m.colour, 'circle-radius': 4.5, 'circle-stroke-color': '#ffffff', 'circle-stroke-width': 1.5, 'circle-opacity': m.opacity, 'circle-stroke-opacity': m.opacity } });
        if (p.type === 'FEATURES') {
          for (const line of [false, true]) {
            add({ id: name + (line ? ':name-line' : ':name'), type: 'symbol', ...at, minzoom: Math.max(minzoom, 9), filter: line ? is('LineString') : ['!=', ['geometry-type'], 'LineString'],
              layout: { 'text-field': ['get', '_name'], 'text-font': [LABEL_FONT], 'text-size': 12, 'text-optional': true, ...(line ? { 'symbol-placement': 'line' } : { 'text-anchor': 'top', 'text-offset': [0, 0.6] }) },
              paint: { 'text-color': '#2c2620', 'text-halo-color': '#ffffff', 'text-halo-width': 1.8 } });
          }
        }
      }
    });
  }
  return out;
}

/** Puts exactly these maps on a map: above the street or terrain background, below everything the page draws and below the labels. */
export function applyLibrary(map: MlMap, base: LibraryMap | null, over: LibraryMap[], origin = document.baseURI): void {
  const want = libraryLayers([...(base ? [base] : []), ...over], origin);
  const style = map.getStyle();
  style.layers.filter((l) => l.id.startsWith(LIB)).forEach((l) => map.removeLayer(l.id));
  Object.entries(want.sources).forEach(([id, s]) => {
    // the same source with another credit or address is another source
    if (map.getSource(id) && JSON.stringify(style.sources[id]) !== JSON.stringify(s)) map.removeSource(id);
    if (!map.getSource(id)) map.addSource(id, s);
  });
  Object.keys(style.sources).filter((id) => id.startsWith(LIB) && !want.sources[id]).forEach((id) => map.removeSource(id));
  const before = style.layers.find((l) => !l.id.startsWith(LIB) && !(l.metadata as Record<string, unknown> | undefined)?.[GROUP])?.id ?? OVERLAY_ANCHOR;
  want.layers.forEach((l) => map.addLayer(l, before));
  const labels = !base || base.labels;
  style.layers
    .filter((l) => l.id !== OVERLAY_ANCHOR && (l.metadata as Record<string, unknown> | undefined)?.[GROUP] === 'labels')
    .forEach((l) => map.setLayoutProperty(l.id, 'visibility', labels ? 'visible' : 'none'));
}
