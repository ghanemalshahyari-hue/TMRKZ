import { fullTime } from '../../lib/dates';
import './accessTrail.css';

type State = 'DONE' | 'CURRENT' | 'UPCOMING' | 'SKIPPED' | 'REJECTED' | 'RETURNED' | 'CANCELLED';

/** «متابعة الطلب» as the server reads it: the steps in order, and everything done since the request was sent. */
export type AccessTrailData = {
  steps: { title: string; state: State; detail: string | null; at: string | null }[];
  log: { action: string; where: string | null; who: string | null; result: string; state: State; at: string | null; notes: string | null }[];
};

const MARK: Record<State, string> = { DONE: '✓', CURRENT: '●', UPCOMING: '', SKIPPED: '↷', REJECTED: '✕', RETURNED: '↩', CANCELLED: '–' };

/**
 * «متابعة الطلب» (owner, 17 Dec 2026, as the movement programme): the same diagram and log for the applicant and for everyone who
 * decides — who it waits for now, who decided what and when, and the permissions that came of it.
 */
export function AccessTrail({ trail, open = false }: { trail?: AccessTrailData; open?: boolean }) {
  if (!trail) return null;
  const next = trail.log.findIndex((l) => !l.at);
  return (
    <section className="at" data-testid="access-trail" aria-label="متابعة الطلب">
      <ol className="at-flow">
        {trail.steps.map((s, i) => (
          <li key={i} className="at-node" data-state={s.state}>
            <span className="at-dot" aria-hidden="true">{MARK[s.state] || i + 1}</span>
            <span className="at-text">
              <b>{s.title}</b>
              {s.detail && <small>{s.detail}</small>}
              {s.at && <small>{fullTime(s.at)}</small>}
            </span>
          </li>
        ))}
      </ol>
      <details className="at-log" open={open}>
        <summary>سجل الإجراءات من تقديم الطلب إلى الاعتماد ({trail.log.length})</summary>
        <div className="table-scroll">
          <table className="data-table">
            <thead>
              <tr><th>#</th><th>الإجراء</th><th>الجهة / الدور</th><th>المنفّذ</th><th>النتيجة</th><th>التاريخ</th><th>ملاحظات</th></tr>
            </thead>
            <tbody>
              {trail.log.map((l, i) => [
                i === next && <tr key="next" className="at-wait"><td colSpan={7}>المراحل التالية — لم تتم بعد</td></tr>,
                <tr key={i} data-state={l.state}>
                  <td className="latin">{i + 1}</td>
                  <td><b>{l.action}</b></td>
                  <td>{l.where || '—'}</td>
                  <td>{l.who || '—'}</td>
                  <td><span className="at-badge" data-state={l.state}>{l.result}</span></td>
                  <td>{l.at ? fullTime(l.at) : '—'}</td>
                  <td>{l.notes || '—'}</td>
                </tr>,
              ])}
            </tbody>
          </table>
        </div>
      </details>
    </section>
  );
}
