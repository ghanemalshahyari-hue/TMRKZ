import { useEffect, useMemo, useRef, useState } from 'react';
import type { Map as MlMap } from 'maplibre-gl';
import { api } from '../../api/client';
import type { Separation, RestationingChecks, RestationingRequest, SiteGeometry } from '../../api/types';
import { formatArea } from '../../lib/footprint';
import { useApp } from '../../lib/app';
import { fromServer, HOST_NOTE, nearestGround, nearFeatures, nearText, occupiedFeatures, onHostLand, overlapsOccupied, type OccupiedSite } from '../../lib/occupied';
import { centre, legText } from '../../lib/requestMap';
import { distanceM } from '../../lib/geo';
import { occupiedText } from '../../lib/deploymentAreasFlow';
import { builtAs } from '../../lib/shapeTransform';
import { partsOf } from '../../lib/siteGeometry';
import { INITIAL_SLOPE_LIMITS, type SlopeLimits } from '../../lib/terrainRgb';
import { DemSampler, SiteEditor, SlopeInside, installedTerrain3d, type SiteLive } from '../map/maplibre';
import type { EditorLook } from '../map/maplibre/SiteEditor';
import { Dialog, DialogHead } from '../ui';
import { RequestMap } from './RequestMap';
import { SlopeControl } from './TerrainPanel';

const PART_NAME = { primary: 'منطقة الانتشار الرئيسية', alternative: 'منطقة الانتشار الفرعية' } as const;
/** The area being corrected is the green one, the only one that moves (owner, 29 Nov 2026); the others stay as drawn. */
const EDITING_LOOK: EditorLook = { tag: 'قيد التعديل', stroke: '#1f9d55', fill: '#2bb36a', symbol: false };
const HOW: Record<'ROUND' | 'BOX' | 'FREE', string> = {
  ROUND: 'دائرة أو شكل بيضاوي — يُعدَّل كما رُسم: حرّكه، أو كبّره وصغّره ومدّه من مقابض الإطار، أو دوّره بـ ↻',
  BOX: 'مربع أو مستطيل — يُعدَّل كما رُسم: حرّكه، أو كبّره وصغّره ومدّه من مقابض الإطار، أو دوّره بـ ↻',
  FREE: 'رسم حر: حرّكه، أو عدّل إطاره، أو اسحب رؤوسه واحداً واحداً',
};
type Tool = 'select' | 'move' | 'vertices';

/**
 * «تعديل بنفسي» (owner, 29 Nov 2026; ADR-117): the approver deciding the current stage corrects a deployment area himself on
 * the request's own map, writes a short note and saves. The server checks the shape, his right and occupied ground again; the
 * change is recorded and shown to the requester and every later stage. He then approves, returns or rejects as usual.
 *
 * What he sees while he corrects it (owner, 29 Nov 2026):
 * - only the area being corrected is green and moves; the site and the other area are drawn as they are;
 * - it is corrected the way it was built — a circle, an ellipse, a square or a rectangle with its frame (move, scale,
 *   stretch, turn) and stays that shape; only a free drawing has its corners dragged one by one;
 * - both distance arrows, site → main area and main → sub area, follow it with the distance, the allowed range and whether
 *   it is within it;
 * - the other units' approved camps in red: an area on one cannot be saved;
 * - the ground's slope inside the areas from the installed elevation model, before and while he moves it.
 */
export function ApproverEditDialog({ request, part, onDone, onClose }: {
  request: RestationingRequest;
  part: 'primary' | 'alternative';
  onDone: (r: RestationingRequest) => void;
  onClose: () => void;
}) {
  const app = useApp();
  const editor = useRef<SiteEditor | null>(null);
  const [map, setMap] = useState<MlMap | null>(null);
  const [live, setLive] = useState<SiteLive | null>(null);
  const [tool, setTool] = useState<Tool>('select');
  const [note, setNote] = useState('');
  const [busy, setBusy] = useState(false);
  const [checks, setChecks] = useState<RestationingChecks | null>(null);
  const [occupied, setOccupied] = useState<OccupiedSite[]>([]);
  const [separation, setSeparation] = useState<Separation | null>(null);
  const [sampler, setSampler] = useState<DemSampler | null | undefined>(undefined);
  const [limits, setLimits] = useState<SlopeLimits>(INITIAL_SLOPE_LIMITS);
  const [slopeOn, setSlopeOn] = useState(true);
  const [slope, setSlope] = useState<SlopeInside | null>(null);
  const original = (part === 'primary' ? request.content.primary : request.content.alternative) as unknown as SiteGeometry | null;
  const other: 'primary' | 'alternative' = part === 'primary' ? 'alternative' : 'primary';
  const kind = useMemo(() => {
    const parts = original ? partsOf(original) : [];
    return parts.length === 1 ? builtAs(parts[0][0]) : 'FREE';
  }, [original]);
  const before = useRef<number | null>(null);

  useEffect(() => {
    let on = true;
    // the allowed ranges of the request's policy, for the distance arrows' verdict
    api.restationingChecks(request.id).then((c) => on && setChecks(c)).catch(() => undefined);
    // the occupied ground around this request: its own units' camps are free
    api.occupiedGroundFor(request.id).then((rows) => on && setOccupied(rows.map(fromServer))).catch(() => on && setOccupied([]));
    // the installed elevation model and the policy's slope colours
    installedTerrain3d().then((t) => on && setSampler(t ? new DemSampler(t.url) : null)).catch(() => on && setSampler(null));
    api.stationingPolicy().then((p) => {
      if (!on) return;
      if (p.inForce?.values.slopeDisplay) setLimits(p.inForce.values.slopeDisplay);
      setSeparation(p.inForce?.values.separation ?? null);
    }).catch(() => undefined);
    return () => {
      on = false;
    };
  }, [request.id]);

  const onMap = (m: MlMap) => {
    if (editor.current || !original) return;
    editor.current = new SiteEditor(m, { onChange: (l) => setLive(l), maxAreaM2: () => null, flyOnFinish: false });
    editor.current.setLook(EDITING_LOOK);
    editor.current.load(original, false);
    setMap(m);
  };
  useEffect(() => () => editor.current?.destroy(), []);
  useEffect(() => {
    if (live && before.current == null) before.current = live.areaM2;
  }, [live]);
  // the tools of the shape as it was built: the frame for every shape, the corners for a free drawing only
  useEffect(() => {
    const ed = editor.current;
    if (!ed || !map) return;
    ed.setMode(tool === 'vertices' ? 'vertices' : 'move');
    ed.setShapeHandles(tool === 'select');
  }, [tool, map]);

  const shape = (live?.geometry ?? original) as SiteGeometry | null;
  const hits = useMemo(() => overlapsOccupied(shape, occupied).map((o) => o.name), [shape, occupied]);
  const near = useMemo(() => nearestGround(shape, occupied, separation), [shape, occupied, separation]);
  const hosted = useMemo(() => onHostLand(shape, occupied), [shape, occupied]);
  useEffect(() => {
    editor.current?.setConflict(hits.length > 0);
  }, [hits.length]);
  // other units' camps stop the area while it is moved, turned or resized (owner, 29 Nov 2026)
  useEffect(() => {
    editor.current?.setBlocked(occupied.length ? (g) => overlapsOccupied(g, occupied).length > 0 : null,
      () => app.toast('أرض مشغولة لوحدة أخرى: توقفت المنطقة عند آخر موضع خالٍ.'));
  }, [occupied, map]); // eslint-disable-line react-hooks/exhaustive-deps

  // the slope inside both areas, the one being corrected as it moves
  useEffect(() => {
    if (!map || !sampler || !slopeOn) return;
    const x = new SlopeInside(map, sampler, limits);
    setSlope(x);
    return () => {
      x.destroy();
      setSlope(null);
    };
  }, [map, sampler, slopeOn, limits]);
  useEffect(() => {
    const g = request.content[other] as unknown as SiteGeometry | null;
    slope?.update(other, g ? partsOf(g) : null, false);
    slope?.setActive(part);
  }, [slope, request.content, other, part]);
  useEffect(() => {
    slope?.update(part, shape ? partsOf(shape) : null, false);
  }, [slope, shape, part]);

  // the two distance arrows as they stand now, with the corrected area where it is being moved to
  const legs = useMemo(() => {
    const c = request.content;
    const isShape = (g: unknown): g is SiteGeometry => !!g && ['Polygon', 'MultiPolygon'].includes((g as { type?: string }).type ?? '');
    const site = [c.site?.geometry, request.currentSites[0]?.geometry].find(isShape) ?? null;
    const primary = part === 'primary' ? shape : (c.primary as unknown as SiteGeometry | null);
    const alternative = part === 'alternative' ? shape : (c.alternative as unknown as SiteGeometry | null);
    const one = (from: SiteGeometry | null, to: SiteGeometry | null, leg: 'primary' | 'alternative', name: string) =>
      from && to ? { leg, name, ...legText(distanceM(centre(from), centre(to)), checks?.legs?.find((x) => x.leg === leg)) } : null;
    return [one(site, primary, 'primary', 'الموقع ← الرئيسية'), one(primary, alternative, 'alternative', 'الرئيسية ← الفرعية')].filter((x) => !!x);
  }, [request, part, shape, checks]);

  const save = async () => {
    const geometry = live?.geometry;
    if (!geometry) return app.toast('ارسم حدود المنطقة أولاً.');
    if (hits.length) return app.toast(PART_NAME[part] + ' ' + occupiedText(hits));
    setBusy(true);
    try {
      const r = await api.approverEditRestationing(request.id, part, geometry, note.trim() || null);
      app.toast('حُفظ تعديلك على ' + PART_NAME[part] + ' — يظهر لمقدم الطلب' + (request.route.some((x) => x.mark === 'APPROVED') ? '، وتعيد المراحل السابقة الاعتماد' : ''));
      onDone(r);
    } catch (e) {
      app.toast((e as Error).message);
    } finally {
      setBusy(false);
    }
  };
  // the request as drawn, with the corrected area where it is now: the map draws its distance arrows, the editor its shape
  const shown = useMemo(() => ({ ...request, content: { ...request.content, [part]: shape } }) as RestationingRequest, [request, part, shape]);
  const occupiedFc = useMemo(() => {
    if (!occupied.length) return null;
    const fc = occupiedFeatures(occupied);
    return { ...fc, features: [...fc.features, ...nearFeatures(near)] };
  }, [occupied, near]);
  const toolButton = (t: Tool, label: string, title: string) => (
    <button type="button" className={'button compact' + (tool === t ? ' primary' : '')} aria-pressed={tool === t} data-tool={t} title={title} onClick={() => setTool(t)}>{label}</button>
  );
  return (
    <Dialog open onClose={onClose} className="large-dialog">
      <DialogHead eyebrow={request.number} title={'تعديل ' + PART_NAME[part]} small="المنطقة الخضراء وحدها تتحرك — تعيد المراحل التي اعتمدت قبلك الاعتماد بعد التعديل، ثم يعود الطلب إليك" onClose={onClose} />
      <div className="dialog-content" data-testid="approver-edit" data-built={kind}>
        <div className="flex" style={{ gap: 8, marginBottom: 6, flexWrap: 'wrap', alignItems: 'center' }}>
          {toolButton('select', 'الإطار', 'الزوايا تكبّر وتصغّر، الجوانب تغيّر العرض أو الطول، ↻ يدوّر')}
          {toolButton('move', 'تحريك', 'اسحب المنطقة كاملة')}
          {kind === 'FREE' && toolButton('vertices', 'الرؤوس', 'اسحب الرؤوس واحداً واحداً')}
          <button type="button" className="button compact" onClick={() => editor.current?.undo()}>↶ تراجع</button>
          <button type="button" className="button compact" onClick={() => editor.current?.reset()}>إعادة الأصل</button>
          <span className="pill" data-testid="approver-edit-area">
            المساحة: {live ? formatArea(live.areaM2) : '—'}
            {before.current != null && live && Math.abs(live.areaM2 - before.current) > 1 ? ` (كانت ${formatArea(before.current)})` : ''}
          </span>
        </div>
        <p className="micro muted" style={{ margin: '0 0 6px' }} data-testid="approver-edit-how">{HOW[kind]}</p>
        <div className="da-chips" data-testid="approver-edit-legs">
          {legs.map((l) => (
            <span key={l.leg} className={'da-chip ' + (l.tone === 'ok' ? 'is-ok' : l.tone === 'none' ? '' : 'is-bad')} data-tone={l.tone}>
              {l.tone === 'ok' ? '✓' : l.tone === 'none' ? '' : '✗'} {l.name}: {l.text}
            </span>
          ))}
          {hits.length > 0 && <span className="da-chip is-bad" data-testid="approver-edit-occupied">✗ {occupiedText(hits)}</span>}
          {near && <span className={'da-chip' + (near.level === 'BLOCK' ? ' is-bad' : near.level === 'WARN' ? ' is-warn' : '')} data-testid="approver-edit-near">{nearText(near)}</span>}
          {hosted && <span className="da-chip is-warn">{HOST_NOTE}</span>}
        </div>
        <div style={{ height: 480, position: 'relative' }}>
          <RequestMap request={shown} checks={checks} mode="terrain" onMap={onMap} fit fitMaxZoom={13} occupied={occupiedFc} editing={part} />
          {map && sampler !== undefined && <SlopeControl on={slopeOn} setOn={setSlopeOn} limits={limits} available={!!sampler} inside={slope} />}
        </div>
        <label className="field" style={{ marginTop: 8 }}>
          <span>ملاحظة لمقدم الطلب (اختيارية)</span>
          <input value={note} onChange={(e) => setNote(e.target.value)} placeholder="مثال: نُقلت المنطقة إلى أرض مستوية ضمن المسافة المسموحة" />
        </label>
      </div>
      <div className="dialog-actions">
        <button className="button primary" disabled={busy || !live?.geometry || hits.length > 0} onClick={() => void save()} data-testid="approver-edit-save">حفظ التعديل</button>
        <button className="button" onClick={onClose}>إلغاء</button>
      </div>
    </Dialog>
  );
}
