import { useState } from 'react';
import type { RequestPart } from '../../api/types';

export type PartChoice = 'APPROVE' | 'CHANGES' | 'REJECT';

const STATE_TEXT: Record<string, string> = {
  APPROVED: 'معتمد',
  REOPENED: 'عُدّل بعد اعتماده: يُقرَّر من جديد',
  CHANGES_REQUESTED: 'تعديل مطلوب',
  EDITED: 'عُدّل بعد طلب التعديل',
  PENDING: 'بانتظار القرار',
  REJECTED: 'مرفوضة',
};
const TONE: Record<string, string> = { APPROVED: 'ok', REOPENED: 'warn', CHANGES_REQUESTED: 'bad', EDITED: 'warn', PENDING: 'none', REJECTED: 'bad' };

/** Which parts still need this stage's decision: those it has not approved, or approved and changed since. */
export const openParts = (parts: readonly RequestPart[]) => parts.filter((p) => p.current !== 'APPROVED');

const names = (parts: readonly RequestPart[]) => parts.map((p) => p.label).join(' و');

/** What sending these choices does, said before it is sent. */
export function partsOutcome(all: readonly RequestPart[], choice: Record<string, PartChoice>): { text: string; button: string; tone: 'ok' | 'back' | 'no' } {
  const open = openParts(all);
  const changes = open.filter((p) => choice[p.part] === 'CHANGES');
  const refused = open.filter((p) => choice[p.part] === 'REJECT');
  if (changes.length) return { text: `يُعاد الطلب إلى مقدمه لتعديل ${names(changes)}، ثم يعود إليك مباشرة. ما اعتمدته يبقى معتمداً.`, button: 'إعادة للتعديل', tone: 'back' };
  if (refused.length && refused.length === all.length) return { text: 'يُرفض الطلب كاملاً.', button: 'رفض الطلب', tone: 'no' };
  if (refused.length) return { text: `يُعتمد الطلب من دون ${names(refused)}؛ ولمقدم الطلب أن يطلبها وحدها بطلب جديد.`, button: 'اعتماد الباقي', tone: 'no' };
  return { text: 'كل الأجزاء معتمدة.', button: 'اعتماد كل الأجزاء', tone: 'ok' };
}

/**
 * «الاعتماد الجزئي» (ADR-090; made easier for the owner on 28 Dec 2026, ADR-139): folded until it is wanted, since the everyday
 * answer is on the whole request. Every part starts as approved and the approver marks only the one with a remark; one sentence
 * says what will happen, and one button does it. A part this stage approved and that has not changed is kept and not decided
 * again. The decision is the server's: RETURN when a part needs changes, APPROVE when all are approved.
 */
export function PartReviewPanel({ parts, busy, onDecide, finalStage = false }: {
  parts: readonly RequestPart[];
  busy: boolean;
  onDecide: (choices: Record<string, PartChoice>, notes: Record<string, string>) => void;
  /** The final approval may also refuse an area alone (owner, 29 Nov 2026): the other goes on, the refused one is asked for alone. */
  finalStage?: boolean;
}) {
  const [shown, setShown] = useState(false);
  const [marked, setMarked] = useState<Record<string, PartChoice>>({});
  const [notes, setNotes] = useState<Record<string, string>>({});
  const open = openParts(parts);
  const choice = Object.fromEntries(open.map((p) => [p.part, marked[p.part] ?? 'APPROVE'])) as Record<string, PartChoice>;
  const outcome = partsOutcome(parts, choice);
  // what is to be changed, or why it is refused, is written where it is marked: its requester reads it on that part
  const missing = open.filter((p) => choice[p.part] !== 'APPROVE' && (notes[p.part] ?? '').trim().length < 5);
  if (!open.length) return null;
  return (
    <section className="pr-panel" data-testid="part-review" aria-label="الاعتماد الجزئي">
      <button type="button" className="button pr-open" aria-expanded={shown} onClick={() => setShown(!shown)} data-testid="part-open">
        {shown ? 'إغلاق الاعتماد الجزئي' : 'الملاحظة على جزء واحد فقط؟ اعتماد جزئي'}
      </button>
      {shown && (
        <>
          <p className="pr-lead">غيّر الجزء الذي عليه ملاحظة فقط، واترك الباقي معتمداً.</p>
          <ul className="pr-list">
            {parts.map((p) => {
              const kept = p.current === 'APPROVED';
              const c = choice[p.part];
              const pick = (to: PartChoice, label: string, id: string) => (
                <button type="button" className={'pr-pick' + (c === to ? ' on is-' + to.toLowerCase() : '')} aria-pressed={c === to} data-testid={`part-${id}-${p.part}`} onClick={() => setMarked({ ...marked, [p.part]: to })}>{label}</button>
              );
              return (
                <li key={p.part} className={'pr-row' + (kept ? ' is-kept' : '')} data-part={p.part}>
                  <div className="pr-head">
                    <b>{p.label}</b>
                    {p.current !== 'PENDING' && <span className={'da-chip is-' + TONE[p.current]} data-testid={`part-state-${p.part}`}>{STATE_TEXT[p.current] ?? p.current}</span>}
                  </div>
                  {p.last && p.last.state !== p.current && <small className="tz-muted">آخر قرار: {STATE_TEXT[p.last.state] ?? p.last.state} — {p.last.stageLabel}{p.last.note ? ': ' + p.last.note : ''}</small>}
                  {kept ? (
                    <small className="pr-kept">✓ اعتمدته سابقاً ولم يتغير.</small>
                  ) : (
                    <div className="pr-choose" role="group" aria-label={'قرار ' + p.label}>
                      {pick('APPROVE', 'معتمد', 'approve')}
                      {pick('CHANGES', 'يحتاج تعديلاً', 'changes')}
                      {finalStage && p.part !== 'SITE' && pick('REJECT', 'مرفوض', 'reject')}
                    </div>
                  )}
                  {!kept && c !== 'APPROVE' && (
                    <input className="sw-input" aria-label={(c === 'REJECT' ? 'سبب رفض ' : 'ما المطلوب في ') + p.label} autoFocus
                      placeholder={c === 'REJECT' ? 'سبب الرفض (يراه مقدم الطلب)' : 'ما المطلوب تعديله؟ (يراه مقدم الطلب)'} value={notes[p.part] ?? ''} onChange={(e) => setNotes({ ...notes, [p.part]: e.target.value })} />
                  )}
                </li>
              );
            })}
          </ul>
          <p className={'pr-outcome is-' + outcome.tone} role="status" data-testid="part-outcome"><b>النتيجة:</b> {outcome.text}</p>
          <button type="button" className={'button ' + (outcome.tone === 'ok' ? 'primary' : 'danger')} data-testid="part-decide" disabled={busy || missing.length > 0} onClick={() => onDecide(choice, notes)}>
            {outcome.button}
          </button>
          {missing.length > 0 && <p className="micro tz-muted">اكتب ملاحظتك على {names(missing)} أولاً (5 أحرف على الأقل).</p>}
        </>
      )}
    </section>
  );
}

/**
 * For the requester of a returned request: which parts are approved and which need changes — each part to change with a
 * button straight to it on the map (owner, 29 Nov 2026: «direct him to the page he needs to edit»).
 */
export function ReturnedParts({ parts, onEdit }: { parts: readonly RequestPart[]; onEdit?: (part: string) => void }) {
  const shown = parts.filter((p) => p.last);
  if (!shown.length) return null;
  return (
    <ul className="pr-list pr-returned" data-testid="returned-parts">
      {shown.map((p) => (
        <li key={p.part} className="pr-row">
          <div className="pr-head">
            <b>{p.label}</b>
            {/* changed since it was returned: green, ready to send (owner, 29 Nov 2026) */}
            {p.current === 'EDITED' || p.last!.state === 'EDITED'
              ? <span className="da-chip is-ok" data-testid={'part-edited-' + p.part}>✓ عُدّل — جاهز للإرسال</span>
              : <span className={'da-chip is-' + TONE[p.last!.state]}>{STATE_TEXT[p.last!.state] ?? p.last!.state}</span>}
          </div>
          <small className="tz-muted">{p.last!.state === 'APPROVED' ? 'معتمد في «' + p.last!.stageLabel + '»: تعديله يعيد فتح اعتماده.' : p.last!.note ?? p.last!.stageLabel}</small>
          {onEdit && (p.last!.state === 'CHANGES_REQUESTED' || p.last!.state === 'EDITED') && (
            <button type="button" className="button primary compact" data-testid={'edit-part-' + p.part} onClick={() => onEdit(p.part)}>✎ عدّل {p.label}</button>
          )}
        </li>
      ))}
    </ul>
  );
}
