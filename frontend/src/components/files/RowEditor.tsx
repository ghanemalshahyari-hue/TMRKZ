import { useState } from 'react';
import type { Site } from '../../api/types';
import { useApp } from '../../lib/app';
import { spotChoices, rowNumber, TYPE_LABEL, type FileRow, type RowEdit, type RowType } from '../../lib/fileReadings';
import { MAIN_KINDS } from '../../lib/siteWizard';
import { OrgTree } from '../map/BrowseTrees';
import { RadiusInput } from './RowTools';

/** One row opened: everything read about the place, each field saved as it is left. */
export function RowEditor({ row, largest, rows, sites, busy, onEdit, onSplit, onMap, onPicture }: {
  row: FileRow;
  largest: number | null;
  rows: FileRow[];
  sites: Site[];
  busy: boolean;
  onEdit: (e: RowEdit) => void;
  onSplit: () => void;
  onMap: () => void;
  onPicture: (() => void) | null;
}) {
  const app = useApp();
  const [picking, setPicking] = useState(false);
  const [more, setMore] = useState('');
  const site = row.type === 'MAIN' || row.type === 'SUB';
  const raw = row.points.map((p) => p.raw);
  const ids = row.units.filter((u) => u.id).map((u) => u.id!);
  const setPoint = (i: number, t: string) => t.trim() !== raw[i] && onEdit({ points: raw.map((x, j) => (j === i ? t : x)) });
  const text = (label: string, value: string, save: (v: string) => void, extra: React.InputHTMLAttributes<HTMLInputElement> = {}) => (
    <label className="field"><span>{label}</span>
      <input key={row.ref + label + value} defaultValue={value} disabled={busy} {...extra} onBlur={(e) => e.target.value !== value && save(e.target.value)} onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()} />
    </label>
  );
  return (
    <div className="fr-editor" data-testid="fr-editor">
      {row.evidence && <blockquote className="fr-evidence"><small>{[row.file, row.page].filter(Boolean).join('، ') || 'المصدر'}</small>{row.evidence.length > 260 ? row.evidence.slice(0, 260) + '…' : row.evidence}</blockquote>}
      <div className="fr-fields">
        {text('الاسم', row.name, (name) => onEdit({ name }))}
        <label className="field"><span>ما هو؟</span>
          <select value={row.type} disabled={busy} onChange={(e) => onEdit({ type: e.target.value as RowType })} data-testid="fr-type">
            {(Object.keys(TYPE_LABEL) as RowType[]).map((t) => <option key={t} value={t}>{TYPE_LABEL[t]}</option>)}
          </select></label>
        {row.type === 'SUB' && (
          <label className="field"><span>يتبع</span>
            <select value={row.parentRef ?? row.parentSiteId ?? ''} disabled={busy} data-testid="fr-parent" onChange={(e) => onEdit({ parent: e.target.value })}>
              <option value="">{row.parentText ? `«${row.parentText}» غير معروف` : 'اختر'}</option>
              <optgroup label="من هذا الملف">
                {rows.filter((r) => r.ref !== row.ref && r.state !== 'EXCLUDED' && (r.type === 'MAIN' || r.type === 'SUB')).map((r) => <option key={r.ref} value={r.ref}>{rowNumber(r)} · {r.name || 'بلا اسم'}</option>)}
              </optgroup>
              <optgroup label="المواقع المسجلة">{sites.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</optgroup>
            </select></label>
        )}
        {site && text('نوع الموقع', row.siteKind, (siteKind) => onEdit({ siteKind }), { list: 'fr-kinds', placeholder: 'موقع' })}
        {site && text('ملاحظات', row.notes ?? '', (notes) => onEdit({ notes }))}
      </div>
      <datalist id="fr-kinds">{MAIN_KINDS.map((k) => <option key={k} value={k} />)}</datalist>

      <div className="fr-block">
        <b>{site ? 'الوحدات المتمركزة فيه' : 'الوحدة صاحبة المنطقة'}</b>
        {row.units.map((u, i) => (
          <div key={i} className="fr-unit">
            {u.id ? <span className="fr-chip ok">{u.name}{u.text && u.text !== u.name ? <small> (في الملف: {u.text})</small> : null}</span> : <span className="fr-chip bad">«{u.text}» لم تُعرف</span>}
            {!u.id && u.options.map((o) => (
              <button key={o.id} type="button" className="button compact" disabled={busy} onClick={() => onEdit({ unitIds: [...ids, o.id] })} title={o.under ? 'تتبع ' + o.under : undefined}>{o.name}{o.under ? ` (${o.under})` : ''}</button>
            ))}
            <button type="button" className="sw-link" disabled={busy} onClick={() => onEdit({ unitIds: ids.filter((x) => x !== u.id) })}>حذف</button>
          </div>
        ))}
        {!picking ? <button type="button" className="sw-link" onClick={() => setPicking(true)} data-testid="fr-add-unit">＋ اختر وحدة من الهيكل</button> : (
          <div className="fr-tree">
            <OrgTree selectedId={null} includeSub={false} onIncludeSub={() => undefined} subOption={false} revision={app.revision} onSelect={(o) => { if (o) onEdit({ unitIds: site ? [...ids, o.id] : [o.id] }); setPicking(false); }} />
            <button type="button" className="sw-link" onClick={() => setPicking(false)}>إغلاق</button>
          </div>
        )}
      </div>

      <div className="fr-block">
        <b>المكان</b>
        {row.points.map((p, i) => (
          <div key={i} className="fr-point">
            <span className="fr-n">{i + 1}</span>
            <input key={p.raw} dir="ltr" defaultValue={p.raw} disabled={busy} aria-label={'إحداثي النقطة ' + (i + 1)} className={p.problem ? 'bad' : ''} onBlur={(e) => setPoint(i, e.target.value)} onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()} />
            <button type="button" className="icon-button" aria-label={'حذف النقطة ' + (i + 1)} disabled={busy} onClick={() => onEdit({ points: raw.filter((_, j) => j !== i) })}>×</button>
            {spotChoices(p).map((c) => <button key={c.text} type="button" className="button compact" disabled={busy} onClick={() => setPoint(i, c.text)}>{c.label}</button>)}
          </div>
        ))}
        <div className="fr-point">
          <span className="fr-n">＋</span>
          <input dir="ltr" value={more} disabled={busy} placeholder="24.4539, 54.3773" aria-label="إحداثي نقطة جديدة" data-testid="fr-new-point" onChange={(e) => setMore(e.target.value)}
            onBlur={() => { if (more.trim()) { onEdit({ points: [...raw, more.trim()] }); setMore(''); } }} onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()} />
        </div>
        <div className="flex" style={{ gap: 8, flexWrap: 'wrap' }}>
          <button type="button" className="button compact" disabled={busy} onClick={onMap} data-testid="fr-on-map">حدّده على الخريطة</button>
          {onPicture && <button type="button" className="button compact" onClick={onPicture}>افتح صورته</button>}
          {row.points.length > 1 && <button type="button" className="button compact" disabled={busy} onClick={onSplit} data-testid="fr-split">كل نقطة موقع مستقل</button>}
        </div>
        <div className="fr-shape" role="group" aria-label="الشكل">
          {([['POINT', 'نقطة'], ['POLYGON', 'حدود من النقاط'], ['CIRCLE', 'دائرة حول النقطة'], ['RECT', 'مستطيل حول النقطة']] as const).map(([k, l]) => (
            <button key={k} type="button" className={'button compact' + (row.shape === k ? ' primary' : '')} aria-pressed={row.shape === k} disabled={busy || (k === 'POLYGON' && row.points.length < 3)} onClick={() => onEdit(k === 'CIRCLE' ? { shape: k, radius: row.radius ?? Math.min(250, largest ?? 250) } : { shape: k })}>{l}</button>
          ))}
          {row.shape === 'CIRCLE' && <RadiusInput value={row.radius} busy={busy} onSave={(radius) => onEdit({ radius })} />}
          {row.shape === 'RECT' && (
            <>
              {text('العرض (م)', String(row.width ?? ''), (v) => onEdit({ width: Number(v) }), { type: 'number', min: 1, max: 50000 })}
              {text('الطول (م)', String(row.length ?? ''), (v) => onEdit({ length: Number(v) }), { type: 'number', min: 1, max: 50000 })}
            </>
          )}
        </div>
      </div>
      {row.fromPicture && (
        <label className="check-label"><input type="checkbox" checked={row.checked} disabled={busy} data-testid="fr-checked" onChange={(e) => onEdit({ checked: e.target.checked })} /> قارنت هذا الصف بالصورة وهو صحيح</label>
      )}
      {row.doubts.length > 0 && <ul className="fr-doubts">{row.doubts.map((d) => <li key={d}>{d}</li>)}</ul>}
      {row.sameName && <p className="site-name-note">يوجد موقع مسجل بالاسم نفسه. ميّز الاسم إن كان موقعاً آخر، أو استبعد الصف.</p>}
    </div>
  );
}
