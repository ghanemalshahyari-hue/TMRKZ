import { useEffect, useMemo, useRef, useState, type CSSProperties } from 'react';
import type { GeoJSONSource, Map as MlMap, MapMouseEvent } from 'maplibre-gl';
import { api } from '../api/client';
import { useApp } from '../lib/app';
import { fullDate } from '../lib/dates';
import { centroid, formatArea, mainRing, toPolygon, type Ring } from '../lib/footprint';
import { distanceM, type LatLng } from '../lib/geo';
import { GIVEN_TEXT, PIECE_COLOURS, afterCut, dragged, firstSize, giveTo, nextFree, sides, sized, type CutInput, type CutPiece, type Ground, type LandPart, type LandView, type PartShape, type UnitLand } from '../lib/landParts';
import { BASEMAP_URL, HILLSHADE, OfflineMapLibre, addOverlayLayer } from './map/maplibre';
import { LABEL_FONT, type BasemapMode } from './map/maplibre/offlineStyle';
import { Dialog, DialogHead, Icon } from './ui';
import { MapModeSwitcher } from './workspace/MapFrame';
import { addPlate, labelPillLayout } from './workspace/siteLayers';
import './landParts.css';

/** «الأجزاء»: what a unit was given, what it gave, and the button that divides its land. Shown only where there is something. */
export function UnitLandCard({ unitId, revision }: { unitId: string; revision: number }) {
  const app = useApp();
  const [land, setLand] = useState<UnitLand | null>(null);
  const [ground, setGround] = useState<Ground | null>(null);
  const [again, setAgain] = useState(0);
  useEffect(() => {
    let on = true;
    setLand(null);
    api.landOfUnit(unitId).then((l) => on && setLand(l)).catch(() => undefined);
    return () => void (on = false);
  }, [unitId, revision, again]);
  if (!land || !(land.received.length + land.given.length + land.grounds.length)) return null;
  const start = async (p: LandPart) => {
    try {
      location.hash = '#restationing/' + (p.request ? p.request.id : (await api.requestLandPart(p.id)).id);
    } catch (e) {
      app.toast((e as Error).message);
    }
  };
  return (
    <section className="card lp-card" data-testid="unit-land">
      <h3>أجزاء المناطق</h3>
      {land.received.map((p) => (
        <div key={p.id} className="lp-line" data-testid="lp-received">
          <p><b>جزء من {p.role ? 'منطقة انتشار ' : ''}«{p.site}»</b> خصصته «{p.owner.name}»، {formatArea(p.areaM2)}، منذ {fullDate(p.since)}{p.stationed ? '. تمركز الوحدة الرسمي فيه.' : '.'}</p>
          {p.loose && <p className="lp-loose">انتهى الإلحاق، والجزء باقٍ حتى تقرر الوحدة صاحبة الأرض.</p>}
          {(p.canRequest || p.request) && <button type="button" className="button compact primary" data-testid="lp-request" onClick={() => void start(p)}>{p.request ? 'افتح طلب إعادة التمركز' : 'ابدأ طلب إعادة التمركز إليه'}</button>}
          {p.canDivide && <button type="button" className="button compact" onClick={() => setGround({ partId: p.id })}>قسّم هذا الجزء بين الوحدات الفرعية</button>}
        </div>
      ))}
      {land.given.length > 0 && <p>خُصصت أجزاء لـ{land.given.map((p) => `«${p.unit.name}»${p.loose ? ' (انتهى إلحاقها)' : ''}`).join('، ')}.</p>}
      <div className="flex">{land.grounds.map((g) => <button key={g.siteId ?? g.areaId} type="button" className="button compact" data-testid="lp-open" onClick={() => setGround(g.siteId ? { siteId: g.siteId } : { areaId: g.areaId })}>قسّم {g.label}</button>)}</div>
      {ground && <LandPartsDialog ground={ground} onClose={() => { setGround(null); setAgain(again + 1); app.bump(); }} />}
    </section>
  );
}

const partsText = (n: number) => (n === 1 ? 'الجزء' : n === 2 ? 'الجزأين' : n <= 10 ? `${n} أجزاء` : `${n} جزءاً`);
type Tool = 'CUT' | PartShape | 'MOVE';
const TOOLS: [Tool, string, string][] = [
  ['CUT', 'قصّ بخط', '<circle cx="6" cy="6" r="2.6"/><circle cx="6" cy="18" r="2.6"/><path d="M8.2 7.6 20 17M8.2 16.4 20 7"/>'],
  ['SQUARE', 'مربع', '<rect x="4.5" y="4.5" width="15" height="15" rx="1.5"/>'],
  ['RECT', 'مستطيل', '<rect x="2.5" y="6.5" width="19" height="11" rx="1.5"/>'],
  ['CIRCLE', 'دائرة', '<circle cx="12" cy="12" r="8.2"/>'],
  ['MOVE', 'تحريك', '<path d="M12 3v18M3 12h18M9.5 5.5 12 3l2.5 2.5M9.5 18.5 12 21l2.5-2.5M5.5 9.5 3 12l2.5 2.5M18.5 9.5 21 12l-2.5 2.5"/>'],
];
const EQUAL = [2, 3, 4, 5, 6, 8];
const colourOf = (i: number) => PIECE_COLOURS[i % PIECE_COLOURS.length];

/**
 * «تقسيم المنطقة» (owner, 29 Dec 2026: the simplest way; ADR-150): the land is cut like a sheet of paper. A drawn line, a number
 * or a shape cuts it; a press on a piece and a press on a unit gives it; one press saves them all. A piece without a unit
 * stays with the owner. Nothing is saved before that press, and every step can be taken back.
 */
export function LandPartsDialog({ ground, onClose }: { ground: Ground; onClose: () => void }) {
  const app = useApp();
  const [land, setLand] = useState<LandView | null>(null);
  const [error, setError] = useState('');
  const [steps, setSteps] = useState<{ pieces: CutPiece[]; sel: number | null }[]>([]);
  const [tool, setTool] = useState<Tool>('CUT');
  const [size, setSize] = useState({ width: 0, length: 0 });
  const [q, setQ] = useState('');
  const [busy, setBusy] = useState(false);
  const [ending, setEnding] = useState<{ part: LandPart; why: string } | null>(null);
  const now = steps[steps.length - 1] ?? { pieces: [], sel: null };
  const { pieces, sel } = now;
  const cut = steps.length > 1;
  const step = (n: { pieces: CutPiece[]; sel: number | null }) => setSteps((s) => [...s, n]);
  const select = (i: number | null) => setSteps((s) => [...s.slice(0, -1), { ...s[s.length - 1], sel: i }]);
  const load = async () => {
    const [l, free] = await Promise.all([api.landParts(ground), api.cutLand({ ground })]);
    setLand(l);
    setSteps([{ pieces: afterCut([], free, null), sel: null }]);
    const ring = mainRing(l.geometry);
    if (ring) setSize((x) => (x.width ? x : { width: firstSize(ring), length: firstSize(ring) }));
  };
  useEffect(() => { load().catch((e: Error) => setError(e.message)); }, [JSON.stringify(ground)]); // eslint-disable-line react-hooks/exhaustive-deps
  const act = async (f: () => Promise<unknown>) => {
    if (busy) return false;
    setBusy(true);
    try {
      await f();
      return true;
    } catch (e) {
      app.toast((e as Error).message);
      return false;
    } finally {
      setBusy(false);
    }
  };
  const doCut = (how: Pick<CutInput, 'line' | 'equal' | 'target' | 'shape'>, shape: PartShape | null = null) => act(async () => {
    const r = await api.cutLand({ ground, pieces: pieces.map((p) => p.geometry), ...how });
    const next = afterCut(pieces, r, shape);
    step({ pieces: next, sel: nextFree(next, next.length - 1) });
  });
  const target = sel ?? pieces.reduce((m, p, i) => (p.areaM2 > (pieces[m]?.areaM2 ?? 0) ? i : m), 0);
  const give = (unit: string) => {
    if (sel === null) return;
    const next = giveTo(pieces, sel, unit);
    step({ pieces: next, sel: nextFree(next, sel) });
  };
  const given = pieces.filter((p) => p.unit);
  const names = new Map(land?.units.map((u) => [u.id, u.name]));
  const save = () => act(async () => {
    const r = await api.giveLandParts(ground, given.map((p) => ({ unitId: p.unit!, geometry: p.geometry, shape: p.shape })));
    await load();
    const move = r.parts.filter((x) => x.result === 'REQUEST_NEEDED').map((x) => `«${names.get(x.unitId)}»`);
    app.toast((r.parts.length === 1 ? GIVEN_TEXT[r.parts[0].result] ?? GIVEN_TEXT.RECORDED : `حُفظ ${partsText(r.parts.length)}، وأُبلغت الوحدات.${move.length ? ` تنتقل ${move.join(' و')} بطلب إعادة تمركز يبدأ من بطاقتها.` : ''}`));
  });
  const units = (land?.units ?? []).filter((u) => !q.trim() || u.name.includes(q.trim()));
  const hint = !pieces.length ? 'خُصصت المنطقة كلها. أنهِ جزءاً من القائمة لتعيد تقسيمه.'
    : tool === 'MOVE' ? 'اسحب الخريطة لتحريكها، واضغط جزءاً لاختياره.'
    : tool !== 'CUT' ? 'اسحب على المنطقة لترسم الشكل، أو اضغط مكانه ليأخذ المقاس المكتوب.'
    : !cut ? 'اسحب خطاً فوق المنطقة لتقصها، أو اختر عدد الأجزاء.'
    : sel !== null ? `اختر الوحدة التي تستلم الجزء ${sel + 1}.`
    : 'لكل جزء وحدته. راجع الخريطة ثم احفظ، أو اضغط جزءاً لتغيير وحدته.';
  return (
    <Dialog open onClose={onClose} className="large-dialog lp-dialog" labelledBy="lp-title">
      <DialogHead title="تقسيم المنطقة" small={land ? `${land.label}، لـ«${land.owner.name}»` : undefined} onClose={onClose} />
      {error ? <p className="fr-bad">{error}</p> : !land || !steps.length ? <div className="tz-suspense-pane" aria-busy="true" /> : (
        <div className="lp-body" data-testid="lp-dialog" data-busy={busy}>
          <div className="lp-side">
            <p className="lp-hint" data-testid="lp-hint" aria-live="polite">{hint}</p>
            {pieces.length > 0 && (
              <div className="lp-equal" role="group" aria-label="أجزاء متساوية"><span>{cut && pieces.length > 1 ? `قسّم الجزء ${target + 1} بالتساوي` : 'أجزاء متساوية'}</span>
                {EQUAL.map((n) => <button key={n} type="button" data-equal={n} disabled={busy} onClick={() => void doCut({ equal: n, target })}>{n}</button>)}</div>
            )}
            {cut && (
              <ol className="lp-pieces" data-testid="lp-pieces">
                {pieces.map((p, i) => (
                  <li key={i} className={(i === sel ? 'on' : '') + (p.unit ? ' given' : '')} style={{ '--piece': colourOf(i) } as CSSProperties}>
                    <button type="button" aria-pressed={i === sel} onClick={() => select(i)}><i>{i + 1}</i><b>{p.unit ? names.get(p.unit) : `يبقى لـ«${land.owner.name}»`}</b><small>{formatArea(p.areaM2)}</small></button>
                    {p.unit && <button type="button" className="lp-off" aria-label={`إزالة ${names.get(p.unit)}`} title="إزالة الوحدة" onClick={() => step({ pieces: giveTo(pieces, i, null), sel: i })}><Icon name="close" /></button>}
                  </li>
                ))}
              </ol>
            )}
            {cut && (
              <div className="lp-units">
                {land.units.length > 7 && <input type="search" value={q} placeholder="ابحث عن وحدة" aria-label="ابحث عن وحدة" onChange={(e) => setQ(e.target.value)} />}
                {!land.units.length && <p className="muted">لا توجد وحدات فرعية ولا وحدات ملحقة تستلم جزءاً.</p>}
                <div>{units.map((u) => {
                  const has = pieces.findIndex((p) => p.unit === u.id);
                  return <button key={u.id} type="button" data-unit={u.id} data-testid="lp-unit" disabled={sel === null} aria-pressed={has >= 0} style={has >= 0 ? ({ '--piece': colourOf(has) } as CSSProperties) : undefined} onClick={() => give(u.id)}>{u.name}{u.attached && <em>ملحقة</em>}</button>;
                })}</div>
              </div>
            )}
            {land.parts.length > 0 && (
              <details className="lp-saved" open={!cut}><summary>أجزاء محفوظة ({land.parts.length})</summary>
                <ul>{land.parts.map((p) => (
                  <li key={p.id} data-testid="lp-part"><b>{p.unit.name}</b> <span className="muted">{formatArea(p.areaM2)}{p.stationed ? '، متمركزة فيه' : p.request ? `، طلب ${p.request.number}` : ''}</span>
                    {p.canEnd && ending?.part.id !== p.id && <button type="button" className="sw-link" onClick={() => setEnding({ part: p, why: '' })}>إنهاء</button>}
                    {p.loose && <p className="lp-loose">انتهى إلحاقها. الجزء باقٍ حتى تنهيه.</p>}
                    {ending?.part.id === p.id && (
                      <form onSubmit={(e) => { e.preventDefault(); void act(async () => { await api.endLandPart(p.id, ending.why.trim()); await load(); setEnding(null); app.toast('أُنهي الجزء'); }); }}>
                        <input autoFocus aria-label="سبب الإنهاء" placeholder="سبب الإنهاء" value={ending.why} onChange={(e) => setEnding({ part: p, why: e.target.value })} />
                        <button className="button compact" disabled={busy || ending.why.trim().length < 5}>أنهِ الجزء</button><button type="button" className="sw-link" onClick={() => setEnding(null)}>إلغاء</button>
                      </form>
                    )}
                  </li>
                ))}</ul>
              </details>
            )}
            {land.mayGap && !cut && (
              <details className="lp-saved"><summary>مسافة بين الأجزاء{land.gap ? `: ${land.gap} م` : ''}</summary>
                <label className="field"><span>بالمتر. اتركها فارغة لتتلاصق الأجزاء.</span>
                  <input key={String(land.gap)} type="number" min={0} max={5000} defaultValue={land.gap ?? ''} disabled={busy} data-testid="lp-gap"
                    onBlur={(e) => { const v = e.target.value === '' ? null : Number(e.target.value); if (v !== land.gap) void act(async () => { await api.landPartGap(land.siteId, v); await load(); app.toast('حُفظت المسافة'); }); }} onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()} /></label>
              </details>
            )}
            {cut && <button type="button" className="button primary lp-save" data-testid="lp-save" disabled={busy || !given.length} onClick={() => void save()}>{given.length ? `احفظ ${partsText(given.length)}` : 'احفظ'}</button>}
          </div>
          <div className="lp-stage">
            <div className="lp-bar">
            {pieces.length > 0 && (
              <div className="lp-tools" role="toolbar" aria-label="أدوات التقسيم">
                {TOOLS.map(([k, label, path]) => <button key={k} type="button" data-tool={k} aria-pressed={tool === k} onClick={() => setTool(k)}><svg viewBox="0 0 24 24" aria-hidden="true" dangerouslySetInnerHTML={{ __html: path }} />{label}</button>)}
                <button type="button" data-testid="lp-undo" disabled={!cut || busy} onClick={() => setSteps((s) => s.slice(0, -1))}><Icon name="reset" />تراجع</button>
              </div>
            )}
            {tool !== 'CUT' && tool !== 'MOVE' && (
              <div className="lp-size">
                <label>{tool === 'CIRCLE' ? 'القطر' : tool === 'SQUARE' ? 'الضلع' : 'العرض'}<input type="number" min={5} max={5000} value={size.width || ''} onChange={(e) => setSize({ ...size, width: Number(e.target.value) })} />م</label>
                {tool === 'RECT' && <label>الطول<input type="number" min={5} max={5000} value={size.length || ''} onChange={(e) => setSize({ ...size, length: Number(e.target.value) })} />م</label>}
              </div>
            )}
            </div>
            <PartsMap land={land} pieces={pieces} sel={sel} cut={cut} names={names} tool={tool} size={size} busy={busy} onSelect={select}
              onLine={(a, b) => void doCut({ line: [[a.lng, a.lat], [b.lng, b.lat]] })} onShape={(ring, shape) => void doCut({ shape: toPolygon(ring) }, shape)} />
          </div>
        </div>
      )}
    </Dialog>
  );
}

type Box = { width: number; length: number };
const EMPTY: GeoJSON.FeatureCollection = { type: 'FeatureCollection', features: [] };
const feature = (geometry: unknown, properties: Record<string, unknown>) => ({ type: 'Feature', geometry, properties }) as GeoJSON.Feature;
const lineString = (a: LatLng, b: LatLng) => ({ type: 'LineString', coordinates: [[a.lng, a.lat], [b.lng, b.lat]] });
const pointAt = (p: LatLng) => ({ type: 'Point', coordinates: [p.lng, p.lat] });

function PartsMap({ land, pieces, sel, cut, names, tool, size, busy, onSelect, onLine, onShape }: {
  land: LandView; pieces: CutPiece[]; sel: number | null; cut: boolean; names: Map<string, string>; tool: Tool; size: Box; busy: boolean;
  onSelect: (i: number | null) => void; onLine: (a: LatLng, b: LatLng) => void; onShape: (ring: Ring, shape: PartShape) => void;
}) {
  const [map, setMap] = useState<MlMap | null>(null);
  const [mode, setMode] = useState<BasemapMode>('street');
  const live = useRef({ tool, size, busy, onSelect, onLine, onShape });
  live.current = { tool, size, busy, onSelect, onLine, onShape };
  const data = useMemo(() => {
    const out: GeoJSON.Feature[] = [];
    const ring = mainRing(land.geometry);
    // everything outside the land steps back, so the land is the sheet on the table
    if (ring) out.push(feature({ type: 'Polygon', coordinates: [[[-180, -85], [180, -85], [180, 85], [-180, 85], [-180, -85]], [...ring, ring[0]].map((p) => [p.lng, p.lat])] }, { role: 'VEIL' }));
    if (land.geometry) out.push(feature(land.geometry, { role: 'LAND' }));
    for (const p of land.parts) {
      if (p.parentId !== land.partId) continue;
      out.push(feature(p.geometry, { role: 'SAVED', colour: '#6d6354' }));
      const c = mainRing(p.geometry);
      if (c) out.push(feature(pointAt(centroid(c)), { role: 'NAME', plate: 'lp-plate-saved', label: p.unit.name, size: formatArea(p.areaM2) }));
    }
    if (cut) {
      pieces.forEach((p, i) => {
        out.push(feature(p.geometry, { role: 'PIECE', i, colour: colourOf(i), given: !!p.unit, on: i === sel }));
        out.push(feature({ type: 'Point', coordinates: p.at }, { role: 'NAME', plate: p.unit ? `lp-plate-${i % PIECE_COLOURS.length}` : 'lp-plate-free', free: !p.unit, label: p.unit ? names.get(p.unit) : `الجزء ${i + 1}`, size: formatArea(p.areaM2) }));
      });
      const r = sel === null ? null : mainRing(pieces[sel]?.geometry);
      if (r) {
        // each length stands just inside its side
        const mid = centroid(r);
        for (const s of sides(r)) {
          const [x, y] = [(mid.lng - s.at.lng) * Math.cos((mid.lat * Math.PI) / 180), s.at.lat - mid.lat];
          const d = Math.hypot(x, y) || 1;
          out.push(feature(pointAt(s.at), { role: 'SIDE', label: `${Math.round(s.metres)} م`, off: [(x / d) * 2.4, (y / d) * 1.7] }));
        }
      }
    }
    return { type: 'FeatureCollection', features: out } as GeoJSON.FeatureCollection;
  }, [land, pieces, sel, cut, names]);
  useEffect(() => { (map?.getSource('lp') as GeoJSONSource | undefined)?.setData(data); }, [map, data]);
  useEffect(() => {
    const ring = mainRing(land.geometry);
    if (!map || !ring) return;
    const lng = ring.map((p) => p.lng);
    const lat = ring.map((p) => p.lat);
    map.fitBounds([[Math.min(...lng), Math.min(...lat)], [Math.max(...lng), Math.max(...lat)]], { padding: 56, duration: 0, maxZoom: 19 });
  }, [map, land.siteId, land.areaId, land.partId]); // eslint-disable-line react-hooks/exhaustive-deps
  // one hand: press and pull cuts or draws, a press alone picks the piece (or puts the typed size there)
  useEffect(() => {
    if (!map) return;
    const el = map.getCanvasContainer();
    const at = (e: PointerEvent): LatLng => {
      // as the map itself reads the pointer: the page may be drawn at a zoom
      const b = map.getCanvas().getBoundingClientRect();
      const k = b.width / map.getCanvas().offsetWidth || 1;
      return map.unproject([(e.clientX - b.left) / k, (e.clientY - b.top) / k]);
    };
    const draft = (d: GeoJSON.Feature[]) => (map.getSource('lp-draft') as GeoJSONSource | undefined)?.setData({ ...EMPTY, features: d });
    const show = (a: LatLng, b: LatLng) => {
      const t = live.current.tool;
      if (t === 'CUT') return draft([feature(lineString(a, b), { role: 'KNIFE' }), feature(pointAt(a), { role: 'END' }), feature(pointAt(b), { role: 'END' })]);
      const ring = t === 'MOVE' ? null : dragged(t, a, b);
      if (!ring) return draft([]);
      const mid = t === 'CIRCLE' ? [{ at: b, metres: distanceM(a, b) }] : sides(ring).slice(0, 2);
      draft([feature(toPolygon(ring), { role: 'SHAPE' }), ...mid.map((s) => feature(pointAt(s.at), { role: 'SIDE', label: `${Math.round(s.metres)} م` }))]);
    };
    let from: { x: number; y: number; at: LatLng; id: number } | null = null;
    const down = (e: PointerEvent) => {
      if (live.current.tool === 'MOVE' || live.current.busy || e.button !== 0) return;
      // a second finger is a zoom, not a cut
      if (from) return stop();
      from = { x: e.clientX, y: e.clientY, at: at(e), id: e.pointerId };
      window.addEventListener('pointermove', move);
      window.addEventListener('pointerup', up);
      window.addEventListener('pointercancel', stop);
    };
    const move = (e: PointerEvent) => from && e.pointerId === from.id && show(from.at, at(e));
    const stop = () => {
      from = null;
      draft([]);
      window.removeEventListener('pointermove', move);
      window.removeEventListener('pointerup', up);
      window.removeEventListener('pointercancel', stop);
    };
    const pick = (e: { x: number; y: number }) => {
      const f = map.queryRenderedFeatures([e.x, e.y], { layers: ['lp-fill'] })[0];
      if (f) live.current.onSelect(Number(f.properties.i));
    };
    const up = (e: PointerEvent) => {
      if (!from || e.pointerId !== from.id) return;
      const a = from;
      const b = at(e);
      const { tool: t, size: s } = live.current;
      stop();
      if (Math.hypot(e.clientX - a.x, e.clientY - a.y) > 12) {
        if (t === 'CUT') return live.current.onLine(a.at, b);
        const ring = t === 'MOVE' ? null : dragged(t, a.at, b);
        if (ring) live.current.onShape(ring, t as PartShape);
        return;
      }
      if (t === 'CUT') return pick(map.project(a.at));
      const ring = t === 'MOVE' ? null : sized(t, a.at, s.width, s.length);
      if (ring) live.current.onShape(ring, t as PartShape);
    };
    const click = (e: MapMouseEvent) => live.current.tool === 'MOVE' && pick(e.point);
    el.addEventListener('pointerdown', down);
    map.on('click', click);
    return () => {
      stop();
      el.removeEventListener('pointerdown', down);
      map.off('click', click);
    };
  }, [map]);
  useEffect(() => {
    if (!map) return;
    if (tool === 'MOVE') map.dragPan.enable();
    else map.dragPan.disable();
    map.getCanvas().style.cursor = tool === 'MOVE' ? 'grab' : 'crosshair';
  }, [map, tool]);
  return (
    <div className="lp-map" data-testid="lp-map">
      <div className="fr-mapbar"><MapModeSwitcher mode={mode} setMode={setMode} /></div>
      <OfflineMapLibre basemapUrl={BASEMAP_URL} hillshade={HILLSHADE} mode={mode} center={[54.4, 24.4]} zoom={7} className="lp-maplibre" onReady={(m) => {
        m.addSource('lp', { type: 'geojson', data: EMPTY });
        m.addSource('lp-draft', { type: 'geojson', data: EMPTY });
        PIECE_COLOURS.forEach((c, i) => addPlate(m, `lp-plate-${i}`, c, '#ffffff'));
        addPlate(m, 'lp-plate-saved', '#6d6354', '#ffffff');
        addPlate(m, 'lp-plate-free', '#ffffff', '#6d6354');
        const role = (r: string) => ['==', ['get', 'role'], r] as ['==', ['get', string], string];
        const c = ['get', 'colour'] as unknown as string;
        addOverlayLayer(m, { id: 'lp-veil', type: 'fill', source: 'lp', filter: role('VEIL'), paint: { 'fill-color': '#8d7f69', 'fill-opacity': 0.42, 'fill-antialias': false } });
        addOverlayLayer(m, { id: 'lp-shadow', type: 'line', source: 'lp', filter: role('LAND'), paint: { 'line-color': '#2e2618', 'line-width': 16, 'line-blur': 14, 'line-opacity': 0.45 } });
        addOverlayLayer(m, { id: 'lp-saved', type: 'fill', source: 'lp', filter: role('SAVED'), paint: { 'fill-color': c, 'fill-opacity': 0.4 } });
        addOverlayLayer(m, { id: 'lp-fill', type: 'fill', source: 'lp', filter: role('PIECE'), paint: { 'fill-color': ['case', ['get', 'given'], c, '#fffdf6'], 'fill-opacity': ['case', ['get', 'on'], ['case', ['get', 'given'], 0.5, 0.75], ['get', 'given'], 0.34, 0.4] } });
        // the colour of a piece runs along the inside of its edge, so two neighbours never share a line
        addOverlayLayer(m, { id: 'lp-inner', type: 'line', source: 'lp', filter: ['in', ['get', 'role'], ['literal', ['PIECE', 'SAVED']]], layout: { 'line-join': 'round' }, paint: { 'line-color': c, 'line-width': ['case', ['boolean', ['get', 'on'], false], 7, 4], 'line-offset': ['case', ['boolean', ['get', 'on'], false], 4.5, 3], 'line-opacity': ['case', ['boolean', ['get', 'on'], false], 0.95, 0.6] } });
        // the cut itself: a white seam
        addOverlayLayer(m, { id: 'lp-seam', type: 'line', source: 'lp', filter: ['in', ['get', 'role'], ['literal', ['PIECE', 'SAVED']]], paint: { 'line-color': '#ffffff', 'line-width': 3 } });
        addOverlayLayer(m, { id: 'lp-land', type: 'line', source: 'lp', filter: role('LAND'), layout: { 'line-join': 'round' }, paint: { 'line-color': '#2e2618', 'line-width': 2.6 } });
        addOverlayLayer(m, { id: 'lp-shape', type: 'fill', source: 'lp-draft', filter: role('SHAPE'), paint: { 'fill-color': '#c2410c', 'fill-opacity': 0.28 } }, 'top');
        addOverlayLayer(m, { id: 'lp-shape-line', type: 'line', source: 'lp-draft', filter: role('SHAPE'), paint: { 'line-color': '#c2410c', 'line-width': 2.5 } }, 'top');
        addOverlayLayer(m, { id: 'lp-knife-under', type: 'line', source: 'lp-draft', filter: role('KNIFE'), layout: { 'line-cap': 'round' }, paint: { 'line-color': '#ffffff', 'line-width': 7 } }, 'top');
        addOverlayLayer(m, { id: 'lp-knife', type: 'line', source: 'lp-draft', filter: role('KNIFE'), paint: { 'line-color': '#c2410c', 'line-width': 2.6, 'line-dasharray': [3, 1.6] } }, 'top');
        addOverlayLayer(m, { id: 'lp-knife-end', type: 'circle', source: 'lp-draft', filter: role('END'), paint: { 'circle-radius': 6, 'circle-color': '#ffffff', 'circle-stroke-color': '#c2410c', 'circle-stroke-width': 3 } }, 'top');
        const label = (id: string, source: string) => addOverlayLayer(m, { id, type: 'symbol', source, filter: role('SIDE'), layout: { 'text-field': ['get', 'label'], 'text-font': [LABEL_FONT], 'text-size': 12.5, 'text-padding': 1, 'text-offset': ['array', 'number', 2, ['coalesce', ['get', 'off'], ['literal', [0, 0]]]] as never }, paint: { 'text-color': '#2e2618', 'text-halo-color': '#ffffff', 'text-halo-width': 2.4 } }, 'top');
        label('lp-side', 'lp');
        label('lp-draft-side', 'lp-draft');
        addOverlayLayer(m, { id: 'lp-name', type: 'symbol', source: 'lp', filter: role('NAME'), layout: { 'text-field': ['format', ['get', 'label'], {}, '\n', {}, ['get', 'size'], { 'font-scale': 0.82 }], 'text-font': [LABEL_FONT], 'text-size': 13.5, 'text-line-height': 1.3, 'text-max-width': 14, ...labelPillLayout, 'icon-image': ['get', 'plate'] as never, 'icon-text-fit-padding': [3, 7, 3, 7], 'text-allow-overlap': false }, paint: { 'text-color': ['case', ['boolean', ['get', 'free'], false], '#3b3324', '#ffffff'] } }, 'top');
        setMap(m);
      }} />
    </div>
  );
}
