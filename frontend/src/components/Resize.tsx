import { useEffect, useLayoutEffect, useRef, useState, type KeyboardEvent, type PointerEvent as RPointerEvent } from 'react';
import { columns, dragged, loadSizes, MIN_MAIN, pageZoom, saveSizes, sized, type Sizes } from '../lib/splits';
import './resize.css';

/**
 * Sizes are the person's, as with windows (owner, 30 Dec 2026; ADR-156): every separator between panels is dragged, folds a panel when dragged to
 * its edge, and returns to the usual size with a double click. Kept in this browser only.
 */
const HINT = 'اسحب لتغيير الحجم. نقرتان تعيدان الحجم المعتاد.';

/** One grip: reports the pointer's movement in the page's own pixels. */
function Grip({ row = false, className = '', style, folded = false, label, onStart, onMove, onEnd, onStep, onReset, onOpen }: {
  row?: boolean; className?: string; style?: React.CSSProperties; folded?: boolean; label: string;
  onStart: () => void; onMove: (d: number) => void; onEnd: () => void; onStep: (d: number) => void; onReset: () => void; onOpen: () => void;
}) {
  const from = useRef<{ at: number; moved: boolean } | null>(null);
  const [on, setOn] = useState(false);
  const at = (e: RPointerEvent) => (row ? e.clientY : e.clientX);
  const end = () => {
    if (!from.current) return;
    const { moved } = from.current;
    from.current = null;
    setOn(false);
    document.body.classList.remove('is-resizing');
    if (moved) onEnd();
    else if (folded) onOpen();
  };
  useEffect(() => () => document.body.classList.remove('is-resizing'), []);
  return (
    <div role="separator" tabIndex={0} aria-orientation={row ? 'horizontal' : 'vertical'} aria-label={label} title={HINT} data-testid="resize-grip" data-folded={folded || undefined}
      className={'rz-grip ' + (row ? 'rz-row ' : '') + (on ? 'on ' : '') + className} style={style}
      onPointerDown={(e) => {
        if (e.button !== 0) return;
        e.preventDefault();
        e.currentTarget.setPointerCapture(e.pointerId);
        e.currentTarget.focus({ preventScroll: true });
        from.current = { at: at(e), moved: false };
        setOn(true);
        document.body.classList.add('is-resizing');
        onStart();
      }}
      onPointerMove={(e) => {
        const f = from.current;
        if (!f) return;
        const d = at(e) - f.at;
        if (!f.moved && Math.abs(d) < 3) return;
        f.moved = true;
        onMove(d / pageZoom());
      }}
      onPointerUp={end} onPointerCancel={end} onLostPointerCapture={end}
      onDoubleClick={onReset}
      onKeyDown={(e: KeyboardEvent) => {
        const step = ({ ArrowLeft: row ? 0 : -24, ArrowRight: row ? 0 : 24, ArrowUp: row ? -24 : 0, ArrowDown: row ? 24 : 0 } as Record<string, number>)[e.key];
        if (step) (e.preventDefault(), onStart(), onStep(step));
        else if (e.key === 'Home') (e.preventDefault(), onReset());
        else if (e.key === 'Enter' && folded) (e.preventDefault(), onOpen());
      }}>
      <i />
    </div>
  );
}

type Layout = { left: number; width: number; folded: boolean }[];

/**
 * Put inside a grid of columns: makes the separators between them. `main` is the column that takes the rest, counted from the start, or
 * from the end when negative. `held` marks the columns whose width the page's own buttons decide at the moment.
 */
export function Splits({ id, main, held, onTake, onFold }: {
  id: string; main: number; held?: Record<string, boolean>; onTake?: (side: number) => void; onFold?: (side: number) => void;
}) {
  const probe = useRef<HTMLSpanElement>(null);
  const sizes = useRef<Sizes>(loadSizes(id));
  const props = useRef({ held, onTake, onFold });
  props.current = { held, onTake, onFold };
  const [grips, setGrips] = useState<Layout>([]);
  const last = useRef('');
  const now = useRef<{ widths: number[]; main: number; sign: number }>({ widths: [], main: 0, sign: 1 });

  const place = useRef(() => {});
  place.current = () => {
    const box = probe.current?.parentElement;
    if (!box) return;
    // the page's own layout first: it may be another one now (a phone, a hidden panel)
    box.style.gridTemplateColumns = '';
    const css = getComputedStyle(box);
    const read = () => getComputedStyle(box).gridTemplateColumns.split(' ').map(parseFloat);
    const base = css.display.endsWith('grid') ? read() : [];
    const cells = [...box.children].filter((c) => { const s = getComputedStyle(c); return s.display !== 'none' && s.position !== 'absolute' && s.position !== 'fixed'; });
    cells.forEach((c) => c.removeAttribute('data-split-folded'));
    let out: Layout = [];
    if (base.length > 1 && !base.some(Number.isNaN)) {
      const m = main < 0 ? base.length + main : main;
      const want = columns(base, m, sizes.current, props.current.held);
      const changed = want.some((w, i) => i !== m && Math.abs(w! - base[i]) > 0.5);
      if (changed) box.style.gridTemplateColumns = want.map((w) => (w == null ? 'minmax(0, 1fr)' : w + 'px')).join(' ');
      const tracks = changed ? read() : base;
      want.forEach((w, i) => w === 0 && cells[i]?.setAttribute('data-split-folded', ''));
      if (css.position === 'static') box.style.position = 'relative';
      const rtl = css.direction === 'rtl';
      const gap = parseFloat(css.columnGap) || 0;
      const width = Math.max(12, gap);
      let x = parseFloat(rtl ? css.paddingRight : css.paddingLeft) || 0;
      out = tracks.slice(0, -1).map((t, i) => {
        x += t;
        const middle = x + gap / 2;
        x += gap;
        return { left: (rtl ? box.clientWidth - middle : middle) - width / 2, width, folded: want[sized(i, m)] === 0 };
      });
      now.current = { widths: tracks, main: m, sign: rtl ? -1 : 1 };
    }
    const key = JSON.stringify(out);
    if (key !== last.current) (last.current = key), setGrips(out);
  };

  // `held` follows the page's buttons; the class of the grid follows the rest of its layout
  useLayoutEffect(() => place.current(), [held && JSON.stringify(held)]); // eslint-disable-line react-hooks/exhaustive-deps
  useEffect(() => {
    const box = probe.current?.parentElement;
    if (!box) return;
    let width = -1;
    const sizesSeen = new ResizeObserver(() => {
      if (box.clientWidth !== width) (width = box.clientWidth), place.current();
    });
    sizesSeen.observe(box);
    const changes = new MutationObserver(() => place.current());
    changes.observe(box, { attributes: true, attributeFilter: ['class'], childList: true });
    return () => (sizesSeen.disconnect(), changes.disconnect());
  }, []);

  const start = useRef({ width: 0, was: 0, most: 0 });
  const begin = (i: number) => {
    const { widths, main: m } = now.current;
    const t = sized(i, m);
    start.current = { width: widths[t], was: sizes.current[t - m] ?? widths[t], most: widths[t] + widths[m] - MIN_MAIN };
  };
  const move = (i: number, d: number) => {
    const { main: m, sign } = now.current;
    const t = sized(i, m), side = t - m;
    const px = start.current.width + d * sign * (t < m ? 1 : -1);
    const next = dragged(px, start.current.was, start.current.most);
    if (next < 0 && props.current.onFold) {
      if (!props.current.held?.[side]) props.current.onFold(side);
      return;
    }
    if (props.current.held?.[side]) props.current.onTake?.(side);
    sizes.current = { ...sizes.current, [side]: next };
    place.current();
  };
  const keep = () => saveSizes(id, sizes.current);
  const reset = (i: number) => {
    const { main: m } = now.current;
    const side = sized(i, m) - m;
    const rest = { ...sizes.current };
    delete rest[side];
    sizes.current = rest;
    if (props.current.held?.[side]) props.current.onTake?.(side);
    place.current();
    keep();
  };
  const reopen = (i: number) => {
    const { main: m } = now.current;
    const side = sized(i, m) - m;
    sizes.current = { ...sizes.current, [side]: Math.abs(sizes.current[side] ?? 0) || 300 };
    place.current();
    keep();
  };
  return (
    <>
      <span ref={probe} className="rz-probe" aria-hidden="true" />
      {grips.map((g, i) => (
        <Grip key={i} label="تغيير عرض اللوحة" folded={g.folded} style={{ left: g.left, width: g.width }}
          onStart={() => begin(i)} onMove={(d) => move(i, d)} onEnd={keep} onStep={(d) => (move(i, d), keep())} onReset={() => reset(i)} onOpen={() => reopen(i)} />
      ))}
    </>
  );
}

/** A separator between two things one above the other: sizes the one before it, or the one after it. */
export function RowGrip({ id, of, min = 60 }: { id: string; of: 'before' | 'after'; min?: number }) {
  const box = useRef<HTMLDivElement>(null);
  const size = useRef<number | null>(loadSizes(id).h ?? null);
  const [folded, setFolded] = useState((size.current ?? 0) < 0);
  const start = useRef({ h: 0, most: 0 });
  const target = () => (of === 'before' ? box.current?.previousElementSibling : box.current?.nextElementSibling) as HTMLElement | null | undefined;
  const put = () => {
    const t = target();
    if (!t) return;
    const h = size.current;
    t.classList.toggle('rz-tall', h != null);
    t.style.height = h == null ? '' : Math.max(0, h) + 'px';
    t.toggleAttribute('data-split-folded', h != null && h < 0);
    setFolded(h != null && h < 0);
  };
  useLayoutEffect(put); // the neighbour may be a new element after any change of the page
  const begin = () => {
    const t = target();
    // a strip under a map never takes the map's last 160 pixels; a map may grow down the page
    const over = box.current?.previousElementSibling as HTMLElement | null;
    start.current = { h: t?.offsetHeight ?? 0, most: of === 'before' ? 1600 : (t?.offsetHeight ?? 0) + (over?.offsetHeight ?? 0) - 160 };
  };
  const move = (d: number) => {
    const px = start.current.h + (of === 'before' ? d : -d);
    size.current = of === 'before' ? Math.round(Math.max(200, Math.min(px, 1600))) : dragged(px, Math.max(min, start.current.h), start.current.most, min, min / 2);
    put();
  };
  const keep = () => saveSizes(id, size.current == null ? {} : { h: size.current });
  return (
    <div className="rz-rowbox" ref={box}>
      <Grip row label="تغيير الارتفاع" folded={folded} onStart={begin} onMove={move} onEnd={keep} onStep={(d) => (move(d), keep())}
        onReset={() => ((size.current = null), put(), keep())} onOpen={() => ((size.current = Math.abs(size.current ?? min)), put(), keep())} />
    </div>
  );
}

/**
 * The separator of a panel that floats over a map: `panel` is its selector in the same box, `side` the edge of the box it stands at. The width
 * is given to the page's styles as `--{name}`, so what stands beside the panel follows it.
 */
export function PanelGrip({ name, panel, side, label }: { name: string; panel: string; side: 'left' | 'right'; label: string }) {
  const probe = useRef<HTMLSpanElement>(null);
  const size = useRef<number | null>(loadSizes(name).w ?? null);
  const [at, setAt] = useState<{ left: number; top: number; height: number; folded: boolean } | null>(null);
  const start = useRef({ w: 0, most: 0 });
  const find = () => {
    const box = probe.current?.parentElement;
    return { box, el: box?.querySelector<HTMLElement>(':scope > ' + panel) };
  };
  const put = () => {
    const { box, el } = find();
    if (!box || !el) return;
    const w = size.current;
    if (w == null) box.style.removeProperty('--' + name);
    else box.style.setProperty('--' + name, Math.min(Math.max(0, w), Math.max(MIN_MAIN, box.clientWidth - 420)) + 'px');
    el.toggleAttribute('data-split-folded', w != null && w < 0);
    const next = { left: (side === 'left' ? el.offsetLeft + el.offsetWidth : el.offsetLeft) - 6, top: el.offsetTop, height: Math.max(60, el.offsetHeight), folded: w != null && w < 0 };
    setAt((a) => (a && a.left === next.left && a.top === next.top && a.height === next.height && a.folded === next.folded ? a : next));
  };
  useLayoutEffect(() => {
    put();
    const { box, el } = find();
    if (!box || !el) return;
    const seen = new ResizeObserver(put);
    seen.observe(box);
    seen.observe(el);
    return () => seen.disconnect();
  }, []); // eslint-disable-line react-hooks/exhaustive-deps
  const move = (d: number) => {
    size.current = dragged(start.current.w + (side === 'left' ? d : -d), Math.max(200, start.current.w), start.current.most, 200, 110);
    put();
  };
  const keep = () => saveSizes(name, size.current == null ? {} : { w: size.current });
  return (
    <>
      <span ref={probe} className="rz-probe" aria-hidden="true" />
      {at && (
        <Grip label={label} className="rz-float" folded={at.folded} style={{ left: at.left, top: at.top, height: at.height, width: 12 }}
          onStart={() => { const { box, el } = find(); start.current = { w: el?.offsetWidth ?? 0, most: (box?.clientWidth ?? 0) - 420 }; }}
          onMove={move} onEnd={keep} onStep={(d) => (move(d), keep())} onReset={() => ((size.current = null), put(), keep())}
          onOpen={() => ((size.current = Math.abs(size.current ?? 280)), put(), keep())} />
      )}
    </>
  );
}

const EDGE = 7;

/** A window over the page is resized by its edges and corners, as in Windows; a double click on an edge gives the usual size. It opens at its usual size. */
export function resizableWindow(d: HTMLDialogElement): () => void {
  let drag: { x: number; y: number; w: number; h: number; ex: number; ey: number } | null = null;
  const edges = (e: PointerEvent | MouseEvent) => {
    const r = d.getBoundingClientRect();
    // older browsers give the box in the page's own pixels, newer ones in the window's
    const k = 'currentCSSZoom' in d ? 1 : pageZoom();
    const near = (a: number, b: number) => Math.abs(a - b) <= EDGE;
    if (innerWidth <= 760) return { ex: 0, ey: 0 };
    return { ex: near(e.clientX, r.right * k) ? 1 : near(e.clientX, r.left * k) ? -1 : 0, ey: near(e.clientY, r.bottom * k) ? 1 : near(e.clientY, r.top * k) ? -1 : 0 };
  };
  const cursor = (ex: number, ey: number) => (ex && ey ? (ex === ey ? 'nwse-resize' : 'nesw-resize') : ex ? 'ew-resize' : ey ? 'ns-resize' : '');
  const move = (e: PointerEvent) => {
    if (!drag) {
      const { ex, ey } = edges(e);
      const c = cursor(ex, ey);
      d.classList.toggle('rz-edge', !!c);
      if (d.style.cursor !== c) d.style.cursor = c;
      return;
    }
    // the window stays in the middle, so each side moves with the pointer
    const z = pageZoom();
    if (drag.ex) {
      d.style.maxWidth = 'none';
      d.style.width = Math.round(Math.min((innerWidth - 16) / z, Math.max(300, drag.w + (2 * drag.ex * (e.clientX - drag.x)) / z))) + 'px';
    }
    if (drag.ey) {
      d.style.maxHeight = 'none';
      d.style.height = Math.round(Math.min((innerHeight - 16) / z, Math.max(180, drag.h + (2 * drag.ey * (e.clientY - drag.y)) / z))) + 'px';
    }
  };
  const down = (e: PointerEvent) => {
    const { ex, ey } = edges(e);
    if (e.button !== 0 || (!ex && !ey)) return;
    e.preventDefault();
    e.stopPropagation();
    d.setPointerCapture(e.pointerId);
    drag = { x: e.clientX, y: e.clientY, w: d.offsetWidth, h: d.offsetHeight, ex, ey };
    document.body.classList.add('is-resizing');
  };
  const up = () => {
    drag = null;
    document.body.classList.remove('is-resizing');
  };
  const usual = (e: MouseEvent) => {
    const { ex, ey } = edges(e);
    if (ex || ey) clearWindowSize(d);
  };
  d.addEventListener('pointermove', move);
  d.addEventListener('pointerdown', down, true);
  d.addEventListener('pointerup', up);
  d.addEventListener('pointercancel', up);
  d.addEventListener('dblclick', usual);
  return () => {
    up();
    d.removeEventListener('pointermove', move);
    d.removeEventListener('pointerdown', down, true);
    d.removeEventListener('pointerup', up);
    d.removeEventListener('pointercancel', up);
    d.removeEventListener('dblclick', usual);
  };
}

export function clearWindowSize(d: HTMLElement) {
  for (const p of ['width', 'height', 'max-width', 'max-height', 'cursor']) d.style.removeProperty(p);
}
