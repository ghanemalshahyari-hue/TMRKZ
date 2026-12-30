import { useMemo, useRef, useState } from 'react';
import { parseCoordinate, fmtLatLon } from '../../lib/coordFormats';
import { rowNumber, type FileRow } from '../../lib/fileReadings';
import { fitOf, turnOf, type Anchor, type Spot } from '../../lib/pictureFit';
import { Dialog, DialogHead } from '../ui';
import { Splits } from '../Resize';

/**
 * A page's picture, large, beside the rows read from it; and «ثبّت الصورة على الخريطة»: for a drawn map with no coordinates written on
 * it, the person marks two spots they know and then clicks the place of each site. The program guesses nothing.
 */
export function PictureView({ src, title, rows, target, onClose, onPlace }: {
  src: string;
  title: string;
  rows: FileRow[];
  /** The row to place when the picture was opened from it. */
  target: string | null;
  onClose: () => void;
  onPlace: (ref: string, text: string) => Promise<void>;
}) {
  const img = useRef<HTMLImageElement>(null);
  const [placing, setPlacing] = useState(!!target);
  const [spots, setSpots] = useState<(Spot | null)[]>([null, null]);
  const [texts, setTexts] = useState(['', '']);
  const [ref, setRef] = useState(target ?? '');
  const [click, setClick] = useState<Spot | null>(null);
  const [busy, setBusy] = useState(false);
  const [big, setBig] = useState(false);
  const known = useMemo(() => texts.map((t) => (t.trim() ? parseCoordinate(t) : null)), [texts]);
  const anchors = spots.map((s, i) => { const k = known[i]; return s && k && k.ok ? ({ ...s, lat: k.lat, lng: k.lon } as Anchor) : null; });
  const fit = anchors[0] && anchors[1] ? fitOf(anchors[0], anchors[1]) : null;
  const turn = anchors[0] && anchors[1] ? turnOf(anchors[0], anchors[1]) : 0;
  const step = !spots[0] || !known[0]?.ok ? 0 : !spots[1] || !known[1]?.ok ? 1 : 2;
  const at = fit && click ? fit.at(click) : null;
  const open = rows.filter((r) => r.state === 'OPEN');
  const press = (e: React.MouseEvent) => {
    if (!placing || !img.current) return;
    const box = img.current.getBoundingClientRect();
    const k = img.current.naturalWidth / box.width;
    const p = { x: (e.clientX - box.left) * k, y: (e.clientY - box.top) * k };
    if (step < 2) setSpots((s) => s.map((x, i) => (i === step ? p : x)));
    else setClick(p);
  };
  const dot = (p: Spot, label: string, cls: string) =>
    img.current && <span key={label} className={'fr-dot ' + cls} style={{ left: (p.x / img.current.naturalWidth) * 100 + '%', top: (p.y / img.current.naturalHeight) * 100 + '%' }}>{label}</span>;
  return (
    <Dialog open onClose={onClose} className="large-dialog fr-picture-dialog" labelledBy="fr-picture">
      <DialogHead title={title} onClose={onClose} />
      <div className="fr-picture">
      <Splits id="picture" main={1} />
        <div className={'fr-picture-side'}>
          <div className="flex" style={{ gap: 8, flexWrap: 'wrap' }}>
            <button type="button" className="button compact" onClick={() => setBig(!big)}>{big ? 'الصورة كاملة' : 'تكبير'}</button>
            <button type="button" className={'button compact' + (placing ? ' primary' : '')} aria-pressed={placing} data-testid="fr-place" onClick={() => setPlacing(!placing)}>حدّد المواقع من الصورة</button>
          </div>
          {!placing ? <p className="muted">قارن الأرقام المقروءة بالصورة. إن كانت خريطة بلا إحداثيات مكتوبة فاضغط «حدّد المواقع من الصورة».</p> : (
            <>
              {[0, 1].map((i) => (
                <div key={i} className={'fr-anchor' + (step === i ? ' on' : '')}>
                  <b>{i === 0 ? 'النقطة المعروفة الأولى' : 'النقطة المعروفة الثانية'}</b>
                  <span className="muted">{spots[i] ? 'حُددت على الصورة.' : step === i ? 'انقر مكانها على الصورة.' : 'بعد الأولى.'}</span>
                  <input dir="ltr" aria-label={'إحداثي النقطة المعروفة ' + (i + 1)} placeholder="24.4539, 54.3773" value={texts[i]} onChange={(e) => setTexts((t) => t.map((x, j) => (j === i ? e.target.value : x)))} />
                  {texts[i].trim() && known[i] && !known[i]!.ok && <span className="fr-bad">{(known[i] as { error: string }).error}</span>}
                  {spots[i] && <button type="button" className="sw-link" onClick={() => (setSpots((s) => s.map((x, j) => (j === i ? null : x))), setClick(null))}>غيّر مكانها</button>}
                </div>
              ))}
              {step === 2 && !fit && <p className="fr-bad">النقطتان متقاربتان جداً. اختر نقطتين متباعدتين.</p>}
              {fit && (
                <div className="fr-anchor on">
                  {turn > 25 && <p className="fr-bad">الصورة مائلة {Math.round(turn)} درجة عن الشمال. إن كان الشمال أعلى الصورة فإحدى النقطتين في غير مكانها.</p>}
                  <b>انقر مكان الموقع على الصورة</b>
                  <label className="field"><span>الموقع</span>
                    <select value={ref} onChange={(e) => setRef(e.target.value)} data-testid="fr-place-row">
                      <option value="">اختر الصف</option>
                      {open.map((r) => <option key={r.ref} value={r.ref}>{rowNumber(r)} · {r.name || 'بلا اسم'}</option>)}
                    </select></label>
                  {at && <span dir="ltr" data-testid="fr-place-at">{fmtLatLon(at.lat, at.lng, 5)}</span>}
                  <button type="button" className="button primary" disabled={!at || !ref || busy} data-testid="fr-place-use"
                    onClick={() => { setBusy(true); void onPlace(ref, fmtLatLon(at!.lat, at!.lng, 6)).then(() => { setClick(null); setRef(''); }).finally(() => setBusy(false)); }}>اعتمد هذا المكان للصف</button>
                  <p className="muted">الناتج تقريبي بقدر دقة الصورة ودقة النقطتين. راجعه على الخريطة قبل الحفظ.</p>
                </div>
              )}
            </>
          )}
        </div>
        <div className="fr-picture-main">
          <div className={'fr-sheet' + (placing ? ' placing' : '') + (big ? ' big' : '')} onClick={press}>
            <img ref={img} src={src} alt={title} data-testid="fr-picture" draggable={false} />
            {placing && spots.map((s, i) => s && dot(s, String(i + 1), 'known'))}
            {placing && click && dot(click, '؟', 'new')}
            {placing && fit && open.flatMap((r) => r.points.filter((p) => !p.problem && p.lat != null).slice(0, 1).map((p) => {
              const s = fit.spot({ lat: p.lat!, lng: p.lng! });
              const w = img.current?.naturalWidth ?? 0, h = img.current?.naturalHeight ?? 0;
              return s.x >= 0 && s.y >= 0 && s.x <= w && s.y <= h ? dot(s, 'ص' + rowNumber(r), 'row') : null;
            }))}
          </div>
        </div>
      </div>
    </Dialog>
  );
}
