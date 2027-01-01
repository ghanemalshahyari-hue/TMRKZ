import { useEffect, useMemo, useRef, useState } from 'react';
import type { GeoJSONSource, Map as MlMap } from 'maplibre-gl';
import type { RestationingChecks, RestationingRequest } from '../../api/types';
import { BASEMAP_URL, HILLSHADE, OfflineMapLibre, addOverlayLayer, setView3d, type MapView } from '../map/maplibre';
import { LABEL_FONT, type BasemapMode, type Terrain3dSource } from '../map/maplibre/offlineStyle';
import { centre, requestFeatures, startName } from '../../lib/requestMap';
import { siteReferenceFeatures, sitesExtent } from '../../lib/sitesLayer';
import { SiteInfoCard } from './SiteInfoCard';
import { addPlate, addSiteLayers, namePlaces, labelPillLayout, bindSiteClicks, setSiteData, OCCUPIED_FROM_ZOOM } from './siteLayers';
import { useRegisteredSites } from './useRegisteredSites';

/**
 * Map semantics of the operational workspace (owner brief «FULL APPLICATION UI REBUILD», §9, and «TRUE OFFLINE 3D
 * TERRAIN», §6–§7): current site blue, the proposed re-stationing site green, the primary deployment area amber, the
 * alternative purple, occupied ground red, and the re-stationing move a neutral slate line (information only: no colour
 * verdict). The primary area was green until 6 Nov 2026; amber keeps it apart from the green proposed site.
 */
export const MAP_COLOURS = {
  CURRENT: '#2f6db0',
  SITE: '#0b9e86',
  PRIMARY: '#d9822b',
  ALTERNATIVE: '#7b4fc0',
  BAND_PRIMARY: '#127f73',
  BAND_ALTERNATIVE: '#2a6fa8',
  MOVE: '#3c4c59',
  OCCUPIED: '#c0392b',
  /** another unit's deployment area in force: occupied for an area, in its own colour (owner, 29 Nov 2026; ADR-125) */
  OCCUPIED_AREA: '#7a4b2a',
} as const;

/**
 * The same roles over 3D terrain (§24): brighter colours, a translucent fill that leaves the ground readable, a stronger
 * outline and a soft halo around the selected geometry. Presentation only; 2D keeps its accepted look.
 */
export const COLOURS_3D = { CURRENT: '#3d8bfd', SITE: '#22c55e', PRIMARY: '#f59e0b', ALTERNATIVE: '#b06cf5', OCCUPIED: '#ef4444' } as const;
const byRole3d = ['match', ['get', 'role'], 'CURRENT', COLOURS_3D.CURRENT, 'SITE', COLOURS_3D.SITE, 'PRIMARY', COLOURS_3D.PRIMARY, COLOURS_3D.ALTERNATIVE];
const byRole2d = ['match', ['get', 'role'], 'CURRENT', MAP_COLOURS.CURRENT, 'SITE', MAP_COLOURS.SITE, 'PRIMARY', MAP_COLOURS.PRIMARY, MAP_COLOURS.ALTERNATIVE];

/** Switches the request's own layers between their 2D and 3D look (setView3d turns the terrain itself on or off). */
function lookFor(m: MlMap, view: MapView, selected: string | null) {
  const on = view === '3d';
  const set = (layer: string, prop: string, value: unknown) => m.getLayer(layer) && m.setPaintProperty(layer, prop as never, value as never);
  const show = (layer: string, v: boolean) => m.getLayer(layer) && m.setLayoutProperty(layer, 'visibility', v ? 'visible' : 'none');
  set('rs-fill', 'fill-color', on ? ['match', ['get', 'role'], 'CURRENT', COLOURS_3D.CURRENT, COLOURS_3D.SITE] : ['match', ['get', 'role'], 'CURRENT', '#4a86c8', MAP_COLOURS.SITE]);
  set('rs-fill', 'fill-opacity', on ? 0.3 : ['match', ['get', 'role'], 'CURRENT', 0.22, 0.16]);
  set('rs-line', 'line-color', on ? byRole3d : byRole2d);
  set('rs-line', 'line-width', on ? ['match', ['get', 'role'], selected ?? '', 4.6, 3.6] : ['match', ['get', 'role'], 'SITE', 3, 2.4]);
  set('occ-line', 'line-color', on ? COLOURS_3D.OCCUPIED : MAP_COLOURS.OCCUPIED);
  // the deployment areas (owner brief «طلب مناطق الانتشار» §4): a transparent fill in both views, the sub-area lighter
  show('rs-hatch', false);
  show('rs-area-fill', true);
  set('rs-area-fill', 'fill-color', on ? ['match', ['get', 'role'], 'PRIMARY', COLOURS_3D.PRIMARY, COLOURS_3D.ALTERNATIVE] : ['match', ['get', 'role'], 'PRIMARY', MAP_COLOURS.PRIMARY, MAP_COLOURS.ALTERNATIVE]);
  set('rs-area-fill', 'fill-opacity', ['match', ['get', 'role'], 'PRIMARY', on ? 0.3 : 0.22, on ? 0.18 : 0.12]);
  show('rs-glow', on && !!selected);
  if (m.getLayer('rs-glow')) m.setFilter('rs-glow', ['==', ['get', 'role'], selected ?? '']);
  // names and distances stand on the ground as cards and chips in 3D (TerrainCards); the flat labels stay in 2D
  show('rs-label', !on);
  show('rs-distance', !on);
  show('rs-edit-glow', on);
}

const rgb = (hex: string) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));

/** A diagonal hatch (drawn here, no sprite file): 16 px tiles at device pixel ratio 2. */
function hatch(hex: string) {
  const n = 16;
  const data = new Uint8Array(n * n * 4);
  const [r, g, b] = rgb(hex);
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      const i = (y * n + x) * 4;
      const on = (x + y) % 8 < 2;
      data[i] = r;
      data[i + 1] = g;
      data[i + 2] = b;
      data[i + 3] = on ? 150 : 28;
    }
  }
  return { image: { width: n, height: n, data }, options: { pixelRatio: 2 } };
}

/** The arrowhead of the move line, pointing north before rotation. */
function arrow(hex: string) {
  const n = 28;
  const data = new Uint8Array(n * n * 4);
  const [r, g, b] = rgb(hex);
  for (let y = 0; y < n; y++) {
    for (let x = 0; x < n; x++) {
      const half = ((y + 1) / n) * (n / 2);
      const inside = y >= 3 && y <= n - 4 && Math.abs(x + 0.5 - n / 2) <= half * 0.85;
      const i = (y * n + x) * 4;
      if (!inside) continue;
      data[i] = r;
      data[i + 1] = g;
      data[i + 2] = b;
      data[i + 3] = 235;
    }
  }
  return { image: { width: n, height: n, data }, options: { pixelRatio: 2 } };
}

/** The request on the offline map: current sites, the proposed site, the deployment areas, their bands and the move. */
export function RequestMap({ request, checks, mode, view = '2d', terrain3d = null, selected = null, onMap, fitMaxZoom = 15, hideSite = false, fit = true, fitKey = 0, referenceInteractive = true, pick = null, focus = null, fitSites = false, highlight = null, occupied = null, referenceBoundaries = 'ALL', referenceLabels = 'NORMAL', registeredCatalogue = 'load', fullView = true, editing = null, whole = false }: {
  request: RestationingRequest;
  checks: RestationingChecks | null;
  mode: BasemapMode;
  /** 2D or the 3D terrain view (presentation only: nothing of the request changes). */
  view?: MapView;
  /** The installed package's elevation tiles; without them the map stays 2D. */
  terrain3d?: Terrain3dSource | null;
  /** The request geometry shown with a halo in 3D (CURRENT, SITE, PRIMARY or ALTERNATIVE). */
  selected?: string | null;
  onMap?: (m: MlMap) => void;
  fitMaxZoom?: number;
  hideSite?: boolean;
  fit?: boolean;
  /** Changing it frames every site and area of the request again («الحدود والمناطق»). */
  fitKey?: number;
  /** Frames the whole request for reading (ADR-139): a current site known only by its point too, and room for the names. */
  whole?: boolean;
  /** The deployment area being placed: its band shows before the area exists (requestFeatures). */
  /** False while the editor places the proposed site or an area: the registered sites then take no click. */
  referenceInteractive?: boolean;
  /**
   * Whether to load the whole registered-sites catalogue (`/map/features` + `/stationing/current`). Pass
   * {@code 'off'} on hosts that already carry the needed sites, like the Operational Posture page after
   * ADR-094 Gate 2 §G: the Site-Hub summary already answers "which sites, where" so the whole-catalogue load
   * is redundant. Defaults to {@code 'load'} to preserve current behaviour on every other host.
   */
  registeredCatalogue?: 'load' | 'off';
  /**
   * The current-site step of a new request: a click on a site picks it (the editor shows its card with the explicit
   * «بدء طلب إعادة تمركز من هذا الموقع»; a click alone starts nothing), and the picked or chosen site is highlighted.
   */
  /**
   * Click-to-pick (owner, 21 Nov 2026 UI closure §6): `onPick` returns `true` when the click was handled (e.g. a posture
   * unit was selected), `false`/`undefined` when the click should fall through to the normal information card instead.
   * This lets the posture map select the person's units on a click AND still open a reference-site card for sites that
   * have no posture unit.
   */
  pick?: { selectedId: string | null; onPick: (siteId: string | null, here?: string[]) => boolean | void } | null;
  /** Bring one site into view (a search result, a site chosen elsewhere); a new key flies again. */
  focus?: { siteId: string; key: number } | null;
  /** With nothing of the request to frame yet, frame every registered site once. */
  fitSites?: boolean;
  /** Opens on the whole country with «الخريطة كاملة» (the standard of every map page, owner 25 Nov 2026). */
  fullView?: boolean;
  /** A site kept highlighted (the request's current site) while clicks still open information cards. */
  highlight?: string | null;
  /** Occupied ground while the new site is placed: sites of units other than the moving ones, in red. */
  occupied?: GeoJSON.FeatureCollection | null;
  /** The area an editor draws itself: not drawn by the map, its distance lines still are (owner, 29 Nov 2026). */
  editing?: 'primary' | 'alternative' | null;
  /**
   * How reference-site boundary polygons (`ref-fill` / `ref-line`) render (owner, 21 Nov 2026 «FIX THE REAL REMAINING
   * POLYGON LEAK»):
   *   - 'ALL' (default) — every registered site's polygon is rendered. Backward-compatible; Site Setup, request
   *     editors and inspection pages all see what they always saw.
   *   - 'SELECTED' — only the site whose id matches `highlight` (or `pick.selectedId`) renders a polygon. The
   *     markers/clusters stay on so the operator still sees «where is each site». Operational Posture uses this.
   *   - 'NONE' — no reference polygon renders. Markers/clusters stay on.
   */
  referenceBoundaries?: 'ALL' | 'SELECTED' | 'NONE';
  /**
   * How reference-site labels (`ref-label` for sites with a boundary + `ref-pt-label` for clustered points) render:
   *   - 'NORMAL' (default) — labels appear at the default minzoom. Backward-compatible.
   *   - 'POSTURE' — individual site labels are held back until closer zoom, so the overview is not flooded with
   *     large site labels; the selected site's label stays visible at any zoom via the detail card and the
   *     status-marker overlay.
   */
  referenceLabels?: 'NORMAL' | 'POSTURE';
}) {
  const [map, setMap] = useState<MlMap | null>(null);
  // the registered sites as a reference layer below the request (owner decision of 5 Nov 2026, item 4): information on
  // a click, never a change to the request
  const registered = useRegisteredSites({ enabled: registeredCatalogue !== 'off' });
  const [info, setInfo] = useState<string | null>(null);
  const highlighted = pick ? pick.selectedId : (info ?? highlight);
  // a request's current site is one object: the request draws its boundary, the registered layer its symbol and one name
  const currentIds = useMemo(() => new Set(request.currentSites.filter((s) => s.geometry?.type === 'Polygon' || s.geometry?.type === 'MultiPolygon').map((s) => s.site.id)), [request.currentSites]);
  const currentName = startName(request);
  const refData = useMemo(() => {
    const fc = siteReferenceFeatures(registered.all, highlighted, registered.counts, currentIds, currentName);
    // the request's own site is named on the side its lines leave free
    const side = new Map(requestFeatures(request, null).features.filter((f) => f.properties.siteId && f.properties.side).map((f) => [f.properties.siteId, f.properties.side]));
    if (side.size) for (const f of fc.features) if (side.has(f.properties.siteId)) (f.properties as { side?: string }).side = side.get(f.properties.siteId);
    return fc;
  }, [registered.all, highlighted, registered.counts, currentIds, currentName, request]);
  const interactive = useRef(referenceInteractive);
  interactive.current = referenceInteractive;
  const onSite = useRef<(id: string | null, here?: string[]) => void>(setInfo);
  // §6: when a `pick` is given, try it first; if it returns false/undefined the click falls through to the info card.
  onSite.current = pick
    ? (id, here) => { if (!pick.onPick(id, here)) setInfo(id); }
    : setInfo;
  useEffect(() => {
    if (!referenceInteractive) setInfo(null);
  }, [referenceInteractive]);
  useEffect(() => {
    if (map) setSiteData(map, refData);
  }, [map, refData]);
  /**
   * Progressive-disclosure filter for the registered-site boundary layers (owner, 21 Nov 2026 «FIX THE REAL REMAINING
   * POLYGON LEAK»). The `ref-sites` SOURCE is left untouched so other paints that read it (markers, cluster bubbles)
   * keep working; only the `ref-fill` / `ref-line` / `ref-label` RENDERING is filtered.
   */
  useEffect(() => {
    if (!map) return;
    const hasLayer = (id: string) => !!map.getLayer(id);
    const baseRef: ['==', ['get', string], string] = ['==', ['get', 'role'], 'REF_SITE'];
    const labelBase: ['in', ['get', string], ['literal', string[]]] = ['in', ['get', 'role'], ['literal', ['REF_LABEL', 'REF_MARKER']]];
    // «hidden» filter — reliably matches no feature. Using `['==', 1, 0]` gives a constant false.
    const hidden: ['==', ['literal', number], number] = ['==', ['literal', 1], 0];
    let boundaryFilter: unknown;
    if (referenceBoundaries === 'ALL') boundaryFilter = baseRef;
    else if (referenceBoundaries === 'NONE') boundaryFilter = hidden;
    else {
      boundaryFilter = highlighted
        ? ['all', baseRef, ['==', ['get', 'siteId'], highlighted]]
        : hidden;
    }
    if (hasLayer('ref-fill')) map.setFilter('ref-fill', boundaryFilter as never);
    if (hasLayer('ref-line')) map.setFilter('ref-line', boundaryFilter as never);
    // Labels: POSTURE mode suppresses the big black per-site label (only the selected site keeps it); NORMAL keeps
    // the original layer filter. The source is unchanged.
    if (hasLayer('ref-label')) {
      if (referenceLabels === 'POSTURE') {
        const sel = highlighted
          ? ['all', labelBase, ['==', ['get', 'siteId'], highlighted]]
          : hidden;
        map.setFilter('ref-label', sel as never);
      } else {
        map.setFilter('ref-label', labelBase as never);
      }
    }
  }, [map, referenceBoundaries, referenceLabels, highlighted]);
  useEffect(() => {
    (map?.getSource('occ') as GeoJSONSource | undefined)?.setData(occupied ?? { type: 'FeatureCollection', features: [] });
  }, [map, occupied]);
  const wrap = useRef<HTMLDivElement>(null);
  // the info card shows whenever `info` is set — whether we're in free-click mode (!pick) or in pick mode and the click
  // fell through to the fallback (§6).
  const pickedSite = info ? registered.all.find((x) => x.siteId === info) : undefined;
  // the selected (or chosen) site stays in view: near or beyond an edge, the map glides to it, keeping the zoom
  useEffect(() => {
    if (!map || !highlighted) return;
    const f = refData.features.find((x) => x.properties.siteId === highlighted && x.geometry.type === 'Point');
    if (!f) return;
    const ll = (f.geometry as GeoJSON.Point).coordinates as [number, number];
    const p = map.project(ll);
    const c = map.getCanvas();
    const w = c.clientWidth;
    const h = c.clientHeight;
    if (p.x < w * 0.15 || p.x > w * 0.85 || p.y < h * 0.15 || p.y > h * 0.85) map.easeTo({ center: ll, duration: 500 });
  }, [map, highlighted]); // eslint-disable-line react-hooks/exhaustive-deps
  // fly to a site asked for (a search result); frame every site when the request has nothing to frame yet
  const focused = useRef<number | null>(null);
  useEffect(() => {
    if (!map || !focus || focused.current === focus.key) return;
    // its registered shape, whatever the request draws in its place: with the name's point alone the map stayed as far as the
    // main site around it (ADR-170); a register still loading is waited for
    const at = registered.all.find((s) => s.siteId === focus.siteId && s.onMap);
    if (!at) return;
    focused.current = focus.key;
    const one = sitesExtent(siteReferenceFeatures([at]));
    const c = map.getContainer();
    if (one) map.fitBounds([[one[0], one[1]], [one[2], one[3]]], { padding: Math.round(Math.min(140, c.clientWidth * 0.2, c.clientHeight * 0.2)), maxZoom: 17, duration: 600 });
  }, [map, focus?.key, registered.all]); // eslint-disable-line react-hooks/exhaustive-deps
  const sitesFramed = useRef(false);
  useEffect(() => {
    // ADR-105 (owner, 25 Nov 2026): a map page opens on the whole country; the sites are not framed on load any more
    if (!map || !fitSites || sitesFramed.current || !registered.loaded || fullView) return;
    const e = sitesExtent(refData);
    if (e) {
      sitesFramed.current = true;
      // every site fully on the map with its name, clear of the legend (bottom left) and the scale (bottom right)
      map.fitBounds([[e[0], e[1]], [e[2], e[3]]], { padding: { top: 70, right: 80, bottom: 130, left: 90 }, maxZoom: 13, duration: 0 });
    }
  }, [map, fitSites, registered.loaded, refData]);
  // the editor draws the shape it is editing itself (hideSite, or the deployment area left out of the request)
  const data = useMemo(() => {
    const fc = requestFeatures(request, checks, hideSite, editing);
    // the name of a current site the registered layer already names (a site not visible there keeps this label)
    const named = new Set(registered.all.filter((s) => s.onMap).map((s) => s.siteId));
    return { ...fc, features: fc.features.filter((f) => !(f.properties.siteId && named.has(f.properties.siteId))) };
  }, [request, checks, hideSite, editing, registered.all]);
  const initial = useMemo(() => {
    const c = request.content.site?.geometry ? centre(request.content.site.geometry) : { lng: 55.3, lat: 25.2 };
    return [c.lng, c.lat] as [number, number];
  }, [request.id]); // eslint-disable-line react-hooks/exhaustive-deps

  const fitted = useRef<string | null>(null);
  useEffect(() => {
    if (!map) return;
    (map.getSource('rs') as GeoJSONSource | undefined)?.setData(data);
    const pts = data.features.flatMap((f) =>
      f.properties.role === 'BAND'
        ? []
        : f.geometry.type === 'Polygon'
          ? (f.geometry.coordinates[0] as [number, number][])
          : f.geometry.type === 'MultiPolygon'
            ? f.geometry.coordinates.flatMap((part) => part[0] as [number, number][])
            : [],
    );
    if (whole) for (const s of request.currentSites) if (s.geometry?.type === 'Point') pts.push(s.geometry.coordinates as [number, number]);
    // the camera follows a newly opened request once (and on «الحدود والمناطق»); editing never moves it under the hand
    const key = request.id + '#' + fitKey;
    if (fit && pts.length && fitted.current !== key) {
      fitted.current = key;
      const side = Math.min(150, Math.round(map.getCanvas().clientWidth * 0.22));
      const xs = pts.map((p) => p[0]);
      const ys = pts.map((p) => p[1]);
      map.fitBounds([[Math.min(...xs), Math.min(...ys)], [Math.max(...xs), Math.max(...ys)]], { padding: whole ? { top: 60, bottom: 90, left: side, right: side } : 60, maxZoom: fitMaxZoom, duration: fitKey ? 400 : 0 });
    }
  }, [map, data, fitKey]); // eslint-disable-line react-hooks/exhaustive-deps

  // the 3D terrain view and the request's 3D look follow the view, the background mode and the selection
  useEffect(() => {
    if (!map) return;
    setView3d(map, view, mode);
    lookFor(map, view, selected);
  }, [map, view, mode, selected]);

  const bands = data.features.filter((f) => f.properties.role === 'BAND').length;
  return (
    <div ref={wrap} className="tz-map-layer" data-bands={bands} data-ref-sites={new Set(refData.features.map((f) => f.properties.siteId)).size}>
    <OfflineMapLibre
      basemapUrl={BASEMAP_URL}
      hillshade={HILLSHADE}
      terrain3d={terrain3d}
      mode={mode}
      center={initial}
      zoom={12}
      fullView={fullView}
      className="tz-request-map"
      onReady={(m) => {
        // read by the headless acceptance script to place a click on a registered site (project coordinates to pixels)
        if (wrap.current) (wrap.current as HTMLDivElement & { tmrkzMap?: MlMap }).tmrkzMap = m;
        addSiteLayers(m);
        bindSiteClicks(m, () => interactive.current, (id, here) => onSite.current(id, here));
        m.addImage('tz-hatch-primary', hatch(MAP_COLOURS.PRIMARY).image, hatch(MAP_COLOURS.PRIMARY).options);
        m.addImage('tz-hatch-occupied', hatch(MAP_COLOURS.OCCUPIED).image, hatch(MAP_COLOURS.OCCUPIED).options);
        m.addImage('tz-hatch-occupied-area', hatch(MAP_COLOURS.OCCUPIED_AREA).image, hatch(MAP_COLOURS.OCCUPIED_AREA).options);
        // occupied ground (other units' sites) above the registered sites, below the request's own shapes
        m.addSource('occ', { type: 'geojson', data: { type: 'FeatureCollection', features: [] } });
        // only where the sites stand on their own (OCCUPIED_FROM_ZOOM): grouped, the camps are inside the bubbles (owner, 30 Nov 2026)
        const occFrom = OCCUPIED_FROM_ZOOM;
        addOverlayLayer(m, { id: 'occ-fill', type: 'fill', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_SITE'], paint: { 'fill-pattern': 'tz-hatch-occupied', 'fill-opacity': 0.75 } });
        addOverlayLayer(m, { id: 'occ-line', type: 'line', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_SITE'], paint: { 'line-color': MAP_COLOURS.OCCUPIED, 'line-width': 1.3 } });
        addOverlayLayer(m, { id: 'occ-area-fill', type: 'fill', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_AREA'], paint: { 'fill-pattern': 'tz-hatch-occupied-area', 'fill-opacity': 0.8 } });
        addOverlayLayer(m, { id: 'occ-area-line', type: 'line', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_AREA'], paint: { 'line-color': MAP_COLOURS.OCCUPIED_AREA, 'line-width': 1.3 } });
        // held by another unit's sent request (ADR-149); the host's land and the part given to these units (ADR-148)
        addOverlayLayer(m, { id: 'occ-pending-fill', type: 'fill', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_PENDING'], paint: { 'fill-color': '#c98a1b', 'fill-opacity': 0.22 } });
        addOverlayLayer(m, { id: 'occ-pending-line', type: 'line', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_PENDING'], paint: { 'line-color': '#c98a1b', 'line-width': 2.2, 'line-dasharray': [2, 2] } });
        addOverlayLayer(m, { id: 'occ-host-line', type: 'line', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_HOST'], paint: { 'line-color': '#4a6b8a', 'line-width': 2.2, 'line-dasharray': [5, 2] } });
        addOverlayLayer(m, { id: 'occ-free-fill', type: 'fill', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_FREE'], paint: { 'fill-color': '#2f9e6e', 'fill-opacity': 0.18 } });
        addOverlayLayer(m, { id: 'occ-free-line', type: 'line', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_FREE'], paint: { 'line-color': '#2f9e6e', 'line-width': 2.4 } });
        // the distance to the nearest other ground, as on a drawing: a thin measured line between two points, its length on a plate
        addOverlayLayer(m, { id: 'occ-near', type: 'line', source: 'occ', filter: ['==', ['get', 'role'], 'OCC_NEAR'], paint: { 'line-color': ['match', ['get', 'level'], 'BLOCK', '#c0392b', 'WARN', '#b07508', '#3d4f5c'], 'line-width': 1.8 } });
        addOverlayLayer(m, { id: 'occ-near-end', type: 'circle', source: 'occ', filter: ['==', ['get', 'role'], 'OCC_NEAR_END'], paint: { 'circle-radius': 4, 'circle-color': '#ffffff', 'circle-stroke-color': ['match', ['get', 'level'], 'BLOCK', '#c0392b', 'WARN', '#b07508', '#3d4f5c'], 'circle-stroke-width': 2.2 } });
        for (const [id, colour] of Object.entries({ BLOCK: '#b3261e', WARN: '#8a5a00', OK: '#3d4f5c' })) addPlate(m, 'tz-near-' + id, colour, '#ffffff');
        addOverlayLayer(m, { id: 'occ-near-label', type: 'symbol', source: 'occ', filter: ['==', ['get', 'role'], 'OCC_NEAR'], layout: { 'symbol-placement': 'line-center', 'text-field': ['get', 'name'], 'text-font': [LABEL_FONT], 'text-size': 12.5, 'text-rotation-alignment': 'viewport', ...labelPillLayout, 'icon-rotation-alignment': 'viewport', 'icon-allow-overlap': true, 'icon-image': ['match', ['get', 'level'], 'BLOCK', 'tz-near-BLOCK', 'WARN', 'tz-near-WARN', 'tz-near-OK'] as never, 'text-allow-overlap': true }, paint: { 'text-color': '#ffffff' } });
        addOverlayLayer(m, { id: 'occ-marker', type: 'circle', source: 'occ', minzoom: occFrom, filter: ['==', ['get', 'role'], 'OCC_MARKER'], paint: { 'circle-radius': 8, 'circle-color': MAP_COLOURS.OCCUPIED, 'circle-stroke-color': '#ffffff', 'circle-stroke-width': 2 } });
        addOverlayLayer(m, {
          id: 'occ-label',
          type: 'symbol',
          source: 'occ',
          minzoom: occFrom,
          filter: ['!', ['in', ['get', 'role'], ['literal', ['OCC_NEAR', 'OCC_NEAR_END']]]],
          layout: { 'text-field': ['get', 'name'], 'text-font': [LABEL_FONT], 'text-size': 11.5, 'text-offset': [0, 1.2], 'text-anchor': 'top', 'text-optional': true, 'text-max-width': 30, 'text-allow-overlap': false, 'text-padding': 4 },
          paint: { 'text-color': ['match', ['get', 'role'], 'OCC_AREA', '#5a3519', 'OCC_PENDING', '#7a5200', 'OCC_HOST', '#2c4560', 'OCC_FREE', '#1c6547', '#8e1f17'], 'text-halo-color': '#ffffff', 'text-halo-width': 1.8 },
        });
        m.addImage('tz-hatch-alternative', hatch(MAP_COLOURS.ALTERNATIVE).image, hatch(MAP_COLOURS.ALTERNATIVE).options);
        m.addImage('tz-arrow', arrow(MAP_COLOURS.MOVE).image, arrow(MAP_COLOURS.MOVE).options);
        m.addImage('tz-arrow-primary', arrow(MAP_COLOURS.PRIMARY).image, arrow(MAP_COLOURS.PRIMARY).options);
        m.addImage('tz-arrow-alternative', arrow(MAP_COLOURS.ALTERNATIVE).image, arrow(MAP_COLOURS.ALTERNATIVE).options);
        m.addSource('rs', { type: 'geojson', lineMetrics: true, data: { type: 'FeatureCollection', features: [] } });
        const role = (r: string) => ['==', ['get', 'role'], r] as ['==', ['get', string], string];
        // deployment bands (leg 1 around the stationing site, leg 2 around the primary area)
        addOverlayLayer(m, { id: 'rs-band', type: 'fill', source: 'rs', filter: role('BAND'), paint: { 'fill-color': ['match', ['get', 'leg'], 'primary', MAP_COLOURS.BAND_PRIMARY, MAP_COLOURS.BAND_ALTERNATIVE], 'fill-opacity': 0.06 } });
        addOverlayLayer(m, {
          id: 'rs-band-line',
          type: 'line',
          source: 'rs',
          filter: role('BAND'),
          paint: { 'line-color': ['match', ['get', 'leg'], 'primary', MAP_COLOURS.BAND_PRIMARY, MAP_COLOURS.BAND_ALTERNATIVE], 'line-width': 5, 'line-blur': 4, 'line-opacity': 0.4 },
        });
        addOverlayLayer(m, {
          id: 'rs-fill',
          type: 'fill',
          source: 'rs',
          filter: ['in', ['get', 'role'], ['literal', ['CURRENT', 'SITE']]],
          paint: { 'fill-color': ['match', ['get', 'role'], 'CURRENT', '#4a86c8', MAP_COLOURS.SITE], 'fill-opacity': ['match', ['get', 'role'], 'CURRENT', 0.22, 0.16] },
        });
        addOverlayLayer(m, {
          id: 'rs-hatch',
          type: 'fill',
          source: 'rs',
          filter: ['in', ['get', 'role'], ['literal', ['PRIMARY', 'ALTERNATIVE']]],
          layout: { visibility: 'none' },
          paint: { 'fill-pattern': ['match', ['get', 'role'], 'PRIMARY', 'tz-hatch-primary', 'tz-hatch-alternative'] },
        });
        // 3D only (lookFor): the deployment areas as a translucent fill instead of the hatch, and the selection's halo
        addOverlayLayer(m, {
          id: 'rs-area-fill',
          type: 'fill',
          source: 'rs',
          filter: ['in', ['get', 'role'], ['literal', ['PRIMARY', 'ALTERNATIVE']]],
          paint: { 'fill-color': ['match', ['get', 'role'], 'PRIMARY', MAP_COLOURS.PRIMARY, MAP_COLOURS.ALTERNATIVE], 'fill-opacity': ['match', ['get', 'role'], 'PRIMARY', 0.22, 0.12] },
        });
        addOverlayLayer(m, {
          id: 'rs-glow',
          type: 'line',
          source: 'rs',
          filter: ['==', ['get', 'role'], ''],
          layout: { visibility: 'none', 'line-join': 'round' },
          paint: { 'line-color': byRole3d as never, 'line-width': 12, 'line-blur': 7, 'line-opacity': 0.55 },
        });
        // the colour runs along the inside of the edge: a shape reads as ground, not as one more line (owner, 29 Dec 2026)
        addOverlayLayer(m, { id: 'rs-inner', type: 'line', source: 'rs', filter: ['in', ['get', 'role'], ['literal', ['CURRENT', 'SITE', 'PRIMARY', 'ALTERNATIVE']]], layout: { 'line-join': 'round' }, paint: { 'line-color': byRole2d as never, 'line-width': 7, 'line-offset': 4.5, 'line-opacity': 0.32 } });
        addOverlayLayer(m, {
          id: 'rs-line',
          type: 'line',
          source: 'rs',
          filter: ['in', ['get', 'role'], ['literal', ['CURRENT', 'SITE', 'PRIMARY', 'ALTERNATIVE']]],
          paint: {
            'line-color': ['match', ['get', 'role'], 'CURRENT', MAP_COLOURS.CURRENT, 'SITE', MAP_COLOURS.SITE, 'PRIMARY', MAP_COLOURS.PRIMARY, MAP_COLOURS.ALTERNATIVE],
            'line-width': ['match', ['get', 'role'], 'SITE', 3, 2.4],
            // the sub-area's outline is dashed, the main area's solid (owner brief §4)
            'line-dasharray': ['match', ['get', 'role'], 'ALTERNATIVE', ['literal', [2.6, 1.6]], ['literal', [1, 0]]],
          },
        });
        // the re-stationing move: neutral, information only. One stroke growing stronger towards the new site
        addOverlayLayer(m, { id: 'rs-move', type: 'line', source: 'rs', filter: role('MOVE'), layout: { 'line-cap': 'round' }, paint: { 'line-width': 5, 'line-gradient': ['interpolate', ['linear'], ['line-progress'], 0, 'rgba(60, 76, 89, 0.12)', 0.35, 'rgba(60, 76, 89, 0.55)', 1, MAP_COLOURS.MOVE] } });
        // a deployment leg, centre to centre: a thin stroke in its area's colour on a white casing (the label carries distance, range, verdict)
        addOverlayLayer(m, { id: 'rs-leg-case', type: 'line', source: 'rs', filter: role('LEG'), paint: { 'line-color': '#ffffff', 'line-width': 5.5, 'line-opacity': 0.85 } });
        addOverlayLayer(m, { id: 'rs-leg', type: 'line', source: 'rs', filter: role('LEG'), layout: { 'line-cap': 'round' }, paint: { 'line-color': ['match', ['get', 'leg'], 'primary', MAP_COLOURS.PRIMARY, MAP_COLOURS.ALTERNATIVE], 'line-width': 2.4 } });
        addOverlayLayer(
          m,
          {
            id: 'rs-move-head',
            type: 'symbol',
            source: 'rs',
            filter: role('MOVE_HEAD'),
            layout: { 'icon-image': 'tz-arrow', 'icon-rotate': ['get', 'rotate'], 'icon-rotation-alignment': 'map', 'icon-pitch-alignment': 'map', 'icon-allow-overlap': true, 'icon-ignore-placement': true },
          },
          'top',
        );
        addOverlayLayer(
          m,
          {
            id: 'rs-leg-head',
            type: 'symbol',
            source: 'rs',
            filter: role('LEG_HEAD'),
            layout: {
              'icon-image': ['match', ['get', 'leg'], 'primary', 'tz-arrow-primary', 'tz-arrow-alternative'],
              'icon-rotate': ['get', 'rotate'],
              'icon-rotation-alignment': 'map',
              'icon-pitch-alignment': 'map',
              'icon-allow-overlap': true,
              'icon-ignore-placement': true,
            },
          },
          'top',
        );
        addOverlayLayer(
          m,
          {
            id: 'rs-label',
            type: 'symbol',
            source: 'rs',
            // only the label points carry a label: one per site or area, a MultiPolygon included (requestFeatures)
            filter: ['all', ['has', 'label'], ['!', ['in', ['get', 'role'], ['literal', ['LEG_LABEL', 'MOVE_LABEL']]]]],
            // labels never overlap (owner, 4 Nov 2026): each may move around its point; when none fits at this zoom the
            // least important waits for a closer zoom (proposed site first, then the areas, the current site, the bands)
            layout: {
              // the name and its size, in the colour of its outline and without a plate; beside the shape, never over it: only a
              // distance has a plate, so the two are told apart at a glance (owner, 28 Dec 2026)
              'text-field': ['format', ['coalesce', ['get', 'name'], ['get', 'label']], {}, ['case', ['==', ['coalesce', ['get', 'size'], ''], ''], '', ['concat', '\n', ['get', 'size']]], { 'font-scale': 0.85 }],
              'text-font': [LABEL_FONT],
              'text-size': 14.5,
              'text-line-height': 1.25,
              // one line: a mixed Arabic/Latin name («موقع RS-2026-0012») must not wrap inside its number
              'text-max-width': 40,
              'text-allow-overlap': false,
              'text-variable-anchor-offset': namePlaces(1.3) as never,
              'text-justify': 'auto',
              'text-padding': 4,
              'symbol-sort-key': ['match', ['get', 'role'], 'SITE', 0, 'PRIMARY', 1, 'ALTERNATIVE', 2, 3],
            },
            paint: {
              'text-color': ['match', ['get', 'role'], 'CURRENT', '#173f6d', 'SITE', '#033a2e', 'PRIMARY', '#5c2b00', 'ALTERNATIVE', '#351466', '#1d2733'],
              'text-halo-color': '#ffffff',
              'text-halo-width': 2.2,
            },
          },
          'top',
        );
        // a distance: its number alone on a small plate in the colour of its line; red or amber only when it breaks the policy
        // (the allowed range is in the request's checks beside the map)
        for (const [id, colour] of Object.entries({ move: MAP_COLOURS.MOVE, primary: '#9a5212', alternative: '#5b3896', bad: '#b3261e', warn: '#8a5a00' })) addPlate(m, 'tz-km-' + id, colour, '#ffffff');
        addOverlayLayer(
          m,
          {
            id: 'rs-distance',
            type: 'symbol',
            source: 'rs',
            filter: ['in', ['get', 'role'], ['literal', ['LEG_LABEL', 'MOVE_LABEL']]],
            layout: {
              'text-field': ['get', 'short'],
              'text-font': [LABEL_FONT],
              'text-size': 12.5,
              'text-max-width': 40,
              ...labelPillLayout,
              'icon-image': ['concat', 'tz-km-', ['match', ['get', 'tone'], 'bad', 'bad', 'warn', 'warn', ['coalesce', ['get', 'leg'], 'move']]] as never,
            },
            paint: { 'text-color': '#ffffff' },
          },
          'top',
        );
        setMap(m);
        onMap?.(m);
      }}
    />
    {pickedSite && <SiteInfoCard site={pickedSite} current={registered.current} sites={registered.all} onSelect={setInfo} onClose={() => setInfo(null)} />}
    </div>
  );
}
