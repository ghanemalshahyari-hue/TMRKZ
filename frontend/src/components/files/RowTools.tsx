import { useState } from 'react';
import type { Site } from '../../api/types';
import { rowNumber, TYPE_LABEL, type FileReading, type FileRow, type RowEdit, type RowsShown, type RowType } from '../../lib/fileReadings';

const SIZES = [100, 250, 500, 1000];

/** «نقطة أم دائرة»: optional, for every place given as one point; asked where there is such a place. */
export function PointShape({ value, largest, busy, onChange }: { value: number | null; largest: number | null; busy: boolean; onChange: (radius: number | null) => void }) {
  const [own, setOwn] = useState(false);
  const other = value != null && !SIZES.includes(value);
  return (
    <div className="fr-pointshape" role="group" aria-label="شكل المواقع المكتوبة نقطةً واحدة" data-testid="fr-pointshape">
      <span>المواقع المكتوبة نقطةً واحدة:</span>
      <button type="button" className={'button compact' + (value == null ? ' primary' : '')} aria-pressed={value == null} disabled={busy} onClick={() => (setOwn(false), onChange(null))}>نقطة فقط</button>
      {SIZES.filter((m) => largest == null || m <= largest).map((m) => <button key={m} type="button" className={'button compact' + (value === m ? ' primary' : '')} aria-pressed={value === m} disabled={busy} onClick={() => (setOwn(false), onChange(m))}>دائرة {m} م</button>)}
      {own || other ? <RadiusInput value={other ? value : null} busy={busy} onSave={onChange} /> : <button type="button" className="button compact" disabled={busy} onClick={() => setOwn(true)}>مقدار آخر</button>}
      <small className="muted">نصف القطر حول النقطة. {largest != null && `أكبر ما تسمح به سياسة التمركز ${largest} متراً. `}تغييره لا يمس صفاً اخترت شكله بنفسك.</small>
    </div>
  );
}

export function RadiusInput({ value, busy, onSave }: { value: number | null; busy: boolean; onSave: (m: number) => void }) {
  return (
    <label className="fr-radius"><input key={String(value)} type="number" min={10} max={25000} defaultValue={value ?? ''} disabled={busy} aria-label="نصف القطر بالمتر" data-testid="fr-radius" placeholder="750"
      onBlur={(e) => Number(e.target.value) > 0 && Number(e.target.value) !== value && onSave(Number(e.target.value))} onKeyDown={(e) => e.key === 'Enter' && e.currentTarget.blur()} /> م</label>
  );
}

export type Narrow = { q: string; show: RowsShown; file: string };

/** Search and filters over many rows. */
export function RowsFilter({ r, by, setBy }: { r: FileReading; by: Narrow; setBy: (n: Narrow) => void }) {
  const n = (f: (x: FileRow) => boolean) => r.rows.filter(f).length;
  const shown: [RowsShown, string, number][] = [
    ['ALL', 'الكل', r.rows.length],
    ['NEEDS', 'يحتاج إكمالاً', n((x) => x.state === 'OPEN' && x.problems.length > 0)],
    ['READY', 'جاهز', n((x) => x.state === 'OPEN' && !x.problems.length)],
    ['SAVED', 'محفوظ', n((x) => x.state === 'SAVED')],
    ['EXCLUDED', 'مستبعد', n((x) => x.state === 'EXCLUDED')],
  ];
  return (
    <div className="fr-filter">
      <input type="search" placeholder="ابحث باسم موقع أو وحدة أو رقم صف" aria-label="بحث في الصفوف" value={by.q} onChange={(e) => setBy({ ...by, q: e.target.value })} data-testid="fr-search" />
      {r.files.length > 1 && <select aria-label="الملف" value={by.file} onChange={(e) => setBy({ ...by, file: e.target.value })}><option value="">كل الملفات</option>{r.files.map((f) => <option key={f.id} value={f.id}>{f.name}</option>)}</select>}
      <div className="fr-shows" role="group" aria-label="حالة الصفوف">
        {shown.filter(([k, , c]) => k === 'ALL' || c > 0 || k === by.show).map(([k, l, c]) => <button key={k} type="button" className={'button compact' + (by.show === k ? ' primary' : '')} aria-pressed={by.show === k} data-show={k} onClick={() => setBy({ ...by, show: k })}>{l} ({c})</button>)}
      </div>
    </div>
  );
}

/** One change to every chosen row. */
export function ManyRows({ rows, all, sites, busy, onEdit }: { rows: FileRow[]; all: FileRow[]; sites: Site[]; busy: boolean; onEdit: (e: RowEdit) => void }) {
  const [circle, setCircle] = useState(false);
  const up = all.filter((x) => x.state !== 'EXCLUDED' && !x.type.startsWith('D') && all.length <= 400);
  return (
    <div className="fr-many" data-testid="fr-many">
      <select value="" disabled={busy} aria-label="نوع المحدد" data-testid="fr-many-type" onChange={(e) => onEdit({ type: e.target.value as RowType })}>
        <option value="">غيّر النوع إلى…</option>{(Object.keys(TYPE_LABEL) as RowType[]).map((t) => <option key={t} value={t}>{TYPE_LABEL[t]}</option>)}
      </select>
      <select value="" disabled={busy} aria-label="ما يتبعه المحدد" data-testid="fr-many-parent" onChange={(e) => onEdit({ type: 'SUB', parent: e.target.value })}>
        <option value="">اجعلها تابعة لـ…</option>
        <optgroup label="من هذه القراءة">{up.map((x) => <option key={x.ref} value={x.ref}>{rowNumber(x)} · {x.name || 'بلا اسم'}</option>)}</optgroup>
        <optgroup label="المواقع المسجلة">{sites.map((s) => <option key={s.id} value={s.id}>{s.name}</option>)}</optgroup>
      </select>
      <button type="button" className="button compact" disabled={busy} onClick={() => (setCircle(false), onEdit({ shape: 'POINT' }))}>نقطة</button>
      {circle ? <RadiusInput value={null} busy={busy} onSave={(m) => (setCircle(false), onEdit({ shape: 'CIRCLE', radius: m }))} /> : <button type="button" className="button compact" disabled={busy} onClick={() => setCircle(true)}>دائرة…</button>}
      <button type="button" className="button compact" disabled={busy} data-testid="fr-many-out" onClick={() => onEdit({ excluded: true })}>استبعد</button>
      {rows.some((x) => x.fromPicture && !x.checked) && <button type="button" className="button compact" disabled={busy} onClick={() => onEdit({ checked: true })}>قارنتها بالصور وهي صحيحة</button>}
    </div>
  );
}
