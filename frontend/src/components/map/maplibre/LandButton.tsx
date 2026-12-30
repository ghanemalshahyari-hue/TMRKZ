import { useEffect, useId, useRef, useState, type PointerEvent as ReactPointerEvent } from 'react';
import type { Map as MlMap } from 'maplibre-gl';
import type { LandInside as Inside } from '../../../api/client';
import { Icon } from '../../ui';
import { LandAnswer } from '../LandInside';
import { landInside, showLand } from './land';

type Point = [number, number];

/** Keeps a point only when the hand moved on: a slow hand gives hundreds of points for the same line. */
const near = (a: Point, b: Point) => Math.hypot(a[0] - b[0], a[1] - b[1]) < 4;

/**
 * «المباني والطرق» on every map (ADR-157): draw round any place with one movement of the hand, or take what the map shows now, and read
 * how many buildings and roads are inside. The drawing lies over the map, so it never touches what the page itself draws; nothing is saved.
 */
export function LandButton({ map, beside, after }: { map: MlMap; beside: boolean; after: boolean }) {
  const id = useId();
  const [open, setOpen] = useState(false);
  const [drawing, setDrawing] = useState(false);
  const [line, setLine] = useState<Point[]>([]);
  const [ring, setRing] = useState<Point[] | null>(null);
  const [answer, setAnswer] = useState<{ r?: Inside; error?: string } | null>(null);
  const [, moved] = useState(0);
  const sheet = useRef<HTMLDivElement>(null);
  const asked = useRef(0);

  const clear = () => {
    asked.current++;
    setLine([]);
    setRing(null);
    setAnswer(null);
    showLand(id, null);
  };
  const close = () => {
    clear();
    setDrawing(false);
    setOpen(false);
  };
  useEffect(() => () => showLand(id, null), [id]);
  useEffect(() => {
    if (!open) return;
    const key = (e: KeyboardEvent) => e.key === 'Escape' && close();
    document.addEventListener('keydown', key);
    return () => document.removeEventListener('keydown', key);
  });
  // the outline of the area follows the map
  useEffect(() => {
    if (!ring) return;
    const again = () => moved((n) => n + 1);
    map.on('move', again);
    map.on('resize', again);
    return () => {
      map.off('move', again);
      map.off('resize', again);
    };
  }, [map, ring]);

  const ask = (r: Point[]) => {
    const mine = ++asked.current;
    setRing(r);
    setAnswer({});
    showLand(id, null);
    landInside({ type: 'Polygon', coordinates: [r] }).then(
      (x) => {
        if (mine !== asked.current) return;
        setAnswer({ r: x });
        showLand(id, x.shapes);
      },
      (e: Error) => mine === asked.current && setAnswer({ error: e.message }),
    );
  };
  const degrees = (p: Point): Point => {
    const l = map.unproject(p);
    return [+l.lng.toFixed(6), +l.lat.toFixed(6)];
  };
  const here = () => {
    setDrawing(false);
    const { clientWidth: w, clientHeight: h } = map.getContainer();
    const r = ([[0, 0], [w, 0], [w, h], [0, h], [0, 0]] as Point[]).map(degrees);
    ask(r);
  };
  // points are kept in the map's own pixels. The page is drawn smaller than its size and the map is not, so a pixel of the sheet over
  // the map is not a pixel of the map: what is asked must be exactly what was drawn
  const at = (e: ReactPointerEvent): Point => {
    const box = map.getContainer();
    const b = box.getBoundingClientRect();
    return [((e.clientX - b.left) * box.offsetWidth) / b.width, ((e.clientY - b.top) * box.offsetHeight) / b.height];
  };
  const down = (e: ReactPointerEvent) => {
    if (e.button !== 0) return;
    sheet.current!.setPointerCapture(e.pointerId);
    clear();
    setLine([at(e)]);
  };
  const move = (e: ReactPointerEvent) => {
    if (!line.length) return;
    const p = at(e);
    setLine((l) => (l.length && near(l[l.length - 1], p) ? l : [...l, p]));
  };
  const up = () => {
    const l = line;
    setLine([]);
    if (l.length < 3) return;
    setDrawing(false);
    const r = l.map(degrees);
    ask([...r, r[0]]);
  };
  // never taller than the map it stands on: a phone's map is low
  const room = open ? Math.max(150, map.getContainer().getBoundingClientRect().height - 80) : 0;
  const outline = line.length > 1 ? line : ring && !drawing ? ring.map((p) => { const q = map.project(p); return [q.x, q.y] as Point; }) : null;

  return (
    <>
      {open && (
        <div ref={sheet} className={'land-sheet' + (drawing ? ' drawing' : '')} data-testid="land-sheet" onPointerDown={drawing ? down : undefined} onPointerMove={drawing ? move : undefined}
          onPointerUp={drawing ? up : undefined} onPointerCancel={() => setLine([])}>
          {outline && <svg aria-hidden="true" viewBox={`0 0 ${map.getContainer().offsetWidth} ${map.getContainer().offsetHeight}`} preserveAspectRatio="none"><path d={'M' + outline.map((p) => p.map((v) => v.toFixed(1)).join(' ')).join('L') + (line.length ? '' : 'Z')} /></svg>}
          {drawing && !line.length && <p>اضغط على الخريطة وحرّك المؤشر حول المنطقة، ثم ارفع يدك.</p>}
        </div>
      )}
      <div className={'ml-library land-tool' + (beside ? ' beside' : '') + (after ? ' after' : '')}>
        <button type="button" className="ml-library-button" aria-expanded={open} onClick={() => (open ? close() : (setOpen(true), setDrawing(true)))} data-testid="land-button">
          <Icon name="building" /> المباني والطرق
        </button>
        {open && (
          <div className="ml-library-panel land-panel" role="group" aria-label="المباني والطرق في منطقة" data-testid="land-panel" style={{ maxHeight: `min(430px, ${Math.round(room)}px)` }}>
            <div className="land-panel-ways">
              <button type="button" className={'button compact' + (drawing ? ' primary' : '')} aria-pressed={drawing} onClick={() => (clear(), setDrawing(true))} data-testid="land-draw">{answer ? 'رسم منطقة أخرى' : 'رسم منطقة'}</button>
              <button type="button" className="button compact" onClick={here} data-testid="land-view">ما تعرضه الخريطة الآن</button>
              <button type="button" className="land-close" aria-label="إغلاق" onClick={close}>×</button>
            </div>
            {!answer ? <p>ارسم حول أي مكان لتعرف ما فيه من مبانٍ وطرق.</p> : answer.error ? <p role="alert">{answer.error}</p> : answer.r ? <LandAnswer r={answer.r} /> : <p role="status">جارٍ الحساب…</p>}
          </div>
        )}
      </div>
    </>
  );
}
