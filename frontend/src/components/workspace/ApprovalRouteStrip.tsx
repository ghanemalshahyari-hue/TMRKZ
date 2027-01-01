import type { RestationingChecks, RestationingRequest } from '../../api/types';
import { fullDate } from '../../lib/dates';
import { NO_HOLDER, routeStrip, routeTable, type RouteTone, type StripStatus } from '../../lib/workspace';
import { Icon } from '../ui';
import { No } from './RequestsRail';

/** The coloured mark of a row's outcome (owner, 29 Nov 2026): what happened at a glance. */
const ROW_MARK: Record<RouteTone, string> = {
  done: '✓', sent: '✓', carried: '↺', skipped: '⤼', returned: '↩', rejected: '✕', current: '●', upcoming: '○', edited: '✎', none: '•',
};

const MARK: Record<StripStatus, [string, string]> = {
  done: ['✓', 'مكتملة'],
  carried: ['↺', 'محمولة من قرار سابق'],
  skipped: ['⤼', 'تم التجاوز — لا يوجد معتمد للسلسلة الهرمية'],
  current: ['●', 'المرحلة الحالية'],
  upcoming: ['', 'قادمة'],
  rejected: ['✕', 'رُفض الطلب'],
  returned: ['↩', 'أعادت الطلب للتعديل'],
};


/**
 * The approval strip along the bottom of the map (§15): the request's ACTUAL route, stage by stage — fixed label, unit,
 * status, who decided and when, the current stage — with the full history (every stage's facts, earlier routes and the
 * submissions) one click away. Nothing is assumed about which levels exist.
 */
export function ApprovalRouteStrip({ request, checks, open, setOpen, no }: { /** Its number among the parts of the open request. */ no?: number; request: RestationingRequest; checks: RestationingChecks | null; open: boolean; setOpen: (o: boolean) => void }) {
  const { nodes, expected } = routeStrip(request, checks);
  const r = request;
  const rows = routeTable(r, checks);
  return (
    <div className={'tz-strip rs-route' + (open ? ' open' : '')}>
      <div className="tz-strip-head">
        <h3>
          {no ? <No n={no} /> : <Icon name="route" />} مسار الاعتماد {r.routeNo > 1 ? `(البناء ${r.routeNo})` : ''} {expected && <small>المسار المتوقع عند الإرسال</small>}
        </h3>
        <button className="tz-tool" aria-expanded={open} onClick={() => setOpen(!open)}>
          {open ? 'إخفاء التفاصيل' : 'السجل الكامل'} <Icon name="chevron" />
        </button>
      </div>
      <ol className="tz-steps" aria-label="مراحل الاعتماد">
        {nodes.map((n) => (
          <li key={n.key} className={'tz-step ' + n.status} aria-current={n.status === 'current' ? 'step' : undefined} title={MARK[n.status][1]}>
            <span className="tz-step-mark" aria-label={MARK[n.status][1]}>{MARK[n.status][0]}</span>
            {/* the place that decides the step, not the stage's name (owner, 29 Nov 2026); several places one under another */}
            {n.places.length > 1 ? (
              <ul className="rs-places">{n.places.map((p) => <li key={p}><b>{p}</b></li>)}</ul>
            ) : n.places.length === 1 ? (
              <b>{n.places[0]}</b>
            ) : n.role && !expected ? (
              // before sending, the place is not worked out yet: that is not «nobody holds it»
              <b className="rs-noholder">{NO_HOLDER}</b>
            ) : (
              <b>{n.label}</b>
            )}
            {n.role && <small className="rs-stage-unit">{n.role}</small>}
            {n.person && <small>{n.status === 'carried' ? 'اعتمده سابقاً' : n.key === 'requester' ? '' : 'قرره'} {n.person}</small>}
            {n.at && n.key !== 'requester' && <small className="tz-muted">{fullDate(n.at)}</small>}
            {n.note && <small className="tz-muted">{n.note}</small>}
          </li>
        ))}
      </ol>
      <div className="tz-strip-history" hidden={!open}>
        {/* «سجل الإجراءات» (owner, 29 Nov 2026): every step stays a row of its own as a reference — what happened at the end
            of the row, in words and as a coloured mark (routeTable) */}
        <table className="data-table rs-route-table" data-testid="route-actions">
          <thead>
            <tr>
              <th>#</th>
              <th>الجهة</th>
              <th>الصفة</th>
              <th>بواسطة</th>
              <th>التاريخ</th>
              <th>السبب / الملاحظة</th>
              <th>الإجراء</th>
              <th aria-label="الحالة">الحالة</th>
            </tr>
          </thead>
          <tbody>
            {rows.map((row, i) => (
              <tr key={row.key} data-action={row.action} data-tone={row.tone} data-pending={row.tone === 'current' ? 'current' : row.tone === 'upcoming' ? 'upcoming' : undefined}
                className={row.tone === 'current' ? 'is-current' : row.tone === 'upcoming' ? 'tz-muted' : undefined}>
                <td className="latin">{i + 1}</td>
                <td>{row.place.length ? row.place.map((p) => <div key={p}>{p}</div>) : '—'}</td>
                <td>{row.role ?? '—'}</td>
                <td>{row.by ?? '—'}</td>
                <td>{row.at ? fullDate(row.at) : '—'}</td>
                <td>{row.note ?? '—'}</td>
                <td>{row.outcome}</td>
                <td><span className={'rs-mark ' + row.tone} title={row.outcome} aria-label={row.outcome}>{ROW_MARK[row.tone]}</span></td>
              </tr>
            ))}
          </tbody>
        </table>
      </div>
    </div>
  );
}

