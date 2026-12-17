import { useEffect, useState } from 'react';
import { api } from '../api/client';
import type { MainUnitCardView } from '../api/types';
import { useApp } from '../lib/app';
import { fullDate } from '../lib/dates';
import { declareMain } from './MainUnitsDialog';
import './mainUnitCard.css';

const ICON = { MAIN: '✓', SUB: '↑', WARN: '!' } as const;
/** «الوحدة الرئيسية»: the first rows the server sends before «عرض الكل». */
const FIRST = 50;

/**
 * «الوحدة الرئيسية» on «الوحدات» (owner-approved 16 Dec 2026; ADR-132): whether the chosen unit is a main unit, or which one it
 * belongs to, as HR says. Where HR says nothing — it is not connected yet — the main unit is declared here (ADR-136).
 */
export function MainUnitCard({ orgId, revision, onSelect }: { orgId: string; revision: number; onSelect: (id: string) => void }) {
  const app = useApp();
  const [card, setCard] = useState<MainUnitCardView | null>(null);
  const [error, setError] = useState('');
  const [open, setOpen] = useState(false);
  const [all, setAll] = useState(false);
  useEffect(() => {
    setOpen(false);
    setAll(false);
  }, [orgId]);
  useEffect(() => {
    const ask = new AbortController();
    api
      .mainUnit(orgId, all, ask.signal)
      .then((c) => (setCard(c), setError('')))
      .catch((e: Error) => !ask.signal.aborted && (setCard(null), setError(e.message)));
    return () => ask.abort();
  }, [orgId, all, revision]);
  if (error) return <div className="mu-card"><h4>الوحدة الرئيسية</h4><p className="error-text">{error}</p></div>;
  if (!card || card.id !== orgId) return null;
  const declare = (main: boolean) =>
    void declareMain(card.id, card.name, main).then((done) => done && app.bump()).catch((e: Error) => app.toast(e.message));
  const facts: [string, string | number | null][] = [
    ['رقم الوحدة', card.number],
    ['رقم وحدتها الرئيسية', card.mainNumber],
    ['المستوى', card.level],
    ['وحدات تتبعها', card.below],
    ['في الموارد البشرية', card.hrState],
    ['آخر مزامنة', card.syncedAt ? fullDate(card.syncedAt) : null],
  ];
  return (
    <div className="mu-card" data-testid="main-unit-card" data-kind={card.kind}>
      <h4>الوحدة الرئيسية</h4>
      <div className="mu-said">
        <i aria-hidden="true">{ICON[card.kind]}</i>
        <div>
          <b>{card.title}</b>
          <p>{card.text}</p>
        </div>
      </div>
      <dl>
        {facts.map(([k, v]) => (
          <div key={k}>
            <dt>{k}</dt>
            <dd>{v == null || v === '' ? '—' : v}</dd>
          </div>
        ))}
      </dl>
      <div className="mu-acts">
        {card.main && <button type="button" className="button compact" data-testid="main-unit-go" onClick={() => onSelect(card.main!.id)}>فتح «{card.main.name}»</button>}
        {card.declared ? (
          <button type="button" className="button compact" data-testid="main-unit-undo" onClick={() => declare(false)}>إلغاء تحديدها كرئيسية</button>
        ) : card.canDeclare && card.kind !== 'MAIN' && (
          <button type="button" className="button compact" data-testid="main-unit-declare" onClick={() => declare(true)}>تحديد كوحدة رئيسية</button>
        )}
        {card.below > 0 && (
          <button type="button" className="button compact" data-testid="main-unit-below" aria-expanded={open} onClick={() => setOpen(!open)}>
            {open ? 'إخفاء الوحدات التابعة' : 'عرض الوحدات التابعة (' + card.below.toLocaleString('en-US') + ')'}
          </button>
        )}
      </div>
      {open && (
        <div className="mu-below">
          <div className="mu-levels">
            {card.levels.map((l) => (
              <span key={l.level ?? 'x'}>{l.level == null ? 'بلا مستوى' : 'المستوى ' + l.level}: <b>{l.units}</b></span>
            ))}
          </div>
          <div className="table-scroll">
            <table className="data-table">
              <thead>
                <tr><th>الوحدة</th><th>المستوى</th><th>رقمها</th><th>رقم وحدتها الرئيسية</th></tr>
              </thead>
              <tbody>
                {card.units.map((u) => (
                  <tr key={u.id}>
                    <td style={{ paddingInlineStart: 8 + Math.min(u.depth - 1, 10) * 14 }}>
                      <button type="button" className="text-link" onClick={() => onSelect(u.id)}>{u.name}</button>
                    </td>
                    <td>{u.level ?? '—'}</td>
                    <td>{u.number ?? '—'}</td>
                    <td>{u.mainNumber ?? '—'}</td>
                  </tr>
                ))}
              </tbody>
            </table>
          </div>
          {card.units.length < card.below && (
            <div className="mu-more">
              يظهر {card.units.length.toLocaleString('en-US')} من {card.below.toLocaleString('en-US')}.
              {card.units.length <= FIRST && <button type="button" className="button compact" data-testid="main-unit-all" onClick={() => setAll(true)}>عرض الكل</button>}
            </div>
          )}
        </div>
      )}
    </div>
  );
}
