import { useEffect, useRef, useState } from 'react';
import { api } from '../api/client';
import type { MainUnitFound, MainUnitSearch } from '../api/types';
import { useApp } from '../lib/app';
import { fullDate } from '../lib/dates';
import { askReason } from './ask';
import { Dialog, DialogHead } from './ui';
import './mainUnitCard.css';

const said = (u: MainUnitFound): string =>
  u.main ? (u.declared ? 'رئيسية — محددة في تمركز' : u.directory ? 'رئيسية — من بيانات الدخول' : 'رئيسية — من الموارد البشرية') : u.under ? 'فرعية — تتبع «' + u.under.name + '»' : 'لا تُعرف وحدتها الرئيسية';

/** Declares a unit a main one, or takes that back, with its reason; returns whether it was done. */
export async function declareMain(id: string, name: string, main: boolean): Promise<boolean> {
  const reason = await askReason(main ? 'تحديد «' + name + '» كوحدة رئيسية' : 'إلغاء تحديد «' + name + '» كوحدة رئيسية', {
    text: main
      ? 'تتبعها كل الوحدات تحتها، ويقف عندها مسار اعتماد الطلبات الجديدة. إذا ذكرت الموارد البشرية وحدتها الرئيسية لاحقاً فقولها هو المعتمد.'
      : 'تعود الوحدات تحتها إلى الوحدة الرئيسية التي فوقها إن وُجدت.',
    ok: main ? 'تحديد كرئيسية' : 'إلغاء التحديد', danger: !main, min: 3,
  });
  if (!reason) return false;
  await api.declareMainUnit(id, main, reason);
  return true;
}

/**
 * «الوحدات الرئيسية» (owner, 17 Dec 2026; ADR-136): the units already in TMRKZ's database, found by name, code or number, each with
 * whether it is a main unit. It asks no HR source, so it answers before one is connected; where HR says nothing, the main unit is
 * declared here.
 */
export function MainUnitsDialog({ onClose, onOpen }: { onClose: () => void; onOpen: (id: string) => void }) {
  const app = useApp();
  const [text, setText] = useState('');
  const [result, setResult] = useState<MainUnitSearch | null>(null);
  const [error, setError] = useState('');
  const asked = useRef(0);
  const search = () => {
    const mine = ++asked.current;
    api.mainUnits(text.trim()).then((r) => mine === asked.current && (setResult(r), setError(''))).catch((e: Error) => mine === asked.current && setError(e.message));
  };
  useEffect(() => {
    const t = window.setTimeout(search, text ? 300 : 0);
    return () => window.clearTimeout(t);
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [text]);
  const declare = (u: MainUnitFound) =>
    declareMain(u.id, u.name, !u.main)
      .then((done) => done && (app.toast(u.main ? 'أُلغي التحديد' : '«' + u.name + '» وحدة رئيسية الآن'), app.bump(), search()))
      .catch((e: Error) => setError(e.message));
  const q = text.trim();
  return (
    <Dialog open onClose={onClose} className="large-dialog au-dialog">
      <DialogHead title="الوحدات الرئيسية" small="تُعرف تلقائياً من الموارد البشرية أو من بيانات الدخول. ابحث هنا لتراها." onClose={onClose} />
      <div className="dialog-content mu-search" data-testid="main-units">
        <input type="search" data-focus autoFocus value={text} onChange={(e) => setText(e.target.value)} placeholder="اسم الوحدة أو رمزها أو رقمها…" aria-label="البحث عن وحدة" data-testid="main-units-search" />
        {result && (
          <p className="micro muted" data-testid="main-units-count">
            في قاعدة البيانات <b>{result.units.toLocaleString('en-US')}</b> وحدة، منها <b>{result.mains.toLocaleString('en-US')}</b> رئيسية ·{' '}
            {result.hr ? 'مصدر الموارد البشرية مفعّل' + (result.syncedAt ? '، آخر نسخة منه ' + fullDate(result.syncedAt) : '') : 'تُعرف الرئيسية من بيانات الدخول تلقائياً'}
          </p>
        )}
        {error && <div className="error-text" role="alert">{error}</div>}
        {result && !result.found.length && (
          <div className="note" data-testid="main-units-none">{q ? 'لا توجد وحدة باسم أو رقم «' + q + '» في قاعدة البيانات.' : 'لا توجد وحدة رئيسية معروفة بعد. تُعرف تلقائياً من الموارد البشرية، أو من بيانات الدخول عند دخول أحد منسوبيها.'}</div>
        )}
        <ul className="mu-found">
          {result?.found.map((u) => (
            <li key={u.id} data-testid="main-units-row" data-main={u.main}>
              <span>
                <b>{u.name}</b>{u.number && !/[A-Za-z]/.test(u.number) && <span className="tiny muted"> {u.number}</span>}
                {u.path && <small>{u.path}</small>}
                <small className={u.main ? 'mu-yes' : undefined}>{u.main ? '✓ ' : ''}{said(u)}{!u.active && ' · متوقفة'}</small>
              </span>
              <span className="mu-acts">
                <button type="button" className="button compact" onClick={() => onOpen(u.id)}>فتح</button>
                {u.declared ? <button type="button" className="button compact" data-testid="main-units-undo" onClick={() => void declare(u)}>إلغاء التحديد</button>
                  : !u.main && u.canDeclare && <button type="button" className="button compact primary" data-testid="main-units-declare" onClick={() => void declare(u)}>تحديد كرئيسية</button>}
              </span>
            </li>
          ))}
        </ul>
      </div>
    </Dialog>
  );
}
