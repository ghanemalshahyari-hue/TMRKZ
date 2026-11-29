import { fullDate } from '../../lib/dates';

/** One approval step of an access request, as the server reads it (owner, 29 Nov 2026). */
export type AccessRouteStep = {
  key: string;
  name: string;
  role: string | null;
  state: 'DONE' | 'CURRENT' | 'UPCOMING' | 'SKIPPED' | 'REJECTED' | 'RETURNED';
  unit: string | null;
  skipReason?: string | null;
  decision?: string;
  by?: string;
  byRole?: string;
  byUnit?: string;
  note?: string | null;
  at?: string;
  since?: string;
  holders?: string[];
};

const STATE: Record<AccessRouteStep['state'], [string, string]> = {
  DONE: ['✓', 'تمت'],
  CURRENT: ['●', 'بانتظار القرار'],
  UPCOMING: ['', 'قادمة'],
  SKIPPED: ['⤼', 'تم التجاوز'],
  REJECTED: ['✕', 'رُفض'],
  RETURNED: ['↩', 'أُعيد للتعديل'],
};

const DECISION: Record<string, string> = {
  APPROVE: 'اعتماد',
  APPROVED: 'اعتماد',
  RECOMMEND: 'توصية',
  RECOMMENDED: 'توصية',
  REJECT: 'رفض',
  REJECTED: 'رفض',
  RETURN: 'إعادة للتعديل',
  RETURNED: 'إعادة للتعديل',
};

/**
 * «مسار الاعتماد» of an access request (owner, 29 Nov 2026): every step in order with its state, who may decide the open step,
 * and who decided each done step, what and when — so the person and everyone responsible can follow the request.
 */
export function AccessRoute({ steps }: { steps?: AccessRouteStep[] }) {
  if (!steps?.length) return null;
  return (
    <div className="access-route" data-testid="access-route" style={{ marginTop: 8, flexBasis: "100%", width: "100%" }}>
      <div className="micro" style={{ marginBottom: 4 }}>
        <b>مسار الاعتماد:</b>{' '}
        {steps.map((s, i) => (
          <span key={s.key} data-state={s.state} style={{ fontWeight: s.state === 'CURRENT' ? 700 : undefined }}>
            {i > 0 && ' ← '}
            {STATE[s.state][0] && STATE[s.state][0] + ' '}
            {s.name}
          </span>
        ))}
      </div>
      <table className="data-table" data-testid="access-route-table">
        <thead>
          <tr>
            <th>#</th>
            <th>المرحلة</th>
            <th>الجهة</th>
            <th>الحالة</th>
            <th>المسؤول / القرار</th>
            <th>التاريخ</th>
            <th>ملاحظة</th>
          </tr>
        </thead>
        <tbody>
          {steps.map((s, i) => (
            <tr key={s.key} data-state={s.state}>
              <td className="latin">{i + 1}</td>
              <td>
                {s.name}
                {s.role && <div className="micro muted">{s.role}</div>}
              </td>
              <td>{s.unit ?? '—'}</td>
              <td>
                {STATE[s.state][0]} {STATE[s.state][1]}
              </td>
              <td>
                {s.by ? (
                  <>
                    {DECISION[s.decision ?? ''] ?? s.decision} — {s.by}
                    {(s.byRole || s.byUnit) && <div className="micro muted">{[s.byRole, s.byUnit].filter(Boolean).join(' · ')}</div>}
                  </>
                ) : s.state === 'CURRENT' ? (
                  s.holders?.length ? <span className="latin-mixed">{s.holders.join('، ')}</span> : <span className="error-text">لا يوجد صاحب لهذا الدور يغطي الجهة</span>
                ) : s.state === 'SKIPPED' ? (
                  s.skipReason ?? '—'
                ) : (
                  '—'
                )}
              </td>
              <td>{s.at ? fullDate(s.at) : s.since ? 'منذ ' + fullDate(s.since) : '—'}</td>
              <td>{s.note || '—'}</td>
            </tr>
          ))}
        </tbody>
      </table>
    </div>
  );
}
