import { useEffect, useId, useState } from 'react';
import type { LandInside as Inside } from '../../api/client';
import { landRelease, landText } from '../../lib/land';
import { landInside, showLand, useLandReady } from './maplibre/land';
import './landInside.css';

/** The answer about one area: a line that says it, the numbers, the source. */
export function LandAnswer({ r }: { r: Inside }) {
  const t = landText(r);
  return (
    <div className="land-answer" data-testid="land-answer" data-buildings={r.buildings}>
      <b className={t.found ? 'found' : ''}>{t.title}</b>
      {t.rows.length > 0 && <dl>{t.rows.map(([k, v]) => <div key={k}><dt>{k}</dt><dd>{v}</dd></div>)}</dl>}
      {t.notes.map((n) => <p key={n}>{n}</p>)}
      <small>من بيانات {r.source} بتاريخ <bdi>{landRelease(r.release)}</bdi>. للعلم فقط، وقد ينقصها مبنى جديد أو بعيد.</small>
    </div>
  );
}

/**
 * «المباني والطرق في المنطقة» beside a shape being drawn or shown. It asks once the shape rests, and colours what is inside on the map.
 * It stops nothing and is not saved. Absent while the data is not on the server. `brief`: for a shape that is only looked at, one line
 * that opens, and the colours only when asked for.
 */
export function LandInside({ geometry, title = 'المباني والطرق في المنطقة', brief = false }: { geometry: unknown; title?: string; brief?: boolean }) {
  const id = useId();
  const ready = useLandReady();
  const [r, setR] = useState<Inside | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [on, setOn] = useState(!brief);
  const type = (geometry as { type?: string } | null | undefined)?.type;
  const key = ready && (type === 'Polygon' || type === 'MultiPolygon') ? JSON.stringify(geometry) : null;
  useEffect(() => {
    setR(null);
    setError(null);
    if (!key) return;
    let live = true;
    const t = setTimeout(() => {
      landInside(JSON.parse(key)).then((x) => live && setR(x), (e: Error) => live && setError(e.message));
    }, 350);
    return () => {
      live = false;
      clearTimeout(t);
    };
  }, [key]);
  useEffect(() => {
    showLand(id, on && r ? r.shapes : null);
    return () => showLand(id, null);
  }, [id, on, r]);
  if (!key) return null;
  const colour = r?.shapes && r.shapes.features.length > 0 && <label><input type="checkbox" checked={on} onChange={(e) => setOn(e.target.checked)} /> تلوينها على الخريطة</label>;
  if (brief) {
    return (
      <details className="land-inside" data-testid="land-inside">
        <summary>{title}: <b>{error ?? (r ? landText(r).title : 'جارٍ الحساب…')}</b></summary>
        {r && <LandAnswer r={r} />}
        {colour}
      </details>
    );
  }
  return (
    <section className="land-inside" aria-label={title} data-testid="land-inside">
      <header>
        <h4>{title}</h4>
        {colour}
      </header>
      {error ? <p role="alert">{error}</p> : r ? <LandAnswer r={r} /> : <p role="status">جارٍ الحساب…</p>}
    </section>
  );
}
